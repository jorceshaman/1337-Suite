package com.danielsapps.suite1337.core.gallery

import com.danielsapps.suite1337.core.security.Hashing
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Size
import coil3.ImageLoader
import coil3.asImage
import coil3.bitmapFactoryMaxParallelism
import coil3.decode.ContentMetadata
import coil3.decode.DataSource
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.decode.ImageSource
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.fetch.SourceFetchResult
import coil3.gif.AnimatedImageDecoder
import coil3.map.Mapper
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.Options
import coil3.size.pxOrElse
import coil3.svg.SvgDecoder
import coil3.video.VideoFrameDecoder
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import com.awxkee.jxlcoder.coil.AnimatedJxlDecoder
import com.danielsapps.suite1337.core.music.podcasts.PodcastArtworkCoilFetcher
import com.danielsapps.suite1337.core.music.podcasts.PodcastArtworkAndroidUriMapper
import com.danielsapps.suite1337.core.music.podcasts.PodcastArtworkCoilUriMapper
import com.danielsapps.suite1337.core.music.podcasts.PodcastArtworkKeyer
import com.danielsapps.suite1337.core.music.podcasts.PodcastArtworkStringMapper
import com.danielsapps.suite1337.core.music.podcasts.PodcastFeedClient
import com.danielsapps.suite1337.core.radio.RadioFaviconAndroidUriMapper
import com.danielsapps.suite1337.core.radio.RadioFaviconCoilFetcher
import com.danielsapps.suite1337.core.radio.RadioFaviconCoilUriMapper
import com.danielsapps.suite1337.core.radio.RadioFaviconKeyer
import com.danielsapps.suite1337.core.radio.RadioFaviconStringMapper
import com.danielsapps.suite1337.core.remote.RemoteExplorerCoilFetcher
import com.danielsapps.suite1337.core.remote.RemoteExplorerCoilKeyer
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfApiClient
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfCoilFetcher
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfImageAndroidUriMapper
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfImageCoilUriMapper
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfImageKeyer
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfImageStringMapper
import com.danielsapps.suite1337.core.remote.documents.OpdsCatalogClient
import com.danielsapps.suite1337.core.remote.documents.OpdsCoilFetcher
import com.danielsapps.suite1337.core.remote.documents.OpdsCoverKeyer
import com.danielsapps.suite1337.core.remote.documents.PaperlessNgxApiClient
import com.danielsapps.suite1337.core.remote.documents.PaperlessNgxCoilFetcher
import com.danielsapps.suite1337.core.remote.documents.PaperlessThumbnailKeyer
import com.danielsapps.suite1337.core.remote.immich.ImmichApiClient
import com.danielsapps.suite1337.core.remote.immich.ImmichCoilFetcher
import com.danielsapps.suite1337.core.remote.immich.ImmichThumbnailKeyer
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinApiClient
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinCoilFetcher
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinImageAndroidUriMapper
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinImageCoilUriMapper
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinImageKeyer
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinImageStringMapper
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeApiClient
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeCoverArtAndroidUriMapper
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeCoverArtCoilUriMapper
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeCoverArtFetcher
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeCoverArtKeyer
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeCoverArtStringMapper
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudOcsClient
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudPreviewFetcher
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudPreviewKeyer
import com.t8rin.psd.coil.PsdDecoder
import com.t8rin.qoi_coder.coil.QoiDecoder
import com.t8rin.raw_coder.coil.RawDecoder
import com.t8rin.tiff_coder.coil.TiffDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.BufferedSource
import org.beyka.tiffbitmapfactory.TiffBitmapFactory
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * 100% offline 4-tier Coil 3 ImageLoader supporting both `content://` and `file://` URIs:
 * - 25% [MemoryCache] + 300 MB [DiskCache] at `cacheDir/gallery_thumb_cache` (zero `coil-network-*` fetchers).
 * 1. Android ImageDecoder / AnimatedImageDecoder (JPEG, PNG, WebP, HEIC/HEIF, AVIF, BMP, ICO, animated GIF/WebP/HEIF)
 * 2. Official Coil 3 extensions: SvgDecoder (coil-svg) & VideoFrameDecoder (coil-video)
 * 3. Wide-format open-source decoders: AnimatedJxlDecoder (JXL), TiffDecoder (TIFF), RawDecoder (RAW/DNG), PsdDecoder (PSD), QoiDecoder (QOI)
 * 4. Custom lowest-priority [FfmpegFallbackDecoder] extracting a cached scaled PNG frame (`-frames:v 1`) via FFmpegKit.
 */
