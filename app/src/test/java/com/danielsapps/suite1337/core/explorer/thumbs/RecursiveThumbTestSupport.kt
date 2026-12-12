package com.danielsapps.suite1337.core.explorer.thumbs

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.remote.smb.ThumbnailLane
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.delay

internal const val TEST_MTIME = 1_700_000_000_000L

/** Valid VP8X WebP header parsed cleanly by [FolderThumbPackCodec.parseImageDimensions]. */
internal fun syntheticWebp(width: Int = 256, height: Int = 256, tag: Byte = 1): ByteArray {
    val out = ByteArrayOutputStream(64)
    out.write("RIFF".toByteArray(StandardCharsets.US_ASCII))
    out.write(byteArrayOf(56, 0, 0, 0))
    out.write("WEBP".toByteArray(StandardCharsets.US_ASCII))
    out.write("VP8X".toByteArray(StandardCharsets.US_ASCII))
    out.write(byteArrayOf(10, 0, 0, 0))
    out.write(byteArrayOf(0, 0, 0, 0))
    val wm1 = (width - 1).coerceAtLeast(0)
    val hm1 = (height - 1).coerceAtLeast(0)
    out.write(byteArrayOf((wm1 and 0xFF).toByte(), ((wm1 shr 8) and 0xFF).toByte(), ((wm1 shr 16) and 0xFF).toByte()))
    out.write(byteArrayOf((hm1 and 0xFF).toByte(), ((hm1 shr 8) and 0xFF).toByte(), ((hm1 shr 16) and 0xFF).toByte()))
    repeat(34) { out.write(tag.toInt()) }
    return out.toByteArray()
}

/** Valid synthetic JPEG SOI/SOF0 header extracted cleanly by [Ole2CompoundFileReader.extractImagePayload]. */
internal fun syntheticJpeg(width: Int = 128, height: Int = 96, tag: Byte = 7): ByteArray {
    val out = ByteArrayOutputStream(64)
    out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xC0.toByte(), 0x00, 0x11, 0x08))
    out.write(byteArrayOf(((height shr 8) and 0xFF).toByte(), (height and 0xFF).toByte()))
    out.write(byteArrayOf(((width shr 8) and 0xFF).toByte(), (width and 0xFF).toByte()))
    repeat(53) { out.write(tag.toInt()) }
    return out.toByteArray()
}

internal fun File.writeTestMedia(relative: String, bytes: ByteArray = ByteArray(100) { 7 }): File =
    File(this, relative).also { f ->
        f.parentFile?.mkdirs()
        f.writeBytes(bytes)
        f.setLastModified(TEST_MTIME)
    }

internal fun testStore(thumbsRoot: File, fallback: File): MirroredThumbDbStore =
    MirroredThumbDbStore(
        configuredRootProvider = { thumbsRoot.absolutePath },
        fallbackRootProvider = { fallback }
    )

/**
 * Real-disk [RecursiveThumbBackend] (listing + sidecars) with deterministic fake WebP decoding. Symlink loops are
 * simulated through [canonicalAliases] (path -> canonical path) because Windows CI cannot create symlinks.
 */
internal class DiskTreeBackend(
    private val thumbsRoot: File,
    private val canonicalAliases: Map<String, String> = emptyMap(),
    override val serverId: String? = null,
    private val decodeDelayMs: Long = 0L,
    private val beforeDecode: suspend (ExplorerNode) -> Unit = {}
) : RecursiveThumbBackend {
    override val mountId: String = MOUNT
    override val providerType: ExplorerProviderType = ExplorerProviderType.LOCAL_DIRECT

    val decodedPaths = CopyOnWriteArrayList<String>()

    fun path(f: File): String = f.absolutePath.replace('\\', '/')

    fun node(f: File): ExplorerNode = ExplorerNode(
        mountId = MOUNT,
        providerType = ExplorerProviderType.LOCAL_DIRECT,
        path = path(f),
        name = f.name,
        kind = if (f.isDirectory) ExplorerNodeKind.DIRECTORY else ExplorerNodeKind.FILE,
        sizeBytes = if (f.isFile) f.length() else 0L,
        lastModifiedMs = f.lastModified(),
        extension = f.extension,
        uriString = f.toURI().toString(),
        isHidden = f.name.startsWith(".")
    )

    override suspend fun listDirectory(path: String): List<ExplorerNode> =
        File(path).listFiles().orEmpty().sortedBy { it.name }.map(::node)

    override fun canonicalKey(node: ExplorerNode): String = "$MOUNT::${canonicalAliases[node.path] ?: node.path}"

    override fun isExcludedPath(node: ExplorerNode): Boolean =
        ExplorerPathUtils.isSameOrDescendantPath(path(thumbsRoot), node.path)

    override fun specFor(folderPath: String): MirroredThumbFolderSpec =
        MirroredThumbFolderSpec(MOUNT, ExplorerProviderType.LOCAL_DIRECT, ExplorerPathUtils.normalizePath(folderPath))

    override suspend fun decodeWebp(node: ExplorerNode, lane: ThumbnailLane): ByteArray? {
        beforeDecode(node)
        decodedPaths += node.path
        if (decodeDelayMs > 0L) delay(decodeDelayMs)
        return syntheticWebp(tag = (node.name.hashCode() and 0x7F).toByte())
    }

    override fun sidecarReader(folderPath: String): PremadeSidecarReader = LocalPremadeSidecarReader(File(folderPath))

    fun decodeCount(suffix: String): Int = decodedPaths.count { it.endsWith(suffix) }

    companion object {
        const val MOUNT = "local_test"
    }
}

internal fun MirroredThumbDbStore.entryCountFor(backend: DiskTreeBackend, folder: File): Int {
    val db = resolveDbFile(backend.specFor(backend.path(folder))) ?: return -1
    return if (db.isFile) inspectDatabase(db).entryCount else 0
}

internal fun MirroredThumbDbStore.dbFileFor(backend: DiskTreeBackend, folder: File): File? =
    resolveDbFile(backend.specFor(backend.path(folder)))
