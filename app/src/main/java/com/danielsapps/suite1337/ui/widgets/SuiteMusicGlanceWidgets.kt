package com.danielsapps.suite1337.ui.widgets

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.itemsIndexed
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.danielsapps.suite1337.MainActivity
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.settings.AppFeature
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

private val PARAM_RATING = ActionParameters.Key<Int>("rating")
private val PARAM_QUEUE_INDEX = ActionParameters.Key<Int>("queue_index")

data class MusicWidgetSnapshot(
    val featureHidden: Boolean = false,
    val isPrivateTrackLocked: Boolean = false,
    val hasActiveTrack: Boolean = false,
    val title: String = "",
    val subtitle: String = "",
    val isPlaying: Boolean = false,
    val shuffleEnabled: Boolean = false,
    val repeatMode: String = "OFF",
    val isFavorite: Boolean = false,
    val userRating: Int = 0,
    val trackUri: String = "",
    val artBitmap: Bitmap? = null,
    val queueTitles: List<String> = emptyList(),
    val currentQueueIndex: Int = 0
)

/**
 * Resizable Material 3 **Jetpack Glance** home-screen music widget supporting:
 * - **4x1 (`250x64 dp`):** Compact playback bar with cover art, title/artist, prev/play-pause/next.
 * - **4x2 (`250x130 dp`):** Adds Favorite heart, `1–5★` rating row, shuffle, and repeat.
 * - **4x4 (`250x260 dp`):** Adds scrollable upcoming Queue list with tap-to-play.
 *
 * Strictly respects `hiddenFeatureIds` (`MUSIC_SURFACE_LIBRARY` / `UNIVERSAL_PLAYER`) and suppresses
 * `.nomedia` private tracks when hidden/locked.
 */
class SuiteMusicGlanceWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Responsive(
        setOf(SIZE_4X1, SIZE_4X2, SIZE_4X4)
    )

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snap = loadWidgetSnapshot(context)
        provideContent {
            GlanceTheme {
                WidgetContent(snap)
            }
        }
    }

    private suspend fun loadWidgetSnapshot(context: Context): MusicWidgetSnapshot {
        val app = context.applicationContext as? VideoEditorApplication ?: return MusicWidgetSnapshot()
        val container = app.container
        val settings = runCatching { container.appSettingsPreferences.awaitLoadedSettings() }
            .getOrDefault(container.appSettingsPreferences.settingsState.value)

        val musicVisible = settings.isFeatureVisible(AppFeature.MUSIC_SURFACE_LIBRARY)
        val playerVisible = settings.isFeatureVisible(AppFeature.UNIVERSAL_PLAYER)
        if (!musicVisible && !playerVisible) {
            return MusicWidgetSnapshot(featureHidden = true)
        }

        val session = if (container.isFolderAudioSessionControllerInitialized) {
            container.folderAudioSessionController.state.value
        } else null
        val track = session?.currentTrack
        if (track == null) {
            val activeQueue = runCatching { container.playlistStore.getActiveQueue() }.getOrNull()
            if (activeQueue == null || activeQueue.activeTrackUris.isEmpty()) {
                return MusicWidgetSnapshot(hasActiveTrack = false)
            }
            val idx = activeQueue.currentTrackIndex.coerceIn(0, activeQueue.activeTrackUris.lastIndex)
            val uriStr = activeQueue.activeTrackUris[idx]
            val dbRow = runCatching { container.appDatabase.musicLibraryDao().getTrackByUri(uriStr) }.getOrNull()
            val allowHidden = settings.showHiddenFolders && container.privacyLockManager.isAccessGranted(settings)
            val isUnlocked = container.privacyLockManager.isAccessGranted(settings)
            if (!container.lanGalleryRepository.isRemoteMediaUriPermitted(uriStr, settings, isUnlocked)) {
                return MusicWidgetSnapshot(isPrivateTrackLocked = true, hasActiveTrack = true)
            }
            val previewSnap = buildRestoredSnapshotFromQueue(
                activeQueue = activeQueue,
                dbRow = dbRow,
                allowHidden = allowHidden,
                favoriteUris = settings.favoriteUris
            )
            if (previewSnap.isPrivateTrackLocked) return previewSnap
            return previewSnap.copy(artBitmap = loadSmallCoverBitmap(context, dbRow?.albumArtUri))
        }

        val isUnlocked = container.privacyLockManager.isAccessGranted(settings)
        val isPrivate = (track.isHiddenFile && (!settings.showHiddenFolders || !isUnlocked)) ||
            !container.lanGalleryRepository.isRemoteMediaUriPermitted(track.uri.toString(), settings, isUnlocked)
        if (isPrivate) {
            return MusicWidgetSnapshot(isPrivateTrackLocked = true, hasActiveTrack = true)
        }

        val trackUriStr = track.uri.toString()
        val dbRow = if (container.isAppDatabaseInitialized) {
            runCatching { container.appDatabase.musicLibraryDao().getTrackByUri(trackUriStr) }.getOrNull()
        } else null

        val displayTitle = dbRow?.title?.ifBlank { track.displayName } ?: track.displayName.substringBeforeLast('.')
        val subtitle = buildString {
            val artist = dbRow?.artist?.takeIf { it.isNotBlank() } ?: session.folderName
            if (artist.isNotBlank()) append(artist)
            val album = dbRow?.album?.takeIf { it.isNotBlank() }
            if (album != null && album != artist) {
                if (isNotEmpty()) append(" • ")
                append(album)
            }
        }
        val artBmp = loadSmallCoverBitmap(context, dbRow?.albumArtUri)
        val isFav = dbRow?.isFavorite == true || trackUriStr in settings.favoriteUris
        val rating = dbRow?.userRating ?: 0
        val queueNames = session.tracks.map { it.displayName.substringBeforeLast('.').ifBlank { it.displayName } }

        return MusicWidgetSnapshot(
            hasActiveTrack = true,
            title = displayTitle,
            subtitle = subtitle,
            isPlaying = session.isPlaying,
            shuffleEnabled = session.shuffleEnabled,
            repeatMode = session.repeatMode,
            isFavorite = isFav,
            userRating = rating,
            trackUri = trackUriStr,
            artBitmap = artBmp,
            queueTitles = queueNames,
            currentQueueIndex = session.currentIndex
        )
    }

    private fun loadSmallCoverBitmap(context: Context, artUriRaw: String?): Bitmap? {
        if (artUriRaw.isNullOrBlank()) return null
        return runCatching {
            val uri = Uri.parse(artUriRaw)
            val bytes = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                val f = File(uri.path!!)
                if (f.isFile && f.length() in 1..4_000_000) f.readBytes() else return null
            } else if (uri.scheme == "content") {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
            } else {
                return null // Never fetch remote art inside widget provider directly.
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth / sample > 144 && bounds.outHeight / sample > 144) sample *= 2
            BitmapFactory.decodeByteArray(
                bytes,
                0,
                bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample }
            )
        }.getOrNull()
    }

    companion object {
        val SIZE_4X1 = DpSize(250.dp, 64.dp)
        val SIZE_4X2 = DpSize(250.dp, 130.dp)
        val SIZE_4X4 = DpSize(250.dp, 260.dp)

        fun buildRestoredSnapshotFromQueue(
            activeQueue: com.danielsapps.suite1337.core.player.PlaylistRecord,
            dbRow: com.danielsapps.suite1337.data.local.MusicTrackEntity?,
            allowHidden: Boolean,
            favoriteUris: Set<String>,
            artBitmap: Bitmap? = null
        ): MusicWidgetSnapshot {
            if (activeQueue.activeTrackUris.isEmpty()) {
                return MusicWidgetSnapshot(hasActiveTrack = false)
            }
            val idx = activeQueue.currentTrackIndex.coerceIn(0, activeQueue.activeTrackUris.lastIndex)
            val uriStr = activeQueue.activeTrackUris[idx]
            val isHidden = (dbRow?.isHiddenNomedia == true) || uriStr.contains("/.")
            if (isHidden && !allowHidden) {
                return MusicWidgetSnapshot(isPrivateTrackLocked = true, hasActiveTrack = true)
            }
            fun leafName(raw: String, defaultName: String): String =
                raw.substringBefore('?')
                    .substringAfterLast('/')
                    .substringBeforeLast('.')
                    .ifBlank { defaultName }
            val fallbackName = leafName(uriStr, activeQueue.name)
            val displayTitle = dbRow?.title?.ifBlank { fallbackName } ?: fallbackName
            val subtitle = buildString {
                val artist = dbRow?.artist?.takeIf { it.isNotBlank() } ?: activeQueue.name
                if (artist.isNotBlank()) append(artist)
                val album = dbRow?.album?.takeIf { it.isNotBlank() }
                if (album != null && album != artist) {
                    if (isNotEmpty()) append(" • ")
                    append(album)
                }
            }
            return MusicWidgetSnapshot(
                hasActiveTrack = true,
                title = displayTitle,
                subtitle = subtitle,
                isPlaying = false,
                shuffleEnabled = activeQueue.isShuffled,
                repeatMode = activeQueue.repeatMode,
                isFavorite = dbRow?.isFavorite == true || uriStr in favoriteUris,
                userRating = dbRow?.userRating ?: 0,
                trackUri = uriStr,
                artBitmap = artBitmap,
                queueTitles = activeQueue.activeTrackUris.map { leafName(it, it) },
                currentQueueIndex = idx
            )
        }
    }
}

