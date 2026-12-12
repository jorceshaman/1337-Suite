package com.danielsapps.suite1337.core.explorer.thumbs

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecursiveFolderThumbnailGeneratorTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class Fixture(
        val root: File,
        val thumbsRoot: File,
        val store: MirroredThumbDbStore,
        val backend: DiskTreeBackend,
        val seeder: RecursiveFolderSeeder
    )

    /**
     * 4-level tree:
     * ```
     * Root/ a.jpg b.mp4 seeded.jpg @eaDir/seeded.jpg/SYNOPHOTO_THUMB_XL.jpg
     *   2024/ p1.jpg p2.jpg win_seeded.jpg Thumbs.db
     *   2025/ c.jpg  Trips/ t1.jpg  Day1/ d1.jpg
     *   .nomedia_secret/ s.jpg      (dot folder)
     *   Private/ .nomedia hidden.jpg
     *   .1337trash/ x.jpg   $RECYCLE.BIN/ y.jpg   lost+found/ z.jpg
     *   loop/                       (symlink loop back to Root)
     *   ThumbsStore/                (<thumbnailsRootFolderPath>, inside the tree)
     * ```
     */
    private fun fixture(): Fixture {
        val root = tmp.newFolder("Root")
        val thumbsRoot = File(root, "ThumbsStore").also { it.mkdirs() }
        root.writeTestMedia("a.jpg")
        root.writeTestMedia("b.mp4")
        root.writeTestMedia("seeded.jpg")
        root.writeTestMedia("@eaDir/seeded.jpg/SYNOPHOTO_THUMB_XL.jpg", syntheticWebp(tag = 99))
        root.writeTestMedia("2024/p1.jpg")
        root.writeTestMedia("2024/p2.jpg")
        root.writeTestMedia("2024/win_seeded.jpg")
        val thumbsDbBytes = Ole2CompoundFileReader.buildSyntheticThumbsDbForTest(
            entries = linkedMapOf("win_seeded.jpg" to syntheticJpeg(tag = 88)),
            fileTimeMs = TEST_MTIME
        )
        root.writeTestMedia("2024/Thumbs.db", thumbsDbBytes)
        root.writeTestMedia("2025/c.jpg")
        root.writeTestMedia("2025/Trips/t1.jpg")
        root.writeTestMedia("2025/Trips/Day1/d1.jpg")
        root.writeTestMedia(".nomedia_secret/s.jpg")
        root.writeTestMedia("Private/.nomedia")
        root.writeTestMedia("Private/hidden.jpg")
        root.writeTestMedia(".1337trash/x.jpg")
        root.writeTestMedia("\$RECYCLE.BIN/y.jpg")
        root.writeTestMedia("lost+found/z.jpg")
        root.writeTestMedia("ThumbsStore/stale/other.jpg")
        File(root, "loop").mkdirs()
        val backend = DiskTreeBackend(thumbsRoot, canonicalAliases = mapOf(File(root, "loop").absolutePath.replace('\\', '/') to root.absolutePath.replace('\\', '/')))
        val store = testStore(thumbsRoot, tmp.newFolder("fallback"))
        val packStore = UniversalFolderThumbPackStore(tmp.newFolder("pack_fallback"))
        val seeder = PremadeRecursiveFolderSeeder(
            store = store,
            premade = PremadeThumbDbSeeder(packStore, normalizer = PremadeThumbNormalizer { raw, _ -> raw to (256 to 256) }),
            packStore = packStore,
            mountId = DiskTreeBackend.MOUNT,
            sidecarReaderFor = backend::sidecarReader
        )
        return Fixture(root, thumbsRoot, store, backend, seeder)
    }

    private fun generator(f: Fixture, options: RecursiveThumbOptions = RecursiveThumbOptions()) =
        RecursiveFolderThumbnailGenerator(
            store = f.store, backend = f.backend, options = options, seeder = f.seeder,
            photoWorkers = 3, videoWorkers = 1, flushBatchSize = 2
        )

    @Test
    fun `BFS visits subfolders in order, breaks symlink loop, skips exclusions and writes one valid thumbs db per folder`() = runBlocking {
        val f = fixture()
        val gen = generator(f)
        val result = gen.run(listOf(f.backend.node(f.root)))

        val rootPath = f.backend.path(f.root)
        // Breadth-first across all 4 levels: Root -> (2024, 2025) -> Trips -> Day1.
        assertEquals(
            listOf(rootPath, "$rootPath/2024", "$rootPath/2025", "$rootPath/2025/Trips", "$rootPath/2025/Trips/Day1"),
            gen.visitedFolderPaths
        )
        assertEquals(RecursiveThumbStatus.COMPLETED, result.status)
        assertEquals(5, result.foldersDiscovered)
        assertEquals(5, result.foldersCompleted)

        // Nothing from loop / thumbnails root / trash / recycle / eaDir / hidden / .nomedia folders was decoded.
        val decoded = f.backend.decodedPaths.map { it.substringAfterLast('/') }.toSet()
        assertEquals(setOf("a.jpg", "b.mp4", "p1.jpg", "p2.jpg", "c.jpg", "t1.jpg", "d1.jpg"), decoded)
        listOf("x.jpg", "y.jpg", "z.jpg", "s.jpg", "hidden.jpg", "other.jpg", "SYNOPHOTO_THUMB_XL.jpg").forEach {
            assertFalse("must not decode $it", decoded.contains(it))
        }
        // Every file decoded exactly once.
        assertEquals(f.backend.decodedPaths.size, f.backend.decodedPaths.toSet().size)

        // Pre-made @eaDir and Windows Thumbs.db thumbnails seeded instead of decoding sources.
        assertEquals(2, result.seededFromPremade)
        assertEquals(0, f.backend.decodeCount("seeded.jpg"))
        assertEquals(0, f.backend.decodeCount("win_seeded.jpg"))

        // Separate, valid thumbs.1337db per visited media folder.
        assertEquals(3, f.store.entryCountFor(f.backend, f.root)) // a.jpg, b.mp4, seeded.jpg
        assertEquals(3, f.store.entryCountFor(f.backend, File(f.root, "2024"))) // p1.jpg, p2.jpg, win_seeded.jpg
        assertEquals(1, f.store.entryCountFor(f.backend, File(f.root, "2025")))
        assertEquals(1, f.store.entryCountFor(f.backend, File(f.root, "2025/Trips")))
        assertEquals(1, f.store.entryCountFor(f.backend, File(f.root, "2025/Trips/Day1")))
        val dbs = setOf(
            f.store.dbFileFor(f.backend, f.root), f.store.dbFileFor(f.backend, File(f.root, "2024")),
            f.store.dbFileFor(f.backend, File(f.root, "2025")), f.store.dbFileFor(f.backend, File(f.root, "2025/Trips")),
            f.store.dbFileFor(f.backend, File(f.root, "2025/Trips/Day1"))
        )
        assertEquals(5, dbs.size)
        // Flat heap: every per-folder index table was evicted as soon as its folder finished.
        assertEquals(0, f.store.cachedIndexCount())

        val a = f.backend.node(File(f.root, "a.jpg"))
        assertNotNull(f.store.readThumbnailWebpSync(f.backend.specFor(rootPath), a.name, a.sizeBytes, a.lastModifiedMs))
        val ws = f.backend.node(File(f.root, "2024/win_seeded.jpg"))
        assertNotNull(f.store.readThumbnailWebpSync(f.backend.specFor("$rootPath/2024"), ws.name, ws.sizeBytes, ws.lastModifiedMs))
        // Excluded folders got no mirrored DB, and no .tmp artifacts are left behind.
        assertEquals(0, f.store.entryCountFor(f.backend, File(f.root, ".1337trash")))
        assertTrue(f.thumbsRoot.walkTopDown().none { it.name.endsWith(".tmp") })
    }

    @Test
    fun `includeHiddenSubfolders walks dot and nomedia folders but never trash or sidecar folders`() = runBlocking {
        val f = fixture()
        val gen = generator(f, RecursiveThumbOptions(includeHiddenSubfolders = true))
        gen.run(listOf(f.backend.node(f.root)))
        val decoded = f.backend.decodedPaths.map { it.substringAfterLast('/') }.toSet()
        assertTrue(decoded.containsAll(listOf("s.jpg", "hidden.jpg")))
        listOf("x.jpg", "y.jpg", "z.jpg", "other.jpg").forEach { assertFalse(decoded.contains(it)) }
        assertTrue(gen.visitedFolderPaths.any { it.endsWith("/.nomedia_secret") })
        assertTrue(gen.visitedFolderPaths.any { it.endsWith("/Private") })
    }

    @Test
    fun `privacy lock forces hidden subfolders off even when requested`() = runBlocking {
        val f = fixture()
        val gen = RecursiveFolderThumbnailGenerator(
            store = f.store, backend = f.backend, options = RecursiveThumbOptions(includeHiddenSubfolders = true),
            seeder = f.seeder, isPrivacyLocked = { true }, photoWorkers = 2, videoWorkers = 1
        )
        gen.run(listOf(f.backend.node(f.root)))
        assertTrue(gen.visitedFolderPaths.none { it.endsWith("/.nomedia_secret") || it.endsWith("/Private") })
    }

    @Test
    fun `includeVideos false generates photos only and does not prune existing video thumbs`() = runBlocking {
        val f = fixture()
        val roots = listOf(f.backend.node(f.root))
        generator(f, RecursiveThumbOptions(includeVideos = false)).run(roots)
        assertEquals(0, f.backend.decodeCount("b.mp4"))
        assertEquals(2, f.store.entryCountFor(f.backend, f.root)) // a.jpg + seeded.jpg

        // Populate b.mp4, then sweep again with includeVideos = false -> b.mp4 must stay cached.
        generator(f, RecursiveThumbOptions(includeVideos = true)).run(roots)
        assertEquals(3, f.store.entryCountFor(f.backend, f.root))
        generator(f, RecursiveThumbOptions(includeVideos = false)).run(roots)
        assertEquals(3, f.store.entryCountFor(f.backend, f.root))
        val videoNode = f.backend.node(File(f.root, "b.mp4"))
        assertNotNull(
            f.store.readThumbnailWebpSync(
                f.backend.specFor(f.backend.path(f.root)),
                videoNode.name, videoNode.sizeBytes, videoNode.lastModifiedMs
            )
        )
    }

    @Test
    fun `skipExisting keeps cached thumbnails on a second pass and false rebuilds everything`() = runBlocking {
        val f = fixture()
        val roots = listOf(f.backend.node(f.root))
        generator(f).run(roots)
        val firstPassDecodes = f.backend.decodedPaths.size
        val second = generator(f).run(roots)
        assertEquals("second pass must not decode anything", firstPassDecodes, f.backend.decodedPaths.size)
        assertEquals(second.itemsDiscovered, second.skippedExisting)

        val rebuilt = generator(f, RecursiveThumbOptions(skipExisting = false)).run(roots)
        // Rebuild regenerates all 9 eligible files (including the 2 previously seeded ones).
        assertEquals(firstPassDecodes + 9, f.backend.decodedPaths.size)
        assertEquals(9, rebuilt.thumbnailsGenerated)
    }

    @Test
    fun `deleted media is delta-pruned from thumbs db on the next sweep`() = runBlocking {
        val f = fixture()
        val roots = listOf(f.backend.node(f.root))
        generator(f).run(roots)
        assertEquals(3, f.store.entryCountFor(f.backend, File(f.root, "2024")))
        File(f.root, "2024/p2.jpg").delete()
        generator(f).run(roots)
        assertEquals(2, f.store.entryCountFor(f.backend, File(f.root, "2024")))
    }

    @Test
    fun `depth guard stops at 32 levels`() = runBlocking {
        val root = tmp.newFolder("Deep")
        var dir = root
        repeat(40) { dir = File(dir, "x").also { d -> d.mkdirs() } }
        val thumbsRoot = tmp.newFolder("DeepThumbs")
        val backend = DiskTreeBackend(thumbsRoot)
        val gen = RecursiveFolderThumbnailGenerator(testStore(thumbsRoot, tmp.newFolder("fb")), backend)
        gen.run(listOf(backend.node(root)))
        // Root (depth 0) + 32 nested levels.
        assertEquals(33, gen.visitedFolderPaths.size)
    }
}
