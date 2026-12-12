package com.danielsapps.suite1337.core.explorer

import com.danielsapps.suite1337.core.explorer.fs.ExplorerBookmark
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import org.junit.Assert.assertEquals
import org.junit.Test

class ExplorerSortAndCodecTest {

    private fun fakeNode(
        name: String,
        isDir: Boolean = false,
        size: Long = 100L,
        modified: Long = 1000L,
        ext: String = if (isDir) "" else name.substringAfterLast('.', "")
    ): ExplorerNode = ExplorerNode(
        mountId = "local_primary",
        providerType = ExplorerProviderType.LOCAL_DIRECT,
        path = "/storage/emulated/0/$name",
        name = name,
        kind = if (isDir) ExplorerNodeKind.DIRECTORY else ExplorerNodeKind.FILE,
        sizeBytes = size,
        lastModifiedMs = modified,
        mimeType = ExplorerPathUtils.guessMimeType(name, isDir),
        extension = ext,
        uriString = "file:///storage/emulated/0/$name",
        isHidden = name.startsWith(".")
    )

    @Test
    fun `natural numeric sort orders numeric sequences naturally and avoids overflow`() {
        val nodes = listOf(
            fakeNode("clip10.mp4"),
            fakeNode("clip2.mp4"),
            fakeNode("clip1.mp4"),
            fakeNode("clip999999999999999999999999.mp4"),
            fakeNode("clip1000000000000000000000000.mp4"),
            fakeNode("Archive", isDir = true)
        )

        val sorted = ExplorerSortEngine.sort(
            nodes,
            ExplorerSortConfig(
                field = ExplorerSortField.NATURAL_NUMERIC,
                ascending = true,
                foldersFirst = true
            )
        )
        assertEquals(
            listOf(
                "Archive",
                "clip1.mp4",
                "clip2.mp4",
                "clip10.mp4",
                "clip999999999999999999999999.mp4",
                "clip1000000000000000000000000.mp4"
            ),
            sorted.map { it.name }
        )

        val descending = ExplorerSortEngine.sort(
            nodes,
            ExplorerSortConfig(
                field = ExplorerSortField.NATURAL_NUMERIC,
                ascending = false,
                foldersFirst = true
            )
        )
        assertEquals("Archive", descending.first().name)
        assertEquals("clip1000000000000000000000000.mp4", descending[1].name)
        assertEquals("clip1.mp4", descending.last().name)
    }

    @Test
    fun `sort handles date, size, extension, and foldersFirst toggle`() {
        val nodes = listOf(
            fakeNode("b.txt", size = 500L, modified = 20L),
            fakeNode("a.mp4", size = 100L, modified = 50L),
            fakeNode("FolderZ", isDir = true, size = 0L, modified = 10L)
        )

        val bySizeMixed = ExplorerSortEngine.sort(
            nodes,
            ExplorerSortConfig(ExplorerSortField.SIZE, ascending = false, foldersFirst = false)
        )
        assertEquals(listOf("b.txt", "a.mp4", "FolderZ"), bySizeMixed.map { it.name })

        val byExt = ExplorerSortEngine.sort(
            nodes,
            ExplorerSortConfig(ExplorerSortField.EXTENSION, ascending = true, foldersFirst = true)
        )
        assertEquals(listOf("FolderZ", "a.mp4", "b.txt"), byExt.map { it.name })

        val byDateDesc = ExplorerSortEngine.sort(
            nodes,
            ExplorerSortConfig(ExplorerSortField.DATE, ascending = false, foldersFirst = true)
        )
        assertEquals(listOf("FolderZ", "a.mp4", "b.txt"), byDateDesc.map { it.name })
    }

