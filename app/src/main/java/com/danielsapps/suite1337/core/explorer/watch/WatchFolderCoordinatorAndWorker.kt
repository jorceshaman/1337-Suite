package com.danielsapps.suite1337.core.explorer.watch

import android.content.Context
import android.os.FileObserver
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Coordinates debounced [FileObserver] watchers + `WorkManager` periodic fallback scans for local
 * Watch-Folder automation rules. Stops all observers and cancels all tagged work immediately when
 * [AppFeature.WATCH_FOLDER_RULES] is hidden in `hiddenFeatureIds`.
 */
class WatchFolderCoordinator(
    private val context: Context,
    private val ruleRepository: WatchFolderRuleRepository,
    private val loopGuard: WatchFolderLoopGuard
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val observers = ConcurrentHashMap<String, FileObserver>()

    fun reconcileVisibility(settings: AppSettings) {
        if (!settings.isFeatureVisible(AppFeature.FILE_EXPLORER) ||
            !settings.isFeatureVisible(AppFeature.WATCH_FOLDER_RULES)
        ) {
            stopAllObservers()
            runCatching { WorkManager.getInstance(context).cancelAllWorkByTag(WORK_TAG) }
            return
        }
        scope.launch {
            val rules = ruleRepository.getRulesSnapshot()
            syncObserversLocked(rules)
            schedulePeriodicFallback(hasEnabledRules = rules.any { it.enabled })
        }
    }

    fun triggerImmediateScan(ruleId: String? = null, bypassDebounce: Boolean = true) {
        val data = workDataOf(
            KEY_RULE_ID to (ruleId ?: ""),
            KEY_BYPASS_DEBOUNCE to bypassDebounce
        )
        val req = OneTimeWorkRequestBuilder<WatchFolderAutomationWorker>()
            .setInputData(data)
            .addTag(WORK_TAG)
            .build()
        val unique = if (ruleId.isNullOrBlank()) "watch_folder_scan_all" else "watch_folder_scan_$ruleId"
        runCatching {
            WorkManager.getInstance(context).enqueueUniqueWork(unique, ExistingWorkPolicy.REPLACE, req)
        }
    }

    fun stopAllObservers() {
        observers.values.forEach { runCatching { it.stopWatching() } }
        observers.clear()
    }

    private fun syncObserversLocked(rules: List<WatchFolderRule>) {
        val activeDirs = rules.filter { it.enabled }.map { it.watchedDirPath }.toSet()
        val existingKeys = observers.keys.toList()
        existingKeys.filterNot { it in activeDirs }.forEach { dirPath ->
            observers.remove(dirPath)?.let { runCatching { it.stopWatching() } }
        }
        activeDirs.filterNot { it in observers.keys }.forEach { dirPath ->
            val dir = File(dirPath)
            if (!dir.isDirectory) return@forEach
            val observer = createObserver(dir, rules.filter { it.enabled && it.watchedDirPath == dirPath })
            runCatching {
                observer.startWatching()
                observers[dirPath] = observer
            }
        }
    }

    private fun createObserver(dir: File, dirRules: List<WatchFolderRule>): FileObserver {
        val mask = FileObserver.CLOSE_WRITE or FileObserver.MOVED_TO
        return object : FileObserver(dir, mask) {
            override fun onEvent(event: Int, path: String?) {
                val fileName = path ?: return
                if (WatchFolderLoopGuard.isIgnoredFileName(fileName)) return
                val file = File(dir, fileName)
                if (loopGuard.isSelfWriteSuppressed(file)) return
                val delaySec = dirRules
                    .filter { WatchFolderRuleCodec.matchesGlob(fileName, it.globPattern) }
                    .minOfOrNull { it.debounceSeconds } ?: return
                enqueueDebouncedScan(dir.absolutePath, delaySec)
            }
        }
    }

    private fun enqueueDebouncedScan(dirPath: String, delaySeconds: Int) {
        val data = workDataOf(
            KEY_RULE_ID to "",
            KEY_BYPASS_DEBOUNCE to false
        )
        val req = OneTimeWorkRequestBuilder<WatchFolderAutomationWorker>()
            .setInitialDelay(delaySeconds.coerceIn(1, 300).toLong(), TimeUnit.SECONDS)
            .setInputData(data)
            .addTag(WORK_TAG)
            .build()
        val unique = "watch_folder_evt_${dirPath.hashCode()}"
        runCatching {
            WorkManager.getInstance(context).enqueueUniqueWork(unique, ExistingWorkPolicy.REPLACE, req)
        }
    }

    private fun schedulePeriodicFallback(hasEnabledRules: Boolean) {
        val wm = runCatching { WorkManager.getInstance(context) }.getOrNull() ?: return
        if (!hasEnabledRules) {
            wm.cancelUniqueWork(PERIODIC_WORK_NAME)
            return
        }
        val req = PeriodicWorkRequestBuilder<WatchFolderAutomationWorker>(15, TimeUnit.MINUTES)
            .setInputData(workDataOf(KEY_BYPASS_DEBOUNCE to false))
            .addTag(WORK_TAG)
            .build()
        wm.enqueueUniquePeriodicWork(PERIODIC_WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, req)
    }

    companion object {
        const val WORK_TAG = "suite1337_watch_folder_rules"
        private const val PERIODIC_WORK_NAME = "suite1337_watch_folder_periodic"
        const val KEY_RULE_ID = "rule_id"
        const val KEY_BYPASS_DEBOUNCE = "bypass_debounce"
    }
}

class WatchFolderAutomationWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? VideoEditorApplication ?: return Result.success()
        val container = app.container
        val settings = runCatching { container.appSettingsPreferences.awaitLoadedSettings() }
            .getOrDefault(container.appSettingsPreferences.settingsState.value)
        if (!settings.isFeatureVisible(AppFeature.FILE_EXPLORER) ||
            !settings.isFeatureVisible(AppFeature.WATCH_FOLDER_RULES)
        ) {
            container.watchFolderCoordinator.reconcileVisibility(settings)
            return Result.success()
        }
        val targetRuleId = inputData.getString(WatchFolderCoordinator.KEY_RULE_ID).orEmpty()
        val bypassDebounce = inputData.getBoolean(WatchFolderCoordinator.KEY_BYPASS_DEBOUNCE, false)
        val rules = container.watchFolderRuleRepository.getRulesSnapshot()
            .filter { if (targetRuleId.isNotBlank()) it.id == targetRuleId else it.enabled }
        for (rule in rules) {
            container.watchFolderActionExecutor.executeRule(rule, bypassDebounce = bypassDebounce)
        }
        return Result.success()
    }
}
