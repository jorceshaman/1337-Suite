package com.danielsapps.suite1337.core.explorer.viewer

import android.net.TestUriSupport
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.media.MediaFamily
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExplorerMediaSessionTapAndRamDecodeTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @After
    fun tearDown() {
        ExplorerMediaGalleryBridge.clearAllForTest()
    }

    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply {
            isAccessible = true
        }
        val unsafe = unsafeField.get(null)
        val allocate = unsafe.javaClass.getMethod("allocateInstance", Class::class.java)
        @Suppress("UNCHECKED_CAST")
        return allocate.invoke(unsafe, clazz) as T
    }

    @Test
    fun `extension-first classification and special-char SMB URIs round-trip without dropping rows`() = runBlocking {
        ExplorerMediaGalleryBridge.uriParserOverrideForTest = TestUriSupport::parse

        assertEquals(MediaFamily.IMAGE, ExplorerMediaGalleryBridge.classifyVisualMedia("shot 1.JPG", extension = "", mimeType = null))
        assertEquals(MediaFamily.IMAGE, ExplorerMediaGalleryBridge.classifyVisualMedia("raw.CR3", extension = "", mimeType = null))
        assertEquals(MediaFamily.IMAGE, ExplorerMediaGalleryBridge.classifyVisualMedia("anim.GIF", extension = "", mimeType = null))
        assertEquals(MediaFamily.VIDEO, ExplorerMediaGalleryBridge.classifyVisualMedia("clip [1].MKV", extension = "", mimeType = null))
        assertNull(ExplorerMediaGalleryBridge.classifyVisualMedia("notes.pdf", extension = "", mimeType = null))
        assertNull(ExplorerMediaGalleryBridge.classifyVisualMedia("app.apk", extension = "", mimeType = null))
        assertNull(ExplorerMediaGalleryBridge.classifyVisualMedia("Photos.jpg", extension = "jpg", mimeType = "image/jpeg", isDirectory = true))

        val folder = "/Private/1337 Suite"
        val nodes = listOf(
            ExplorerNode("smb_primary", ExplorerProviderType.SMB, "$folder/dir.jpg", "dir.jpg", ExplorerNodeKind.DIRECTORY, 0L, 0L, "", "", "", false),
            ExplorerNode("smb_primary", ExplorerProviderType.SMB, "$folder/readme.pdf", "readme.pdf", ExplorerNodeKind.FILE, 100L, 0L, "", "", "", false),
            ExplorerNode("smb_primary", ExplorerProviderType.SMB, "$folder/shot 1.jpg", "shot 1.jpg", ExplorerNodeKind.FILE, 5_000L, 1_700_000_000_000L, "", "", "smb://KESTREL04/Private/1337 Suite/shot 1.jpg", false),
            ExplorerNode("smb_primary", ExplorerProviderType.SMB, "$folder/pic #2 [100%].png", "pic #2 [100%].png", ExplorerNodeKind.FILE, 6_000L, 1_700_000_001_000L, "", "", "", false),
            ExplorerNode("smb_primary", ExplorerProviderType.SMB, "$folder/clip #3.mp4", "clip #3.mp4", ExplorerNodeKind.FILE, 50_000L, 1_700_000_002_000L, "", "", "", false)
        )

        // Tapping the second visual item ("pic #2 [100%].png") yields initialIndex == 1
        val tapped = nodes[3]
        val session = ExplorerMediaGalleryBridge.createSession(
            sourceTabId = "tab-1",
            mountId = "smb_primary",
            folderPath = folder,
            folderNodes = nodes,
            tappedNode = tapped,
            hasNomediaSentinel = false
        )
        assertNotNull(session)
        assertEquals(3, session!!.nodes.size)
        assertEquals(1, session.initialIndex)
        assertEquals(3, session.lazyMediaItems.size)

        // Every special-character path round-trips byte-for-byte via canonicalStreamUriFor -> parseCustomStreamUri
        session.nodes.forEach { n ->
            val streamUri = ExplorerMediaGalleryBridge.canonicalStreamUriFor(n)
            assertTrue("Expected encoded spaces/specials in $streamUri", !streamUri.contains(' ') && !streamUri.contains('#'))
            val parsed = ExplorerMediaGalleryBridge.parseCustomStreamUri(streamUri)
            assertEquals("smb_primary" to n.path, parsed)
        }

        // MediaStoreRepository.observeMediaInFolder(sessionId) bypasses MediaStore entirely (even with null context/prefs)
        val bareRepo = allocateWithoutConstructor(MediaStoreRepository::class.java)
        val observed = bareRepo.observeMediaInFolder(session.sessionId).first()
        assertEquals("Bridge session must never return empty folder", 3, observed.size)
        assertTrue(observed.any { it.displayName == "shot 1.jpg" })
        assertTrue(observed.any { it.displayName == "pic #2 [100%].png" })
        assertTrue(observed.any { it.displayName == "clip #3.mp4" && it.isVideo })

        // Verify 4-session LRU retains recently accessed session
        val s2 = ExplorerMediaGalleryBridge.createSession("t2", "m", folder, nodes, nodes[2], false)!!
        val s3 = ExplorerMediaGalleryBridge.createSession("t3", "m", folder, nodes, nodes[2], false)!!
        val s4 = ExplorerMediaGalleryBridge.createSession("t4", "m", folder, nodes, nodes[2], false)!!
        // Touch original session so s2 becomes LRU
        assertNotNull(ExplorerMediaGalleryBridge.getSession(session.sessionId))
        val s5 = ExplorerMediaGalleryBridge.createSession("t5", "m", folder, nodes, nodes[2], false)!!
        assertNotNull("Most-recently-used session must survive eviction", ExplorerMediaGalleryBridge.getSession(session.sessionId))
        assertNull("Oldest untouched session must be evicted past 4", ExplorerMediaGalleryBridge.getSession(s2.sessionId))
        assertNotNull(ExplorerMediaGalleryBridge.getSession(s3.sessionId))
        assertNotNull(ExplorerMediaGalleryBridge.getSession(s4.sessionId))
        assertNotNull(ExplorerMediaGalleryBridge.getSession(s5.sessionId))
    }

    @Test
    fun `EphemeralViewerPhotoLoader loads RAM-only bytes with zero disk cache files and purges on swipe and close`() = runBlocking {
        val cacheDir = tempFolder.newFolder("empty_cache")
        val gifPayload = "GIF89a\u0001\u0000\u0001\u0000\u0000\u0000\u0000;".toByteArray()
        val closeCount = AtomicInteger(0)
        val loader = EphemeralViewerPhotoLoader()

        val payload = loader.loadFromRandomAccessRamOnly(pageIndex = 2, fileName = "anim.gif") {
            object : ExplorerRandomAccess {
                private var pos = 0L
                override val length: Long = gifPayload.size.toLong()
                override fun seek(position: Long) { pos = position.coerceIn(0L, length) }
                override fun read(buffer: ByteArray, offset: Int, byteCount: Int): Int {
                    if (pos >= length) return -1
                    val n = minOf(byteCount, (length - pos).toInt())
                    System.arraycopy(gifPayload, pos.toInt(), buffer, offset, n)
                    pos += n
                    return n
                }
                override fun close() { closeCount.incrementAndGet() }
            }
        }

        assertNotNull(payload)
        assertNull(payload!!.bitmap)
        assertArrayEquals(gifPayload, payload.animatedOrRawBytes)
        assertEquals(1, closeCount.get())
        assertEquals(1, loader.trackedByteBufferCount())
        assertEquals(0, cacheDir.listFiles()?.size ?: 0)

        // Page swipe keeps active page 2; switching to page 3 clears page 2
        loader.evictOffPage(activePageIndex = 2)
        assertEquals(1, loader.trackedByteBufferCount())
        loader.evictOffPage(activePageIndex = 3)
        assertEquals(0, loader.trackedByteBufferCount())

        // Viewer close purges everything
        loader.trackByteBufferLease(3, gifPayload)
        loader.purgeAll()
        assertEquals(0, loader.trackedByteBufferCount())
    }
}
