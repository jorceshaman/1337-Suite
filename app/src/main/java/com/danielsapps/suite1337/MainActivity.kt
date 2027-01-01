package com.danielsapps.suite1337

import android.Manifest
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.util.Rational
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.core.settings.AppThemeMode
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import com.danielsapps.suite1337.core.remote.oauth.OAuthProviderSpec
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.share.IncomingShareRouter
import com.danielsapps.suite1337.ui.navigation.AppNavHost
import com.danielsapps.suite1337.ui.theme._1337VideoEditorTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Pure-Kotlin helper clamping Picture-in-Picture aspect ratios within Android's allowed
 * `[100/239, 239/100]` (`~0.42f..2.38f`) window bounds.
 */
object PipAspectRatioClamper {
    const val MIN_RATIO = 0.42f
    const val MAX_RATIO = 2.38f

    fun clamp(width: Int, height: Int): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return 16 to 9
        val clamped = (width.toFloat() / height.toFloat()).coerceIn(MIN_RATIO, MAX_RATIO)
        return (clamped * 1000f).toInt().coerceAtLeast(1) to 1000
    }
}

/**
 * Lightweight bridge allowing Compose video players (`MediaViewerScreen`, `MediaPlayerScreen`,
 * `JellyfinBrowserScreen`) to drive System Picture-in-Picture with dynamic clamped aspect ratio,
 * `setSeamlessResizeEnabled(true)`, `setAutoEnterEnabled(true)` on API 31+, and `-10s` / Play-Pause
 * / `+10s` `RemoteAction`s.
 */
class PipHostController(
    private val onRequestEnterPip: (aspectWidth: Int, aspectHeight: Int) -> Boolean,
    private val onPipParamsChanged: (() -> Unit)? = null
) {
    @Volatile
    var isVideoActivelyPlaying: Boolean = false

    @Volatile
    var isPipEligibleVideoVisible: Boolean = false

    @Volatile
    var activeAspectWidth: Int = 16

    @Volatile
    var activeAspectHeight: Int = 9

    @Volatile
    var sourceRectHint: Rect? = null

    @Volatile
    var onTogglePlayPause: (() -> Unit)? = null

    @Volatile
    var onSeekDeltaMs: ((Long) -> Unit)? = null

    private val _isInPipMode = MutableStateFlow(false)
    val isInPipMode: StateFlow<Boolean> = _isInPipMode.asStateFlow()

    fun updatePlaybackState(
        isPlaying: Boolean,
        width: Int = activeAspectWidth,
        height: Int = activeAspectHeight,
        isVideoScreenVisible: Boolean = isPlaying,
        rectHint: Rect? = sourceRectHint
    ) {
        val changed = isVideoActivelyPlaying != isPlaying ||
            isPipEligibleVideoVisible != isVideoScreenVisible ||
            (width > 0 && height > 0 && (activeAspectWidth != width || activeAspectHeight != height)) ||
            sourceRectHint != rectHint
        isVideoActivelyPlaying = isPlaying
        isPipEligibleVideoVisible = isVideoScreenVisible
        if (width > 0 && height > 0) {
            activeAspectWidth = width
            activeAspectHeight = height
        }
        sourceRectHint = rectHint
        if (changed) {
            onPipParamsChanged?.invoke()
        }
    }

    fun attachTransportCallbacks(
        togglePlayPause: (() -> Unit)?,
        seekDeltaMs: ((Long) -> Unit)?
    ) {
        onTogglePlayPause = togglePlayPause
        onSeekDeltaMs = seekDeltaMs
        onPipParamsChanged?.invoke()
    }

    fun requestEnterPip(width: Int = activeAspectWidth, height: Int = activeAspectHeight): Boolean {
        if (width > 0 && height > 0) {
            activeAspectWidth = width
            activeAspectHeight = height
        }
        return onRequestEnterPip(activeAspectWidth, activeAspectHeight)
    }

    internal fun setInPipMode(inPip: Boolean) {
        _isInPipMode.value = inPip
    }
}

val LocalPipHostController = compositionLocalOf<PipHostController?> { null }
val LocalMarkTransientSystemLaunch = compositionLocalOf<() -> Unit> { {} }

class HardwareShutterController {
    @Volatile
    var onVolumeShutter: (() -> Boolean)? = null

    @Volatile
    var onVolumeKey: ((keyCode: Int) -> Boolean)? = null
}

val LocalHardwareShutterController = compositionLocalOf<HardwareShutterController?> { null }

