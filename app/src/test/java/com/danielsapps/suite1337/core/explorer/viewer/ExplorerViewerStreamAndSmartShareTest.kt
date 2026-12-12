package com.danielsapps.suite1337.core.explorer.viewer

import android.net.TestUriSupport
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import coil3.memory.MemoryCache
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.share.CandidateShareApp
import com.danielsapps.suite1337.core.share.SmartShareItemDescriptor
import com.danielsapps.suite1337.core.share.SmartShareSizePreset
import com.danielsapps.suite1337.core.share.SmartShareTargetResolver
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExplorerViewerStreamAndSmartShareTest {

    @After
    fun tearDown() {
        ExplorerMediaGalleryBridge.clearAllForTest()
    }

    /** Simulated Cryptomator-style random-access handle aligned on 32 KiB GCM chunk boundaries. */
    private class ChunkedMemoryRandomAccess(
        private val data: ByteArray,
        private val chunkSize: Int = 32 * 1024,
        private val closeCounter: AtomicInteger
    ) : ExplorerRandomAccess {
        private var pos = 0L
        override val length: Long get() = data.size.toLong()
        override fun seek(position: Long) {
            pos = position.coerceIn(0L, data.size.toLong())
        }
        override fun read(buffer: ByteArray, offset: Int, byteCount: Int): Int {
            if (pos >= data.size) return -1
            // Simulate reading strictly inside a 32 KiB chunk boundary
            val chunkEnd = (((pos / chunkSize) + 1) * chunkSize).coerceAtMost(data.size.toLong())
            val available = minOf(byteCount.toLong(), chunkEnd - pos).toInt()
            System.arraycopy(data, pos.toInt(), buffer, offset, available)
            pos += available
            return available
        }
        override fun close() {
            closeCounter.incrementAndGet()
        }
    }

    private fun node(
        name: String,
        provider: ExplorerProviderType = ExplorerProviderType.LOCAL_DIRECT,
        mountId: String = "m1",
        path: String = "/dir/$name",
        kind: ExplorerNodeKind = ExplorerNodeKind.FILE,
        mime: String = ""
    ) = ExplorerNode(
        mountId = mountId,
        providerType = provider,
        path = path,
        name = name,
        kind = kind,
        sizeBytes = 1024L,
        lastModifiedMs = 1_700_000_000_000L,
        mimeType = mime,
        extension = name.substringAfterLast('.', ""),
        uriString = if (provider == ExplorerProviderType.SMB) "smb://192.168.47.182$path" else "",
        isHidden = false
    )

    @Test
    fun `ExplorerMediaGalleryBridge classifies visual media and round-trips custom stream URIs`() {
        assertTrue(ExplorerMediaGalleryBridge.isVisualMedia(node("photo.jpg")))
        assertTrue(ExplorerMediaGalleryBridge.isVisualMedia(node("raw.DNG")))
        assertTrue(ExplorerMediaGalleryBridge.isVisualMedia(node("canon.cr3")))
        assertTrue(ExplorerMediaGalleryBridge.isVisualMedia(node("anim.gif")))
        assertTrue(ExplorerMediaGalleryBridge.isVisualMedia(node("pic.webp")))
        assertTrue(ExplorerMediaGalleryBridge.isVisualMedia(node("clip.mp4")))
        assertTrue(ExplorerMediaGalleryBridge.isVisualMedia(node("movie.mkv")))
        assertFalse(ExplorerMediaGalleryBridge.isVisualMedia(node("app.apk")))
        assertFalse(ExplorerMediaGalleryBridge.isVisualMedia(node("doc.pdf")))
        assertFalse(ExplorerMediaGalleryBridge.isVisualMedia(node("arch.zip")))
        assertFalse(ExplorerMediaGalleryBridge.isVisualMedia(node("song.mp3")))
        assertFalse(ExplorerMediaGalleryBridge.isVisualMedia(node("folder", kind = ExplorerNodeKind.DIRECTORY)))

        listOf(
            ExplorerProviderType.CRYPTOMATOR to "cryptomator://",
            ExplorerProviderType.SHIZUKU to "shizuku://",
            ExplorerProviderType.ROOT to "root://",
            ExplorerProviderType.ARCHIVE to "archive://",
            ExplorerProviderType.SFTP to "sftp://"
        ).forEach { (provider, prefix) ->
            val n = node("vid.mp4", provider = provider, mountId = "mnt_01", path = "/a/vid.mp4")
            val uriStr = ExplorerMediaGalleryBridge.canonicalStreamUriFor(n)
            assertTrue("Expected prefix $prefix for $uriStr", uriStr.startsWith(prefix))
            assertTrue(ExplorerMediaGalleryBridge.isExplorerCustomStreamUri(uriStr))
            val parsed = ExplorerMediaGalleryBridge.parseCustomStreamUri(uriStr)
            assertEquals("mnt_01" to "/a/vid.mp4", parsed)
        }

        // Session cap eviction (max 4 active sessions)
        val media = node("one.jpg")
        val ids = (1..5).map { idx ->
            ExplorerMediaGalleryBridge.createSession(
                sourceTabId = "tab-$idx",
                mountId = "m1",
                folderPath = "/dir",
                folderNodes = listOf(media),
                tappedNode = media,
                hasNomediaSentinel = false
            )!!.sessionId
        }
        assertNull(ExplorerMediaGalleryBridge.getSession(ids.first()))
        assertNotNull(ExplorerMediaGalleryBridge.getSession(ids.last()))
        ExplorerMediaGalleryBridge.releaseSession(ids.last())
        assertNull(ExplorerMediaGalleryBridge.getSession(ids.last()))
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    @Test
    fun `ExplorerSeekableMediaDataSource and LoopbackRangeStreamServer stream HTTP 206 across 32KiB chunks and close cleanly`() {
        val payload = ByteArray(160 * 1024) { i -> (i * 31).toByte() }
        val closeCount = AtomicInteger(0)
        val ds = ExplorerSeekableMediaDataSource(
            openRandomAccess = { ChunkedMemoryRandomAccess(payload, closeCounter = closeCount) }
        )
        // Open directly at a non-zero offset crossing 32 KiB chunks
        val startOffset = 30_000L
        val wantLen = 10_000
        val remaining = ds.open(
            DataSpec.Builder()
                .setUri(TestUriSupport.parse("cryptomator://vault01/videos/clip.mkv"))
                .setPosition(startOffset)
                .setLength(wantLen.toLong())
                .build()
        )
        assertEquals(wantLen.toLong(), remaining)
        val buf = ByteArray(wantLen)
        var got = 0
        while (got < wantLen) {
            val n = ds.read(buf, got, wantLen - got)
            if (n <= 0) break
            got += n
        }
        assertEquals(wantLen, got)
        assertArrayEquals(payload.copyOfRange(startOffset.toInt(), startOffset.toInt() + wantLen), buf)
        ds.close()
        assertEquals(1, closeCount.get())

        val server = LoopbackRangeStreamServer()
        try {
            val reg = server.registerStream("clip.mkv", "video/x-matroska") {
                ChunkedMemoryRandomAccess(payload, chunkSize = 32 * 1024, closeCounter = closeCount)
            }

            // Bad token -> 403
            val badConn = (URL("http://127.0.0.1:${server.port}/stream/badtoken/clip.mkv").openConnection() as HttpURLConnection)
            assertEquals(403, badConn.responseCode)
            badConn.disconnect()

            // Full 200 read
            val fullConn = (URL(reg.url).openConnection() as HttpURLConnection)
            assertEquals(200, fullConn.responseCode)
            val fullBytes = fullConn.inputStream.use { it.readBytes() }
            assertArrayEquals(payload, fullBytes)
            fullConn.disconnect()

            // Partial 206 range across 32 KiB chunk boundaries
            val rangeStart = 65_536
            val rangeEnd = 131_071
            val rangeConn = (URL(reg.url).openConnection() as HttpURLConnection).apply {
                setRequestProperty("Range", "bytes=$rangeStart-$rangeEnd")
            }
            assertEquals(206, rangeConn.responseCode)
            val out = ByteArrayOutputStream()
            rangeConn.inputStream.use { it.copyTo(out) }
            assertArrayEquals(payload.copyOfRange(rangeStart, rangeEnd + 1), out.toByteArray())
            rangeConn.disconnect()

            // Revoke immediately rejects subsequent requests with 403
            server.revokeToken(reg.token)
            val revokedConn = (URL(reg.url).openConnection() as HttpURLConnection)
            assertEquals(403, revokedConn.responseCode)
            revokedConn.disconnect()
            assertEquals(0, server.activeRegistrationCount())
        } finally {
            server.close()
        }
    }

    @Test
    fun `EphemeralViewerPhotoLoader evicts off-page keys on swipe and purges all on close`() {
        val evicted = ArrayList<String>()
        val loader = EphemeralViewerPhotoLoader(memoryCacheEvictor = { key -> evicted.add(key.key) })
        loader.trackMemoryCacheKey(0, MemoryCache.Key("exp_p0"))
        loader.trackMemoryCacheKey(1, MemoryCache.Key("exp_p1"))
        loader.trackMemoryCacheKey(2, MemoryCache.Key("exp_p2"))
        assertEquals(3, loader.trackedKeyCount())

        loader.evictOffPage(activePageIndex = 1)
        assertEquals(1, loader.trackedKeyCount())
        assertTrue(evicted.containsAll(listOf("exp_p0", "exp_p2")))
        assertFalse(evicted.contains("exp_p1"))

        loader.purgeAll()
        assertEquals(0, loader.trackedKeyCount())
        assertTrue(evicted.contains("exp_p1"))
        assertEquals(3, loader.evictedKeysTotal())
    }

    @Test
    fun `SmartShareTargetResolver enforces media-only resize, Full Size default, transcode skip, and APK Google Drive union`() {
        val jpg = SmartShareItemDescriptor("file:///a/p.jpg", "p.jpg", "image/jpeg", 4L * 1024 * 1024)
        val raw = SmartShareItemDescriptor("file:///a/r.dng", "r.dng", null, 20L * 1024 * 1024)
        val mp4 = SmartShareItemDescriptor("file:///a/v.mp4", "v.mp4", "video/mp4", 18L * 1024 * 1024)
        val apk = SmartShareItemDescriptor("file:///a/app.apk", "app.apk", "application/vnd.android.package-archive", 12L * 1024 * 1024)
        val xapk = SmartShareItemDescriptor("file:///a/bundle.xapk", "bundle.xapk", "application/octet-stream", 12L * 1024 * 1024)
        val zip = SmartShareItemDescriptor("file:///a/archive.zip", "archive.zip", "application/zip", 5L * 1024 * 1024)
        val pdf = SmartShareItemDescriptor("file:///a/doc.pdf", "doc.pdf", "application/pdf", 2L * 1024 * 1024)
        val db = SmartShareItemDescriptor("file:///a/data.sqlite", "data.sqlite", "application/x-sqlite3", 1L * 1024 * 1024)

        assertTrue(SmartShareTargetResolver.areAllItemsResizableMedia(listOf(jpg, raw, mp4)))
        assertFalse(SmartShareTargetResolver.areAllItemsResizableMedia(listOf(apk)))
        assertFalse(SmartShareTargetResolver.areAllItemsResizableMedia(listOf(xapk)))
        assertFalse(SmartShareTargetResolver.areAllItemsResizableMedia(listOf(zip)))
        assertFalse(SmartShareTargetResolver.areAllItemsResizableMedia(listOf(pdf)))
        assertFalse(SmartShareTargetResolver.areAllItemsResizableMedia(listOf(db)))
        assertFalse(SmartShareTargetResolver.areAllItemsResizableMedia(listOf(jpg, apk)))

        assertEquals(SmartShareSizePreset.FULL_SIZE_ORIGINAL, SmartShareSizePreset.defaultPreset)
        assertFalse(SmartShareTargetResolver.shouldTranscodeMedia(false, SmartShareSizePreset.DISCORD_10MB, null, 20L * 1024 * 1024))
        assertFalse(SmartShareTargetResolver.shouldTranscodeMedia(true, SmartShareSizePreset.FULL_SIZE_ORIGINAL, null, 20L * 1024 * 1024))
        assertFalse(SmartShareTargetResolver.shouldTranscodeMedia(true, SmartShareSizePreset.DISCORD_10MB, null, 8L * 1024 * 1024))
        assertTrue(SmartShareTargetResolver.shouldTranscodeMedia(true, SmartShareSizePreset.DISCORD_10MB, null, 18L * 1024 * 1024))

        val queriedMimes = ArrayList<String>()
        val drive = CandidateShareApp("com.google.android.apps.docs", "com.google.android.apps.docs.drive.upload.UploadActivity", "Save to Drive")
        val self = CandidateShareApp("com.danielsapps.suite1337", "com.danielsapps.suite1337.MainActivity", "1337 Suite")
        val installerG = CandidateShareApp("com.google.android.packageinstaller", "com.android.packageinstaller.InstallStart", "Package installer")
        val installerA = CandidateShareApp("com.android.packageinstaller", "com.android.packageinstaller.PackageInstallerActivity", "Package installer")
        val gmail = CandidateShareApp("com.google.android.gm", "com.google.android.gm.ComposeActivityGmail", "Gmail")

        val targets = SmartShareTargetResolver.resolveQualifyingShareTargets(
            items = listOf(apk),
            isMultiple = false,
            selfPackageName = "com.danielsapps.suite1337",
            queryActivities = { action, mime ->
                assertEquals(SmartShareTargetResolver.ACTION_SEND, action)
                queriedMimes.add(mime)
                when (mime) {
                    SmartShareTargetResolver.APK_MIME_TYPE -> listOf(self, installerG, installerA)
                    SmartShareTargetResolver.OCTET_STREAM_MIME_TYPE -> listOf(drive, self)
                    SmartShareTargetResolver.ANY_MIME_TYPE -> listOf(drive, gmail, installerG)
                    else -> emptyList()
                }
            }
        )
        assertEquals(
            listOf(
                SmartShareTargetResolver.APK_MIME_TYPE,
                SmartShareTargetResolver.OCTET_STREAM_MIME_TYPE,
                SmartShareTargetResolver.ANY_MIME_TYPE
            ),
            queriedMimes
        )
        assertEquals(listOf("com.google.android.gm", "com.google.android.apps.docs"), targets.map { it.packageName })
    }
}