@Composable
private fun WidgetContent(snap: MusicWidgetSnapshot) {
    val context = LocalContext.current
    val size = LocalSize.current
    val isTall = size.height >= 220.dp
    val isMedium = size.height >= 115.dp

    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(GlanceTheme.colors.surface)
            .cornerRadius(20.dp)
            .padding(10.dp)
            .clickable(actionStartActivity<MainActivity>()),
        contentAlignment = Alignment.Center
    ) {
        when {
            snap.featureHidden -> {
                Column(
                    modifier = GlanceModifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = context.getString(R.string.widget_music_hidden_title),
                        style = TextStyle(color = GlanceTheme.colors.onSurface, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    )
                    Spacer(GlanceModifier.height(4.dp))
                    Text(
                        text = context.getString(R.string.widget_music_hidden_sub),
                        style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp)
                    )
                }
            }

            snap.isPrivateTrackLocked -> {
                Column(
                    modifier = GlanceModifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = context.getString(R.string.widget_music_private_track),
                        style = TextStyle(color = GlanceTheme.colors.onSurface, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    )
                    Text(
                        text = context.getString(R.string.widget_music_private_sub),
                        style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp)
                    )
                }
            }

            !snap.hasActiveTrack -> {
                Row(
                    modifier = GlanceModifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Image(
                        provider = ImageProvider(R.mipmap.ic_launcher),
                        contentDescription = context.getString(R.string.widget_music_open_app),
                        modifier = GlanceModifier.size(44.dp).cornerRadius(10.dp)
                    )
                    Spacer(GlanceModifier.width(10.dp))
                    Column(modifier = GlanceModifier.defaultWeight()) {
                        Text(
                            text = context.getString(R.string.widget_music_idle_title),
                            style = TextStyle(color = GlanceTheme.colors.onSurface, fontWeight = FontWeight.Bold, fontSize = 14.sp),
                            maxLines = 1
                        )
                        Text(
                            text = context.getString(R.string.widget_music_idle_sub),
                            style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp),
                            maxLines = 1
                        )
                    }
                }
            }

            else -> {
                Column(modifier = GlanceModifier.fillMaxSize()) {
                    // Header row (4x1 base)
                    Row(
                        modifier = GlanceModifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val artProvider = if (snap.artBitmap != null) {
                            ImageProvider(snap.artBitmap)
                        } else {
                            ImageProvider(R.mipmap.ic_launcher)
                        }
                        Image(
                            provider = artProvider,
                            contentDescription = snap.title,
                            contentScale = ContentScale.Crop,
                            modifier = GlanceModifier.size(if (isMedium) 52.dp else 40.dp).cornerRadius(10.dp)
                        )
                        Spacer(GlanceModifier.width(8.dp))
                        Column(modifier = GlanceModifier.defaultWeight()) {
                            Text(
                                text = snap.title,
                                style = TextStyle(color = GlanceTheme.colors.onSurface, fontWeight = FontWeight.Bold, fontSize = 13.sp),
                                maxLines = 1
                            )
                            if (snap.subtitle.isNotBlank()) {
                                Text(
                                    text = snap.subtitle,
                                    style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 11.sp),
                                    maxLines = 1
                                )
                            }
                        }
                        if (!isMedium) {
                            WidgetControlChip(text = "⏮", onClick = actionRunCallback<PrevTrackAction>())
                            Spacer(GlanceModifier.width(4.dp))
                            WidgetControlChip(
                                text = if (snap.isPlaying) "⏸" else "▶",
                                onClick = actionRunCallback<TogglePlayPauseAction>()
                            )
                            Spacer(GlanceModifier.width(4.dp))
                            WidgetControlChip(text = "⏭", onClick = actionRunCallback<NextTrackAction>())
                        }
                    }

                    if (isMedium) {
                        Spacer(GlanceModifier.height(6.dp))
                        // Transport row (Shuffle, Prev, Play/Pause, Next, Repeat)
                        Row(
                            modifier = GlanceModifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            WidgetControlChip(
                                text = if (snap.shuffleEnabled) "⇄*" else "⇄",
                                onClick = actionRunCallback<ToggleShuffleAction>()
                            )
                            Spacer(GlanceModifier.width(8.dp))
                            WidgetControlChip(text = "⏮", onClick = actionRunCallback<PrevTrackAction>())
                            Spacer(GlanceModifier.width(8.dp))
                            WidgetControlChip(
                                text = if (snap.isPlaying) "⏸" else "▶",
                                onClick = actionRunCallback<TogglePlayPauseAction>()
                            )
                            Spacer(GlanceModifier.width(8.dp))
                            WidgetControlChip(text = "⏭", onClick = actionRunCallback<NextTrackAction>())
                            Spacer(GlanceModifier.width(8.dp))
                            WidgetControlChip(
                                text = when (snap.repeatMode) {
                                    "ONE" -> "1↺"
                                    "ALL" -> "↺*"
                                    else -> "↺"
                                },
                                onClick = actionRunCallback<CycleRepeatAction>()
                            )
                        }

                        Spacer(GlanceModifier.height(6.dp))
                        // Favorite & 1–5★ Rating row
                        Row(
                            modifier = GlanceModifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            WidgetControlChip(
                                text = if (snap.isFavorite) "♥" else "♡",
                                onClick = actionRunCallback<ToggleFavoriteAction>()
                            )
                            Spacer(GlanceModifier.width(8.dp))
                            (1..5).forEach { star ->
                                WidgetControlChip(
                                    text = if (snap.userRating >= star) "★" else "☆",
                                    onClick = actionRunCallback<SetRatingAction>(actionParametersOf(PARAM_RATING to star))
                                )
                                if (star < 5) Spacer(GlanceModifier.width(2.dp))
                            }
                        }
                    }

                    if (isTall && snap.queueTitles.isNotEmpty()) {
                        Spacer(GlanceModifier.height(8.dp))
                        Text(
                            text = context.getString(R.string.widget_music_queue_header, snap.queueTitles.size),
                            style = TextStyle(color = GlanceTheme.colors.primary, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                        )
                        Spacer(GlanceModifier.height(4.dp))
                        LazyColumn(modifier = GlanceModifier.fillMaxSize()) {
                            itemsIndexed(snap.queueTitles.take(15)) { idx, trackTitle ->
                                val isCur = idx == snap.currentQueueIndex
                                Row(
                                    modifier = GlanceModifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp, horizontal = 6.dp)
                                        .cornerRadius(8.dp)
                                        .clickable(
                                            actionRunCallback<PlayQueueIndexAction>(
                                                actionParametersOf(PARAM_QUEUE_INDEX to idx)
                                            )
                                        ),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "${idx + 1}. $trackTitle",
                                        style = TextStyle(
                                            color = if (isCur) GlanceTheme.colors.primary else GlanceTheme.colors.onSurface,
                                            fontWeight = if (isCur) FontWeight.Bold else FontWeight.Normal,
                                            fontSize = 12.sp
                                        ),
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WidgetControlChip(
    text: String,
    onClick: androidx.glance.action.Action
) {
    Box(
        modifier = GlanceModifier
            .size(34.dp)
            .cornerRadius(17.dp)
            .background(GlanceTheme.colors.secondaryContainer)
            .clickable(onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = TextStyle(
                color = GlanceTheme.colors.onSecondaryContainer,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp
            )
        )
    }
}

class TogglePlayPauseAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext as? VideoEditorApplication ?: return
        app.container.folderAudioSessionController.ensureRestoredFromActiveQueue()
        app.container.folderAudioSessionController.togglePlayPause()
        SuiteMusicGlanceWidget().updateAll(context)
    }
}

class NextTrackAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext as? VideoEditorApplication ?: return
        app.container.folderAudioSessionController.ensureRestoredFromActiveQueue()
        app.container.folderAudioSessionController.skipNext()
        SuiteMusicGlanceWidget().updateAll(context)
    }
}

class PrevTrackAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext as? VideoEditorApplication ?: return
        app.container.folderAudioSessionController.ensureRestoredFromActiveQueue()
        app.container.folderAudioSessionController.skipPrevious()
        SuiteMusicGlanceWidget().updateAll(context)
    }
}

class ToggleShuffleAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext as? VideoEditorApplication ?: return
        app.container.folderAudioSessionController.ensureRestoredFromActiveQueue()
        app.container.folderAudioSessionController.toggleShuffle()
        SuiteMusicGlanceWidget().updateAll(context)
    }
}

class CycleRepeatAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext as? VideoEditorApplication ?: return
        app.container.folderAudioSessionController.ensureRestoredFromActiveQueue()
        app.container.folderAudioSessionController.cycleRepeatMode()
        SuiteMusicGlanceWidget().updateAll(context)
    }
}

class ToggleFavoriteAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext as? VideoEditorApplication ?: return
        app.container.folderAudioSessionController.ensureRestoredFromActiveQueue()
        val track = app.container.folderAudioSessionController.state.value.currentTrack ?: return
        val uri = track.uri.toString()
        val isFav = uri in app.container.appSettingsPreferences.settingsState.value.favoriteUris
        app.container.musicCatalogRepository.setTrackFavorite(uri, !isFav)
        SuiteMusicGlanceWidget().updateAll(context)
    }
}

class SetRatingAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext as? VideoEditorApplication ?: return
        app.container.folderAudioSessionController.ensureRestoredFromActiveQueue()
        val track = app.container.folderAudioSessionController.state.value.currentTrack ?: return
        val stars = parameters[PARAM_RATING] ?: return
        app.container.musicCatalogRepository.setTrackRating(track.uri.toString(), stars)
        SuiteMusicGlanceWidget().updateAll(context)
    }
}

class PlayQueueIndexAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext as? VideoEditorApplication ?: return
        app.container.folderAudioSessionController.ensureRestoredFromActiveQueue()
        val idx = parameters[PARAM_QUEUE_INDEX] ?: return
        app.container.folderAudioSessionController.playTrackAt(idx)
        SuiteMusicGlanceWidget().updateAll(context)
    }
}

class MusicWidget4x1Receiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = SuiteMusicGlanceWidget()
}

class MusicWidget4x2Receiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = SuiteMusicGlanceWidget()
}

class MusicWidget4x4Receiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = SuiteMusicGlanceWidget()
}

object SuiteMusicWidgetUpdater {
    private val updateScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun requestUpdate(context: Context) {
        val appCtx = context.applicationContext
        updateScope.launch {
            runCatching { SuiteMusicGlanceWidget().updateAll(appCtx) }
        }
    }

    fun syncWidgetReceiverVisibility(context: Context, enabled: Boolean) {
        val pm = context.applicationContext.packageManager
        val state = if (enabled) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        listOf(
            MusicWidget4x1Receiver::class.java,
            MusicWidget4x2Receiver::class.java,
            MusicWidget4x4Receiver::class.java
        ).forEach { cls ->
            runCatching {
                pm.setComponentEnabledSetting(
                    ComponentName(context.applicationContext, cls),
                    state,
                    PackageManager.DONT_KILL_APP
                )
            }
        }
    }
}
