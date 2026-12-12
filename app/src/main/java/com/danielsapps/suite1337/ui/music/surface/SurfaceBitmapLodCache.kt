package com.danielsapps.suite1337.ui.music.surface

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.danielsapps.suite1337.core.gallery.WideFormatImageLoader
import com.danielsapps.suite1337.core.music.library.MusicAlbumSummary
import com.danielsapps.suite1337.core.music.surface.SurfaceLodCacheEngine
import com.danielsapps.suite1337.core.music.surface.SurfaceTileRequest
import com.danielsapps.suite1337.data.local.MusicTrackEntity

enum class SurfaceLodTier(val px: Int) {
    LOW_64(64),
    HIGH_256(256)
}

/**
 * Two-tier Coil 3 album cover LOD cache (`64x64` fast pan/zoom -> `256x256` settled).
 *
 * - Routes `LOCAL` artwork strictly through [localImageLoader] (offline-only, zero network fetchers)
 *   and remote artwork strictly through [remoteImageLoader].
 * - Uses software `Bitmap`s (`allowHardware(false)`) compatible with Canvas drawing and eviction.
 * - Delegates byte-bounded LRU caching, frustum culling, concurrency limits, atomic `inFlight`
 *   management, and `TRIM_MEMORY_UI_HIDDEN` / `TRIM_MEMORY_BACKGROUND` eviction to [SurfaceLodCacheEngine].
 */
class SurfaceBitmapLodCache(
    private val context: Context,
    private val localImageLoader: ImageLoader,
    private val remoteImageLoader: ImageLoader
) {
    /** Bumped monotonically when any bitmap decodes or evicts so Compose Canvas redraws. */
    var generation by mutableIntStateOf(0)
        private set

    private val generationLock = Any()

    private fun bumpGeneration() {
        synchronized(generationLock) { generation++ }
    }

    private val engine = SurfaceLodCacheEngine<Bitmap>(
        maxLowBytes = MAX_LOW_BYTES,
        maxHighBytes = MAX_HIGH_BYTES,
        sizeOf = { bmp -> bmp.allocationByteCount.toLong().coerceAtLeast(1L) },
        isValid = { bmp -> !bmp.isRecycled },
        onChanged = ::bumpGeneration,
        decodeTile = { req, tier ->
            val art = req.artworkUri?.takeIf { it.isNotBlank() } ?: return@SurfaceLodCacheEngine null
            val loader = if (req.isLocal) localImageLoader else remoteImageLoader
            val parsedUri = runCatching { Uri.parse(art) }.getOrNull() ?: return@SurfaceLodCacheEngine null
            val model = WideFormatImageLoader.coilModelFor(parsedUri)
            val request = ImageRequest.Builder(context)
                .data(model)
                .size(tier.px, tier.px)
                .allowHardware(false)
                .build()
            val result = runCatching { loader.execute(request) }.getOrNull()
            if (result is SuccessResult) {
                runCatching { result.image.toBitmap(tier.px, tier.px) }.getOrNull()
            } else {
                null
            }
        }
    )

    fun getBestBitmap(albumKey: String, preferHigh: Boolean): Bitmap? =
        engine.getBest(albumKey, preferHigh)

    fun requestVisibleTiles(
        albums: List<MusicAlbumSummary>,
        tier: SurfaceLodTier
    ) {
        engine.requestVisibleTiles(
            requests = albums.map { album ->
                SurfaceTileRequest(
                    albumKey = album.albumKey,
                    artworkUri = album.artworkUri,
                    isLocal = album.sourceType == MusicTrackEntity.SOURCE_LOCAL
                )
            },
            tier = tier
        )
    }

    fun evictOffScreen(visibleAlbumKeys: Set<String>) {
        engine.evictOffScreen(visibleAlbumKeys)
    }

    fun onTrimMemory(level: Int) {
        engine.onTrimMemory(level)
    }

    fun clear() {
        engine.clear()
    }

    fun dispose() {
        engine.dispose()
    }

    companion object {
        private const val MAX_LOW_BYTES = 12L * 1024L * 1024L  // ~750 64x64 thumbnails
        private const val MAX_HIGH_BYTES = 36L * 1024L * 1024L // ~140 256x256 thumbnails
    }
}