object WideFormatImageLoader {

    const val DISK_CACHE_DIR_NAME = "gallery_thumb_cache"
    const val REMOTE_DISK_CACHE_DIR_NAME = "remote_thumb_cache"
    const val FFMPEG_THUMB_DIR_NAME = "ffmpeg_thumbs"
    const val DISK_CACHE_MAX_BYTES = 300L * 1024L * 1024L
    const val REMOTE_THUMB_FETCHER_PARALLELISM = 12
    const val REMOTE_THUMB_DECODER_PARALLELISM = 8

    fun create(
        context: Context,
        immichApiClient: ImmichApiClient? = null,
        jellyfinApiClient: JellyfinApiClient? = null,
        navidromeApiClient: NavidromeApiClient? = null,
        audiobookshelfApiClient: AudiobookshelfApiClient? = null,
        podcastFeedClient: PodcastFeedClient? = null,
        radioFaviconUserAgentProvider: (() -> String)? = null,
        nextcloudOcsClient: NextcloudOcsClient? = null,
        remoteStorageCoordinator: RemoteStorageCoordinator? = null,
        paperlessNgxApiClient: PaperlessNgxApiClient? = null,
        opdsCatalogClient: OpdsCatalogClient? = null,
        diskCacheDirName: String = DISK_CACHE_DIR_NAME,
        sharedMemoryCache: (() -> MemoryCache?)? = null
    ): ImageLoader {
        val appContext = context.applicationContext
        val cacheDir = File(appContext.cacheDir, diskCacheDirName).apply { mkdirs() }
        val ffmpegThumbDir = File(appContext.cacheDir, FFMPEG_THUMB_DIR_NAME).apply { mkdirs() }

        val isRemoteLoader = remoteStorageCoordinator != null
        return ImageLoader.Builder(appContext)
            .diskCachePolicy(CachePolicy.DISABLED)
            .apply {
                if (isRemoteLoader) {
                    fetcherCoroutineContext(Dispatchers.IO.limitedParallelism(REMOTE_THUMB_FETCHER_PARALLELISM))
                    decoderCoroutineContext(Dispatchers.IO.limitedParallelism(REMOTE_THUMB_DECODER_PARALLELISM))
                    bitmapFactoryMaxParallelism(REMOTE_THUMB_DECODER_PARALLELISM)
                }
            }
            .memoryCache {
                sharedMemoryCache?.invoke()
                    ?: MemoryCache.Builder()
                        .maxSizePercent(appContext, 0.25)
                        .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir)
                    .maxSizeBytes(DISK_CACHE_MAX_BYTES)
                    .build()
            }
            .components {
                add(FileSchemeUriCoilMapper())
                if (!isRemoteLoader) {
                    add(MediaStoreThumbnailCoilFetcher.Factory(appContext))
                }
                val packStore = remoteStorageCoordinator?.universalThumbPackStore
                    ?: com.danielsapps.suite1337.core.explorer.thumbs.UniversalFolderThumbPackStore(appContext.cacheDir)
                add(com.danielsapps.suite1337.core.explorer.thumbs.LocalFolderThumbPackFetcher.Factory(packStore))
                if (immichApiClient != null) {
                    add(ImmichThumbnailKeyer())
                    add(ImmichCoilFetcher.Factory(immichApiClient))
                }
                if (jellyfinApiClient != null) {
                    add(JellyfinImageStringMapper())
                    add(JellyfinImageAndroidUriMapper())
                    add(JellyfinImageCoilUriMapper())
                    add(JellyfinImageKeyer())
                    add(JellyfinCoilFetcher.Factory(jellyfinApiClient))
                }
                if (navidromeApiClient != null) {
                    add(NavidromeCoverArtStringMapper())
                    add(NavidromeCoverArtAndroidUriMapper())
                    add(NavidromeCoverArtCoilUriMapper())
                    add(NavidromeCoverArtKeyer())
                    add(NavidromeCoverArtFetcher.Factory(navidromeApiClient))
                }
                if (audiobookshelfApiClient != null) {
                    add(AudiobookshelfImageStringMapper())
                    add(AudiobookshelfImageAndroidUriMapper())
                    add(AudiobookshelfImageCoilUriMapper())
                    add(AudiobookshelfImageKeyer())
                    add(AudiobookshelfCoilFetcher.Factory(audiobookshelfApiClient))
                }
                if (podcastFeedClient != null) {
                    add(PodcastArtworkStringMapper())
                    add(PodcastArtworkAndroidUriMapper())
                    add(PodcastArtworkCoilUriMapper())
                    add(PodcastArtworkKeyer())
                    add(PodcastArtworkCoilFetcher.Factory(podcastFeedClient))
                }
                if (isRemoteLoader && radioFaviconUserAgentProvider != null) {
                    add(RadioFaviconStringMapper())
                    add(RadioFaviconAndroidUriMapper())
                    add(RadioFaviconCoilUriMapper())
                    add(RadioFaviconKeyer())
                    add(RadioFaviconCoilFetcher.Factory(radioFaviconUserAgentProvider))
                }
                if (nextcloudOcsClient != null) {
                    add(NextcloudPreviewKeyer())
                    add(NextcloudPreviewFetcher.Factory(nextcloudOcsClient))
                }
                if (remoteStorageCoordinator != null) {
                    add(RemoteExplorerCoilKeyer())
                    add(RemoteExplorerCoilFetcher.Factory(remoteStorageCoordinator))
                }
                if (paperlessNgxApiClient != null) {
                    add(PaperlessThumbnailKeyer())
                    add(PaperlessNgxCoilFetcher.Factory(paperlessNgxApiClient))
                }
                if (opdsCatalogClient != null) {
                    add(OpdsCoverKeyer())
                    add(OpdsCoilFetcher.Factory(opdsCatalogClient))
                }

                // Tier 1: Android AnimatedImageDecoder (API 28+; static native formats fall through to Coil's StaticImageDecoder)
                add(AnimatedImageDecoder.Factory())

                // Tier 2: Official Coil 3 vector & video frame decoders
                add(SvgDecoder.Factory())
                add(VideoFrameDecoder.Factory())

                // Tier 3: Wide-format open-source decoders (JXL, TIFF, RAW/DNG, PSD, QOI)
                add(AnimatedJxlDecoder.Factory())
                add(TiffDecoder.Factory())
                add(RawDecoder.Factory())
                add(PsdDecoder.Factory())
                add(QoiDecoder.Factory())

                // Tier 4: Lowest-priority FFmpegKit fallback decoder for exotic formats
                // (Only activates when magic bytes are NOT native Android JPEG/PNG/WebP/GIF/BMP/ICO/HEIC/AVIF)
                add(FfmpegFallbackDecoder.Factory(ffmpegThumbDir))
            }
            .build()
    }

    /** Returns a [File] model for `file://` URIs so `#`/`?`/`%` in `.nomedia` filenames never break Coil. */
    fun coilModelFor(uri: Uri): Any =
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) File(uri.path!!) else uri

    /**
     * Immediately evicts deleted, moved, or corrupted media entries from Coil's memory & disk caches
     * as well as any cached [FfmpegFallbackDecoder] PNG thumbnails.
     */
    fun evictStaleMedia(
        imageLoader: ImageLoader,
        context: Context,
        uri: Uri,
        filePath: String? = null
    ) {
        val uriString = uri.toString()
        val normalizedPath = filePath ?: uri.takeIf { it.scheme == "file" }?.path
        val candidateDiskKeys = buildSet {
            add(uriString)
            if (!normalizedPath.isNullOrBlank()) {
                add(normalizedPath)
                add(Uri.fromFile(File(normalizedPath)).toString())
            }
        }

        // Evict matching memory cache entries (keys may contain size/parameter extras)
        runCatching {
            val memCache = imageLoader.memoryCache ?: return@runCatching
            val matchingKeys = memCache.keys.filter { memKey ->
                candidateDiskKeys.any { needle -> memKey.key.contains(needle) }
            }
            matchingKeys.forEach { memCache.remove(it) }
        }

        // Evict matching disk cache entries
        runCatching {
            val diskCache = imageLoader.diskCache ?: return@runCatching
            candidateDiskKeys.forEach { key ->
                diskCache.remove(key)
            }
        }

        // Evict matching FFmpeg fallback cached thumbnails (both file path & content URI keys)
        runCatching {
            val thumbDir = File(context.applicationContext.cacheDir, FFMPEG_THUMB_DIR_NAME)
            if (thumbDir.exists()) {
                val prefixes = buildSet {
                    add(FfmpegFallbackDecoder.pathHashPrefix(uriString))
                    if (!normalizedPath.isNullOrBlank()) {
                        add(FfmpegFallbackDecoder.pathHashPrefix(normalizedPath))
                    }
                }
                thumbDir.listFiles()?.forEach { file ->
                    if (prefixes.any { prefix -> file.name.startsWith(prefix) }) {
                        file.delete()
                    }
                }
            }
        }
    }
}

