package com.danielsapps.suite1337.ui.explorer

import com.danielsapps.suite1337.core.explorer.ExplorerClipboard
import com.danielsapps.suite1337.core.explorer.ExplorerConflictPrompt
import com.danielsapps.suite1337.core.explorer.ExplorerSortConfig
import com.danielsapps.suite1337.core.explorer.ExplorerTransferErrorStripState
import com.danielsapps.suite1337.core.explorer.ExplorerTransferProgress
import com.danielsapps.suite1337.core.explorer.ExplorerViewMode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerBookmark
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.remote.smb.ExplorerRemoteThumbMode
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.ui.UiText
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine

internal object ExplorerViewModelUiStateBuilder {
    private data class CoreSlice(
        val mounts: List<ExplorerMount>,
        val quotas: Map<String, ExplorerStorageQuota>,
        val tabs: List<ExplorerTabState>,
        val tabContents: Map<String, ExplorerTabContentState>,
        val leftIdx: Int,
        val rightIdx: Int,
        val focused: ExplorerPane,
        val dualOverride: Boolean?
    )

    private data class PrefSlice(
        val bookmarks: List<ExplorerBookmark>,
        val selected: Map<String, ExplorerNode>,
        val viewMode: ExplorerViewMode,
        val sort: ExplorerSortConfig,
        val showHidden: Boolean,
        val allFiles: Boolean,
        val settings: AppSettings,
        val unlocked: Boolean
    )

