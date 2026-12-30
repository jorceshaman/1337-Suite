package com.danielsapps.suite1337.core.studio.photo

import androidx.exifinterface.media.ExifInterface
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec
import com.danielsapps.suite1337.core.explorer.thumbs.PackWriteItem
import com.danielsapps.suite1337.ui.gallery.viewer.QuickPhotoCropMath
import com.danielsapps.suite1337.ui.gallery.viewer.QuickPhotoCropState
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UniversalPhotoStreamResolverAndCropSaveTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `resolves smb and percent-encoded file URIs decodes EXIF ROTATE_90 upright dims and saves copy and replace updating mirrored stores`() = runBlocking {
        val thumbsRoot = tempFolder.newFolder("thumbs_root")
        val localPhotosDir = tempFolder.newFolder("My Photos")
        val localSample = File(localPhotosDir, "sample.jpg")
        val jpegRotate90 = buildMinimalJpegWithExifOrientation(ExifInterface.ORIENTATION_ROTATE_90)
        localSample.writeBytes(jpegRotate90)

        // 1. %20-encoded local file:// URI resolves to the exact real file on disk
        val encodedFileUri = "file://${localSample.absolutePath.replace('\\', '/').replace(" ", "%20")}"
        val resolvedLocal = UniversalPhotoStreamResolver.resolveLocalFile(encodedFileUri)
        assertNotNull(resolvedLocal)
        assertTrue("Expected resolved local file to exist: ${resolvedLocal!!.absolutePath}", resolvedLocal.isFile)
        assertEquals("sample.jpg", resolvedLocal.name)

        // 2. EXIF orientation header parser reports ROTATE_90 and swaps raw 4000x3000 -> upright 3000x4000
        val orientation = UniversalPhotoStreamResolver.readExifOrientation(jpegRotate90)
        assertEquals(ExifInterface.ORIENTATION_ROTATE_90, orientation)
        val (uprightW, uprightH) = UniversalPhotoStreamResolver.uprightDimensions(4000, 3000, orientation)
        assertEquals(3000, uprightW)
        assertEquals(4000, uprightH)

        // 3. Normalized crop bounds on upright dimensions stay accurate (> 1 x 1 px)
        val cropState = QuickPhotoCropState(left = 0.1f, top = 0.25f, right = 0.9f, bottom = 0.75f)
        val cropBounds = QuickPhotoCropMath.computeTargetPixelBounds(cropState, uprightW, uprightH)
        assertEquals(2400, cropBounds.outputWidth)
        assertEquals(2000, cropBounds.outputHeight)
        assertTrue(cropBounds.outputWidth > 1 && cropBounds.outputHeight > 1)

        // 4. Remote smb://KESTREL04/Private/My%20Photos/sample.jpg resolves via displayName mount match
        val fakeFs = InMemoryExplorerFs(mountId = "smb_primary", displayName = "KESTREL04")
        fakeFs.putBytes("/Private/My Photos/sample.jpg", jpegRotate90)
        val registry = MountRegistry.forTesting(
            listOf(
                ExplorerMount(
                    mountId = fakeFs.mountId,
                    displayName = "KESTREL04",
                    subtitle = "192.168.47.182",
                    providerType = ExplorerProviderType.SMB,
                    rootPath = "/"
                ) to fakeFs
            )
        )
        val smbSource = UniversalPhotoStreamResolver.resolveSource(
            uriString = "smb://KESTREL04/Private/My%20Photos/sample.jpg",
            mountRegistry = registry
        )
        assertNotNull(smbSource.remoteLocation)
        assertEquals("smb_primary", smbSource.remoteLocation!!.mountId)
        assertEquals("/Private/My Photos/sample.jpg", smbSource.remoteLocation!!.normalizedPath)
        assertEquals("/Private/My Photos", smbSource.remoteLocation!!.parentPath)
        assertEquals("sample.jpg", smbSource.remoteLocation!!.fileName)
        val streamed = UniversalPhotoStreamResolver.openInputStream(smbSource, context = null, mountRegistry = registry)
            ?.use { it.readBytes() }
        assertNotNull(streamed)
        assertArrayEquals(jpegRotate90, streamed)

        // 5. Seed initial mirrored thumb + hash, then Save Copy (sample_cropped.jpg) and Replace Original (sample.jpg)
        val thumbStore = MirroredThumbDbStore(
            configuredRootProvider = { thumbsRoot.absolutePath },
            fallbackRootProvider = { thumbsRoot }
        )
        val spec = MirroredThumbFolderSpec("smb_primary", ExplorerProviderType.SMB, "/Private/My Photos", "KESTREL04")
        val oldThumb = "old-thumb-bytes".toByteArray()
        thumbStore.upsertEntries(
            spec,
            listOf(PackWriteItem("sample.jpg", jpegRotate90.size.toLong(), 1_000L, 256, 256, encodedBytes = oldThumb))
        )

        val croppedCopyBytes = buildMinimalJpegWithExifOrientation(ExifInterface.ORIENTATION_NORMAL) + byteArrayOf(1, 2, 3, 4)
        val croppedOutFile = File(tempFolder.root, "out_copy.jpg").apply { writeBytes(croppedCopyBytes) }
        val copyThumb = "new-copy-thumb".toByteArray()
        val copyCommit = UniversalPhotoStreamResolver.saveCroppedBytesToExplorerFs(
            fs = fakeFs,
            parentPath = "/Private/My Photos",
            targetFileName = "sample_cropped.jpg",
            mimeType = "image/jpeg",
            overwrite = false,
            outputFile = croppedOutFile,
            mirroredThumbDbStore = thumbStore,
            serverLabel = "KESTREL04",
            encodedThumbWebp = copyThumb,
            thumbWidth = 240,
            thumbHeight = 200
        )
        assertEquals("sample_cropped.jpg", copyCommit.savedName)
        assertArrayEquals(croppedCopyBytes, fakeFs.getBytes("/Private/My Photos/sample_cropped.jpg"))
        assertTrue("No stray .1337part file should remain", fakeFs.paths().none { it.contains(".1337part") })
        assertTrue(thumbStore.loadExistingIndexMapSync(spec).containsKey("sample_cropped.jpg"))
        assertTrue(thumbStore.hashListStore.loadFolderEntries(spec).containsKey("sample_cropped.jpg"))

        val replacedBytes = buildMinimalJpegWithExifOrientation(ExifInterface.ORIENTATION_NORMAL) + byteArrayOf(9, 8, 7, 6, 5)
        val replacedOutFile = File(tempFolder.root, "out_replace.jpg").apply { writeBytes(replacedBytes) }
        val replacedThumb = "new-replaced-thumb".toByteArray()
        val replaceCommit = UniversalPhotoStreamResolver.saveCroppedBytesToExplorerFs(
            fs = fakeFs,
            parentPath = "/Private/My Photos",
            targetFileName = "sample.jpg",
            mimeType = "image/jpeg",
            overwrite = true,
            outputFile = replacedOutFile,
            mirroredThumbDbStore = thumbStore,
            serverLabel = "KESTREL04",
            encodedThumbWebp = replacedThumb,
            thumbWidth = 240,
            thumbHeight = 200
        )
        assertEquals("sample.jpg", replaceCommit.savedName)
        assertArrayEquals(replacedBytes, fakeFs.getBytes("/Private/My Photos/sample.jpg"))
        val updatedThumbBytes = thumbStore.readThumbnailWebpSync(
            spec, "sample.jpg", replacedBytes.size.toLong(), replaceCommit.savedNode.lastModifiedMs
        )
        assertArrayEquals(replacedThumb, updatedThumbBytes)
        val updatedHash = thumbStore.hashListStore.loadFolderEntries(spec)["sample.jpg"]
        assertNotNull(updatedHash)
        assertEquals(replacedBytes.size.toLong(), updatedHash!!.sizeBytes)
        assertTrue("No stray .1337part file should remain", fakeFs.paths().none { it.contains(".1337part") })
    }

    /** Minimal valid JPEG with APP1 Exif TIFF header (little-endian) carrying orientation tag `0x0112`. */
    private fun buildMinimalJpegWithExifOrientation(orientation: Int): ByteArray {
        val tiff = ByteArray(26)
        tiff[0] = 'I'.code.toByte(); tiff[1] = 'I'.code.toByte()
        tiff[2] = 0x2A; tiff[3] = 0x00
        tiff[4] = 0x08; tiff[5] = 0x00; tiff[6] = 0x00; tiff[7] = 0x00 // IFD0 offset = 8
        tiff[8] = 0x01; tiff[9] = 0x00 // 1 entry
        tiff[10] = 0x12; tiff[11] = 0x01 // tag 0x0112 (Orientation)
        tiff[12] = 0x03; tiff[13] = 0x00 // type SHORT
        tiff[14] = 0x01; tiff[15] = 0x00; tiff[16] = 0x00; tiff[17] = 0x00 // count = 1
        tiff[18] = (orientation and 0xFF).toByte(); tiff[19] = ((orientation ushr 8) and 0xFF).toByte()
        tiff[20] = 0x00; tiff[21] = 0x00
        val payloadLen = 2 + 6 + tiff.size
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte())) // SOI
        out.write(byteArrayOf(0xFF.toByte(), 0xE1.toByte(), ((payloadLen ushr 8) and 0xFF).toByte(), (payloadLen and 0xFF).toByte()))
        out.write("Exif\u0000\u0000".toByteArray(Charsets.US_ASCII))
        out.write(tiff)
        out.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte())) // EOI
        return out.toByteArray()
    }

    private class InMemoryExplorerFs(
        override val mountId: String,
        override val displayName: String
    ) : ExplorerFileSystem {
        override val providerType: ExplorerProviderType = ExplorerProviderType.SMB
        override val rootPath: String = "/"
        private val files = ConcurrentHashMap<String, Pair<ByteArray, Long>>()

        fun putBytes(path: String, bytes: ByteArray, modifiedMs: Long = 10_000L) {
            files[ExplorerPathUtils.normalizePath(path)] = bytes to modifiedMs
        }

        fun getBytes(path: String): ByteArray? = files[ExplorerPathUtils.normalizePath(path)]?.first
        fun paths(): Set<String> = files.keys.toSet()

        override suspend fun listDirectory(path: String, includeHidden: Boolean): List<ExplorerNode> = emptyList()

        override suspend fun stat(path: String): ExplorerNode? {
            val norm = ExplorerPathUtils.normalizePath(path)
            val (data, mtime) = files[norm] ?: return null
            val name = norm.substringAfterLast('/')
            return ExplorerNode(
                mountId = mountId, providerType = providerType, path = norm, name = name,
                kind = ExplorerNodeKind.FILE, sizeBytes = data.size.toLong(), lastModifiedMs = mtime,
                mimeType = "image/jpeg", extension = name.substringAfterLast('.', ""),
                uriString = "smb://$displayName$norm", isHidden = name.startsWith(".")
            )
        }

        override suspend fun openInputStream(path: String): InputStream {
            val norm = ExplorerPathUtils.normalizePath(path)
            val (data, _) = files[norm] ?: throw IOException("Missing $norm")
            return ByteArrayInputStream(data)
        }

        override suspend fun openOutputStream(path: String, mimeType: String, append: Boolean): OutputStream {
            val norm = ExplorerPathUtils.normalizePath(path)
            return object : ByteArrayOutputStream() {
                override fun close() {
                    super.close()
                    files[norm] = toByteArray() to System.currentTimeMillis()
                }
            }
        }

        override suspend fun moveOnServer(
            sourceFs: ExplorerFileSystem, sourcePath: String, targetParentPath: String,
            targetName: String?, overwrite: Boolean
        ): ExplorerNode? {
            val srcNorm = ExplorerPathUtils.normalizePath(sourcePath)
            val entry = files.remove(srcNorm) ?: return null
            val dstName = targetName ?: srcNorm.substringAfterLast('/')
            val dstNorm = ExplorerPathUtils.joinPath(targetParentPath, dstName)
            if (!overwrite && files.containsKey(dstNorm)) {
                files[srcNorm] = entry
                throw IOException("Target exists: $dstNorm")
            }
            val now = System.currentTimeMillis()
            files[dstNorm] = entry.first to now
            return ExplorerNode(
                mountId = mountId, providerType = providerType, path = dstNorm, name = dstName,
                kind = ExplorerNodeKind.FILE, sizeBytes = entry.first.size.toLong(), lastModifiedMs = now,
                mimeType = "image/jpeg", extension = dstName.substringAfterLast('.', ""),
                uriString = "smb://$displayName$dstNorm", isHidden = dstName.startsWith(".")
            )
        }

        override suspend fun openRandomAccess(path: String): ExplorerRandomAccess = throw IOException("unused")
        override suspend fun createDirectory(parentPath: String, name: String): ExplorerNode = throw IOException("unused")
        override suspend fun rename(path: String, newName: String): ExplorerNode = throw IOException("unused")
        override suspend fun copyMoveStream(
            sourceFs: ExplorerFileSystem, sourcePath: String, targetParentPath: String, targetName: String?,
            move: Boolean, overwrite: Boolean, onProgress: (Long, Long) -> Unit
        ): ExplorerNode = throw IOException("unused")
        override suspend fun delete(path: String, recursive: Boolean): Boolean =
            files.remove(ExplorerPathUtils.normalizePath(path)) != null
        override suspend fun getStorageQuota(): ExplorerStorageQuota? = null
    }
}
