package com.danielsapps.suite1337.ui.navigation

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.Environment
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.danielsapps.suite1337.LocalPipHostController
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.conversion.ConversionSourceRef
import com.danielsapps.suite1337.core.di.AppContainer
import com.danielsapps.suite1337.core.documents.DocumentHandoffPolicy
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry
import com.danielsapps.suite1337.core.navigation.DrawerItemSpec
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.share.IncomingPayloadKind
import com.danielsapps.suite1337.core.share.IncomingShareRouter
import com.danielsapps.suite1337.ui.ai.tagging.AutoTagSheetRequest
import com.danielsapps.suite1337.ui.components.AppNavigationChrome
import com.danielsapps.suite1337.ui.components.LocalAppNavigationChrome
import com.danielsapps.suite1337.ui.conversion.LocalAppSettingsSnapshot
import com.danielsapps.suite1337.ui.conversion.LocalFormatConversionLauncher
import com.danielsapps.suite1337.ui.navigation.routes.aiAndWorkflowRoutes
import com.danielsapps.suite1337.ui.navigation.routes.explorerAndReaderRoutes
import com.danielsapps.suite1337.ui.navigation.routes.galleryAndHomeRoutes
import com.danielsapps.suite1337.ui.navigation.routes.homeRoute
import com.danielsapps.suite1337.ui.navigation.routes.mediaStudioRoutes
import com.danielsapps.suite1337.ui.navigation.routes.musicAndAudioRoutes
import com.danielsapps.suite1337.ui.navigation.routes.remoteServerRoutes
import com.danielsapps.suite1337.ui.navigation.routes.terminalAndWatchRoutes
import com.danielsapps.suite1337.ui.player.MiniPlayerBar
import com.danielsapps.suite1337.ui.transfer.LocalTransfersQueueShortcut
import com.danielsapps.suite1337.ui.transfer.TransfersQueueShortcutHook
import com.danielsapps.suite1337.ui.viewer.MediaViewerViewModel
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.withFrameNanos

internal const val KEY_OPENED_FROM_DRAWER = "opened_from_drawer"
internal const val PAPERLESS_STAGING_DIR = "paperless_upload_staging"
internal const val STARTUP_DEFERRED_MAINTENANCE_DELAY_MS = 3_000L

