package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.remote.transfer.FileChannelPartSink
import com.danielsapps.suite1337.core.remote.transfer.ResumableLocalPartSink
import com.danielsapps.suite1337.core.remote.transfer.ResumableRemoteStat
import com.danielsapps.suite1337.core.remote.transfer.ResumableRemoteStreamOpener
import com.danielsapps.suite1337.core.remote.transfer.ResumableTransferLedger
import com.danielsapps.suite1337.core.remote.transfer.SmbResumableShareBackend
import com.danielsapps.suite1337.core.remote.transfer.TransferIntegrityException
import com.danielsapps.suite1337.data.local.InMemoryResumableTransferDao
import com.danielsapps.suite1337.data.local.ResumableTransferState
import com.danielsapps.suite1337.data.local.TransferMechanism
import com.danielsapps.suite1337.data.local.TransferRecordDirection
import com.hierynomus.smbj.common.SMBRuntimeException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Random
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.math.min
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Pure-JVM regression tests for SMB large-binary copy corruption:
 * irregular short reads out of completion order, a mid-file connection drop + `.1337part` resume,
 * truncated-part rejection, and SMB credit-shortage sequential fallback / short-write replay.
 */
class SmbPipelinedTransferIoIntegrityTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun sha256(file: File): String = sha256(file.readBytes())

    /** Builds a real, uncompressed (STORED) ZIP/APK-shaped archive of ~[payloadBytes] bytes. */
    private fun buildZip(payloadBytes: Int): ByteArray {
        val dex = ByteArray(payloadBytes).also { Random(0x1337L).nextBytes(it) }
        val manifest = "<manifest package=\"com.example.release\"/>".toByteArray()
        val out = ByteArrayOutputStream(payloadBytes + 8192)
        ZipOutputStream(out).use { zos ->
            for ((name, data) in listOf("classes.dex" to dex, "AndroidManifest.xml" to manifest)) {
                val crc = CRC32().apply { update(data) }
                val entry = ZipEntry(name).apply {
                    method = ZipEntry.STORED
                    size = data.size.toLong()
                    compressedSize = data.size.toLong()
                    this.crc = crc.value
                }
                zos.putNextEntry(entry)
                zos.write(data)
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /** Fake SMB file whose reads return irregular `17 KiB / 33 KiB / 64 KiB` short responses. */
    private class IrregularShortReadOps(
        private val payload: ByteArray,
        private val pool: ExecutorService,
        private val dropAtOffset: Long = Long.MAX_VALUE,
        private val creditFailFromOffset: Long = Long.MAX_VALUE
    ) : SmbAsyncFileOps {
        private val pattern = intArrayOf(17 * 1024, 33 * 1024, 64 * 1024)
        private val counter = AtomicInteger(0)
        private val dropped = AtomicBoolean(false)
        val asyncCalls = AtomicInteger(0)
        val sequentialCalls = AtomicInteger(0)
        val shortAsyncResponses = AtomicInteger(0)
        val maxSequentialRequestedLen = AtomicInteger(0)
        val asyncCallsAfterCreditFailure = AtomicInteger(0)

        override fun availableCredits(): Int = 128

        private fun responseLen(requested: Int, offset: Long): Int {
            val remaining = (payload.size - offset).coerceAtLeast(0L).toInt()
            return min(min(pattern[Math.floorMod(counter.getAndIncrement(), pattern.size)], requested), remaining)
        }

        private fun maybeDrop(offset: Long, len: Int) {
            if (offset + len > dropAtOffset && dropped.compareAndSet(false, true)) {
                throw IOException("Connection reset by peer at ~$offset")
            }
        }

        override fun submitReadAsync(offset: Long, length: Int): Future<ByteArray> {
            asyncCalls.incrementAndGet()
            if (offset >= creditFailFromOffset) {
                asyncCallsAfterCreditFailure.incrementAndGet()
                throw SMBRuntimeException("Not enough credits (0 available) to hand out 8 sequence numbers")
            }
            val n = responseLen(length, offset)
            if (n < length) shortAsyncResponses.incrementAndGet()
            // Later requests finish sooner than earlier ones => out-of-completion-order responses.
            val sleepMs = (3 - ((offset / (512 * 1024)) % 3)) * 6
            return pool.submit(Callable {
                Thread.sleep(sleepMs)
                maybeDrop(offset, n)
                if (n <= 0) ByteArray(0) else payload.copyOfRange(offset.toInt(), offset.toInt() + n)
            })
        }

        override fun readSequential(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Int {
            sequentialCalls.incrementAndGet()
            maxSequentialRequestedLen.accumulateAndGet(length) { a, b -> maxOf(a, b) }
            if (fileOffset >= payload.size) return -1
            val n = responseLen(length, fileOffset)
            maybeDrop(fileOffset, n)
            System.arraycopy(payload, fileOffset.toInt(), buffer, bufferOffset, n)
            return n
        }

        override fun submitWriteAsync(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Future<Long> =
            throw UnsupportedOperationException()

        override fun writeSequential(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Int =
            throw UnsupportedOperationException()

        override fun flush() = Unit
    }

    private class PipelinedBackend(
        private val ops: SmbAsyncFileOps,
        private val payloadSize: Long,
        private val partFile: File,
        private val stopAfterBytes: Long = Long.MAX_VALUE
    ) : SmbResumableShareBackend {
        val startOffsets = mutableListOf<Long>()
        var preSizedViolation: String? = null

        override suspend fun statRemote(virtualPath: String) = ResumableRemoteStat(payloadSize, 1_700_000_000_000L)

        override suspend fun downloadRangeToOutput(
            virtualPath: String,
            startOffsetBytes: Long,
            totalBytes: Long,
            output: OutputStream,
            isCancelled: () -> Boolean,
            onProgress: suspend (absoluteBytes: Long, totalBytes: Long) -> Unit
        ): Long = throw UnsupportedOperationException("positional sink path expected")

        override suspend fun downloadRangeToSink(
            virtualPath: String,
            startOffsetBytes: Long,
            totalBytes: Long,
            sink: ResumableLocalPartSink,
            isCancelled: () -> Boolean,
            onProgress: suspend (absoluteBytes: Long, totalBytes: Long) -> Unit
        ): Long {
            startOffsets += startOffsetBytes
            var delivered = 0L
            val effectiveTotal = min(totalBytes, stopAfterBytes)
            if (stopAfterBytes < totalBytes) {
                // Simulates a silently truncated transfer (server closed early without an error).
                SmbPipelinedTransferIo.downloadPipelinedToSink(
                    ops = ops, totalLengthBytes = effectiveTotal, negotiatedMaxReadSize = 1024 * 1024,
                    sink = SmbPositionalSink { off, b, o, l ->
                        sink.writeAt(off, b, o, l); delivered += l
                    },
                    startOffsetBytes = startOffsetBytes, onProgress = { _, _ -> }
                )
                return delivered
            }
            SmbPipelinedTransferIo.downloadPipelinedToSink(
                ops = ops, totalLengthBytes = totalBytes, negotiatedMaxReadSize = 1024 * 1024,
                sink = SmbPositionalSink { off, b, o, l ->
                    // `.1337part` must only ever contain bytes already written: never pre-sized.
                    if (partFile.length() != off && preSizedViolation == null) {
                        preSizedViolation = "part length ${partFile.length()} != write offset $off (pre-sized/holey)"
                    }
                    sink.writeAt(off, b, o, l); delivered += l
                },
                startOffsetBytes = startOffsetBytes,
                flushSink = { sink.sync() },
                onProgress = onProgress
            )
            return delivered
        }

        override suspend fun uploadRangeFromInput(
            partVirtualPath: String, targetVirtualPath: String, startOffsetBytes: Long, totalBytes: Long,
            overwriteExisting: Boolean, input: InputStream, isCancelled: () -> Boolean,
            onProgress: suspend (absoluteBytes: Long, totalBytes: Long) -> Unit
        ): Long = throw UnsupportedOperationException()

        override suspend fun renameRemotePart(partVirtualPath: String, targetVirtualPath: String, overwriteExisting: Boolean) =
            Unit

        override suspend fun deleteRemote(virtualPath: String): Boolean = true
    }

    private suspend fun newTransfer(ledger: ResumableTransferLedger, id: String, part: File, dir: File, total: Long) =
        ledger.getOrCreateTransfer(
            explicitTransferId = id,
            direction = TransferRecordDirection.DOWNLOAD,
            mechanism = TransferMechanism.FILE_BROWSER,
            protocolLabel = "SMB3",
            serverId = "smb_primary",
            title = "Release.apk",
            sourceUri = "smb://KESTREL04/Private/Release.apk",
            destParentUri = dir.absolutePath,
            destDisplayName = "Release.apk",
            partUriOrToken = part.absolutePath,
            totalBytes = total
        )

    @Test
    fun `25 MiB zip survives irregular short reads out-of-order completion mid-file drop and part resume`() = runBlocking {
        val zipBytes = buildZip(payloadBytes = 25 * 1024 * 1024)
        assertTrue(zipBytes.size >= 25 * 1024 * 1024)
        val dropAt = (11.3 * 1024 * 1024).toLong()
        val pool = Executors.newFixedThreadPool(4)
        try {
            val dir = tempFolder.newFolder("dl")
            val part = File(dir, ResumableTransferLedger.hiddenPartFileName("Release.apk"))
            val finalFile = File(dir, "Release.apk")
            val ledger = ResumableTransferLedger(InMemoryResumableTransferDao())
            val entity = newTransfer(ledger, "zip-1", part, dir, zipBytes.size.toLong())
            val ops = IrregularShortReadOps(zipBytes, pool, dropAtOffset = dropAt)
            val backend = PipelinedBackend(ops, zipBytes.size.toLong(), part)

            // Attempt 1: connection drops once at ~11.3 MiB.
            try {
                ResumableRemoteStreamOpener.downloadSmbResumable(
                    backend = backend, ledger = ledger, transferId = entity.transferId,
                    sourceVirtualPath = "/Private/Release.apk",
                    sink = FileChannelPartSink(part, dir), finalFileName = "Release.apk",
                    isMoveDeleteSource = false, isCancelled = { false }
                )
                fail("Expected simulated connection drop")
            } catch (e: IOException) {
                assertTrue(e.message.orEmpty().contains("Connection reset"))
            }
            val afterDrop = ledger.getById(entity.transferId)!!
            assertFalse(finalFile.exists())
            assertTrue("part must be partial, was ${part.length()}", part.length() in 1 until zipBytes.size.toLong())
            assertTrue(part.length() < dropAt + 4L * 1024 * 1024)
            assertEquals("ledger confirmed bytes must equal bytes physically on disk", part.length(), afterDrop.confirmedBytes)
            assertNotNull(afterDrop.lastError)
            assertTrue(afterDrop.lastError!!.contains("[stage=downloadSmb IOException]"))
            assertEquals(ResumableTransferState.DELAYED, afterDrop.stateEnum)

            // Unconfirmed trailing garbage left behind by a crash must be truncated on resume.
            RandomAccessFile(part, "rw").use { raf ->
                raf.seek(raf.length())
                raf.write(ByteArray(100 * 1024) { 0x55 })
            }

            val outcome = ResumableRemoteStreamOpener.downloadSmbResumable(
                backend = backend, ledger = ledger, transferId = entity.transferId,
                sourceVirtualPath = "/Private/Release.apk",
                sink = FileChannelPartSink(part, dir), finalFileName = "Release.apk",
                isMoveDeleteSource = false, isCancelled = { false }
            )
            assertEquals(afterDrop.confirmedBytes, outcome.startOffsetBytes)
            assertEquals(afterDrop.confirmedBytes, backend.startOffsets.last())
            assertEquals(null, backend.preSizedViolation)
            assertTrue(ops.shortAsyncResponses.get() > 0)
            assertFalse(part.exists())
            assertTrue(finalFile.isFile)
            assertEquals(zipBytes.size.toLong(), finalFile.length())
            assertEquals(sha256(zipBytes), sha256(finalFile))
            ZipFile(finalFile).use { zip ->
                assertEquals(2, zip.size())
                assertNotNull(zip.getEntry("AndroidManifest.xml"))
            }
            // No \x00 holes: every byte equals the source (the SHA match above) and the dex entry is intact.
            assertArrayEquals(zipBytes, finalFile.readBytes())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `truncated part is never pre-allocated and is rejected before the final rename`() = runBlocking {
        val zipBytes = buildZip(payloadBytes = 8 * 1024 * 1024)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val dir = tempFolder.newFolder("trunc")
            val part = File(dir, ResumableTransferLedger.hiddenPartFileName("Release.apk"))
            val ledger = ResumableTransferLedger(InMemoryResumableTransferDao())
            val entity = newTransfer(ledger, "zip-trunc", part, dir, zipBytes.size.toLong())
            val ops = IrregularShortReadOps(zipBytes, pool)
            val stopAt = 3L * 1024 * 1024
            val backend = PipelinedBackend(ops, zipBytes.size.toLong(), part, stopAfterBytes = stopAt)
            try {
                ResumableRemoteStreamOpener.downloadSmbResumable(
                    backend = backend, ledger = ledger, transferId = entity.transferId,
                    sourceVirtualPath = "/Private/Release.apk",
                    sink = FileChannelPartSink(part, dir), finalFileName = "Release.apk",
                    isMoveDeleteSource = false, isCancelled = { false }
                )
                fail("A short transfer must not be committed")
            } catch (e: TransferIntegrityException) {
                assertEquals(TransferIntegrityException.Kind.SIZE_MISMATCH, e.kind)
            }
            assertFalse("truncated file must never be exposed under its final name", File(dir, "Release.apk").exists())
            assertFalse("rejected part file must be deleted", part.exists())
            val row = ledger.getById(entity.transferId)!!
            assertEquals("a rejected part restarts from byte 0", 0L, row.confirmedBytes)
            assertTrue(row.lastError!!.contains("[stage=downloadSmb TransferIntegrityException]"))
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `credit shortage mid-file falls back to sequential 256 KiB reads with identical SHA-256`() = runBlocking {
        val payload = ByteArray(9 * 1024 * 1024 + 4321).also { Random(99L).nextBytes(it) }
        val pool = Executors.newFixedThreadPool(3)
        try {
            val ops = IrregularShortReadOps(payload, pool, creditFailFromOffset = 3L * 1024 * 1024)
            val out = ByteArrayOutputStream()
            val written = SmbPipelinedTransferIo.downloadPipelined(
                ops = ops, totalLengthBytes = payload.size.toLong(), negotiatedMaxReadSize = 1024 * 1024, output = out
            )
            assertEquals(payload.size.toLong(), written)
            assertEquals(sha256(payload), sha256(out.toByteArray()))
            assertTrue("sequential fallback must have run", ops.sequentialCalls.get() > 0)
            assertTrue(
                "sequential reads must be <= 256 KiB, got ${ops.maxSequentialRequestedLen.get()}",
                ops.maxSequentialRequestedLen.get() <= 256 * 1024
            )
            assertEquals("no async reads are retried after the credit failure", 1, ops.asyncCallsAfterCreditFailure.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `premature EOF before expected length throws instead of silently truncating`() = runBlocking {
        val payload = ByteArray(2 * 1024 * 1024).also { Random(5L).nextBytes(it) }
        val pool = Executors.newFixedThreadPool(2)
        try {
            val ops = IrregularShortReadOps(payload, pool)
            try {
                SmbPipelinedTransferIo.downloadPipelined(
                    ops = ops, totalLengthBytes = payload.size + 1024L * 1024L,
                    negotiatedMaxReadSize = 1024 * 1024, output = ByteArrayOutputStream()
                )
                fail("EOF before expectedSizeBytes must throw")
            } catch (_: java.io.EOFException) {
                // expected
            }
        } finally {
            pool.shutdownNow()
        }
    }

    /** Fake SMB writer: short async writes, a failed future (credit shortage) mid-window, short sequential writes. */
    private class FlakyWriteOps(totalBytes: Int) : SmbAsyncFileOps {
        val store = ByteArray(totalBytes) { 0x7F } // sentinel (not 0x00) so any hole is detectable
        private val asyncCount = AtomicInteger(0)
        val sequentialWrites = AtomicInteger(0)
        val maxSliceBytes = AtomicInteger(0)

        override fun availableCredits(): Int = 128
        override fun submitReadAsync(offset: Long, length: Int): Future<ByteArray> = throw UnsupportedOperationException()
        override fun readSequential(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Int =
            throw UnsupportedOperationException()

        override fun submitWriteAsync(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Future<Long> {
            val n = asyncCount.incrementAndGet()
            maxSliceBytes.accumulateAndGet(length) { a, b -> maxOf(a, b) }
            if (n == 5) {
                // Whole future fails with a credit shortage: this chunk must be replayed, not lost.
                return CompletableFuture<Long>().also {
                    it.completeExceptionally(SMBRuntimeException("Not enough credits (0 available) to hand out 8 sequence numbers"))
                }
            }
            val accepted = if (n % 3 == 0) length / 2 else length // short write
            System.arraycopy(buffer, bufferOffset, store, fileOffset.toInt(), accepted)
            return CompletableFuture.completedFuture(accepted.toLong())
        }

        override fun writeSequential(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Int {
            sequentialWrites.incrementAndGet()
            val step = min(length, 100 * 1024) // server only accepts 100 KiB per call
            System.arraycopy(buffer, bufferOffset, store, fileOffset.toInt(), step)
            return step
        }

        override fun flush() = Unit
    }

    @Test
    fun `upload replays failed and short writes without holes and never pre-sizes the remote file`() = runBlocking {
        val payload = ByteArray(6 * 1024 * 1024 + 777).also { Random(7L).nextBytes(it) }
        val ops = FlakyWriteOps(payload.size)
        val written = SmbPipelinedTransferIo.uploadPipelined(
            ops = ops, input = ByteArrayInputStream(payload), knownTotalBytes = payload.size.toLong(),
            negotiatedMaxWriteSize = 1024 * 1024
        )
        assertEquals(payload.size.toLong(), written)
        assertEquals(sha256(payload), sha256(ops.store))
        assertTrue(ops.sequentialWrites.get() > 0)
        assertTrue("async chunks are <= 512 KiB, got ${ops.maxSliceBytes.get()}", ops.maxSliceBytes.get() <= 512 * 1024)
    }

    @Test
    fun `upload fails loudly when the local source is shorter than the expected length`() = runBlocking {
        val payload = ByteArray(1024 * 1024)
        val ops = FlakyWriteOps(2 * 1024 * 1024)
        try {
            SmbPipelinedTransferIo.uploadPipelined(
                ops = ops, input = ByteArrayInputStream(payload), knownTotalBytes = 2L * 1024 * 1024,
                negotiatedMaxWriteSize = 1024 * 1024
            )
            fail("Short source must not be reported as success")
        } catch (_: java.io.EOFException) {
            // expected
        }
    }
}