/** Maps `file://` [Uri]s (e.g. `.nomedia` hidden items) to direct [File] models for Coil 3. */
class FileSchemeUriCoilMapper : Mapper<Uri, File> {
    override fun map(data: Uri, options: Options): File? {
        if (data.scheme != "file") return null
        val path = data.path?.takeIf { it.isNotBlank() } ?: return null
        return File(path)
    }
}

/**
 * Fast local `content://media/...` thumbnail fetcher backed by Android's OS-cached
 * `ContentResolver.loadThumbnail(uri, Size(320, 320), signal)` (`minSdk = 31`).
 * Full-screen viewer requests (> 640 px or `Size.ORIGINAL`) bypass this fetcher automatically.
 */
class MediaStoreThumbnailCoilFetcher(
    private val context: Context,
    private val contentUri: Uri,
    private val targetSize: Size
) : Fetcher {
    override suspend fun fetch(): FetchResult? = withContext(Dispatchers.IO) {
        val signal = CancellationSignal()
        val handle = currentCoroutineContext().job.invokeOnCompletion { signal.cancel() }
        try {
            val bitmap = runCatching {
                context.contentResolver.loadThumbnail(contentUri, targetSize, signal)
            }.getOrNull() ?: return@withContext null
            ImageFetchResult(
                image = bitmap.asImage(),
                isSampled = true,
                dataSource = DataSource.DISK
            )
        } finally {
            handle.dispose()
        }
    }

    class Factory(private val context: Context) : Fetcher.Factory<Any> {
        private val appContext = context.applicationContext

        override fun create(data: Any, options: Options, imageLoader: ImageLoader): Fetcher? {
            val uri: Uri = when (data) {
                is Uri -> data
                is coil3.Uri -> Uri.parse(data.toString())
                else -> return null
            }
            if (uri.scheme != "content" || uri.authority != MediaStore.AUTHORITY) return null
            val path = uri.path.orEmpty()
            val isMediaItem = path.contains("/images/media/") || path.contains("/video/media/")
            if (!isMediaItem) return null
            val reqW = options.size.width.pxOrElse { Int.MAX_VALUE }
            val reqH = options.size.height.pxOrElse { Int.MAX_VALUE }
            val maxDim = maxOf(reqW, reqH)
            // Keep full-screen viewer / large zoom requests on the full-resolution decode pipeline.
            if (maxDim > MAX_OS_THUMBNAIL_PX) return null
            return MediaStoreThumbnailCoilFetcher(
                context = appContext,
                contentUri = uri,
                targetSize = Size(DEFAULT_OS_THUMBNAIL_PX, DEFAULT_OS_THUMBNAIL_PX)
            )
        }
    }

    companion object {
        const val DEFAULT_OS_THUMBNAIL_PX = 320
        const val MAX_OS_THUMBNAIL_PX = 640
    }
}

