package com.danielsapps.suite1337.core.automation

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.remote.sync.FolderSyncWorkScheduler
import com.danielsapps.suite1337.core.remote.sync.toDomain
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.workflow.WorkflowBatchInputItem
import com.danielsapps.suite1337.core.workflow.WorkflowBatchJobSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Off-by-default token-authenticated **External Automation** receiver for Tasker / MacroDroid.
 *
 * Supported actions:
 * - [ACTION_RUN_SYNC_PAIR]: Enqueues constrained `WorkManager` folder sync (`extra_profile_id`,
 *   `extra_profile_name`, or `extra_all = true`).
 * - [ACTION_RUN_AI_WORKFLOW]: Enqueues a saved workflow preset (`extra_workflow_id` or
 *   `extra_workflow_name`, plus `extra_input_uris` string array or comma-separated extra).
 * - [ACTION_TOGGLE_LOCAL_FILE_SERVER]: Starts, stops, or toggles the LAN file server
 *   (`extra_state`: `"start"`, `"stop"`, or `"toggle"`).
 * - [ACTION_AUTOMATION]: Multiplexed entrypoint selecting via `extra_command`.
 */
class ExternalAutomationReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val app = context.applicationContext as? VideoEditorApplication ?: return
        val pending = goAsync()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        scope.launch {
            try {
                handleIntent(context.applicationContext, app, intent, action)
            } catch (t: Throwable) {
                Log.w(TAG, "Automation command ignored due to error (${t.javaClass.simpleName})")
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun handleIntent(
        context: Context,
        app: VideoEditorApplication,
        intent: Intent,
        action: String
    ) {
        val container = app.container
        val settings = container.appSettingsPreferences.awaitLoadedSettings()
        val token = intent.getStringExtra(EXTRA_TOKEN)
        val authorized = container.externalAutomationManager.verifyToken(
            isAutomationEnabled = settings.externalAutomationEnabled,
            incomingToken = token
        )
        if (!authorized) return

        val resolvedCommand = if (action == ACTION_AUTOMATION) {
            when (intent.getStringExtra(EXTRA_COMMAND)?.trim()?.lowercase()) {
                "run_sync_pair", "sync" -> ACTION_RUN_SYNC_PAIR
                "run_ai_workflow", "workflow" -> ACTION_RUN_AI_WORKFLOW
                "toggle_local_file_server", "lan_server" -> ACTION_TOGGLE_LOCAL_FILE_SERVER
                else -> return
            }
        } else {
            action
        }

        when (resolvedCommand) {
            ACTION_RUN_SYNC_PAIR -> {
                if (!settings.automationAllowSyncPair || !settings.isFeatureVisible(AppFeature.FOLDER_SYNC)) return
                val profileId = intent.getStringExtra(EXTRA_PROFILE_ID)?.trim().orEmpty()
                val profileName = intent.getStringExtra(EXTRA_PROFILE_NAME)?.trim().orEmpty()
                val runAll = intent.getBooleanExtra(EXTRA_ALL, profileId.isEmpty() && profileName.isEmpty())
                val profiles = container.appDatabase.folderSyncDao().getAllProfiles()
                    .map { it.toDomain() }
                    .filter { it.isEnabled }
                val targets = when {
                    profileId.isNotEmpty() -> profiles.filter { it.profileId == profileId }
                    profileName.isNotEmpty() -> profiles.filter { it.name.equals(profileName, ignoreCase = true) }
                    runAll -> profiles
                    else -> emptyList()
                }
                targets.forEach { profile ->
                    FolderSyncWorkScheduler.enqueueImmediateSync(
                        context = context,
                        profile = profile,
                        globalAllowMobileData = settings.allowMobileDataTransfers,
                        isManualTrigger = false
                    )
                }
            }

            ACTION_RUN_AI_WORKFLOW -> {
                if (!settings.automationAllowAiWorkflow || !settings.isFeatureVisible(AppFeature.WORKFLOW_BUILDER)) return
                val workflowId = intent.getStringExtra(EXTRA_WORKFLOW_ID)?.trim().orEmpty()
                val workflowName = intent.getStringExtra(EXTRA_WORKFLOW_NAME)?.trim().orEmpty()
                val allPresets = container.workflowPresetRepository.getAllPresets()
                val preset = when {
                    workflowId.isNotEmpty() -> allPresets.firstOrNull { it.id == workflowId }
                    workflowName.isNotEmpty() -> allPresets.firstOrNull { it.name.equals(workflowName, ignoreCase = true) }
                    else -> allPresets.firstOrNull()
                } ?: return

                val uriStrings = intent.getStringArrayListExtra(EXTRA_INPUT_URIS)
                    ?: intent.getStringExtra(EXTRA_INPUT_URIS)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
                    ?: return
                val items = uriStrings.mapNotNull { raw ->
                    val parsed = runCatching { Uri.parse(raw) }.getOrNull() ?: return@mapNotNull null
                    val name = parsed.lastPathSegment?.substringAfterLast('/').orEmpty().ifBlank { "media_item" }
                    WorkflowBatchInputItem(
                        itemId = UUID.randomUUID().toString(),
                        uriString = raw,
                        displayName = name
                    )
                }
                if (items.isEmpty()) return
                // Guard against unattended cloud/protected media leaks in automation
                if (!settings.allowByokCloudAi &&
                    preset.steps.any {
                        it.enabled && it is com.danielsapps.suite1337.core.workflow.WorkflowStepSpec.NextcloudTaskProcessingStep &&
                            !settings.hasAnyVisibleRemoteOrSyncFeature()
                    }
                ) {
                    return
                }
                container.jobQueueRepository.enqueueWorkflowBatch(
                    spec = WorkflowBatchJobSpec(
                        batchId = UUID.randomUUID().toString(),
                        preset = preset,
                        items = items
                    )
                )
            }

            ACTION_TOGGLE_LOCAL_FILE_SERVER -> {
                if (!settings.automationAllowLocalServer || !settings.isFeatureVisible(AppFeature.LAN_FILE_SERVER)) return
                val desired = intent.getStringExtra(EXTRA_STATE)?.trim()?.lowercase().orEmpty().ifBlank { "toggle" }
                val controller = container.localFileServerController
                val running = controller.state.value.isRunning
                when (desired) {
                    "stop", "off", "false" -> controller.requestStopServer()
                    "start", "on", "true" -> runCatching { controller.requestStartServer() }
                    else -> {
                        if (running) {
                            controller.requestStopServer()
                        } else {
                            runCatching { controller.requestStartServer() }
                        }
                    }
                }
            }
        }
    }

    companion object {
        private const val TAG = "SuiteAutomationRx"

        const val ACTION_AUTOMATION = "com.danielsapps.suite1337.action.AUTOMATION"
        const val ACTION_RUN_SYNC_PAIR = "com.danielsapps.suite1337.action.RUN_SYNC_PAIR"
        const val ACTION_RUN_AI_WORKFLOW = "com.danielsapps.suite1337.action.RUN_AI_WORKFLOW"
        const val ACTION_TOGGLE_LOCAL_FILE_SERVER = "com.danielsapps.suite1337.action.TOGGLE_LOCAL_FILE_SERVER"

        const val EXTRA_TOKEN = "token"
        const val EXTRA_COMMAND = "command"
        const val EXTRA_PROFILE_ID = "profile_id"
        const val EXTRA_PROFILE_NAME = "profile_name"
        const val EXTRA_ALL = "all"
        const val EXTRA_WORKFLOW_ID = "workflow_id"
        const val EXTRA_WORKFLOW_NAME = "workflow_name"
        const val EXTRA_INPUT_URIS = "input_uris"
        const val EXTRA_STATE = "state"
    }
}
