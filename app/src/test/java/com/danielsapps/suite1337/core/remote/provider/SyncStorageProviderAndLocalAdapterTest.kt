package com.danielsapps.suite1337.core.remote.provider

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.immich.ImmichSha1Hasher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

class SyncStorageProviderAndLocalAdapterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `LocalStorageSyncProvider supports folder creation, SHA-1 verified atomic upload, delta listing, Range resume download, and deletion`() = runBlocking {
        val root = tempFolder.newFolder("local_sync_root")
        val provider = LocalStorageSyncProvider(rootDir = root)

        val folder = provider.createRemoteFolder("/", "Exports/2026")
        assertTrue(folder.isFolder)
        assertEquals("/Exports/2026", folder.path)

        val payload = "Suite1337-Sync-Payload-0123456789-ABCDEFGHIJKLMNOPQRSTUVWXYZ".toByteArray()
        val (expectedSha1, _) = ImmichSha1Hasher.computeSha1Hex(ByteArrayInputStream(payload))
        val firstTs = 1_760_000_000_000L

        val uploaded = provider.uploadStream(
            metadata = SyncUploadMetadata(
                targetParentPathOrId = "/Exports/2026",
                fileName = "clip.bin",
                mimeType = "application/octet-stream",
                totalBytes = payload.size.toLong(),
                lastModifiedMs = firstTs,
                sha1Hex = expectedSha1
            ),
            input = ByteArrayInputStream(payload)
        )
        assertFalse(uploaded.wasDeduplicated)
        assertEquals(payload.size.toLong(), uploaded.bytesUploaded)
        assertEquals("/Exports/2026/clip.bin", uploaded.item.path)
        assertEquals(expectedSha1, uploaded.item.checksumSha1)

        // Verify no orphan .sync_tmp_* files remain in target directory
        val targetDir = File(root, "Exports/2026")
        assertFalse(targetDir.listFiles().orEmpty().any { it.name.startsWith(".sync_tmp_") })

        // Verify SHA-1 mismatch rejects upload without clobbering existing file
        var mismatchCaught = false
        try {
            provider.uploadStream(
                metadata = SyncUploadMetadata(
                    targetParentPathOrId = "/Exports/2026",
                    fileName = "clip.bin",
                    totalBytes = payload.size.toLong(),
                    sha1Hex = "0000000000000000000000000000000000000000"
                ),
                input = ByteArrayInputStream("corrupt-replacement-bytes-0123456789-ABCDEFGHIJKLMNOPQRSTUVWXYZ".toByteArray())
            )
        } catch (_: IOException) {
            mismatchCaught = true
        }
        assertTrue("SHA-1 mismatch should throw IOException", mismatchCaught)
        assertArrayEquals(payload, File(targetDir, "clip.bin").readBytes())

        val stat = provider.statRemote("/Exports/2026/clip.bin")
        assertNotNull(stat)
        assertTrue(stat!!.isFile)
        assertEquals(payload.size.toLong(), stat.sizeBytes)

        // Initial recursive listing returns cursor token
        val page1 = provider.listChangesOrChildren(SyncListingRequest(parentPathOrId = "/", recursive = true))
        assertFalse(page1.isDeltaResult)
        assertNotNull(page1.nextChangeToken)
        assertTrue(page1.items.any { it.path == "/Exports/2026/clip.bin" })

        // Upload newer file -> delta cursor returns only the newer item
        val payload2 = "second-newer-file".toByteArray()
        provider.uploadStream(
            metadata = SyncUploadMetadata(
                targetParentPathOrId = "/Exports/2026",
                fileName = "second.txt",
                mimeType = "text/plain",
                totalBytes = payload2.size.toLong(),
                lastModifiedMs = firstTs + 10_000L
            ),
            input = ByteArrayInputStream(payload2)
        )
        val delta = provider.listChangesOrChildren(
            SyncListingRequest(
                parentPathOrId = "/",
                cursorOrChangeToken = page1.nextChangeToken,
                recursive = true
            )
        )
        assertTrue(delta.isDeltaResult)
        assertEquals(1, delta.changes.size)
        assertEquals("/Exports/2026/second.txt", delta.changes.first().path)

        // Resume download from offsetBytes = 10
        val resumedOut = ByteArrayOutputStream()
        val copied = provider.downloadStream("/Exports/2026/clip.bin", resumedOut, offsetBytes = 10L)
        assertEquals((payload.size - 10).toLong(), copied)
        assertArrayEquals(payload.copyOfRange(10, payload.size), resumedOut.toByteArray())

        // Quota & deletion
        val quota = provider.fetchQuota()
        assertNotNull(quota)
        assertTrue((quota!!.totalBytes ?: 0L) > 0L)
        assertTrue((quota.effectiveAvailableBytes ?: -1L) >= 0L)

        assertTrue(provider.deleteRemote("/Exports/2026/second.txt"))
        assertNull(provider.statRemote("/Exports/2026/second.txt"))
    }

    @Test
    fun `LocalStorageSyncProvider filters hidden and nomedia folders and blocks path traversal`() = runBlocking {
        val root = tempFolder.newFolder("nomedia_sync_root")
        File(root, "Public").apply { mkdirs() }
        File(root, "Public/photo.jpg").writeText("pub")
        File(root, "Private").apply { mkdirs() }
        File(root, "Private/.nomedia").writeText("")
        File(root, "Private/secret.jpg").writeText("sec")
        File(root, ".dotfolder").apply { mkdirs() }
        File(root, ".dotfolder/hidden.jpg").writeText("dot")

        val provider = LocalStorageSyncProvider(rootDir = root)
        val visibleOnly = provider.listChangesOrChildren(
            SyncListingRequest(parentPathOrId = "/", includeHidden = false, recursive = true)
        ).items.map { it.path }

        assertTrue("/Public/photo.jpg" in visibleOnly)
        assertFalse(visibleOnly.any { "Private" in it || ".dotfolder" in it })

        val withHidden = provider.listChangesOrChildren(
            SyncListingRequest(parentPathOrId = "/", includeHidden = true, recursive = true)
        ).items.map { it.path }
        assertTrue("/Private/secret.jpg" in withHidden)
        assertTrue("/.dotfolder/hidden.jpg" in withHidden)

        var traversalRejected = false
        try {
            provider.statRemote("../outside.txt")
        } catch (_: IllegalArgumentException) {
            traversalRejected = true
        }
        assertTrue(traversalRejected)
    }

    @Test
    fun `SyncStorageProviderRegistry registers, resolves by ID and RemoteServiceId, and unregisters`() {
        val root = tempFolder.newFolder("registry_root")
        val local = LocalStorageSyncProvider(rootDir = root, providerId = "local:test")
        val immichStub = object : SyncStorageProvider by local {
            override val providerId: String = "immich"
            override val remoteServiceId: RemoteServiceId = RemoteServiceId.IMMICH
        }

        val registry = SyncStorageProviderRegistry()
        registry.register(local)
        registry.register(immichStub)

        assertEquals(local, registry.getById("local:test"))
        assertEquals(immichStub, registry.getByService(RemoteServiceId.IMMICH))
        assertEquals(listOf("immich", "local:test"), registry.allProviders().map { it.providerId })

        registry.unregister("local:test")
        assertNull(registry.getById("local:test"))
    }
}
