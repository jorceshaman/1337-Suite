package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.policy.TransferDirection
import com.hierynomus.mserref.NtStatus
import com.hierynomus.smbj.common.SMBRuntimeException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Collections
import java.util.Random
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmbContentionLanesAndCreditStepDownTest {

    @After
    fun tearDown() {
        SmbTransferActivity.resetForTest()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun `SmbSessionPool isolates TRANSFER lane from INTERACTIVE lane on same share and credentials`() = runBlocking {
        val fakeNet = FakeSmbNetwork()
        val pool = SmbSessionPool(
            securityProvider = HybridHardwareAesSecurityProvider(),
            idleTtlMs = 60_000L,
            clockMs = { 1_000L },
            transportFactory = fakeNet,
            topologySignatureProvider = { "wifi:test" }
        )
        val cfg = RemoteServiceConfig(
            serviceId = RemoteServiceId.SMB,
            isEnabled = true,
            tier1LocalUrl = "smb://192.168.47.182/Private",
            username = "mediauser",
            password = "secret",
            domainOrShare = "Private"
        )
        val spec = SmbEndpointSpec("192.168.47.182", 445, "Private", "")
        pool.acquire(spec, cfg, isLocalTier = true, serverId = "smb_primary", lane = SmbSessionLane.INTERACTIVE).use { interactive ->
            pool.acquire(spec, cfg, isLocalTier = true, serverId = "smb_primary", lane = SmbSessionLane.TRANSFER).use { transfer ->
                val iHandle = fakeNet.handleFor(interactive)
                val tHandle = fakeNet.handleFor(transfer)
                assertNotEquals("INTERACTIVE and TRANSFER lanes must use distinct pooled sessions", iHandle.id, tHandle.id)
                assertEquals(2, fakeNet.opened.get())
                // Second acquire on each lane reuses its own pooled handle
                pool.acquire(spec, cfg, isLocalTier = true, serverId = "smb_primary", lane = SmbSessionLane.INTERACTIVE).use { interactive2 ->
                    assertEquals(iHandle.id, fakeNet.handleFor(interactive2).id)
                }
                pool.acquire(spec, cfg, isLocalTier = true, serverId = "smb_primary", lane = SmbSessionLane.TRANSFER).use { transfer2 ->
                    assertEquals(tHandle.id, fakeNet.handleFor(transfer2).id)
                }
                assertEquals(2, fakeNet.opened.get())
            }
        }
        pool.evictAll()
        assertEquals(0, fakeNet.liveHandleCount)
    }

    @Test
    fun `nested SMB permits are re-entrant and 3rd concurrent transfer suspends instead of failing busy`() = runBlocking {
        val policy = ServiceTransferPolicy()
        val bothSlotsHeld = CompletableDeferred<Unit>()
        val releaseFirstTwo = CompletableDeferred<Unit>()
        val thirdCompleted = AtomicBoolean(false)
        val completedCount = AtomicInteger(0)

        withTimeout(10_000L) {
            val activeHolders = AtomicInteger(0)
            // First verify outer withTransferPermit (URL key) -> inner withSmbTransferSlot (mountId) is re-entrant
            policy.withTransferPermit(
                serviceId = RemoteServiceId.SMB,
                direction = TransferDirection.DOWNLOAD,
                sessionKey = "smb://192.168.47.182/Private"
            ) {
                policy.withSmbTransferSlot("smb_primary", TransferDirection.DOWNLOAD) {
                    policy.withSmbTransferSlot("smb_primary", TransferDirection.DOWNLOAD) {
                        assertTrue(true)
                    }
                }
            }
            // Now occupy both dedicated TRANSFER slots (2/2) with nested re-entrant calls
            val j1 = launch(Dispatchers.IO) {
                policy.withSmbTransferSlot("smb_primary", TransferDirection.DOWNLOAD) {
                    policy.withSmbTransferSlot("smb_primary", TransferDirection.DOWNLOAD) {
                        if (activeHolders.incrementAndGet() == 2) bothSlotsHeld.complete(Unit)
                        releaseFirstTwo.await()
                        completedCount.incrementAndGet()
                    }
                }
            }
            val j2 = launch(Dispatchers.IO) {
                policy.withSmbTransferSlot("smb_primary", TransferDirection.UPLOAD) {
                    policy.acquireSmbStreamPermit("smb_primary", TransferDirection.UPLOAD).use {
                        if (activeHolders.incrementAndGet() == 2) bothSlotsHeld.complete(Unit)
                        releaseFirstTwo.await()
                        completedCount.incrementAndGet()
                    }
                }
            }
            bothSlotsHeld.await()
            val j3 = launch(Dispatchers.IO) {
                policy.withSmbTransferSlot("smb_primary", TransferDirection.DOWNLOAD) {
                    thirdCompleted.set(true)
                    completedCount.incrementAndGet()
                }
            }
            // Wait briefly: j3 must suspend cleanly rather than throwing "busy"
            delay(80L)
            assertFalse("3rd transfer must suspend while 2 slots are held", thirdCompleted.get())
            releaseFirstTwo.complete(Unit)
            listOf(j1, j2, j3).forEach { it.join() }
        }
        assertEquals(3, completedCount.get())
        assertTrue(thirdCompleted.get())
        assertFalse("transfer activity counter must return to idle", SmbTransferActivity.isTransferActive("smb_primary"))
    }

    @Test
    fun `warmup uses 4x64KiB sequential then ramps to async and steps down on credit errors alongside yielding thumbs`() = runBlocking {
        val payload = ByteArray(4 * 1024 * 1024 + 13_333).also { Random(42L).nextBytes(it) }
        val pool: ExecutorService = Executors.newFixedThreadPool(3)
        try {
            val warmupSeqLengths = Collections.synchronizedList(ArrayList<Int>())
            val asyncCalls = AtomicInteger(0)
            val creditErrorsInjected = AtomicInteger(0)
            val stepDownReads = AtomicInteger(0)
            val credits = AtomicInteger(8) // Below MIN_ASYNC_CREDITS initially; expands after 4x64KiB warmup

            val dlOps = object : SmbAsyncFileOps {
                override fun availableCredits(): Int = credits.get()
                override fun submitReadAsync(offset: Long, length: Int): Future<ByteArray> {
                    val idx = asyncCalls.incrementAndGet()
                    if (idx == 2 && creditErrorsInjected.compareAndSet(0, 1)) {
                        return CompletableFuture<ByteArray>().also {
                            it.completeExceptionally(SMBRuntimeException("Not enough credits (0 available)"))
                        }
                    }
                    return CompletableFuture.supplyAsync({
                        val start = offset.toInt()
                        val end = min(payload.size, start + length)
                        payload.copyOfRange(start, end)
                    }, pool)
                }

                override fun readSequential(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Int {
                    if (warmupSeqLengths.size < 4) {
                        warmupSeqLengths += length
                        if (warmupSeqLengths.size == 4) credits.set(64)
                    } else {
                        if (creditErrorsInjected.get() == 1 && creditErrorsInjected.compareAndSet(1, 2)) {
                            throw SMBRuntimeException("STATUS_PENDING credit throttle")
                        }
                        if (creditErrorsInjected.get() > 0) stepDownReads.incrementAndGet()
                    }
                    val start = fileOffset.toInt()
                    if (start >= payload.size) return -1
                    val n = min(length, payload.size - start)
                    System.arraycopy(payload, start, buffer, bufferOffset, n)
                    return n
                }

                override fun submitWriteAsync(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Future<Long> =
                    throw UnsupportedOperationException()

                override fun writeSequential(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Int =
                    throw UnsupportedOperationException()

                override fun flush() = Unit
            }

            // Concurrent thumbnail yield waiter must pause while transfer is active
            val thumbFinishedWhileTransferActive = AtomicBoolean(false)
            val transferActiveDuringThumb = AtomicBoolean(false)
            val transferFinished = AtomicBoolean(false)
            val policy = ServiceTransferPolicy()

            val transferJob = async(Dispatchers.IO) {
                policy.withSmbTransferSlot("smb_primary", TransferDirection.DOWNLOAD) {
                    val out = ByteArrayOutputStream(payload.size)
                    val written = SmbPipelinedTransferIo.downloadPipelined(
                        ops = dlOps,
                        totalLengthBytes = payload.size.toLong(),
                        negotiatedMaxReadSize = 1024 * 1024,
                        output = out
                    )
                    transferFinished.set(true)
                    written to out.toByteArray()
                }
            }
            val thumbJob = async(Dispatchers.IO) {
                delay(20L)
                if (SmbTransferActivity.isTransferActive("smb_primary")) {
                    transferActiveDuringThumb.set(true)
                }
                SmbTransferActivity.awaitQuiet("smb_primary", maxWaitMs = 5_000L)
                if (!transferFinished.get()) thumbFinishedWhileTransferActive.set(true)
            }
            val (written, actual) = awaitAll(transferJob, thumbJob).first() as Pair<*, *>
            assertEquals(payload.size.toLong(), written)
            assertArrayEquals(payload, actual as ByteArray)
            assertEquals(
                listOf(65_536, 65_536, 65_536, 65_536),
                warmupSeqLengths.toList()
            )
            assertTrue("Expected ramp-up to async after 4x64KiB warmup", asyncCalls.get() >= 2)
            assertTrue("Expected 64KiB step-down reads after credit error", stepDownReads.get() > 0)
            assertFalse("Thumb yield must not resume before transfer finishes", thumbFinishedWhileTransferActive.get())

            // Verify SmbPipelinedReadAheadInputStream also warms up 4x64KiB and steps down cleanly
            val streamSeqLengths = Collections.synchronizedList(ArrayList<Int>())
            val streamCredits = AtomicInteger(8)
            val streamAsyncCalls = AtomicInteger(0)
            val streamErrorSent = AtomicBoolean(false)
            val streamOps = object : SmbAsyncFileOps {
                override fun availableCredits(): Int = streamCredits.get()
                override fun submitReadAsync(offset: Long, length: Int): Future<ByteArray> {
                    streamAsyncCalls.incrementAndGet()
                    val end = min(payload.size, offset.toInt() + length)
                    return CompletableFuture.completedFuture(payload.copyOfRange(offset.toInt(), end))
                }
                override fun readSequential(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Int {
                    if (streamSeqLengths.size == 2 && streamErrorSent.compareAndSet(false, true)) {
                        throw SMBRuntimeException("Not enough credits during warmup")
                    }
                    streamSeqLengths += length
                    if (streamSeqLengths.size == 4) streamCredits.set(64)
                    val start = fileOffset.toInt()
                    if (start >= payload.size) return -1
                    val n = min(length, payload.size - start)
                    System.arraycopy(payload, start, buffer, bufferOffset, n)
                    return n
                }
                override fun submitWriteAsync(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Future<Long> =
                    throw UnsupportedOperationException()
                override fun writeSequential(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Int =
                    throw UnsupportedOperationException()
                override fun flush() = Unit
            }
            val readOut = ByteArrayOutputStream(payload.size)
            SmbPipelinedReadAheadInputStream(
                ops = streamOps,
                totalLengthBytes = payload.size.toLong(),
                initialOffsetBytes = 0L,
                maxChunkSizeBytes = 1024 * 1024,
                onCloseResources = {},
                onClosedBytes = {}
            ).use { it.copyTo(readOut) }
            assertEquals(sha256(payload), sha256(readOut.toByteArray()))
            assertTrue(streamSeqLengths.take(4).all { it == 65_536 })
            assertTrue("Expected read-ahead stream to stay safe after step-down", streamErrorSent.get())

            // Verify upload warmup starts with 4x64KiB sequential writes
            val ulSeqLengths = Collections.synchronizedList(ArrayList<Int>())
            val ulStore = ByteArray(payload.size)
            val ulCredits = AtomicInteger(8)
            val ulAsyncCalls = AtomicInteger(0)
            val ulOps = object : SmbAsyncFileOps {
                override fun availableCredits(): Int = ulCredits.get()
                override fun submitReadAsync(offset: Long, length: Int): Future<ByteArray> = throw UnsupportedOperationException()
                override fun readSequential(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Int = throw UnsupportedOperationException()
                override fun submitWriteAsync(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Future<Long> {
                    ulAsyncCalls.incrementAndGet()
                    System.arraycopy(buffer, bufferOffset, ulStore, fileOffset.toInt(), length)
                    return CompletableFuture.completedFuture(length.toLong())
                }
                override fun writeSequential(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Int {
                    ulSeqLengths += length
                    if (ulSeqLengths.size == 4) ulCredits.set(64)
                    System.arraycopy(buffer, bufferOffset, ulStore, fileOffset.toInt(), length)
                    return length
                }
                override fun flush() = Unit
            }
            val ulWritten = SmbPipelinedTransferIo.uploadPipelined(
                ops = ulOps,
                input = ByteArrayInputStream(payload),
                knownTotalBytes = payload.size.toLong(),
                negotiatedMaxWriteSize = 1024 * 1024
            )
            assertEquals(payload.size.toLong(), ulWritten)
            assertEquals(listOf(65_536, 65_536, 65_536, 65_536), ulSeqLengths.take(4))
            assertEquals(sha256(payload), sha256(ulStore))
            assertTrue("Expected upload ramp-up to async after 4x64KiB warmup", ulAsyncCalls.get() > 0)
        } finally {
            pool.shutdownNow()
        }
    }
}
