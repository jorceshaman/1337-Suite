package com.danielsapps.suite1337.core.gallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NomediaCrawlerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun media(dir: File, name: String = "photo.jpg"): File {
        dir.mkdirs()
        return File(dir, name).apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
    }

    private fun nomedia(dir: File) {
        dir.mkdirs()
        File(dir, ".nomedia").writeBytes(ByteArray(0))
    }

    private fun crawl(vararg roots: File): Map<String, CrawledDirectory> {
        val out = LinkedHashMap<String, CrawledDirectory>()
        NomediaCrawler.crawl(roots.toList()) { out[it.relativePath] = it }
        return out
    }

    @Test
    fun `nomedia marker propagates recursively to every nested subfolder`() {
        val root = tmp.newFolder("storage")
        nomedia(File(root, "Private"))
        media(File(root, "Private/Level1/Level2/Level3"), "deep.jpg")
        media(File(root, "Private/Level1"), "mid.png")
        media(File(root, "Pictures/Public"), "open.jpg")

        val dirs = crawl(root)

        val private = dirs.getValue("Private/")
        assertTrue(private.hasDirectNomedia)
        assertFalse(private.ancestorHasNomedia)
        assertTrue(private.isNomediaHidden)

        listOf("Private/Level1/", "Private/Level1/Level2/", "Private/Level1/Level2/Level3/").forEach { rel ->
            val child = dirs.getValue(rel)
            assertFalse("$rel has no marker of its own", child.hasDirectNomedia)
            assertTrue("$rel inherits ancestorHasNomedia", child.ancestorHasNomedia)
            assertTrue("$rel is hidden", child.isNomediaHidden)
        }
        assertEquals(1, dirs.getValue("Private/Level1/Level2/Level3/").supportedFiles.size)

        val open = dirs.getValue("Pictures/Public/")
        assertFalse(open.ancestorHasNomedia)
        assertFalse(open.isNomediaHidden)
    }

    @Test
    fun `dot directories hide all of their descendants`() {
        val root = tmp.newFolder("storage")
        media(File(root, ".vault/albums/2024"), "secret.jpg")

        val dirs = crawl(root)

        assertTrue(dirs.getValue(".vault/").isDotDirectory)
        assertTrue(dirs.getValue(".vault/").isNomediaHidden)
        val nested = dirs.getValue(".vault/albums/2024/")
        assertFalse(nested.isDotDirectory)
        assertTrue(nested.ancestorHasNomedia)
        assertTrue(nested.isNomediaHidden)
    }

    @Test
    fun `sibling branches never inherit nomedia from each other`() {
        val root = tmp.newFolder("storage")
        nomedia(File(root, "A"))
        media(File(root, "A/inner"))
        media(File(root, "B/inner"))

        val dirs = crawl(root)
        assertTrue(dirs.getValue("A/inner/").isNomediaHidden)
        assertFalse(dirs.getValue("B/inner/").isNomediaHidden)
    }

    @Test
    fun `android data obb thumbnails and trash directories are never crawled`() {
        val root = tmp.newFolder("storage")
        media(File(root, "Android/data/com.example/files"), "x.jpg")
        media(File(root, "Android/obb/com.example"), "y.jpg")
        media(File(root, "DCIM/.thumbnails"), "t.jpg")
        media(File(root, ".Trash-1000"), "z.jpg")
        media(File(root, ".trashed/old"), "w.jpg")
        media(File(root, "Pictures"), "keep.jpg")

        val seen = crawl(root).keys
        assertNotNull(seen.firstOrNull { it == "Pictures/" })
        assertTrue(seen.none { it.startsWith("Android/data") })
        assertTrue(seen.none { it.startsWith("Android/obb") })
        assertTrue(seen.none { it.contains(".thumbnails") })
        assertTrue(seen.none { it.startsWith(".Trash") || it.startsWith(".trashed") })
    }

    @Test
    fun `isSkippedDirectory recognises system and trash segments`() {
        assertTrue(NomediaCrawler.isSkippedDirectory("Android/data"))
        assertTrue(NomediaCrawler.isSkippedDirectory("Android/data/com.x/cache"))
        assertTrue(NomediaCrawler.isSkippedDirectory("Android/obb"))
        assertTrue(NomediaCrawler.isSkippedDirectory("DCIM/.thumbnails"))
        assertTrue(NomediaCrawler.isSkippedDirectory(".Trash-1000/files"))
        assertFalse(NomediaCrawler.isSkippedDirectory("Pictures/Android"))
        assertFalse(NomediaCrawler.isSkippedDirectory("Movies"))
        assertFalse(NomediaCrawler.isSkippedDirectory(""))
    }

    @Test
    fun `empty and unsupported files are ignored`() {
        val root = tmp.newFolder("storage")
        File(root, "Docs").mkdirs()
        File(root, "Docs/empty.jpg").writeBytes(ByteArray(0))
        File(root, "Docs/notes.txt").writeBytes(byteArrayOf(1))
        File(root, "Docs/.hidden.jpg").writeBytes(byteArrayOf(1))
        media(File(root, "Docs"), "ok.jpg")

        val files = crawl(root).getValue("Docs/").supportedFiles.map { it.name }
        assertEquals(listOf("ok.jpg"), files)
    }

    @Test
    fun `every mounted volume root is crawled once`() {
        val primary = tmp.newFolder("primary")
        val sdCard = tmp.newFolder("sdcard")
        nomedia(File(sdCard, "Backups"))
        media(File(sdCard, "Backups/2020"), "old.jpg")
        media(File(primary, "DCIM"), "cam.jpg")

        val collected = ArrayList<CrawledDirectory>()
        // The primary root is passed twice (as Environment + StorageManager would) and must be de-duplicated.
        NomediaCrawler.crawl(listOf(primary, sdCard, primary)) { collected += it }

        assertEquals(1, collected.count { it.relativePath == "DCIM/" })
        val sdNested = collected.first { it.relativePath == "Backups/2020/" }
        assertTrue(sdNested.ancestorHasNomedia)
        assertEquals(sdCard, sdNested.volumeRoot)
    }

    @Test
    fun `inheritedHidden truth table`() {
        assertFalse(NomediaCrawler.inheritedHidden(false, false, false))
        assertTrue(NomediaCrawler.inheritedHidden(true, false, false))
        assertTrue(NomediaCrawler.inheritedHidden(false, true, false))
        assertTrue(NomediaCrawler.inheritedHidden(false, false, true))
    }

    @Test
    fun `SAF hidden bucket ids round trip and stay non numeric`() {
        val bucket = SafBucketId.encode(
            "content://com.android.externalstorage.documents/tree/primary%3APrivate",
            "primary:Private/My Folder #1"
        )
        assertTrue(bucket.startsWith(MediaStoreRepository.HIDDEN_BUCKET_PREFIX))
        assertEquals(null, bucket.toLongOrNull())
        val (tree, doc) = SafBucketId.decode(bucket)!!
        assertEquals("content://com.android.externalstorage.documents/tree/primary%3APrivate", tree)
        assertEquals("primary:Private/My Folder #1", doc)
        assertEquals(null, SafBucketId.decode("hidden:/storage/emulated/0/.vault"))
    }

    @Test
    fun `all files access prompt only on API 30 plus when hidden folders enabled and ungranted`() {
        assertTrue(AllFilesAccess.shouldPrompt(hiddenFoldersEnabled = true, sdkInt = 30, isGranted = false))
        assertTrue(AllFilesAccess.shouldPrompt(hiddenFoldersEnabled = true, sdkInt = 36, isGranted = false))
        assertFalse(AllFilesAccess.shouldPrompt(hiddenFoldersEnabled = true, sdkInt = 29, isGranted = false))
        assertFalse(AllFilesAccess.shouldPrompt(hiddenFoldersEnabled = true, sdkInt = 34, isGranted = true))
        assertFalse(AllFilesAccess.shouldPrompt(hiddenFoldersEnabled = false, sdkInt = 34, isGranted = false))
    }
}