/**
 * Lowest-priority Coil 3 fallback decoder that invokes FFmpegKit (`-frames:v 1`) into a local
 * disk cache directory whenever an exotic image or unsupported video container slips past
 * Android native and specialized decoders.
 */
class FfmpegFallbackDecoder(
    private val source: ImageSource,
    private val options: Options,
    private val thumbCacheDir: File
) : Decoder {

    override suspend fun decode(): DecodeResult? = withContext(Dispatchers.IO) {
        val directDiskFile = runCatching { source.fileOrNull()?.toFile() }.getOrNull()
        val inputFile = directDiskFile ?: runCatching { source.file().toFile() }.getOrNull()
            ?: return@withContext null
        if (!inputFile.exists() || inputFile.length() == 0L) return@withContext null

        val targetMax = maxOf(
            options.size.width.pxOrElse { 1024 },
            options.size.height.pxOrElse { 1024 }
        ).coerceIn(256, 2048)

        // Key strictly on stable identity (content URI, direct disk path, diskCacheKey, or content sample)
        // instead of Coil's ephemeral temp file path so cache hits & evictions actually work.
        val stableIdentity = (source.metadata as? ContentMetadata)?.uri?.toString()
            ?: directDiskFile?.absolutePath
            ?: options.diskCacheKey
            ?: runCatching {
                val header = ByteArray(minOf(16 * 1024, inputFile.length().toInt().coerceAtLeast(1)))
                inputFile.inputStream().use { it.read(header) }
                "stream:${inputFile.length()}:${Hashing.sha256Hex(header.decodeToString(), 16)}"
            }.getOrElse { inputFile.absolutePath }

        val pathPrefix = pathHashPrefix(stableIdentity)
        val metaSource = if (directDiskFile != null) {
            "${directDiskFile.length()}:${directDiskFile.lastModified()}:$targetMax"
        } else {
            "${inputFile.length()}:$targetMax"
        }
        val metaHash = Hashing.sha256Hex(metaSource, 16).take(16)
        val cacheKey = "${pathPrefix}_$metaHash"
        val cachedPng = File(thumbCacheDir, "$cacheKey.png")

        if (!cachedPng.exists() || cachedPng.length() == 0L) {
            stripedKeyLock(cacheKey).withLock {
                if (!cachedPng.exists() || cachedPng.length() == 0L) {
                    val uniqueTag = "${System.nanoTime()}_${UUID.randomUUID().toString().take(8)}"
                    val tmpOut = File(thumbCacheDir, "$cacheKey.$uniqueTag.tmp.png")
                    try {
                        val escapedIn = inputFile.absolutePath.replace("\"", "\\\"")
                        val escapedOut = tmpOut.absolutePath.replace("\"", "\\\"")
                        val cmd = "-y -i \"$escapedIn\" -frames:v 1 -vf \"scale='min($targetMax,iw)':'min($targetMax,ih)':force_original_aspect_ratio=decrease\" \"$escapedOut\""
                        val session = FFmpegKit.execute(cmd)
                        if (ReturnCode.isSuccess(session.returnCode) && tmpOut.exists() && tmpOut.length() > 0L) {
                            val stagedFinal = File(thumbCacheDir, "$cacheKey.$uniqueTag.ready.tmp.png")
                            tmpOut.inputStream().use { input ->
                                stagedFinal.outputStream().use { output ->
                                    input.copyTo(output, bufferSize = 32 * 1024)
                                }
                            }
                            if (stagedFinal.exists() && stagedFinal.length() > 0L) {
                                stagedFinal.inputStream().use { input ->
                                    cachedPng.outputStream().use { output ->
                                        input.copyTo(output, bufferSize = 32 * 1024)
                                    }
                                }
                            }
                            stagedFinal.delete()
                            if (!cachedPng.exists() || cachedPng.length() == 0L) {
                                cachedPng.delete()
                                return@withLock null
                            }
                        } else {
                            return@withLock null
                        }
                    } finally {
                        if (tmpOut.exists()) {
                            tmpOut.delete()
                        }
                    }
                    pruneMutex.withLock {
                        pruneThumbCacheIfNeeded(thumbCacheDir, maxBytes = FFMPEG_THUMB_CACHE_MAX_BYTES)
                    }
                }
            }
            if (!cachedPng.exists() || cachedPng.length() == 0L) {
                return@withContext null
            }
        }

        val bitmap = BitmapFactory.decodeFile(cachedPng.absolutePath) ?: return@withContext null
        DecodeResult(
            image = bitmap.asImage(),
            isSampled = true
        )
    }

    class Factory(private val thumbCacheDir: File) : Decoder.Factory {
        override fun create(
            result: SourceFetchResult,
            options: Options,
            imageLoader: ImageLoader
        ): Decoder? {
            val mime = result.mimeType?.lowercase(Locale.US).orEmpty()
            // Never intercept standard Android native formats; let Coil's built-in StaticImageDecoder handle them.
            if (mime in NATIVE_STANDARD_MIMES) return null

            val buffered = runCatching { result.source.source() }.getOrNull() ?: return null
            if (hasNativeImageHeader(buffered)) return null

            return FfmpegFallbackDecoder(
                source = result.source,
                options = options,
                thumbCacheDir = thumbCacheDir
            )
        }

        private fun hasNativeImageHeader(source: BufferedSource): Boolean {
            return runCatching {
                val peek = source.peek()
                if (!peek.request(12)) return false
                val header = peek.readByteArray(12)
                val b0 = header[0].toInt() and 0xFF
                val b1 = header[1].toInt() and 0xFF
                val b2 = header[2].toInt() and 0xFF
                val b3 = header[3].toInt() and 0xFF

                // JPEG: FF D8 FF
                if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) return true
                // PNG: 89 50 4E 47
                if (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47) return true
                // GIF: GIF8
                if (b0 == 'G'.code && b1 == 'I'.code && b2 == 'F'.code && b3 == '8'.code) return true
                // BMP: BM
                if (b0 == 'B'.code && b1 == 'M'.code) return true
                // ICO: 00 00 01 00
                if (b0 == 0x00 && b1 == 0x00 && b2 == 0x01 && b3 == 0x00) return true
                // WebP: RIFF....WEBP
                if (b0 == 'R'.code && b1 == 'I'.code && b2 == 'F'.code && b3 == 'F'.code &&
                    header[8].toInt() == 'W'.code && header[9].toInt() == 'E'.code &&
                    header[10].toInt() == 'B'.code && header[11].toInt() == 'P'.code
                ) return true
                // ISO BMFF (HEIC / HEIF / AVIF): ....ftyp
                if (header[4].toInt() == 'f'.code && header[5].toInt() == 't'.code &&
                    header[6].toInt() == 'y'.code && header[7].toInt() == 'p'.code
                ) return true

                false
            }.getOrDefault(false)
        }
    }

    companion object {
        private const val FFMPEG_THUMB_CACHE_MAX_BYTES = 128L * 1024L * 1024L
        private const val FFMPEG_THUMB_TARGET_LOW_BYTES = 96L * 1024L * 1024L
        private val pruneMutex = Mutex()
        private val decodeKeyLocks = Array(32) { Mutex() }

        private fun stripedKeyLock(cacheKey: String): Mutex =
            decodeKeyLocks[(cacheKey.hashCode() and 0x7FFFFFFF) % decodeKeyLocks.size]

        private val NATIVE_STANDARD_MIMES = setOf(
            "image/jpeg", "image/jpg", "image/png", "image/webp", "image/gif",
            "image/bmp", "image/x-ms-bmp", "image/x-icon", "image/vnd.microsoft.icon",
            "image/heic", "image/heif", "image/avif"
        )

        internal fun pathHashPrefix(absolutePath: String): String =
            Hashing.sha256Hex(absolutePath, 16).take(16)

        internal fun pruneThumbCacheIfNeeded(
            dir: File,
            maxBytes: Long = FFMPEG_THUMB_CACHE_MAX_BYTES,
            targetBytes: Long = FFMPEG_THUMB_TARGET_LOW_BYTES
        ) {
            val committed = dir.listFiles()
                ?.filter { it.isFile && !it.name.endsWith(".tmp.png") }
                ?: return
            var total = committed.sumOf { it.length() }
            if (total <= maxBytes) return
            val sorted = committed.sortedBy { it.lastModified() }
            val trimTarget = targetBytes.coerceAtMost(maxBytes)
            for (candidate in sorted) {
                if (total <= trimTarget) break
                val len = candidate.length()
                if (candidate.delete()) {
                    total -= len
                }
            }
        }
    }
}