@Composable
fun AppNavHost(container: AppContainer) {
    val loadedSettings by container.appSettingsPreferences.loadedSettingsState.collectAsStateWithLifecycle()
    if (loadedSettings == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }
    val settings = loadedSettings!!
    val isPrivacyUnlocked by container.privacyLockManager.isUnlocked.collectAsStateWithLifecycle()
    val privacyUnlocked = !settings.requirePrivacyAuth || isPrivacyUnlocked
    val needsImmediateRemoteConfig = remember(settings.defaultStartDestination) {
        DrawerDestinationRegistry.findItemByRouteOrId(settings.defaultStartDestination)
            ?.requiredAnyConfiguredServices
            ?.isNotEmpty() == true
    }
    val configuredRemoteServices by if (needsImmediateRemoteConfig) {
        val remoteServerConfigs by container.serverConfigRepository.configsFlow.collectAsStateWithLifecycle()
        remember(remoteServerConfigs, settings) {
            mutableStateOf(
                remoteServerConfigs.values.filter { it.isActivelyConfigured(settings) }.map { it.serviceId }.toSet()
            )
        }
    } else {
        container.configuredRemoteServicesFlow.collectAsStateWithLifecycle()
    }
    val activeConfiguredRemoteServices = configuredRemoteServices

    val startupItem = remember {
        DrawerDestinationRegistry.resolveEffectiveStartItem(settings, privacyUnlocked, activeConfiguredRemoteServices)
    }
    val startDestination = remember {
        if (settings.hasCompletedSetup) startupItem.navGraphRoutePattern else AppRoutes.SETUP_WIZARD
    }

    LaunchedEffect(Unit) {
        withFrameNanos { }
        delay(STARTUP_DEFERRED_MAINTENANCE_DELAY_MS)
        container.runDeferredMaintenanceIfNeeded()
    }

    val context = LocalContext.current
    val resources = LocalResources.current
    val navController = rememberNavController()
    val navScope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val snackbarHostState = remember { SnackbarHostState() }
    val selfUpdatedVersionName by com.danielsapps.suite1337.core.explorer.apk.SelfUpdateNoticeBus
        .pendingVersionName.collectAsStateWithLifecycle()
    LaunchedEffect(selfUpdatedVersionName) {
        val versionName = selfUpdatedVersionName ?: return@LaunchedEffect
        com.danielsapps.suite1337.core.explorer.apk.SelfUpdateNoticeBus.consume()
        snackbarHostState.showSnackbar(resources.getString(R.string.self_update_snackbar_updated, versionName))
    }
    val queueBadge by container.queueBadgeSummaryFlow.collectAsStateWithLifecycle()
    val transfersSummary by container.transfersShortcutSummaryFlow.collectAsStateWithLifecycle()
    val incomingShareUris by container.gallerySelectionHolder.incomingShareUris.collectAsStateWithLifecycle()
    val pendingRoute by container.gallerySelectionHolder.pendingRoute.collectAsStateWithLifecycle()
    val incomingShareBatch by container.passiveIncomingShareBatchFlow.collectAsStateWithLifecycle()
    val audioSession by container.passiveAudioSessionFlow.collectAsStateWithLifecycle()
    val deepLinkEvent by container.notificationDeepLinkCoordinator.pendingEvent.collectAsStateWithLifecycle()
    val availableAiCapabilities by container.passiveAiCapabilitiesFlow.collectAsStateWithLifecycle()
    val installedAiModels by container.passiveInstalledAiModelsFlow.collectAsStateWithLifecycle()

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val openedFromDrawer by remember(backStackEntry) {
        backStackEntry?.savedStateHandle?.getStateFlow(KEY_OPENED_FROM_DRAWER, false) ?: MutableStateFlow(false)
    }.collectAsStateWithLifecycle()
    val canNavigateBack = navController.previousBackStackEntry != null
    val activeDrawerItem = remember(backStackEntry, currentRoute) {
        DrawerDestinationRegistry.matchActiveItem(currentRoute) { key -> backStackEntry?.arguments?.getString(key) }
    }
    val drawerGesturesEnabled = drawerState.isOpen || currentRoute !in setOf(
        AppRoutes.SETUP_WIZARD, AppRoutes.MEDIA_VIEWER, AppRoutes.MEDIA_VIEWER_STANDALONE, AppRoutes.MEDIA_PLAYER,
        AppRoutes.MUSIC_SURFACE, AppRoutes.QUICK_COMPARE, AppRoutes.MEDIA_STUDIO, AppRoutes.TRIM_CONVERT,
        AppRoutes.TRACKS_AUDIO_SYNC, AppRoutes.LOCAL_AI_STUDIO, AppRoutes.IOPAINT_STUDIO, AppRoutes.SNAPOTTER_STUDIO,
        AppRoutes.VISION_AI_STUDIO, AppRoutes.AI_ENHANCER_STUDIO, AppRoutes.LAYER_PHOTO_STUDIO, AppRoutes.COLLAGE_MAKER,
        AppRoutes.IMAGE_STITCH_SPLIT, AppRoutes.COLOR_QR_TOOLS, AppRoutes.PDF_VIEWER, AppRoutes.DOCUMENT_SCANNER,
        AppRoutes.COMIC_READER, AppRoutes.EPUB_READER, AppRoutes.PRO_RAW_CAMERA, AppRoutes.PHOTO_SCAN, AppRoutes.PHOTO_EDIT_STACK, AppRoutes.PORTRAIT_STUDIO, AppRoutes.BEST_TAKE_STUDIO, AppRoutes.STORAGE_SWIPER
    )
    val hideMiniPlayer = currentRoute in setOf(
        AppRoutes.MEDIA_VIEWER, AppRoutes.MEDIA_VIEWER_STANDALONE, AppRoutes.MEDIA_PLAYER, AppRoutes.SETUP_WIZARD,
        AppRoutes.PRO_RAW_CAMERA, AppRoutes.PHOTO_SCAN
    )
    val pipController = LocalPipHostController.current
    val isInPipMode by pipController?.isInPipMode?.collectAsStateWithLifecycle() ?: remember { mutableStateOf(false) }
    val isDrawerOpenOrAnimating = drawerState.isOpen || drawerState.currentValue == DrawerValue.Open ||
        drawerState.targetValue == DrawerValue.Open || drawerState.isAnimationRunning
    val isFolderPlayerVisible = settings.isFeatureVisible(AppFeature.TRACKER_MIDI_AUDIOBOOK_PLAYER) ||
        settings.isFeatureVisible(AppFeature.MUSIC_SURFACE_LIBRARY) || settings.isFeatureVisible(AppFeature.SMART_PLAYLISTS) ||
        settings.isFeatureVisible(AppFeature.NAVIDROME_MUSIC) || settings.isFeatureVisible(AppFeature.BACKGROUND_AUDIO) ||
        settings.isFeatureVisible(AppFeature.JELLYFIN_VIDEO_TV) || settings.isFeatureVisible(AppFeature.AUDIOBOOKSHELF) ||
        settings.isFeatureVisible(AppFeature.PODCASTS) || settings.isFeatureVisible(AppFeature.INTERNET_RADIO)
    val showMiniPlayer = audioSession.hasActiveSession && !hideMiniPlayer && isFolderPlayerVisible && !isDrawerOpenOrAnimating && !isInPipMode
    val readAlongState by container.readAlongSyncController.state.collectAsStateWithLifecycle()
    LaunchedEffect(audioSession.hasActiveSession) {
        if (audioSession.hasActiveSession) {
            container.readAlongSyncController.startObservingAudio()
        }
    }
    val openReadAlongCompanion: () -> Unit = {
        val comp = readAlongState.companion
        if (comp != null) {
            val uriObj = runCatching {
                if (comp.uriOrPath.contains("://")) Uri.parse(comp.uriOrPath) else null
            }.getOrNull()
            val route = when {
                comp.isPdf -> AppRoutes.pdfViewerRoute(
                    mountId = comp.mountId.takeIf { it.isNotBlank() },
                    path = comp.path.takeIf { it.isNotBlank() },
                    uri = uriObj,
                    name = comp.displayName
                )
                comp.isComic -> AppRoutes.comicReaderRoute(
                    mountId = comp.mountId.takeIf { it.isNotBlank() },
                    path = comp.path.takeIf { it.isNotBlank() },
                    uri = uriObj,
                    name = comp.displayName
                )
                else -> AppRoutes.epubReaderRoute(
                    mountId = comp.mountId.takeIf { it.isNotBlank() },
                    path = comp.path.takeIf { it.isNotBlank() },
                    uri = uriObj,
                    name = comp.displayName
                )
            }
            navController.navigate(route) { launchSingleTop = true }
        }
    }

    val showNowPlayingSheetState = remember { mutableStateOf(false) }
    val activeSmartShareUrisState = remember { mutableStateOf<List<Uri>>(emptyList()) }
    val activeConversionSourcesState = remember { mutableStateOf<List<ConversionSourceRef>?>(null) }
    val activeBatchLookTargetsState = remember { mutableStateOf<List<com.danielsapps.suite1337.core.studio.photo.stack.BatchLookTarget>>(emptyList()) }
    val activeLocalSendUrisState = remember { mutableStateOf<List<Uri>>(emptyList()) }
    val activePaperlessUploadState = remember { mutableStateOf<Triple<File, String, String>?>(null) }
    var pendingPaperlessQueue by remember { mutableStateOf<List<Triple<File, String, String>>>(emptyList()) }
    val activeCaptionSheetRequestState = remember { mutableStateOf<CaptionReviewSheetRequest?>(null) }
    var lyricsRefreshTrigger by remember { mutableIntStateOf(0) }
    val activeAutoTagSheetRequestState = remember { mutableStateOf<AutoTagSheetRequest?>(null) }
    val explorerQuickActionsHolder = remember { com.danielsapps.suite1337.ui.explorer.ExplorerQuickActionsHolder() }
    val explorerQuickActions by explorerQuickActionsHolder.actions.collectAsStateWithLifecycle()
    val isSavingIncomingCopyState = remember { mutableStateOf(false) }
    val incomingSaveStatusState = remember { mutableStateOf<String?>(null) }

    LaunchedEffect(isDrawerOpenOrAnimating, hideMiniPlayer, isInPipMode) {
        if (isDrawerOpenOrAnimating || hideMiniPlayer || isInPipMode) showNowPlayingSheetState.value = false
    }
    LaunchedEffect(isFolderPlayerVisible) {
        if (!isFolderPlayerVisible) {
            showNowPlayingSheetState.value = false
            if (container.isFolderAudioSessionControllerInitialized) container.folderAudioSessionController.dismissMiniPlayer()
        }
    }
    LaunchedEffect(incomingShareBatch) {
        incomingSaveStatusState.value = null
        isSavingIncomingCopyState.value = false
    }
    LaunchedEffect(incomingShareUris, settings.showAllFeatures, settings.hiddenFeatureIds) {
        if (incomingShareUris.isNotEmpty()) {
            val uris = incomingShareUris
            container.gallerySelectionHolder.clearIncomingShare()
            if (settings.isFeatureVisible(AppFeature.SMART_SHARE)) {
                activeSmartShareUrisState.value = uris
            } else {
                val mime = if (uris.size == 1) context.contentResolver.getType(uris.first()) ?: "*/*" else "*/*"
                container.shareDispatcher.dispatchShare(uris, mime, "Share media")
            }
        }
    }
    LaunchedEffect(pendingRoute, settings.showAllFeatures, settings.hiddenFeatureIds, activeConfiguredRemoteServices, privacyUnlocked) {
        val route = pendingRoute ?: return@LaunchedEffect
        val isPrivacyProtectedTarget = route == AppRoutes.RECYCLE_BIN || AppRoutes.routeTargetsHiddenFolder(route)
        if (isPrivacyProtectedTarget && settings.requirePrivacyAuth && !privacyUnlocked) return@LaunchedEffect
        container.gallerySelectionHolder.clearPendingRoute()
        val isAccessible = DrawerDestinationRegistry.isRouteAccessible(route, settings, activeConfiguredRemoteServices)
        val destination = if (isAccessible) route else AppRoutes.SETTINGS
        if (!isAccessible) navScope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.nav_snackbar_feature_disabled_generic)) }
        if (navController.currentBackStackEntry?.destination?.route != destination) {
            navController.navigate(destination) { launchSingleTop = true }
        }
    }
    LaunchedEffect(deepLinkEvent, settings, privacyUnlocked) {
        val event = deepLinkEvent ?: return@LaunchedEffect
        val coord = container.notificationDeepLinkCoordinator
        when (val target = event.target) {
            is com.danielsapps.suite1337.core.navigation.NotificationDeepLinkTarget.TransfersTab1 -> {
                container.pendingQueueFocusFlow.value = Triple(
                    com.danielsapps.suite1337.ui.transfer.QueueHubTab.UPLOADS_DOWNLOADS,
                    target.focusTransferId,
                    event.eventNonce
                )
                navController.navigate(
                    AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.UPLOADS_DOWNLOADS)
                ) { launchSingleTop = true }
                coord.markConsumed(event.eventNonce)
            }
            is com.danielsapps.suite1337.core.navigation.NotificationDeepLinkTarget.EditsConversionsTab2 -> {
                container.pendingQueueFocusFlow.value = Triple(
                    com.danielsapps.suite1337.ui.transfer.QueueHubTab.EDITS_CONVERSIONS,
                    target.focusJobId,
                    event.eventNonce
                )
                navController.navigate(
                    AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.EDITS_CONVERSIONS)
                ) { launchSingleTop = true }
                coord.markConsumed(event.eventNonce)
            }
            is com.danielsapps.suite1337.core.navigation.NotificationDeepLinkTarget.HistoryTab3 -> {
                container.pendingQueueFocusFlow.value = Triple(
                    com.danielsapps.suite1337.ui.transfer.QueueHubTab.HISTORY,
                    target.focusRecordId,
                    event.eventNonce
                )
                navController.navigate(
                    AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.HISTORY)
                ) { launchSingleTop = true }
                coord.markConsumed(event.eventNonce)
            }
            is com.danielsapps.suite1337.core.navigation.NotificationDeepLinkTarget.QuotasLimitsTab4 -> {
                container.pendingQueueFocusFlow.value = Triple(
                    com.danielsapps.suite1337.ui.transfer.QueueHubTab.QUOTAS_LIMITS,
                    target.focusServiceId,
                    event.eventNonce
                )
                navController.navigate(
                    AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.QUOTAS_LIMITS)
                ) { launchSingleTop = true }
                coord.markConsumed(event.eventNonce)
            }
            is com.danielsapps.suite1337.core.navigation.NotificationDeepLinkTarget.FolderSyncScreenTarget -> {
                container.pendingFolderSyncFocusFlow.value = target.focusProfileId to event.eventNonce
                container.pendingFolderSyncOpenConflictsFlow.value =
                    if (target.openConflictSheet) target.focusProfileId else null
                navController.navigate(AppRoutes.FOLDER_SYNC) { launchSingleTop = true }
                coord.markConsumed(event.eventNonce)
            }
            is com.danielsapps.suite1337.core.navigation.NotificationDeepLinkTarget.ActiveAudioPlayer -> {
                val activeUri = audioSession.currentTrack?.uri?.toString().orEmpty()
                val needsUnlock = (target.requiresPrivacyUnlock ||
                    audioSession.currentTrack?.isHiddenFile == true ||
                    activeUri.startsWith("hidden:")) &&
                    settings.requirePrivacyAuth && !privacyUnlocked
                val openPlayer: () -> Unit = {
                    when (target.playerSurface) {
                        com.danielsapps.suite1337.core.navigation.AudioSurfaceKind.LIVE_RADIO -> {
                            navController.navigate(AppRoutes.INTERNET_RADIO) { launchSingleTop = true }
                            showNowPlayingSheetState.value = true
                        }
                        com.danielsapps.suite1337.core.navigation.AudioSurfaceKind.VIDEO -> {
                            showNowPlayingSheetState.value = true
                        }
                        com.danielsapps.suite1337.core.navigation.AudioSurfaceKind.AUDIO_OR_AUDIOBOOK -> {
                            showNowPlayingSheetState.value = true
                        }
                    }
                }
                coord.markConsumed(event.eventNonce)
                if (needsUnlock) {
                    val activity = context.findFragmentActivity()
                    if (activity == null || !container.privacyLockManager.canAuthenticate(context)) {
                        navScope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.nav_privacy_lock_missing_device_lock)) }
                    } else {
                        container.privacyLockManager.authenticate(
                            activity = activity,
                            title = resources.getString(R.string.nav_privacy_lock_title),
                            subtitle = resources.getString(R.string.privacy_lock_prompt_subtitle),
                            onSuccess = { openPlayer() }
                        )
                    }
                } else {
                    openPlayer()
                }
            }
            is com.danielsapps.suite1337.core.navigation.NotificationDeepLinkTarget.RingingRadioAlarm -> {
                navController.navigate(AppRoutes.INTERNET_RADIO) { launchSingleTop = true }
                coord.markConsumed(event.eventNonce)
            }
        }
    }
    LaunchedEffect(
        settings.showAllFeatures, settings.hiddenFeatureIds, settings.allowByokCloudAi,
        settings.hardBlockCloudAi, activeConfiguredRemoteServices, currentRoute, backStackEntry
    ) {
        val route = currentRoute ?: return@LaunchedEffect
        val isAccessible = DrawerDestinationRegistry.isRouteAccessible(route, settings, activeConfiguredRemoteServices) { key ->
            backStackEntry?.arguments?.getString(key)
        }
        if (!isAccessible) {
            val prevEntry = navController.previousBackStackEntry
            val prevRoute = prevEntry?.destination?.route
            val prevAccessible = prevRoute != null && DrawerDestinationRegistry.isRouteAccessible(prevRoute, settings, activeConfiguredRemoteServices) { key ->
                prevEntry.arguments?.getString(key)
            }
            if (prevAccessible && navController.popBackStack()) return@LaunchedEffect
            val fallbackRoute = DrawerDestinationRegistry.resolveEffectiveStartItem(settings, privacyUnlocked, activeConfiguredRemoteServices).route
            navController.navigate(fallbackRoute) {
                popUpTo(0) { inclusive = true }
                launchSingleTop = true
            }
            navController.currentBackStackEntry?.savedStateHandle?.set(KEY_OPENED_FROM_DRAWER, true)
        }
    }
    LaunchedEffect(
        privacyUnlocked,
        currentRoute,
        backStackEntry,
        settings.showHiddenFolders,
        settings.lanGalleryVisibilityPolicy,
        settings.showUnlockedLanFolders
    ) {
        val isHiddenOrProtectedRoute = when (currentRoute) {
            AppRoutes.RECYCLE_BIN -> !privacyUnlocked
            AppRoutes.FOLDER_DETAIL -> {
                val bucket = backStackEntry?.arguments?.getString("bucketId")?.let(NavArgCodec::decode).orEmpty()
                (bucket.startsWith("hidden:") && (!privacyUnlocked || !settings.showHiddenFolders)) ||
                    (bucket.startsWith(com.danielsapps.suite1337.core.gallery.lan.LAN_BUCKET_PREFIX) &&
                        !container.lanGalleryRepository.isLanBucketPermitted(bucket, settings, privacyUnlocked))
            }
            AppRoutes.MEDIA_VIEWER -> {
                val bucket = backStackEntry?.arguments?.getString("bucketId")?.let(NavArgCodec::decode).orEmpty()
                val itemId = backStackEntry?.arguments?.getString("itemId")?.let(NavArgCodec::decode).orEmpty()
                val targetsHidden = bucket.startsWith("hidden:") || itemId.startsWith("hidden:")
                val targetsBlockedLan = (bucket.startsWith(com.danielsapps.suite1337.core.gallery.lan.LAN_BUCKET_PREFIX) &&
                    !container.lanGalleryRepository.isLanBucketPermitted(bucket, settings, privacyUnlocked)) ||
                    (com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge.isSessionScope(bucket) &&
                        run {
                            val session = com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge.getSession(bucket)
                            if (session == null) {
                                true
                            } else {
                                (session.hasNomediaSentinel && (!privacyUnlocked || !settings.showHiddenFolders)) ||
                                    (session.sourceTabId.startsWith("gallery:${com.danielsapps.suite1337.core.gallery.lan.LAN_BUCKET_PREFIX}") &&
                                        !container.lanGalleryRepository.isLanBucketPermitted(
                                            session.sourceTabId.removePrefix("gallery:"),
                                            settings,
                                            privacyUnlocked
                                        ))
                            }
                        }) ||
                    (com.danielsapps.suite1337.core.gallery.GalleryViewerSessionBridge.isSessionScope(bucket) &&
                        run {
                            val session = com.danielsapps.suite1337.core.gallery.GalleryViewerSessionBridge.getSession(bucket)
                            if (session == null) {
                                true
                            } else {
                                (session.containsHiddenItems && (!privacyUnlocked || !settings.showHiddenFolders)) ||
                                    session.lanBucketIds.any {
                                        !container.lanGalleryRepository.isLanBucketPermitted(it, settings, privacyUnlocked)
                                    }
                            }
                        })
                (targetsHidden && (!privacyUnlocked || !settings.showHiddenFolders)) ||
                    targetsBlockedLan ||
                    (!privacyUnlocked && settings.showHiddenFolders && (bucket == MediaViewerViewModel.ALL_MEDIA_SCOPE || bucket.startsWith("__")))
            }
            AppRoutes.SEARCH -> {
                val bucket = backStackEntry?.arguments?.getString("bucketId")?.let(NavArgCodec::decode).orEmpty()
                (bucket.startsWith("hidden:") && (!privacyUnlocked || !settings.showHiddenFolders)) ||
                    (bucket.startsWith(com.danielsapps.suite1337.core.gallery.lan.LAN_BUCKET_PREFIX) &&
                        !container.lanGalleryRepository.isLanBucketPermitted(bucket, settings, privacyUnlocked))
            }
            AppRoutes.QUICK_COMPARE -> !privacyUnlocked && settings.showHiddenFolders
            else -> false
        }
        if (isHiddenOrProtectedRoute && !navController.popBackStack(AppRoutes.GALLERY, inclusive = false)) {
            navController.navigate(AppRoutes.GALLERY) {
                popUpTo(0) { inclusive = true }
                launchSingleTop = true
            }
            navController.currentBackStackEntry?.savedStateHandle?.set(KEY_OPENED_FROM_DRAWER, true)
        }
    }

    fun requestPrivacyUnlock(reason: String, onGranted: () -> Unit) {
        if (!settings.requirePrivacyAuth || isPrivacyUnlocked) {
            onGranted()
            return
        }
        val activity = context.findFragmentActivity()
        if (activity == null || !container.privacyLockManager.canAuthenticate(context)) {
            navScope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.nav_privacy_lock_missing_device_lock)) }
            return
        }
        container.privacyLockManager.authenticate(
            activity = activity,
            title = resources.getString(R.string.nav_privacy_lock_title),
            subtitle = reason,
            onSuccess = onGranted,
            onError = { message -> navScope.launch { snackbarHostState.showSnackbar(message) } }
        )
    }

    fun performDrawerNavigation(item: DrawerItemSpec) {
        val activeEntry = navController.currentBackStackEntry
        val currentMatch = DrawerDestinationRegistry.matchActiveItem(activeEntry?.destination?.route) { key -> activeEntry?.arguments?.getString(key) }
        if (currentMatch?.id == item.id && currentRoute == item.navGraphRoutePattern) return
        val startDestId = navController.graph.findStartDestination().id
        val isSwitchingVariantOnRoot = currentRoute == item.navGraphRoutePattern && activeEntry?.destination?.id == startDestId
        navController.navigate(item.route) {
            popUpTo(startDestId) { inclusive = isSwitchingVariantOnRoot }
            launchSingleTop = currentRoute != item.navGraphRoutePattern
        }
        navController.currentBackStackEntry?.savedStateHandle?.set(KEY_OPENED_FROM_DRAWER, true)
    }

    fun navigateFromDrawer(item: DrawerItemSpec) {
        if (item.requiresPrivacyUnlock && !privacyUnlocked) {
            requestPrivacyUnlock(resources.getString(R.string.nav_privacy_unlock_open_item, resources.getString(item.titleRes))) {
                performDrawerNavigation(item)
            }
        } else performDrawerNavigation(item)
    }

    fun openRecycleBinGuarded() {
        if (privacyUnlocked) navController.navigate(AppRoutes.RECYCLE_BIN)
        else requestPrivacyUnlock(resources.getString(R.string.nav_privacy_unlock_recycle_bin)) { navController.navigate(AppRoutes.RECYCLE_BIN) }
    }

    fun launchWithSelection(uris: List<Uri>, destinationRoute: String) {
        container.gallerySelectionHolder.setPendingUris(uris)
        navController.navigate(destinationRoute)
    }

    fun openRepair(uri: Uri? = null) {
        if (!settings.isFeatureVisible(AppFeature.MEDIA_REPAIR)) {
            navScope.launch {
                snackbarHostState.showSnackbar(resources.getString(R.string.nav_snackbar_feature_disabled_named, resources.getString(R.string.drawer_item_media_repair)))
            }
            return
        }
        navController.navigate(AppRoutes.mediaRepairRoute(uri))
    }

    fun openSmartShare(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (settings.isFeatureVisible(AppFeature.SMART_SHARE)) activeSmartShareUrisState.value = uris
        else {
            val mime = if (uris.size == 1) context.contentResolver.getType(uris.first()) ?: "*/*" else "*/*"
            container.shareDispatcher.dispatchShare(uris, mime, resources.getString(R.string.nav_share_media_chooser))
        }
    }

    fun openLocalSend(uris: List<Uri>) {
        if (uris.isNotEmpty() && settings.isFeatureVisible(AppFeature.LOCALSEND_LAN_DROP)) activeLocalSendUrisState.value = uris
    }

    suspend fun stageForPaperless(uri: Uri, displayName: String): File? = withContext(Dispatchers.IO) {
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) return@withContext File(uri.path!!).takeIf { it.isFile }
        val dir = File(context.cacheDir, PAPERLESS_STAGING_DIR).apply { mkdirs() }
        val dst = File(dir, "share_${UUID.randomUUID()}_${displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_")}")
        var complete = false
        try {
            context.contentResolver.openInputStream(uri)?.use { inp ->
                FileOutputStream(dst).use { out -> inp.copyTo(out) }
                complete = true
            }
            if (complete && dst.isFile && dst.length() > 0L) dst else null
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            null
        } finally {
            if (!(complete && dst.isFile && dst.length() > 0L)) dst.delete()
        }
    }

    fun discardStagedPaperlessFile(file: File) {
        if (file.parentFile?.name == PAPERLESS_STAGING_DIR) file.delete()
    }

    fun advancePaperlessQueue() {
        activePaperlessUploadState.value?.first?.let(::discardStagedPaperlessFile)
        activePaperlessUploadState.value = pendingPaperlessQueue.firstOrNull()
        pendingPaperlessQueue = pendingPaperlessQueue.drop(1)
    }

    fun stageUriAndOpenPaperlessUpload(uri: Uri, displayName: String, mimeType: String) {
        if (!DocumentHandoffPolicy.isPaperlessAvailable(activeConfiguredRemoteServices)) return
        val safeMime = mimeType.ifBlank { "application/pdf" }
        navScope.launch {
            val stagedFile = stageForPaperless(uri, displayName)
            if (stagedFile != null) activePaperlessUploadState.value = Triple(stagedFile, displayName, safeMime)
            else snackbarHostState.showSnackbar(resources.getString(R.string.paperless_handoff_stage_failed))
        }
    }

    fun archiveItemsToPaperless(items: List<GalleryMediaItem>) {
        if (!DocumentHandoffPolicy.isPaperlessAvailable(activeConfiguredRemoteServices)) return
        val eligible = DocumentHandoffPolicy.archivableToPaperless(items)
        navScope.launch {
            if (eligible.isEmpty()) {
                snackbarHostState.showSnackbar(resources.getString(R.string.paperless_handoff_none_supported))
                return@launch
            }
            val staged = mutableListOf<Triple<File, String, String>>()
            var failed = false
            for (item in eligible) {
                val mime = DocumentHandoffPolicy.paperlessUploadMime(item) ?: continue
                val file = stageForPaperless(item.uri, item.displayName)
                if (file != null) staged += Triple(file, item.displayName, mime) else failed = true
            }
            if (staged.isEmpty()) {
                snackbarHostState.showSnackbar(resources.getString(R.string.paperless_handoff_stage_failed))
                return@launch
            }
            activePaperlessUploadState.value?.first?.let(::discardStagedPaperlessFile)
            pendingPaperlessQueue.forEach { discardStagedPaperlessFile(it.first) }
            activePaperlessUploadState.value = staged.first()
            pendingPaperlessQueue = staged.drop(1)
            if (failed) snackbarHostState.showSnackbar(resources.getString(R.string.paperless_handoff_stage_failed))
        }
    }

    fun openDocumentScannerWith(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (!settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER)) {
            navScope.launch {
                snackbarHostState.showSnackbar(resources.getString(R.string.nav_snackbar_feature_disabled_named, resources.getString(R.string.drawer_item_pdf_scanner)))
            }
            return
        }
        container.gallerySelectionHolder.setPendingScannerUris(uris)
        navController.navigate(AppRoutes.DOCUMENT_SCANNER)
    }

    fun revealMediaItemInExplorer(item: GalleryMediaItem) {
        val file = if (item.uri.scheme == "file" && !item.uri.path.isNullOrBlank()) File(item.uri.path!!) else null
        val path = when {
            file != null -> file.parentFile?.absolutePath ?: file.absolutePath
            item.relativePath.isNotBlank() -> File(Environment.getExternalStorageDirectory(), item.relativePath.trim('/')).absolutePath
            else -> Environment.getExternalStorageDirectory().absolutePath
        }
        navController.navigate(AppRoutes.explorerRoute(path = path))
    }

    fun openClassifiedUri(outUri: Uri, mimeOverride: String? = null) {
        val file = if (outUri.scheme == "file" && !outUri.path.isNullOrBlank()) File(outUri.path!!) else null
        if (file != null && file.isDirectory) {
            if (settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) navController.navigate(AppRoutes.explorerRoute(path = file.absolutePath))
            else navScope.launch {
                snackbarHostState.showSnackbar(resources.getString(R.string.nav_snackbar_feature_disabled_named, resources.getString(R.string.home_tool_file_explorer_title)))
            }
            return
        }
        val (kind, _, mime) = IncomingShareRouter.classifyUri(context, outUri)
        val effectiveMime = mimeOverride?.takeIf { it.isNotBlank() && it != "*/*" } ?: mime
        when (kind) {
            IncomingPayloadKind.PDF_DOCUMENT ->
                if (settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER)) navController.navigate(AppRoutes.pdfViewerRoute(uri = outUri, name = file?.name))
                else navScope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.nav_snackbar_feature_disabled_named, resources.getString(R.string.drawer_item_pdf_scanner))) }
            IncomingPayloadKind.COMIC_BOOK ->
                if (settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER)) navController.navigate(AppRoutes.comicReaderRoute(uri = outUri, name = file?.name))
                else navScope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.nav_snackbar_feature_disabled_named, resources.getString(R.string.drawer_item_pdf_scanner))) }
            IncomingPayloadKind.EPUB_BOOK ->
                if (settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER)) navController.navigate(AppRoutes.epubReaderRoute(uri = outUri, name = file?.name))
                else navScope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.nav_snackbar_feature_disabled_named, resources.getString(R.string.drawer_item_pdf_scanner))) }
            IncomingPayloadKind.ARCHIVE ->
                if (settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) navController.navigate(AppRoutes.explorerRoute(path = file?.parentFile?.absolutePath ?: file?.absolutePath))
                else navScope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.nav_snackbar_feature_disabled_named, resources.getString(R.string.home_tool_file_explorer_title))) }
            IncomingPayloadKind.ANDROID_APK ->
                container.apkPackageInstallerCoordinator.openForIncomingFileOrUri(outUri, file?.name ?: outUri.lastPathSegment.orEmpty().ifBlank { "package.apk" }, file)
            IncomingPayloadKind.SQLITE_DB -> when {
                settings.isFeatureVisible(AppFeature.SQLITE_APK_INSPECTOR) -> navController.navigate(AppRoutes.sqliteViewerRoute(uri = outUri, name = file?.name))
                settings.isFeatureVisible(AppFeature.HEX_VIEWER) -> navController.navigate(AppRoutes.hexViewerRoute(uri = outUri, name = file?.name))
                else -> navScope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.nav_snackbar_feature_disabled_named, resources.getString(R.string.drawer_item_sqlite_apk_inspector))) }
            }
            IncomingPayloadKind.TEXT_OR_CODE -> when {
                settings.isFeatureVisible(AppFeature.TEXT_CODE_EDITOR) -> navController.navigate(AppRoutes.textCodeEditorRoute(uri = outUri, name = file?.name))
                settings.isFeatureVisible(AppFeature.HEX_VIEWER) -> navController.navigate(AppRoutes.hexViewerRoute(uri = outUri, name = file?.name))
                else -> navScope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.nav_snackbar_feature_disabled_named, resources.getString(R.string.drawer_item_text_code_editor))) }
            }
            IncomingPayloadKind.ONNX_MODEL, IncomingPayloadKind.CUSTOM_AI_WEIGHTS -> when {
                kind == IncomingPayloadKind.ONNX_MODEL && settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER) -> navController.navigate(AppRoutes.onnxModelManagerRoute(importUri = outUri))
                settings.isFeatureVisible(AppFeature.HEX_VIEWER) -> navController.navigate(AppRoutes.hexViewerRoute(uri = outUri, name = file?.name))
                else -> navScope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.nav_snackbar_feature_disabled_named, resources.getString(R.string.drawer_item_onnx_model_manager))) }
            }
            IncomingPayloadKind.BINARY_HEX -> when {
                settings.isFeatureVisible(AppFeature.HEX_VIEWER) -> navController.navigate(AppRoutes.hexViewerRoute(uri = outUri, name = file?.name))
                settings.isFeatureVisible(AppFeature.UNIVERSAL_PLAYER) -> navController.navigate(AppRoutes.mediaPlayerRoute(outUri))
                else -> navScope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.nav_snackbar_feature_disabled_named, resources.getString(R.string.drawer_item_hex_viewer))) }
            }
            IncomingPayloadKind.IMAGE, IncomingPayloadKind.SVG_OR_ANIMATED_IMAGE,
            IncomingPayloadKind.VIDEO, IncomingPayloadKind.AUDIO_OR_TRACKER_MIDI ->
                navController.navigate(AppRoutes.mediaViewerStandaloneRoute(outUri, effectiveMime))
        }
    }

    AppNavigationDrawer(
        drawerState = drawerState,
        settings = settings,
        configuredRemoteServices = activeConfiguredRemoteServices,
        activeItem = activeDrawerItem,
        activeQueueCount = queueBadge.runningCount,
        queuedCount = queueBadge.queuedCount,
        transfersBadgeCount = transfersSummary.incompleteCount,
        explorerQuickActions = if (currentRoute?.startsWith("explorer") == true) explorerQuickActions else null,
        gesturesEnabled = drawerGesturesEnabled,
        onSelectItem = ::navigateFromDrawer,
        onOpenActivityHub = {
            navController.navigate(
                AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.EDITS_CONVERSIONS)
            ) { launchSingleTop = true }
        },
        onToggleGroupExpanded = { groupId -> navScope.launch { container.appSettingsPreferences.toggleDrawerGroupExpanded(groupId) } },
        onSetSectionOrder = { sectionIds -> navScope.launch { container.appSettingsPreferences.setDrawerSectionOrder(sectionIds) } },
        onSetSubItemOrder = { groupId, itemIds -> navScope.launch { container.appSettingsPreferences.setDrawerSubItemOrder(groupId, itemIds) } },
        onSetDefaultStartDestination = { destination -> navScope.launch { container.appSettingsPreferences.setDefaultStartDestination(destination) } },
        onSetFeatureIdEnabled = { featureId, enabled -> navScope.launch { container.appSettingsPreferences.setFeatureIdEnabled(featureId, enabled) } },
        onSetFeatureIdsEnabled = { featureIds, enabled -> navScope.launch { container.appSettingsPreferences.setFeatureIdsEnabled(featureIds, enabled) } },
        onResetMenuOrder = { navScope.launch { container.appSettingsPreferences.resetNavigationOrder() } }
    ) {
        Scaffold(
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(hostState = snackbarHostState, modifier = if (showMiniPlayer) Modifier else Modifier.navigationBarsPadding()) },
            bottomBar = {
                if (showMiniPlayer) {
                    MiniPlayerBar(
                        session = audioSession,
                        onExpand = { showNowPlayingSheetState.value = true },
                        onTogglePlayPause = container.folderAudioSessionController::togglePlayPause,
                        onSecondaryAction = {
                            if (audioSession.isAudiobookMode) container.folderAudioSessionController.skipForwardAudiobook()
                            else container.folderAudioSessionController.skipNext()
                        },
                        onDismiss = {
                            showNowPlayingSheetState.value = false
                            container.folderAudioSessionController.dismissMiniPlayer()
                        },
                        onFollowAlong = if (readAlongState.isCompanionAvailable && readAlongState.companion != null && currentRoute != AppRoutes.EPUB_READER) {
                            openReadAlongCompanion
                        } else null
                    )
                }
            }
        ) { outerPadding ->
            val contentModifier = if (showMiniPlayer) {
                Modifier.fillMaxSize().padding(bottom = outerPadding.calculateBottomPadding()).consumeWindowInsets(outerPadding)
            } else Modifier.fillMaxSize()
            Box(modifier = contentModifier) {
                com.danielsapps.suite1337.ui.studio.portrait.ProvidePhotoStudioLaunchers(
                    settings = settings,
                    onOpenPhotoStack = { uri, look -> navController.navigate(AppRoutes.photoEditStackRoute(uri, look)) { launchSingleTop = true } },
                    onOpenBatchLook = { targets -> activeBatchLookTargetsState.value = targets },
                    onOpenPortraitStudio = { uri -> navController.navigate(AppRoutes.portraitStudioRoute(uri)) { launchSingleTop = true } },
                    onOpenBestTake = { uris -> launchWithSelection(uris, AppRoutes.BEST_TAKE_STUDIO) }
                ) {
                CompositionLocalProvider(
                    LocalAppNavigationChrome provides AppNavigationChrome(
                        openDrawer = { navScope.launch { drawerState.open() } },
                        isTopLevelDrawerEntry = !canNavigateBack || openedFromDrawer,
                        canNavigateBack = canNavigateBack
                    ),
                    LocalFormatConversionLauncher provides { refs -> if (refs.isNotEmpty()) activeConversionSourcesState.value = refs },
                    LocalAppSettingsSnapshot provides settings,
                    LocalTransfersQueueShortcut provides TransfersQueueShortcutHook(
                        summary = transfersSummary,
                        onOpenTransfersQueue = { navController.navigate(AppRoutes.TRANSFERS_QUEUE) { launchSingleTop = true } }
                    ),
                    com.danielsapps.suite1337.ui.explorer.LocalExplorerQuickActionsHolder provides explorerQuickActionsHolder
                ) {
                    NavHost(navController = navController, startDestination = startDestination) {
                        galleryAndHomeRoutes(
                            container, navController, settings, context, resources, navScope, snackbarHostState,
                            privacyUnlocked, activeConfiguredRemoteServices, availableAiCapabilities,
                            ::requestPrivacyUnlock, ::launchWithSelection, ::openRepair, ::openSmartShare, ::openLocalSend,
                            ::openRecycleBinGuarded, ::archiveItemsToPaperless, ::openDocumentScannerWith,
                            ::revealMediaItemInExplorer, ::openClassifiedUri, activeAutoTagSheetRequestState, showNowPlayingSheetState
                        )
                        homeRoute(
                            container, navController, settings, activeConfiguredRemoteServices, availableAiCapabilities,
                            installedAiModels, queueBadge.activeCount, ::openRepair, ::openRecycleBinGuarded
                        )
                        mediaStudioRoutes(container, navController, settings, context, startupItem, ::launchWithSelection, ::openRepair, activeCaptionSheetRequestState)
                        musicAndAudioRoutes(container, navController, settings, context, resources, navScope, activeConfiguredRemoteServices, showMiniPlayer, ::openRepair, activeSmartShareUrisState)
                        explorerAndReaderRoutes(
                            container, navController, settings, context, resources, privacyUnlocked, activeConfiguredRemoteServices,
                            ::requestPrivacyUnlock, ::launchWithSelection, ::openRepair, ::openSmartShare, ::openLocalSend,
                            ::openClassifiedUri, activePaperlessUploadState
                        )
                        remoteServerRoutes(container, navController, settings, context, ::requestPrivacyUnlock, ::launchWithSelection, activePaperlessUploadState)
                        terminalAndWatchRoutes(container, navController, settings, context, ::requestPrivacyUnlock)
                        aiAndWorkflowRoutes(container, navController, settings, context, resources, startupItem, activeConfiguredRemoteServices, availableAiCapabilities, ::requestPrivacyUnlock, ::openLocalSend)
                        photoToolRoutes(container, navController, settings, ::openSmartShare)
                    }
                }
                }

                AppNavHostGlobalSheets(
                    container, navController, settings, resources, navScope, snackbarHostState, privacyUnlocked,
                    activeConfiguredRemoteServices, incomingShareBatch, isSavingIncomingCopyState, incomingSaveStatusState,
                    activeConversionSourcesState, activeSmartShareUrisState, activeLocalSendUrisState,
                    activeBatchLookTargetsState,
                    activePaperlessUploadState, pendingPaperlessQueue.size, activeCaptionSheetRequestState,
                    activeAutoTagSheetRequestState, { lyricsRefreshTrigger++ }, ::requestPrivacyUnlock,
                    ::launchWithSelection, ::openRepair, ::openSmartShare, ::openLocalSend,
                    ::stageUriAndOpenPaperlessUpload, ::advancePaperlessQueue
                )
                AppNavHostNowPlayingHost(
                    container, navController, context, navScope, settings, audioSession,
                    showNowPlayingSheetState, activeCaptionSheetRequestState, lyricsRefreshTrigger
                )
            }
        }
    }
}

private tailrec fun Context.findFragmentActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.findFragmentActivity()
    else -> null
}
