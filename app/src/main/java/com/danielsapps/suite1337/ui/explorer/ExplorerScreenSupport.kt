package com.danielsapps.suite1337.ui.explorer

import android.content.res.Resources
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbOptions
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbnailJobManager
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.data.local.IncludedNetworkGalleryFolderEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal object ExplorerScreenSupport {
    fun buildIncludeDraft(
        mount: ExplorerMount,
        remotePath: String,
        fallbackName: String,
        includedLanFolders: List<IncludedNetworkGalleryFolderEntity>,
        serverLabel: String?
    ): IncludeNetworkFolderDraft {
        val normPath = ExplorerPathUtils.normalizePath(remotePath)
        val existing = includedLanFolders.firstOrNull {
            it.mountId == mount.mountId && ExplorerPathUtils.normalizePath(it.remotePath) == normPath
        }
        return buildIncludeNetworkFolderDraft(mount, remotePath, fallbackName, existing, serverLabel)
    }

    fun launchRecursiveThumbnails(
        roots: List<ExplorerNode>,
        options: RecursiveThumbOptions,
        state: ExplorerUiState,
        viewModel: ExplorerViewModel,
        manager: RecursiveThumbnailJobManager,
        resources: Resources,
        coroutineScope: CoroutineScope,
        snackbarHostState: SnackbarHostState,
        runGatedIfLanMount: (String?, () -> Unit) -> Unit,
        onOpenEditsConversionsQueue: (() -> Unit)?,
        onDismissSheet: () -> Unit
    ) {
        val first = roots.firstOrNull() ?: return
        val specs = roots.mapNotNull { root ->
            val serverLabel = viewModel.resolveVirtualServerEntryForMount(root.mountId)
                ?.let { it.displayName.ifBlank { it.hostLabel } }.orEmpty()
            buildRecursiveThumbJobSpec(listOf(root), options, state.mounts, serverLabel, resources)
        }
        if (specs.isEmpty()) return
        runGatedIfLanMount(first.mountId) {
            val results = viewModel.enqueueRecursiveThumbnailsSelection(manager, specs)
            val paired = specs.zip(results)
            onDismissSheet()
            coroutineScope.launch {
                val showQueueAction = onOpenEditsConversionsQueue != null && state.settings.isFeatureVisible(AppFeature.TRANSFERS_QUEUE)
                val message = formatRecursiveThumbEnqueueSnackbar(
                    results = paired.map { it.second },
                    specLabels = paired.map { it.first.rootLabel },
                    resources = resources
                )
                val result = snackbarHostState.showSnackbar(
                    message = message,
                    actionLabel = if (showQueueAction) resources.getString(R.string.thumb_queue_action_view_queue) else null
                )
                if (result == SnackbarResult.ActionPerformed) onOpenEditsConversionsQueue?.invoke()
            }
        }
    }
}
