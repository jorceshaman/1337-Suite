package com.danielsapps.suite1337.core.documents.pdf

import com.danielsapps.suite1337.core.explorer.archive.ArchiveCompressionLevel
import com.danielsapps.suite1337.core.explorer.archive.ArchiveCreateRequest
import com.danielsapps.suite1337.core.explorer.archive.ArchiveEntryInfo
import com.danielsapps.suite1337.core.explorer.archive.ArchiveFormat
import com.danielsapps.suite1337.core.explorer.archive.ArchiveManager
import com.danielsapps.suite1337.core.explorer.archive.ArchivePasswordRequiredException
import com.danielsapps.suite1337.core.explorer.archive.ArchiveSessionPasswordStore
import com.danielsapps.suite1337.core.explorer.archive.ArchiveSourceRef
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.ui.explorer.viewers.comic.CloseableComicSource
import com.danielsapps.suite1337.ui.explorer.viewers.comic.ComicInfoMetadata
import com.danielsapps.suite1337.ui.explorer.viewers.comic.ComicPageWindowCore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class PdfAndComicSessionLifecycleTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakePdfBitmap(val label: String) {
        val disposed = AtomicBoolean(false)
    }

    private class FakePdfDocument(
        override val pageCount: Int,
        private val onOpen: () -> Unit,
        private val onClosePage: () -> Unit
    ) : CloseablePdfDocument<FakePdfDocument.FakePage> {
        val closed = AtomicBoolean(false)

        inner class FakePage(val index: Int) : CloseablePdfPage {
            override val width: Int = 600
            override val height: Int = 800
            private var isClosed = false
            override fun close() {
                if (!isClosed) {
                    isClosed = true
                    onClosePage()
                }
            }
        }

        override fun openPage(index: Int): FakePage {
            onOpen()
            return FakePage(index)
        }

        override fun close() {
            closed.set(true)
        }
    }

    @Test
    fun `PdfSessionCore enforces single open page, closes on error, LRU-evicts at 5, and guards trim`() = runBlocking {
        val openNow = AtomicInteger(0)
        val maxOpen = AtomicInteger(0)
        val closedPages = AtomicInteger(0)
        val cleanupCalled = AtomicBoolean(false)
        val allBitmaps = mutableListOf<FakePdfBitmap>()

        val core = PdfSessionCore<FakePdfDocument.FakePage, FakePdfBitmap>(
            maxCachedPages = 5,
            isValid = { !it.disposed.get() },
            disposeBitmap = { it.disposed.set(true) },
            ioDispatcher = Dispatchers.Default
        )
        try {
            val doc = FakePdfDocument(
                pageCount = 10,
                onOpen = {
                    val cur = openNow.incrementAndGet()
                    maxOpen.updateAndGet { maxOf(it, cur) }
                },
                onClosePage = {
                    openNow.decrementAndGet()
                    closedPages.incrementAndGet()
                }
            )
            core.openDocument { doc to { cleanupCalled.set(true) } }

            // Concurrent renders must serialize strictly to 1 open page at a time
            (0 until 7).map { idx ->
                async(Dispatchers.Default) {
                    core.renderCached(idx, "p_$idx") { page ->
                        Thread.sleep(10)
                        FakePdfBitmap("bmp_${page.index}").also { synchronized(allBitmaps) { allBitmaps += it } }
                    }
                }
            }.awaitAll()

            assertEquals("Only 1 PDF page may be open concurrently", 1, maxOpen.get())
            assertEquals(0, openNow.get())
            assertEquals(5, core.cachedKeysSnapshot().size)
            assertEquals(2, allBitmaps.count { it.disposed.get() })

            // Error inside renderBlock still closes the opened page
            var threw = false
            try {
                core.renderCached(8, "err_page") { throw IllegalStateException("boom") }
            } catch (_: IllegalStateException) {
                threw = true
            }
            assertTrue(threw)
            assertEquals(0, openNow.get())

            // TRIM_MEMORY_UI_HIDDEN (20) retains strictly retainBitmap
            val keepKey = core.cachedKeysSnapshot().first()
            val keepBmp = core.renderCached(keepKey.removePrefix("p_").toInt(), keepKey) {
                error("Expected cache hit")
            }
            core.onTrimMemory(PdfSessionCore.TRIM_MEMORY_UI_HIDDEN_LEVEL, retainBitmap = keepBmp)
            assertEquals(setOf(keepKey), core.cachedKeysSnapshot())
            assertFalse(keepBmp.disposed.get())

            core.close()
            assertTrue(doc.closed.get())
            assertTrue(cleanupCalled.get())
            assertTrue(keepBmp.disposed.get())
        } finally {
            core.close()
        }
    }

    @Test
    fun `PdfSessionCore deferred close disposes late bitmap and never clobbers reopened session`() = runBlocking {
        val renderStarted = CompletableDeferred<Unit>()
        val allowRenderFinish = CompletableDeferred<Unit>()
        val firstCleanup = AtomicBoolean(false)
        val firstDoc = FakePdfDocument(3, {}, {})
        val secondDoc = FakePdfDocument(5, {}, {})
        var lateBitmap: FakePdfBitmap? = null

        val core = PdfSessionCore<FakePdfDocument.FakePage, FakePdfBitmap>(
            isValid = { !it.disposed.get() },
            disposeBitmap = { it.disposed.set(true) },
            ioDispatcher = Dispatchers.Default
        )
        core.openDocument { firstDoc to { firstCleanup.set(true) } }

        val renderJob = async(Dispatchers.Default) {
            try {
                core.renderCached(0, "p_0") {
                    renderStarted.complete(Unit)
                    runBlocking { allowRenderFinish.await() }
                    FakePdfBitmap("late").also { lateBitmap = it }
                }
                false
            } catch (_: IOException) {
                true
            }
        }
        renderStarted.await()

        // Call close() while render holds mutex, then immediately reopen with a new session
        core.close()
        assertFalse(core.isOpen)
        val reopenJob = async(Dispatchers.Default) {
            core.openDocument { secondDoc to {} }
        }
        allowRenderFinish.complete(Unit)

        assertTrue("Late render must fail fast after close()", renderJob.await())
        reopenJob.await()
        assertNotNull(lateBitmap)
        assertTrue("Late bitmap must be disposed, not cached", lateBitmap!!.disposed.get())
        assertTrue(firstDoc.closed.get())
        assertTrue(firstCleanup.get())

        // Deferred close from epoch 1 must NOT close epoch 2
        delay(50)
        assertTrue("Reopened PDF session must remain open", core.isOpen)
        assertFalse(secondDoc.closed.get())
        assertEquals(5, core.pageCount)
        core.close()
    }

    private class FakeComicPage(val id: String) {
        val disposed = AtomicBoolean(false)
    }

    @Test
    fun `ComicPageWindowCore keeps encrypted CBZ password across listEntries and page reads then wipes on close`() = runBlocking {
        val srcDir = tempFolder.newFolder("comic_src_${System.nanoTime()}")
        val outDir = tempFolder.newFolder("comic_out_${System.nanoTime()}")
        val stageDir = tempFolder.newFolder("comic_stage_${System.nanoTime()}")
        val srcFs = LocalDirectFileSystem("comic_src", "Src", srcDir)
        val outFs = LocalDirectFileSystem("comic_out", "Out", outDir)
        val registry = MountRegistry.forTesting(
            listOf(
                ExplorerMount("comic_src", "Src", "Test", ExplorerProviderType.LOCAL_DIRECT, srcFs.rootPath, "") to srcFs,
                ExplorerMount("comic_out", "Out", "Test", ExplorerProviderType.LOCAL_DIRECT, outFs.rootPath, "") to outFs
            )
        )
        val manager = ArchiveManager(context = null, mountRegistry = registry, explicitStagingRoot = stageDir)

        val pagesDir = File(srcDir, "issue1").apply { mkdirs() }
        for (i in 1..8) {
            File(pagesDir, "page${i}.png").writeBytes("PAGE_$i".toByteArray(StandardCharsets.UTF_8))
        }
        File(pagesDir, "ComicInfo.xml").writeText("<ComicInfo><Series>1337 Test</Series></ComicInfo>")

        val seedKey = ArchiveSessionPasswordStore.ephemeralJobKey()
        manager.passwordStore.putPassword(seedKey, "ComicSecret!9".toCharArray())
        val created = manager.createArchive(
            ArchiveCreateRequest(
                sources = listOf(ArchiveSourceRef("comic_src", pagesDir.absolutePath, "issue1", true)),
                targetMountId = "comic_out",
                targetParentPath = outDir.absolutePath,
                archiveFileName = "issue1.cbz",
                format = ArchiveFormat.ZIP,
                compressionLevel = ArchiveCompressionLevel.STORE,
                passwordSessionKey = seedKey
            )
        )
        assertFalse(manager.passwordStore.hasPassword(seedKey))

        val decodedPages = mutableMapOf<String, FakeComicPage>()
        val core = ComicPageWindowCore<FakeComicPage>(
            passwordStore = manager.passwordStore,
            isValid = { !it.disposed.get() },
            disposePage = { it.disposed.set(true) },
            decodeBytes = { bytes, _, _ ->
                FakeComicPage(String(bytes, StandardCharsets.UTF_8)).also { decodedPages[it.id] = it }
            },
            parseComicInfo = { xml ->
                val series = xml.substringAfter("<Series>", "").substringBefore("</Series>", "")
                ComicInfoMetadata(series = series)
            },
            ioDispatcher = Dispatchers.Default
        )

        fun makeSource(): CloseableComicSource = object : CloseableComicSource {
            override suspend fun listEntries(passwordSessionKey: String?): List<ArchiveEntryInfo> =
                manager.listEntries("comic_out", created.primaryOutputPath, "issue1.cbz", passwordSessionKey)

            override suspend fun readEntryBytes(entryPath: String, passwordSessionKey: String?): ByteArray =
                manager.openEntryInputStream(
                    "comic_out",
                    created.primaryOutputPath,
                    "issue1.cbz",
                    entryPath,
                    passwordSessionKey
                ).use { it.readBytes() }

            override fun close() = Unit
        }

        // Wrong password must fail open AND remove its temporary password key from the store
        var wrongPwdCaught = false
        try {
            core.open("WrongPwd".toCharArray()) { makeSource() }
        } catch (_: ArchivePasswordRequiredException) {
            wrongPwdCaught = true
        }
        assertTrue(wrongPwdCaught)
        assertNull(core.activePasswordKey)

        // Real password must survive listEntries -> ComicInfo.xml -> getPage(0) -> updateLookaheadWindow(4)
        core.open("ComicSecret!9".toCharArray()) { makeSource() }
        val sessionPwdKey = core.activePasswordKey
        assertNotNull(sessionPwdKey)
        assertTrue(sessionPwdKey!!.startsWith("comic_session_"))
        assertTrue(manager.passwordStore.hasPassword(sessionPwdKey))
        assertEquals(8, core.pageCount)
        assertEquals("1337 Test", core.metadata.series)

        val p0 = core.getPage(0, trimWhitespace = false)
        assertEquals("PAGE_1", p0?.id)

        // Window around index 4 keeps strictly indices 3..7 and disposes index 0
        core.updateLookaheadWindow(currentIndex = 4, trimWhitespace = false)
        assertEquals(setOf("3_false", "4_false", "5_false", "6_false", "7_false"), core.cachedKeysSnapshot())
        assertTrue(p0!!.disposed.get())

        // TRIM_MEMORY_UI_HIDDEN (20) retains only requested page index 4
        core.onTrimMemory(ComicPageWindowCore.TRIM_MEMORY_UI_HIDDEN_LEVEL, retainPageIndices = setOf(4))
        assertEquals(setOf("4_false"), core.cachedKeysSnapshot())
        assertFalse(decodedPages["PAGE_5"]!!.disposed.get())
        assertTrue(decodedPages["PAGE_4"]!!.disposed.get())

        // Closing wipes session password and clears resident pages
        core.close()
        assertFalse(manager.passwordStore.hasPassword(sessionPwdKey))
        assertTrue(decodedPages["PAGE_5"]!!.disposed.get())
        assertTrue(core.cachedKeysSnapshot().isEmpty())
    }

    @Test
    fun `ComicPageWindowCore deferred close does not clobber reopened session`() = runBlocking {
        val readStarted = CompletableDeferred<Unit>()
        val allowReadFinish = CompletableDeferred<Unit>()
        val store = ArchiveSessionPasswordStore()
        val firstClosed = AtomicBoolean(false)
        val secondClosed = AtomicBoolean(false)

        val core = ComicPageWindowCore<FakeComicPage>(
            passwordStore = store,
            isValid = { !it.disposed.get() },
            disposePage = { it.disposed.set(true) },
            decodeBytes = { bytes, _, _ -> FakeComicPage(String(bytes, StandardCharsets.UTF_8)) },
            ioDispatcher = Dispatchers.Default
        )
        core.open(null) {
            object : CloseableComicSource {
                override suspend fun listEntries(passwordSessionKey: String?) = listOf(
                    ArchiveEntryInfo("page1.jpg", "page1.jpg", false, 4, 4, 0L, false)
                )
                override suspend fun readEntryBytes(entryPath: String, passwordSessionKey: String?): ByteArray {
                    readStarted.complete(Unit)
                    allowReadFinish.await()
                    return "OLD!".toByteArray(StandardCharsets.UTF_8)
                }
                override fun close() { firstClosed.set(true) }
            }
        }

        val pendingRead = async(Dispatchers.Default) { core.getPage(0, false) }
        readStarted.await()

        core.close()
        val reopen = async(Dispatchers.Default) {
            core.open(null) {
                object : CloseableComicSource {
                    override suspend fun listEntries(passwordSessionKey: String?) = listOf(
                        ArchiveEntryInfo("page1.jpg", "page1.jpg", false, 4, 4, 0L, false),
                        ArchiveEntryInfo("page2.jpg", "page2.jpg", false, 4, 4, 0L, false)
                    )
                    override suspend fun readEntryBytes(entryPath: String, passwordSessionKey: String?) =
                        "NEW!".toByteArray(StandardCharsets.UTF_8)
                    override fun close() { secondClosed.set(true) }
                }
            }
        }
        allowReadFinish.complete(Unit)

        assertNull(withTimeout(2_000L) { pendingRead.await() })
        reopen.await()
        delay(40)
        assertTrue(firstClosed.get())
        assertFalse(secondClosed.get())
        assertEquals(2, core.pageCount)
        assertEquals("NEW!", core.getPage(0, false)?.id)
        core.close()
        assertTrue(secondClosed.get())
    }
}
