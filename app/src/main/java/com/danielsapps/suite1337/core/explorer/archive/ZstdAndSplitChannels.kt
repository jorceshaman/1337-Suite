package com.danielsapps.suite1337.core.explorer.archive

import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.github.luben.zstd.util.Native
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.NonWritableChannelException
import java.nio.channels.SeekableByteChannel
import java.nio.file.StandardOpenOption
import java.util.Locale

/**
 * Loads `zstd-jni` safely on both Android (using 16 KB page-aligned `.so` binaries from the AAR)
 * and host JVM unit test runners (extracting the matching desktop binary from `testImplementation`
 * classpath and invoking [Native.assumeLoaded]).
 */
object ZstdNativeBridge {

    private const val ZSTD_VERSION = "1.6.0-1"
    private val lock = Any()

    @Volatile
    private var initialized = false

    fun ensureLoaded() {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            val alreadyLoaded = runCatching { Native.isLoaded() }.getOrDefault(false)
            if (alreadyLoaded) {
                initialized = true
                return
            }

            runCatching { Native.load() }
            if (runCatching { Native.isLoaded() }.getOrDefault(false)) {
                initialized = true
                return
            }

            // Host JVM unit test fallback when Gradle's AAR classes override jar auto-loader
            val resourcePath = resolveHostNativeResourcePath()
                ?: throw UnsatisfiedLinkError("Unable to load native zstd-jni library for ${System.getProperty("os.name")} / ${System.getProperty("os.arch")}")

            val stream = ZstdNativeBridge::class.java.classLoader?.getResourceAsStream(resourcePath)
                ?: Thread.currentThread().contextClassLoader?.getResourceAsStream(resourcePath)
                ?: throw UnsatisfiedLinkError("Missing zstd-jni native resource: $resourcePath")

            val ext = resourcePath.substringAfterLast('.', "bin")
            val tempLib = File.createTempFile("libzstd-jni-$ZSTD_VERSION-", ".$ext").apply {
                deleteOnExit()
            }
            stream.use { input ->
                FileOutputStream(tempLib).use { out ->
                    input.copyTo(out)
                }
            }
            System.load(tempLib.absolutePath)
            Native.assumeLoaded()
            initialized = true
        }
    }

    private fun resolveHostNativeResourcePath(): String? {
        val osName = System.getProperty("os.name").orEmpty().lowercase(Locale.US)
        val osArch = System.getProperty("os.arch").orEmpty().lowercase(Locale.US)
        val osDir = when {
            osName.startsWith("win") -> "win"
            osName.contains("mac") || osName.contains("darwin") -> "darwin"
            osName.contains("nux") || osName.contains("nix") -> "linux"
            else -> return null
        }
        val archDir = when {
            osArch == "amd64" || osArch == "x86_64" -> "amd64"
            osArch == "aarch64" || osArch == "arm64" -> "aarch64"
            osArch == "x86" || osArch == "i386" || osArch == "i686" -> if (osDir == "win") "x86" else "i386"
            else -> return null
        }
        val mappedArch = if (osDir == "darwin" && archDir == "amd64") "x86_64" else archDir
        val ext = when (osDir) {
            "win" -> "dll"
            "darwin" -> "dylib"
            else -> "so"
        }
        return "$osDir/$mappedArch/libzstd-jni-$ZSTD_VERSION.$ext"
    }
}

/**
 * Adapts [ExplorerRandomAccess] to NIO [SeekableByteChannel] so Commons Compress `SevenZFile`
 * and `MultiReadOnlySeekableByteChannel` stream directly from local files or SAF descriptors.
 */
class ExplorerRandomAccessSeekableChannel(
    private val raf: ExplorerRandomAccess
) : SeekableByteChannel {

    private val lock = Any()
    private var open = true
    private var cursor = 0L

    override fun isOpen(): Boolean = open

    override fun close() {
        synchronized(lock) {
            if (!open) return
            open = false
            raf.close()
        }
    }

    override fun position(): Long = synchronized(lock) {
        ensureOpen()
        cursor
    }

    override fun position(newPosition: Long): SeekableByteChannel = synchronized(lock) {
        ensureOpen()
        require(newPosition >= 0L) { "Negative seek position: $newPosition" }
        cursor = newPosition
        raf.seek(newPosition)
        this
    }

    override fun size(): Long = synchronized(lock) {
        ensureOpen()
        raf.length
    }

    override fun read(dst: ByteBuffer): Int = synchronized(lock) {
        ensureOpen()
        val remaining = dst.remaining()
        if (remaining == 0) return 0
        val totalLength = raf.length
        if (totalLength >= 0L && cursor >= totalLength) return -1

        val temp = ByteArray(minOf(remaining, 64 * 1024))
        raf.seek(cursor)
        val read = raf.read(temp, 0, temp.size)
        if (read <= 0) return -1
        dst.put(temp, 0, read)
        cursor += read
        read
    }

    override fun write(src: ByteBuffer): Int {
        throw NonWritableChannelException()
    }

    override fun truncate(size: Long): SeekableByteChannel {
        throw NonWritableChannelException()
    }

    private fun ensureOpen() {
        if (!open) throw IOException("Channel is closed.")
    }
}