    @Test
    fun `state codec round-trips tabs, bookmarks, and SAF mounts cleanly`() {
        val tabs = listOf(
            PersistedExplorerTab("t1", "local_primary", "/storage/emulated/0/Download", "Download"),
            PersistedExplorerTab("t2", "saf_abc", "/Movies", "SD Card")
        )
        assertEquals(tabs, ExplorerStateCodec.parseTabs(ExplorerStateCodec.serializeTabs(tabs)))

        val bookmarks = listOf(
            ExplorerBookmark("b1", "DCIM", "local_primary", "/storage/emulated/0/DCIM", 12345L)
        )
        assertEquals(
            bookmarks,
            ExplorerStateCodec.parseBookmarks(ExplorerStateCodec.serializeBookmarks(bookmarks))
        )

        val safMounts = listOf(
            PersistedSafMount("saf_1", "content://com.android.externalstorage.documents/tree/primary%3AUSB", "USB Drive", 999L)
        )
        assertEquals(
            safMounts,
            ExplorerStateCodec.parseSafMounts(ExplorerStateCodec.serializeSafMounts(safMounts))
        )
    }

    @Test
    fun `breadcrumbs build cleanly for both virtual and absolute paths`() {
        val crumbs = ExplorerPathUtils.buildBreadcrumbs(
            rootPath = "/storage/emulated/0",
            rootLabel = "Internal Storage",
            currentPath = "/storage/emulated/0/DCIM/1337 Suite"
        )
        assertEquals(3, crumbs.size)
        assertEquals("Internal Storage" to "/storage/emulated/0", crumbs[0].label to crumbs[0].path)
        assertEquals("DCIM" to "/storage/emulated/0/DCIM", crumbs[1].label to crumbs[1].path)
        assertEquals("1337 Suite" to "/storage/emulated/0/DCIM/1337 Suite", crumbs[2].label to crumbs[2].path)
    }

    @Test
    fun `ExplorerSortEngine NAME sorts case-insensitively with deterministic tie-breaker and LocalDirectFileSystem skips eager subdir counts`() =
        kotlinx.coroutines.runBlocking {
            fun makeNode(name: String, kind: ExplorerNodeKind, pathSuffix: String = name): ExplorerNode =
                ExplorerNode(
                    mountId = "local_test",
                    providerType = ExplorerProviderType.LOCAL_DIRECT,
                    path = "/test/$pathSuffix",
                    name = name,
                    kind = kind,
                    sizeBytes = 10L,
                    lastModifiedMs = 100L,
                    mimeType = if (kind == ExplorerNodeKind.DIRECTORY) "inode/directory" else "text/plain",
                    extension = name.substringAfterLast('.', ""),
                    uriString = "file:///test/$pathSuffix",
                    isHidden = false
                )

            val sorted = ExplorerSortEngine.sort(
                nodes = listOf(
                    makeNode("zebra.txt", ExplorerNodeKind.FILE),
                    makeNode("alpha.txt", ExplorerNodeKind.FILE, "alpha_lower"),
                    makeNode("Alpha.txt", ExplorerNodeKind.FILE, "alpha_upper"),
                    makeNode("Docs", ExplorerNodeKind.DIRECTORY),
                    makeNode("bin", ExplorerNodeKind.DIRECTORY)
                ),
                config = ExplorerSortConfig(
                    field = ExplorerSortField.NAME,
                    ascending = true,
                    foldersFirst = true
                )
            )
            assertEquals(
                listOf("bin", "Docs", "Alpha.txt", "alpha.txt", "zebra.txt"),
                sorted.map { it.name }
            )

            val tempRoot = java.nio.file.Files.createTempDirectory("explorer_sort_hint_").toFile()
            try {
                val subDir = java.io.File(tempRoot, "nested").apply { mkdirs() }
                java.io.File(subDir, "inside.txt").writeText("data")
                val fs = com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem(
                    mountId = "local_test",
                    displayName = "Test",
                    rootDir = tempRoot
                )
                val entries = fs.listDirectory(tempRoot.absolutePath, includeHidden = true)
                val listedSubDir = entries.firstOrNull { it.name == "nested" }
                assertEquals(null, listedSubDir?.childCountHint)
            } finally {
                tempRoot.deleteRecursively()
            }
        }
}