    private data class OverlaySlice(
        val clip: ExplorerClipboard?,
        val tx: ExplorerTransferProgress?,
        val txErr: ExplorerTransferErrorStripState?,
        val conflict: ExplorerConflictPrompt?,
        val props: ExplorerPropertiesState?,
        val rename: ExplorerBatchRenameSheetState?,
        val ac: ExplorerArchiveCreateDialogState?,
        val ae: ExplorerArchiveExtractDialogState?,
        val ap: ExplorerArchivePasswordPromptState?,
        val apk: ExplorerApkInspectorState?,
        val posix: ExplorerPosixDialogState?,
        val msg: UiText?
    )

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    fun build(
        mounts: StateFlow<List<ExplorerMount>>,
        quotas: StateFlow<Map<String, ExplorerStorageQuota>>,
        tabsFlow: Flow<List<ExplorerTabState>>,
        tabContentsFlow: Flow<Map<String, ExplorerTabContentState>>,
        leftTabIndexFlow: Flow<Int>,
        rightTabIndexFlow: Flow<Int>,
        focusedPaneFlow: Flow<ExplorerPane>,
        dualPaneOverrideFlow: Flow<Boolean?>,
        bookmarksFlow: Flow<List<ExplorerBookmark>>,
        selectedNodesFlow: Flow<Map<String, ExplorerNode>>,
        viewModeFlow: Flow<ExplorerViewMode>,
        sortConfigFlow: Flow<ExplorerSortConfig>,
        showHiddenFilesFlow: Flow<Boolean>,
        hasAllFilesAccessFlow: Flow<Boolean>,
        settingsFlow: Flow<AppSettings>,
        unlockedFlow: Flow<Boolean>,
        clipboardFlow: Flow<ExplorerClipboard?>,
        activeTransferFlow: Flow<ExplorerTransferProgress?>,
        lastTransferErrorFlow: Flow<ExplorerTransferErrorStripState?> = kotlinx.coroutines.flow.flowOf(null),
        pendingConflictFlow: Flow<ExplorerConflictPrompt?>,
        propertiesStateFlow: Flow<ExplorerPropertiesState?>,
        batchRenameStateFlow: Flow<ExplorerBatchRenameSheetState?>,
        posixDialogStateFlow: Flow<ExplorerPosixDialogState?>,
        statusMessageFlow: Flow<UiText?>,
        archiveCreateStateFlow: Flow<ExplorerArchiveCreateDialogState?>,
        archiveExtractStateFlow: Flow<ExplorerArchiveExtractDialogState?>,
        archivePasswordPromptFlow: Flow<ExplorerArchivePasswordPromptState?>,
        apkInspectorStateFlow: Flow<ExplorerApkInspectorState?>,
        smbThumbPackFolderEnabledFlow: Flow<Map<String, Boolean>>,
        tabScrollPositionsFlow: Flow<Map<String, Pair<Int, Int>>>,
        tabScrollCommandsFlow: Flow<Map<String, PendingFolderScrollCommand>>,
        isRootCurrentPathWritableFlow: Flow<Boolean>
    ): Flow<ExplorerUiState> = combine(
        combine(
            combine(mounts, quotas) { m, q -> m to q },
            combine(tabsFlow, tabContentsFlow) { t, c -> t to c },
            combine(leftTabIndexFlow, rightTabIndexFlow, focusedPaneFlow, dualPaneOverrideFlow) { l, r, f, d -> Quad(l, r, f, d) }
        ) { mq, tc, lay -> CoreSlice(mq.first, mq.second, tc.first, tc.second, lay.a, lay.b, lay.c, lay.d) },
        combine(
            combine(bookmarksFlow, selectedNodesFlow, viewModeFlow, sortConfigFlow) { b, s, v, o -> Quad(b, s, v, o) },
            combine(showHiddenFilesFlow, hasAllFilesAccessFlow, settingsFlow, unlockedFlow) { h, a, st, u -> Quad(h, a, st, u) }
        ) { l, r -> PrefSlice(l.a, l.b, l.c, l.d, r.a, r.b, r.c, r.d) },
        combine(
            combine(clipboardFlow, activeTransferFlow, lastTransferErrorFlow, pendingConflictFlow) { c, t, te, cf -> Quad(c, t, te, cf) },
            combine(propertiesStateFlow, batchRenameStateFlow, posixDialogStateFlow, statusMessageFlow) { p, r, x, m -> Quad(p, r, x, m) },
            combine(archiveCreateStateFlow, archiveExtractStateFlow, archivePasswordPromptFlow, apkInspectorStateFlow) { ac, ae, ap, k -> Quad(ac, ae, ap, k) }
        ) { tx, ov, ar -> OverlaySlice(tx.a, tx.b, tx.c, tx.d, ov.a, ov.b, ar.a, ar.b, ar.c, ar.d, ov.c, ov.d) },
        combine(smbThumbPackFolderEnabledFlow, tabScrollPositionsFlow, tabScrollCommandsFlow, isRootCurrentPathWritableFlow) { tp, sc, cmd, rw -> Quad(tp, sc, cmd, rw) }
    ) { core, pref, ov, extra ->
        val (thumbMap, scrollMap, scrollCmds, rootRw) = extra
        ExplorerUiState(
            mounts = core.mounts, quotas = core.quotas, tabs = core.tabs, tabContents = core.tabContents,
            leftTabIndex = core.leftIdx, rightTabIndex = core.rightIdx, focusedPane = core.focused,
            dualPaneOverride = core.dualOverride, bookmarks = pref.bookmarks,
            hasHomeTabsConfigured = pref.settings.explorerHomeTabsRaw.isNotBlank(),
            selectedNodes = pref.selected, viewMode = pref.viewMode, sortConfig = pref.sort,
            showHiddenFiles = pref.showHidden,
            effectiveShowHidden = pref.showHidden && (!pref.settings.requirePrivacyAuth || pref.unlocked),
            hasAllFilesAccess = pref.allFiles, settings = pref.settings,
            clipboard = ov.clip, activeTransfer = ov.tx, lastTransferError = ov.txErr, pendingConflict = ov.conflict,
            propertiesState = ov.props, batchRenameState = ov.rename,
            archiveCreateState = ov.ac, archiveExtractState = ov.ae,
            archivePasswordPrompt = ov.ap, apkInspectorState = ov.apk,
            posixDialogState = ov.posix, smbThumbPackByFolderKey = thumbMap,
            remoteThumbMode = ExplorerRemoteThumbMode.fromStored(
                pref.settings.explorerRemoteThumbMode,
                smbThumbPackFallback = thumbMap.values.any { it }
            ),
            tabScrollPositions = scrollMap,
            tabScrollCommands = scrollCmds,
            isRootCurrentPathWritable = rootRw,
            statusMessage = ov.msg
        )
    }
}