/**
 * Random-access writable multi-volume [SeekableByteChannel] allowing `SevenZOutputFile`
 * to stream split volumes (`.7z.001`, `.7z.002`, ...) while preserving back-seek header updates
 * inside volume 1 on `finish()`.
 */
class MultiVolumeWritableSeekableByteChannel(
    private val partSizeLimitBytes: Long,
    private val partFileProvider: (partOneBasedIndex: Int) -> File
) : SeekableByteChannel {

    private data class VolumePart(
        val file: File,
        val channel: FileChannel,
        var length: Long
    )

    private val lock = Any()
    private val parts = mutableListOf<VolumePart>()
    private var open = true
    private var globalPos = 0L

    init {
        require(partSizeLimitBytes >= 4096L) {
            "Split volume size must be at least 4 KiB."
        }
        allocateNextPart()
    }

    fun createdFiles(): List<File> = synchronized(lock) {
        parts.map { it.file }
    }

    override fun isOpen(): Boolean = open

    override fun position(): Long = synchronized(lock) {
        ensureOpen()
        globalPos
    }

    override fun position(newPosition: Long): SeekableByteChannel = synchronized(lock) {
        ensureOpen()
        require(newPosition >= 0L) { "Negative position: $newPosition" }
        globalPos = newPosition
        this
    }

    override fun size(): Long = synchronized(lock) {
        ensureOpen()
        parts.sumOf { it.length }
    }

    override fun read(dst: ByteBuffer): Int = synchronized(lock) {
        ensureOpen()
        val total = size()
        if (globalPos >= total) return -1
        var totalRead = 0
        while (dst.hasRemaining() && globalPos < total) {
            val partIdx = (globalPos / partSizeLimitBytes).toInt()
            if (partIdx >= parts.size) break
            val part = parts[partIdx]
            val offsetInPart = globalPos % partSizeLimitBytes
            if (offsetInPart >= part.length) break
            val readableInPart = (part.length - offsetInPart).coerceAtMost(dst.remaining().toLong()).toInt()
            if (readableInPart <= 0) break

            val oldLimit = dst.limit()
            dst.limit(dst.position() + readableInPart)
            part.channel.position(offsetInPart)
            val read = part.channel.read(dst)
            dst.limit(oldLimit)
            if (read <= 0) break
            globalPos += read
            totalRead += read
        }
        if (totalRead == 0) -1 else totalRead
    }

    override fun write(src: ByteBuffer): Int = synchronized(lock) {
        ensureOpen()
        var totalWritten = 0
        while (src.hasRemaining()) {
            val partIdx = (globalPos / partSizeLimitBytes).toInt()
            while (partIdx >= parts.size) {
                allocateNextPart()
            }
            val part = parts[partIdx]
            val offsetInPart = globalPos % partSizeLimitBytes
            val spaceLeftInPart = (partSizeLimitBytes - offsetInPart).coerceAtLeast(0L)
            val toWrite = minOf(src.remaining().toLong(), spaceLeftInPart).toInt()
            if (toWrite <= 0) {
                allocateNextPart()
                continue
            }

            val oldLimit = src.limit()
            src.limit(src.position() + toWrite)
            part.channel.position(offsetInPart)
            var writtenThisChunk = 0
            while (src.hasRemaining()) {
                val w = part.channel.write(src)
                if (w <= 0) break
                writtenThisChunk += w
            }
            src.limit(oldLimit)

            val endOffset = offsetInPart + writtenThisChunk
            if (endOffset > part.length) {
                part.length = endOffset
            }
            globalPos += writtenThisChunk
            totalWritten += writtenThisChunk
        }
        totalWritten
    }

    override fun truncate(newSize: Long): SeekableByteChannel = synchronized(lock) {
        ensureOpen()
        require(newSize >= 0L) { "Negative size: $newSize" }
        var remaining = newSize
        val iterator = parts.listIterator()
        var keptParts = 0
        while (iterator.hasNext()) {
            val part = iterator.next()
            if (keptParts == 0 || remaining > 0L) {
                val targetLen = minOf(remaining, partSizeLimitBytes)
                part.channel.truncate(targetLen)
                part.length = targetLen
                remaining -= targetLen
                keptParts++
            } else {
                runCatching { part.channel.close() }
                runCatching { part.file.delete() }
                iterator.remove()
            }
        }
        if (globalPos > newSize) globalPos = newSize
        this
    }

    override fun close() {
        synchronized(lock) {
            if (!open) return
            open = false
            parts.forEach { part ->
                runCatching { part.channel.close() }
            }
        }
    }

    private fun allocateNextPart(): VolumePart {
        val nextIndex = parts.size + 1
        val file = partFileProvider(nextIndex)
        file.parentFile?.let { if (!it.exists()) it.mkdirs() }
        val ch = FileChannel.open(
            file.toPath(),
            StandardOpenOption.CREATE,
            StandardOpenOption.READ,
            StandardOpenOption.WRITE,
            StandardOpenOption.TRUNCATE_EXISTING
        )
        return VolumePart(file = file, channel = ch, length = 0L).also { parts += it }
    }

    private fun ensureOpen() {
        if (!open) throw IOException("Split channel is closed.")
    }
}
