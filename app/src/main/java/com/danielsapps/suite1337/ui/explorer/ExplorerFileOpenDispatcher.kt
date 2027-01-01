package com.danielsapps.suite1337.ui.explorer

import com.danielsapps.suite1337.core.explorer.apk.ApkPackageInstallerCoordinator
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredHashListStore
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.studio.layers.LayerProjectZipCodec
import java.io.File

/**
 * Modular primary file-tap dispatcher extracted from [ExplorerScreen] so `.1337layers` projects
 * launch directly into Layer Photo Studio and [ExplorerScreen] stays cleanly under 800 lines.
 */
internal object ExplorerFileOpenDispatcher {
    fun dispatch(
        tab: ExplorerTabState,
        node: ExplorerNode,
        state: ExplorerUiState,
        viewModel: ExplorerViewModel,
        settings: AppSettings,
        apkInstallerCoordinator: ApkPackageInstallerCoordinator?,
        mirroredThumbDbStore: MirroredThumbDbStore?,
        onOpenCryptomatorVaults: ((String?, String?) -> Unit)?,
        onInspectThumbsDb: (File) -> Unit,
        onOpenInMediaPlayer: (android.net.Uri) -> Unit,
        onOpenInGalleryViewer: (String, Boolean, String, String) -> Unit,
        onOpenInPdfViewer: (ExplorerNode) -> Unit,
        onOpenInComicReader: (ExplorerNode) -> Unit,
        onOpenInEpubReader: (ExplorerNode) -> Unit,
        onOpenInSqliteViewer: (ExplorerNode) -> Unit,
        onOpenInTextEditor: (ExplorerNode) -> Unit,
        onOpenInLayerStudio: ((ExplorerNode) -> Unit)?,
        onOpenTelephonyBackup: ((ExplorerNode) -> Unit)? = null,
        onOpenKeePassVault: ((ExplorerNode) -> Unit)? = null,
        onDecryptFileCrypto: ((ExplorerNode) -> Unit)? = null,
        onVerifySignature: ((ExplorerNode) -> Unit)? = null,
        onFallbackActionSheet: (ExplorerNode) -> Unit
    ) {
        if (state.isSelectionMode) { viewModel.toggleSelect(node); return }
        if (node.isDirectory) { viewModel.navigateTo(tab.tabId, node.mountId, node.path, true); return }
        if ((node.name.equals("vault.cryptomator", true) || node.name.equals("masterkey.cryptomator", true)) && onOpenCryptomatorVaults != null) {
            onOpenCryptomatorVaults(tab.mountId, tab.currentPath); return
        }
        if (node.isAndroidInstallablePackage) {
            if (apkInstallerCoordinator != null) apkInstallerCoordinator.openForExplorerNode(node)
            else viewModel.inspectApk(node)
            return
        }
        if (onOpenTelephonyBackup != null &&
            com.danielsapps.suite1337.core.backup.telephony.TelephonyBackupRules.isTelephonyBackupFileName(node.name) &&
            settings.isFeatureVisible(AppFeature.SMS_CALL_BACKUP)
        ) {
            viewModel.recordViewerOpenFromTab(tab.tabId, node.name)
            onOpenTelephonyBackup(node)
            return
        }
        if (onOpenKeePassVault != null &&
            com.danielsapps.suite1337.core.security.filecrypto.DetachedSignatureVerifier.isKeepassFileName(node.name) &&
            settings.isFeatureVisible(AppFeature.KEEPASS_VAULT)
        ) {
            viewModel.recordViewerOpenFromTab(tab.tabId, node.name)
            onOpenKeePassVault(node)
            return
        }
        if (onDecryptFileCrypto != null &&
            com.danielsapps.suite1337.core.security.filecrypto.DetachedSignatureVerifier.isEncryptedFileName(node.name)
        ) {
            onDecryptFileCrypto(node)
            return
        }
        if (onVerifySignature != null &&
            com.danielsapps.suite1337.core.security.filecrypto.DetachedSignatureVerifier.isSignatureFileName(node.name)
        ) {
            onVerifySignature(node)
            return
        }
        if ((MirroredThumbDbStore.isThumbsDbFileName(node.name) || MirroredHashListStore.isHashListFileName(node.name)) &&
            node.providerType == ExplorerProviderType.LOCAL_DIRECT && mirroredThumbDbStore != null
        ) {
            val clickedFile = File(node.path)
            onInspectThumbsDb(
                if (MirroredHashListStore.isHashListFileName(node.name)) {
                    File(clickedFile.parentFile ?: clickedFile, MirroredThumbDbStore.DB_FILE_NAME)
                } else clickedFile
            )
            return
        }
        // Portable .1337layers project archives open directly in Layer Photo Studio
        if (LayerProjectZipCodec.isLayerProjectFileName(node.name) && onOpenInLayerStudio != null &&
            settings.isFeatureVisible(AppFeature.LAYER_COLLAGE_STUDIO)
        ) {
            viewModel.recordViewerOpenFromTab(tab.tabId, node.name)
            onOpenInLayerStudio(node)
            return
        }
        when {
            node.isAudioLike && settings.isFeatureVisible(AppFeature.UNIVERSAL_PLAYER) -> {
                viewModel.recordViewerOpenFromTab(tab.tabId, node.name)
                if (node.providerType != ExplorerProviderType.LOCAL_DIRECT && !node.uriString.startsWith("http", true)) {
                    viewModel.stageNodesForHandoff(listOf(node)) { it.firstOrNull()?.let(onOpenInMediaPlayer) }
                } else onOpenInMediaPlayer(ExplorerMediaGalleryBridge.toSafeMediaUri(node))
            }
            ExplorerMediaGalleryBridge.isVisualMedia(node) -> {
                viewModel.recordViewerOpenFromTab(tab.tabId, node.name)
                val c = state.tabContents[tab.tabId]
                val hasNomedia = c?.hasNomediaSentinel == true || node.isHidden
                val session = ExplorerMediaGalleryBridge.createSession(
                    sourceTabId = tab.tabId, mountId = tab.mountId, folderPath = tab.currentPath,
                    folderNodes = c?.nodes.orEmpty().ifEmpty { listOf(node) }, tappedNode = node, hasNomediaSentinel = hasNomedia
                )
                if (session != null) onOpenInGalleryViewer(tab.currentPath, hasNomedia, session.sessionId, session.initialItemId)
                else onOpenInGalleryViewer(tab.currentPath, hasNomedia, node.uriString, node.name)
            }
            node.isPdf && settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER) -> { viewModel.recordViewerOpenFromTab(tab.tabId, node.name); onOpenInPdfViewer(node) }
            node.isComicArchive && settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER) -> { viewModel.recordViewerOpenFromTab(tab.tabId, node.name); onOpenInComicReader(node) }
            node.isEpub && settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER) -> { viewModel.recordViewerOpenFromTab(tab.tabId, node.name); onOpenInEpubReader(node) }
            node.isArchive && settings.isFeatureVisible(AppFeature.ARCHIVE_TOOLS) -> viewModel.openArchiveInline(tab.tabId, node)
            node.isSqliteDatabase && settings.isFeatureVisible(AppFeature.SQLITE_APK_INSPECTOR) -> { viewModel.recordViewerOpenFromTab(tab.tabId, node.name); onOpenInSqliteViewer(node) }
            (node.isTextOrCode || node.mimeType.startsWith("text/")) && settings.isFeatureVisible(AppFeature.TEXT_CODE_EDITOR) -> { viewModel.recordViewerOpenFromTab(tab.tabId, node.name); onOpenInTextEditor(node) }
            else -> onFallbackActionSheet(node)
        }
    }

    fun openExternalIntent(
        context: android.content.Context,
        resources: android.content.res.Resources,
        viewModel: ExplorerViewModel,
        fileTransferManager: com.danielsapps.suite1337.core.gallery.FileTransferManager,
        node: ExplorerNode
    ) {
        viewModel.stageNodesForHandoff(listOf(node)) { uris ->
            val targetUri = uris.firstOrNull() ?: return@stageNodesForHandoff
            runCatching {
                val grantable = if (targetUri.scheme == "content") targetUri else fileTransferManager.resolveGrantableUri(targetUri, node.name)
                val intent = android.content.Intent(android.content.Intent.ACTION_VIEW)
                    .setDataAndType(grantable, node.mimeType.ifBlank { "*/*" })
                    .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(
                    android.content.Intent.createChooser(intent, resources.getString(com.danielsapps.suite1337.R.string.explorer_scr_open_chooser, node.name))
                )
            }.onFailure {
                viewModel.showStatusMessage(com.danielsapps.suite1337.core.ui.UiText.StringResource(com.danielsapps.suite1337.R.string.explorer_scr_no_external_app, node.name))
            }
        }
    }
}