class MainActivity : AppCompatActivity() {

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Non-blocking: notifications enhance background progress visibility */ }

    private lateinit var pipController: PipHostController
    private val hardwareShutterController = HardwareShutterController()

    private val pipControlReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ACTION_PIP_CONTROL || !::pipController.isInitialized) return
            when (intent.getStringExtra(EXTRA_PIP_COMMAND)) {
                CMD_PIP_REWIND_10 -> pipController.onSeekDeltaMs?.invoke(-10_000L)
                CMD_PIP_TOGGLE_PLAY -> pipController.onTogglePlayPause?.invoke()
                CMD_PIP_FORWARD_10 -> pipController.onSeekDeltaMs?.invoke(10_000L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestNotificationPermissionIfNeeded()

        val appContainer = (application as VideoEditorApplication).container
        appContainer.startHiddenSessionTaskWatcherObserver()
        pipController = PipHostController(
            onRequestEnterPip = ::enterVideoPictureInPicture,
            onPipParamsChanged = ::syncPictureInPictureParams
        )
        ContextCompat.registerReceiver(
            this,
            pipControlReceiver,
            IntentFilter(ACTION_PIP_CONTROL),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        if (savedInstanceState == null) {
            if (!handleOAuthRedirectIfPresent(intent, appContainer) &&
                intent?.action != ACTION_SMART_OPEN_INTERNAL &&
                intent?.action != Intent.ACTION_EDIT &&
                IncomingShareRouter.isActionableShareOrViewIntent(intent, packageName)
            ) {
                appContainer.incomingShareRouter.handleIntent(intent)
            }
            handleRouteIntent(intent, appContainer)
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                appContainer.transferNotificationController.permissionPromptEvents.collect {
                    requestNotificationPermissionIfNeeded()
                }
            }
        }

        setContent {
            val appSettings by appContainer.appSettingsPreferences.settingsState.collectAsStateWithLifecycle()
            val systemDark = isSystemInDarkTheme()
            val useDarkTheme = when (appSettings.appThemeMode) {
                AppThemeMode.DARK, AppThemeMode.AMOLED_BLACK -> true
                AppThemeMode.LIGHT -> false
                AppThemeMode.SYSTEM -> systemDark
            }
            val useAmoledBlack = appSettings.appThemeMode == AppThemeMode.AMOLED_BLACK
            _1337VideoEditorTheme(darkTheme = useDarkTheme, amoledBlack = useAmoledBlack) {
                CompositionLocalProvider(
                    LocalPipHostController provides pipController,
                    LocalHardwareShutterController provides hardwareShutterController,
                    LocalMarkTransientSystemLaunch provides {
                        appContainer.visibilitySessionObserver.markTransientSystemLaunch()
                    }
                ) {
                    AppNavHost(container = appContainer)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Dismiss the "1337 Suite updated - Tap to reopen" banner as soon as the app is visible and
        // show a brief "Updated to <versionName>" notice after a self-update relaunch.
        com.danielsapps.suite1337.core.explorer.apk.ApkInstallAlerts.cancelSelfUpdated(this)
        if (intent?.getBooleanExtra(com.danielsapps.suite1337.core.explorer.apk.SelfUpdateRestart.EXTRA_RESTARTED, false) == true) {
            intent?.removeExtra(com.danielsapps.suite1337.core.explorer.apk.SelfUpdateRestart.EXTRA_RESTARTED)
            val versionName = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull().orEmpty()
            com.danielsapps.suite1337.core.explorer.apk.SelfUpdateNoticeBus.post(versionName)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN &&
            (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)
        ) {
            if (hardwareShutterController.onVolumeKey?.invoke(event.keyCode) == true) {
                return true
            }
            if (event.repeatCount == 0 && hardwareShutterController.onVolumeShutter?.invoke() == true) {
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(pipControlReceiver) }
        if (isFinishing && !isChangingConfigurations) {
            (application as? VideoEditorApplication)?.container?.onAppTaskCompletelyClosed(
                isChangingConfigurations = false
            )
        }
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val appContainer = (application as VideoEditorApplication).container
        if (!handleOAuthRedirectIfPresent(intent, appContainer) &&
            intent.action != ACTION_SMART_OPEN_INTERNAL &&
            intent.action != Intent.ACTION_EDIT &&
            IncomingShareRouter.isActionableShareOrViewIntent(intent, packageName)
        ) {
            appContainer.incomingShareRouter.handleIntent(intent)
        }
        handleRouteIntent(intent, appContainer)
    }

    private fun handleOAuthRedirectIfPresent(
        intent: Intent?,
        appContainer: com.danielsapps.suite1337.core.di.AppContainer
    ): Boolean {
        val rawUri = intent?.data?.toString() ?: return false
        if (!OAuthProviderSpec.isOAuthRedirectUri(rawUri, packageName)) return false
        appContainer.oauth2PkceCoordinator.onRedirectUriReceivedAsync(rawUri)
        return true
    }

    private fun handleRouteIntent(
        intent: Intent?,
        appContainer: com.danielsapps.suite1337.core.di.AppContainer
    ) {
        if (intent == null) return
        if (handleSmartOpenInternalIntent(intent, appContainer)) {
            return
        }
        if (intent.action == Intent.ACTION_EDIT && intent.data != null) {
            val editSettings = appContainer.appSettingsPreferences.settingsState.value
            if (editSettings.isFeatureVisible(AppFeature.TEXT_CODE_EDITOR)) {
                val editUri = intent.data!!
                val displayName = editUri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                appContainer.gallerySelectionHolder.postPendingRoute(
                    com.danielsapps.suite1337.ui.navigation.AppRoutes.textCodeEditorRoute(
                        uri = editUri,
                        name = displayName
                    )
                )
            }
            return
        }
        if (appContainer.notificationDeepLinkCoordinator.ingestIntent(intent)) {
            return
        }
        val settings = appContainer.appSettingsPreferences.settingsState.value
        val explicitRoute = intent.getStringExtra(EXTRA_OPEN_ROUTE)?.trim()
        if (!explicitRoute.isNullOrBlank()) {
            val isAccessible = com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry.isRouteAccessible(
                routePatternOrRaw = explicitRoute,
                settings = settings,
                configuredRemoteServices = appContainer.configuredRemoteServicesFlow.value
            )
            if (isAccessible) {
                appContainer.gallerySelectionHolder.postPendingRoute(explicitRoute)
            }
            return
        }
        if (intent.action == "android.service.quicksettings.action.QS_TILE_PREFERENCES") {
            val component: android.content.ComponentName? =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_COMPONENT_NAME, android.content.ComponentName::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_COMPONENT_NAME)
                }
            val route = when (component?.className) {
                "com.danielsapps.suite1337.core.automation.SyncNowTileService" -> "folder_sync"
                "com.danielsapps.suite1337.core.automation.LocalSendReceiveTileService" -> "localsend_lan_drop"
                "com.danielsapps.suite1337.core.media.booster.VolumeBoosterTileService" -> "volume_booster"
                "com.danielsapps.suite1337.ui.music.booster.MediaLevelerTileService" -> "volume_booster"
                else -> "device_host_server"
            }
            if (com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry.isRouteAccessible(
                    routePatternOrRaw = route,
                    settings = settings,
                    configuredRemoteServices = appContainer.configuredRemoteServicesFlow.value
                )
            ) {
                appContainer.gallerySelectionHolder.postPendingRoute(route)
            }
        }
        if (intent.action == android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) {
            if (settings.isFeatureVisible(AppFeature.BACKGROUND_AUDIO) ||
                settings.isFeatureVisible(AppFeature.MUSIC_SURFACE_LIBRARY) ||
                settings.isFeatureVisible(AppFeature.INTERNET_RADIO) ||
                settings.isFeatureVisible(AppFeature.UNIVERSAL_PLAYER)
            ) {
                com.danielsapps.suite1337.core.player.BackgroundAudioPlaybackService
                    .playFromVoiceSearchIntent(this, intent)
            }
            if (com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry.isRouteAccessible(
                    routePatternOrRaw = "music_surface",
                    settings = settings,
                    configuredRemoteServices = appContainer.configuredRemoteServicesFlow.value
                )
            ) {
                appContainer.gallerySelectionHolder.postPendingRoute("music_surface")
            }
        }
    }

    override fun onStop() {
        super.onStop()
        val appContainer = (application as VideoEditorApplication).container
        appContainer.visibilitySessionObserver.isChangingConfigurations = isChangingConfigurations
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return // Handled natively by setAutoEnterEnabled(true)
        val appContainer = (application as VideoEditorApplication).container
        val settings = appContainer.appSettingsPreferences.settingsState.value
        if (pipController.isVideoActivelyPlaying &&
            settings.autoPipEnabled &&
            settings.isFeatureVisible(AppFeature.PIP_PLAYBACK)
        ) {
            enterVideoPictureInPicture(
                pipController.activeAspectWidth,
                pipController.activeAspectHeight
            )
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (::pipController.isInitialized) {
            pipController.setInPipMode(isInPictureInPictureMode)
        }
    }

    private fun buildPictureInPictureParams(width: Int, height: Int): PictureInPictureParams {
        val (num, den) = PipAspectRatioClamper.clamp(width, height)
        val appContainer = (application as VideoEditorApplication).container
        val settings = appContainer.appSettingsPreferences.settingsState.value
        val actions = buildList {
            add(
                createPipAction(
                    requestCode = 2001,
                    command = CMD_PIP_REWIND_10,
                    iconRes = android.R.drawable.ic_media_rew,
                    title = getString(R.string.pip_action_rewind_10s),
                    contentDescription = getString(R.string.pip_action_rewind_10s_cd)
                )
            )
            if (pipController.isVideoActivelyPlaying) {
                add(
                    createPipAction(
                        requestCode = 2002,
                        command = CMD_PIP_TOGGLE_PLAY,
                        iconRes = android.R.drawable.ic_media_pause,
                        title = getString(R.string.pip_action_pause),
                        contentDescription = getString(R.string.pip_action_pause)
                    )
                )
            } else {
                add(
                    createPipAction(
                        requestCode = 2002,
                        command = CMD_PIP_TOGGLE_PLAY,
                        iconRes = android.R.drawable.ic_media_play,
                        title = getString(R.string.pip_action_play),
                        contentDescription = getString(R.string.pip_action_play)
                    )
                )
            }
            add(
                createPipAction(
                    requestCode = 2003,
                    command = CMD_PIP_FORWARD_10,
                    iconRes = android.R.drawable.ic_media_ff,
                    title = getString(R.string.pip_action_forward_10s),
                    contentDescription = getString(R.string.pip_action_forward_10s_cd)
                )
            )
        }

        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(num, den))
            .setActions(actions)
        pipController.sourceRectHint?.takeIf { !it.isEmpty }?.let(builder::setSourceRectHint)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setSeamlessResizeEnabled(true)
            val autoEnter = pipController.isPipEligibleVideoVisible &&
                pipController.isVideoActivelyPlaying &&
                settings.autoPipEnabled &&
                settings.isFeatureVisible(AppFeature.PIP_PLAYBACK)
            builder.setAutoEnterEnabled(autoEnter)
        }
        return builder.build()
    }

    private fun createPipAction(
        requestCode: Int,
        command: String,
        iconRes: Int,
        title: String,
        contentDescription: String
    ): RemoteAction {
        val intent = Intent(ACTION_PIP_CONTROL).apply {
            setPackage(packageName)
            putExtra(EXTRA_PIP_COMMAND, command)
        }
        val pi = PendingIntent.getBroadcast(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return RemoteAction(Icon.createWithResource(this, iconRes), title, contentDescription, pi)
    }

    private fun syncPictureInPictureParams() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        if (isDestroyed || isFinishing) return
        runCatching {
            setPictureInPictureParams(
                buildPictureInPictureParams(
                    pipController.activeAspectWidth,
                    pipController.activeAspectHeight
                )
            )
        }
    }

    private fun enterVideoPictureInPicture(width: Int, height: Int): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return false
        return runCatching {
            enterPictureInPictureMode(buildPictureInPictureParams(width, height))
        }.getOrDefault(false)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                val appContainer = (application as VideoEditorApplication).container
                appContainer.visibilitySessionObserver.markTransientSystemLaunch()
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    companion object {
        const val EXTRA_OPEN_ROUTE = "com.danielsapps.suite1337.extra.OPEN_ROUTE"
        const val ACTION_SMART_OPEN_INTERNAL = "com.danielsapps.suite1337.action.SMART_OPEN_INTERNAL"
        const val EXTRA_SMART_OPEN_INTERNAL_TARGET = "com.danielsapps.suite1337.extra.SMART_OPEN_INTERNAL_TARGET"
        const val EXTRA_SMART_OPEN_DISPLAY_NAME = "com.danielsapps.suite1337.extra.SMART_OPEN_DISPLAY_NAME"
        const val ACTION_PIP_CONTROL = "com.danielsapps.suite1337.action.PIP_CONTROL"
        const val EXTRA_PIP_COMMAND = "extra_pip_command"
        const val CMD_PIP_REWIND_10 = "rewind_10"
        const val CMD_PIP_TOGGLE_PLAY = "toggle_play"
        const val CMD_PIP_FORWARD_10 = "forward_10"
    }

    private fun handleSmartOpenInternalIntent(
        intent: Intent,
        appContainer: com.danielsapps.suite1337.core.di.AppContainer
    ): Boolean {
        if (intent.action != ACTION_SMART_OPEN_INTERNAL) return false
        val targetId = com.danielsapps.suite1337.core.system.openwith.SmartOpenInternalTargetId.fromId(
            intent.getStringExtra(EXTRA_SMART_OPEN_INTERNAL_TARGET)
        ) ?: return false
        val targetUri = intent.data ?: return false
        val displayName = intent.getStringExtra(EXTRA_SMART_OPEN_DISPLAY_NAME)
            ?.takeIf { it.isNotBlank() }
            ?: targetUri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        val mime = intent.type?.takeIf { it.isNotBlank() && it != "*/*" }
        val settings = appContainer.appSettingsPreferences.settingsState.value
        val localFile = if (targetUri.scheme.equals("file", ignoreCase = true) && !targetUri.path.isNullOrBlank()) {
            java.io.File(targetUri.path!!)
        } else {
            null
        }
        val appRoutes = com.danielsapps.suite1337.ui.navigation.AppRoutes
        val isComic = (mime != null && (mime.contains("comicbook", ignoreCase = true) || mime.endsWith("cbz", ignoreCase = true) || mime.endsWith("cbr", ignoreCase = true))) ||
            listOf("cbz", "cbr", "cb7", "cbt").any { ext -> displayName?.endsWith(".$ext", ignoreCase = true) == true }
        val directRoute = when (targetId) {
            com.danielsapps.suite1337.core.system.openwith.SmartOpenInternalTargetId.PDF_VIEWER ->
                appRoutes.pdfViewerRoute(uri = targetUri, name = displayName)
            com.danielsapps.suite1337.core.system.openwith.SmartOpenInternalTargetId.MEDIA_VIEWER ->
                appRoutes.mediaViewerStandaloneRoute(uri = targetUri, mimeType = mime)
            com.danielsapps.suite1337.core.system.openwith.SmartOpenInternalTargetId.QUICK_CROP ->
                appRoutes.quickCropRoute(uri = targetUri, name = displayName)
            com.danielsapps.suite1337.core.system.openwith.SmartOpenInternalTargetId.MUSIC_PLAYER ->
                appRoutes.mediaPlayerRoute(uri = targetUri)
            com.danielsapps.suite1337.core.system.openwith.SmartOpenInternalTargetId.TEXT_CODE_EDITOR ->
                appRoutes.textCodeEditorRoute(uri = targetUri, name = displayName)
            com.danielsapps.suite1337.core.system.openwith.SmartOpenInternalTargetId.EBOOK_COMIC_READER ->
                if (isComic) appRoutes.comicReaderRoute(uri = targetUri, name = displayName)
                else appRoutes.epubReaderRoute(uri = targetUri, name = displayName)
            com.danielsapps.suite1337.core.system.openwith.SmartOpenInternalTargetId.ARCHIVE_BROWSER -> {
                if (localFile != null && localFile.exists()) {
                    appRoutes.explorerRoute(path = localFile.parentFile?.absolutePath ?: localFile.absolutePath)
                } else {
                    lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        val stagedParent = runCatching {
                            val ext = displayName?.substringAfterLast('.', "zip")?.takeIf { it.isNotBlank() } ?: "zip"
                            val stem = displayName?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: "archive"
                            val dst = appContainer.scopedMediaStorage.createIncomingShareFile(ext, stem)
                            contentResolver.openInputStream(targetUri)?.use { inp ->
                                dst.outputStream().use { out -> inp.copyTo(out) }
                            }
                            dst.parentFile?.absolutePath
                        }.getOrNull()
                        if (!stagedParent.isNullOrBlank()) {
                            appContainer.gallerySelectionHolder.postPendingRoute(
                                appRoutes.explorerRoute(path = stagedParent)
                            )
                        }
                    }
                    return true
                }
            }
            com.danielsapps.suite1337.core.system.openwith.SmartOpenInternalTargetId.APK_INSPECTOR -> {
                appContainer.apkPackageInstallerCoordinator.openForIncomingFileOrUri(
                    uri = targetUri,
                    displayName = displayName ?: "package.apk",
                    stagedFile = localFile
                )
                return true
            }
        }
        val accessible = com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry.isRouteAccessible(
            routePatternOrRaw = directRoute,
            settings = settings,
            configuredRemoteServices = appContainer.configuredRemoteServicesFlow.value
        )
        if (accessible) {
            appContainer.gallerySelectionHolder.postPendingRoute(directRoute)
        }
        return true
    }
}