/**
 * Helper backed by ImageToolboxLibs' TiffDecoder (`TiffBitmapFactory`) to inspect
 * multi-page TIFF directory counts and decode individual pages on demand in the full-screen viewer.
 */
object TiffPageHelper {

    suspend fun getPageCount(context: Context, uri: Uri): Int = withContext(Dispatchers.IO) {
        runCatching {
            openReadPfd(context, uri)?.use { pfd ->
                val opts = TiffBitmapFactory.Options().apply {
                    inJustDecodeBounds = true
                }
                TiffBitmapFactory.decodeFileDescriptor(pfd.fd, opts)
                opts.outDirectoryCount.coerceAtLeast(1)
            } ?: 1
        }.getOrDefault(1)
    }

    suspend fun decodePage(
        context: Context,
        uri: Uri,
        pageIndex: Int,
        maxDimensionPx: Int = 2048
    ): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            openReadPfd(context, uri)?.use { pfd ->
                val boundsOpts = TiffBitmapFactory.Options().apply {
                    inJustDecodeBounds = true
                    inDirectoryNumber = pageIndex.coerceAtLeast(0)
                }
                TiffBitmapFactory.decodeFileDescriptor(pfd.fd, boundsOpts)
                val maxSide = maxOf(boundsOpts.outWidth, boundsOpts.outHeight)
                var sample = 1
                while (maxSide / sample > maxDimensionPx && sample < 16) {
                    sample *= 2
                }
                val decodeOpts = TiffBitmapFactory.Options().apply {
                    inDirectoryNumber = pageIndex.coerceAtLeast(0)
                    inSampleSize = sample
                    inUseOrientationTag = true
                }
                TiffBitmapFactory.decodeFileDescriptor(pfd.fd, decodeOpts)
            }
        }.getOrNull()
    }

    private fun openReadPfd(context: Context, uri: Uri): ParcelFileDescriptor? {
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            return ParcelFileDescriptor.open(File(uri.path!!), ParcelFileDescriptor.MODE_READ_ONLY)
        }
        return context.contentResolver.openFileDescriptor(uri, "r")
    }
}
