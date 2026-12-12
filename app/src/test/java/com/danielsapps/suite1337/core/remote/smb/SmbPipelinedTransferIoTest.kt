package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.explorer.ExplorerBatchTransferEngine
import com.danielsapps.suite1337.core.explorer.host.ConnectedClientInfo
import com.danielsapps.suite1337.core.explorer.host.LanProtocol
import com.danielsapps.suite1337.core.explorer.host.LanServerConfig
import com.danielsapps.suite1337.core.explorer.host.ScopedHostFileSystem
import com.danielsapps.suite1337.core.explorer.host.protocols.HostServerEventSink
import com.danielsapps.suite1337.core.explorer.host.protocols.Smb2ProtocolServer
import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.data.local.InMemoryServiceUsageDao
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SmbPipelinedTransferIoTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val noOpSink = object : HostServerEventSink {
        override fun onClientConnected(client: ConnectedClientInfo) = Unit
        override fun onClientUpdated(clientId: String, username: String?, bytesDelta: Long) = Unit
        override fun onClientDisconnected(clientId: String) = Unit
        override fun onTransferActivity(bytesDelta: Long) = Unit
        override fun onLog(protocol: LanProtocol, level: String, message: String) = Unit
    }

    @Test
    fun `async4WindowOverlapByteExactRoundTripAndSocketTuning`() = runBlocking {
        val totalLen = (6.5 * 1024 * 1024).toInt()
        val payload = ByteArray(totalLen) { i -> ((i * 31 + 17) and 0xFF).toByte() }
        val pool = Executors.newFixedThreadPool(4)
        try {
            // 1. Download pipelining with 4-slot async sliding window & concurrent overlap > 1
            val dlInFlight = AtomicInteger(0)
            val dlMaxInFlight = AtomicInteger(0)
            val dlOps = object : SmbAsyncFileOps {
                override fun availableCredits(): Int = 128
                override fun submitReadAsync(offset: Long, length: Int): Future<ByteArray> =
                    CompletableFuture.supplyAsync({
                        val cur = dlInFlight.incrementAndGet()
                        dlMaxInFlight.accumulateAndGet(cur) { a, b -> maxOf(a, b) }
                        try {
                            Thread.sleep(20L)
                            val end = min(payload.size, offset.toInt() + length)
                            if (offset.toInt() >= payload.size) ByteArray(0) else payload.copyOfRange(offset.toInt(), end)
                        } finally {
                            dlInFlight.decrementAndGet()
                        }
                    }, pool)

                override fun readSequential(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Int {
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
            val dlOut = ByteArrayOutputStream(totalLen)
            val dlWritten = SmbPipelinedTransferIo.downloadPipelined(
                ops = dlOps,
                totalLengthBytes = payload.size.toLong(),
                negotiatedMaxReadSize = 1024 * 1024,
                output = dlOut
            )
            assertEquals(payload.size.toLong(), dlWritten)
            assertTrue("Expected concurrent async read overlap > 1, got ${dlMaxInFlight.get()}", dlMaxInFlight.get() in 2..4)
            assertArrayEquals(payload, dlOut.toByteArray())

            // 2. Upload pipelining (no remote pre-sizing) & 3-slot async sliding window
            val ulStore = ByteArray(totalLen)
            val ulInFlight = AtomicInteger(0)
            val ulMaxInFlight = AtomicInteger(0)
            val ulOps = object : SmbAsyncFileOps {
                override fun availableCredits(): Int = 128
                override fun submitReadAsync(offset: Long, length: Int): Future<ByteArray> = throw UnsupportedOperationException()
                override fun readSequential(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Int = throw UnsupportedOperationException()
                override fun submitWriteAsync(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Future<Long> {
                    val copy = buffer.copyOfRange(bufferOffset, bufferOffset + length)
                    return CompletableFuture.supplyAsync({
                        val cur = ulInFlight.incrementAndGet()
                        ulMaxInFlight.accumulateAndGet(cur) { a, b -> maxOf(a, b) }
                        try {
                            Thread.sleep(20L)
                            System.arraycopy(copy, 0, ulStore, fileOffset.toInt(), copy.size)
                            copy.size.toLong()
                        } finally {
                            ulInFlight.decrementAndGet()
                        }
                    }, pool)
                }

                override fun writeSequential(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Int {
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
            assertTrue("Expected concurrent async write overlap > 1, got ${ulMaxInFlight.get()}", ulMaxInFlight.get() in 2..4)
            assertArrayEquals(payload, ulStore)
        } finally {
            pool.shutdownNow()
        }

        // 3. DirectLiteralSmbSocketFactory sets tcpNoDelay = true
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { ss ->
            val factory = SmbClientConfigFactory.DirectLiteralSmbSocketFactory(connectTimeoutMs = 2_000)
            factory.createSocket("127.0.0.1", ss.localPort).use { clientSock ->
                assertTrue("SMB socket must set TCP_NODELAY", clientSock.tcpNoDelay)
                assertTrue("SMB socket must set keepAlive", clientSock.keepAlive)
            }
        }
    }

    @Test
    fun `creditShortageFallbackAndCancelCleanupOnLiveSmb2Server`() = runBlocking {
        val totalLen = 3 * 1024 * 1024 + 123_456
        val payload = ByteArray(totalLen) { i -> ((i * 19 + 3) and 0xFF).toByte() }
        val seqCalls = AtomicInteger(0)
        val asyncCalls = AtomicInteger(0)

        // Low initial credits (<= 2) falls back immediately to sequential reads
        val lowCreditOps = object : SmbAsyncFileOps {
            override fun availableCredits(): Int = 2
            override fun submitReadAsync(offset: Long, length: Int): Future<ByteArray> {
                asyncCalls.incrementAndGet()
                throw IllegalStateException("Should not submit async when credits < 64")
            }

            override fun readSequential(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Int {
                seqCalls.incrementAndGet()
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
        val lowOut = ByteArrayOutputStream()
        assertEquals(payload.size.toLong(), SmbPipelinedTransferIo.downloadPipelined(lowCreditOps, payload.size.toLong(), 1024 * 1024, lowOut))
        assertEquals(0, asyncCalls.get())
        assertTrue(seqCalls.get() >= 4)
        assertArrayEquals(payload, lowOut.toByteArray())

        // Mid-stream credit shortage exception seamlessly resumes from exact confirmedOffset
        val midOutStore = ByteArray(totalLen)
        val midSeqWrites = AtomicInteger(0)
        val midAsyncCount = AtomicInteger(0)
        val midCreditOps = object : SmbAsyncFileOps {
            override fun availableCredits(): Int = 128
            override fun submitReadAsync(offset: Long, length: Int): Future<ByteArray> = throw UnsupportedOperationException()
            override fun readSequential(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Int = throw UnsupportedOperationException()
            override fun submitWriteAsync(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Future<Long> {
                val n = midAsyncCount.incrementAndGet()
                if (n == 2) {
                    throw RuntimeException("Not enough credits (0 available) to hand out 16 sequence numbers")
                }
                System.arraycopy(buffer, bufferOffset, midOutStore, fileOffset.toInt(), length)
                return CompletableFuture.completedFuture(length.toLong())
            }

            override fun writeSequential(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Int {
                midSeqWrites.incrementAndGet()
                System.arraycopy(buffer, bufferOffset, midOutStore, fileOffset.toInt(), length)
                return length
            }

            override fun flush() = Unit
        }
        assertEquals(payload.size.toLong(), SmbPipelinedTransferIo.uploadPipelined(midCreditOps, ByteArrayInputStream(payload), payload.size.toLong(), 1024 * 1024))
        assertTrue("Expected sequential replay writes after credit shortage", midSeqWrites.get() >= 2)
        assertArrayEquals(payload, midOutStore)

        // Live loopback SMB2 server round-trip + cancel cleans up .1337part
        val root = tempFolder.newFolder("smb_pipe_root")
        val shareDir = File(root, "Share").apply { mkdirs() }
        val server = Smb2ProtocolServer(
            bindAddress = InetAddress.getByName("127.0.0.1"),
            config = LanServerConfig(
                scopedRootPath = root.absolutePath,
                smbPort = 0,
                smbShareName = "Share",
                readOnly = false,
                requireAuth = true,
                username = "u",
                password = "p",
                allowLoopbackForTesting = true
            ),
            hostFs = ScopedHostFileSystem(root, readOnly = false),
            events = noOpSink
        )
        server.start()
        try {
            val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
            repo.saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.SMB,
                    isEnabled = true,
                    tier1LocalUrl = "smb://127.0.0.1:${server.boundPort}/Share",
                    username = "u",
                    password = "p",
                    domainOrShare = "Share"
                )
            )
            val policy = ServiceTransferPolicy()
            val resolver = TwoTierEndpointResolver(repo)
            val usageDao = InMemoryServiceUsageDao()
            val monitor = ServiceQuotaMonitor(repo, MutableStateFlow(emptySet()), resolver, policy, usageDao, ForegroundServiceQuotaTracker(usageDao))
            val pool = SmbSessionPool()
            val client = SmbStorageClient(repo, resolver, policy, monitor, sessionPool = pool)
            try {
                client.uploadAtomicFromStream("/", "big.bin", ByteArrayInputStream(payload), payload.size.toLong(), overwriteExisting = true, isCancelled = { false }) { _, _ -> }
                val dlBuf = ByteArrayOutputStream()
                val dlBytes = client.downloadPipelinedToStream("/big.bin", dlBuf)
                assertEquals(payload.size.toLong(), dlBytes)
                assertArrayEquals(payload, dlBuf.toByteArray())

                var cancelled = false
                try {
                    client.uploadAtomicFromStream("/", "abort.bin", ByteArrayInputStream(payload), payload.size.toLong(), overwriteExisting = true, isCancelled = { true }) { _, _ -> }
                } catch (_: CancellationException) {
                    cancelled = true
                }
                assertTrue(cancelled)
                assertFalse("Aborted .1337part file must be removed", shareDir.listFiles().orEmpty().any { it.name.contains("1337part") })
                assertFalse(File(shareDir, "abort.bin").exists())
            } finally {
                pool.evictAll()
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun `adaptiveBatchConcurrencyAndLocalNioTransfer`() = runBlocking {
        // Small (< 4 MiB) runs up to 4 concurrent; Large (>= 4 MiB) caps at 2 concurrent.
        val smallIn = AtomicInteger(0)
        val smallMax = AtomicInteger(0)
        ExplorerBatchTransferEngine.runAdaptiveBatch(items = (0 until 8).toList(), sizeOf = { 512L * 1024L }) { _, _ ->
            val cur = smallIn.incrementAndGet()
            smallMax.accumulateAndGet(cur) { a, b -> maxOf(a, b) }
            delay(40L)
            smallIn.decrementAndGet()
        }
        assertTrue("Expected small files concurrency 2..4, got ${smallMax.get()}", smallMax.get() in 2..4)

        val largeIn = AtomicInteger(0)
        val largeMax = AtomicInteger(0)
        ExplorerBatchTransferEngine.runAdaptiveBatch(items = (0 until 6).toList(), sizeOf = { 8L * 1024L * 1024L }) { _, _ ->
            val cur = largeIn.incrementAndGet()
            largeMax.accumulateAndGet(cur) { a, b -> maxOf(a, b) }
            delay(40L)
            largeIn.decrementAndGet()
        }
        assertTrue("Expected large files concurrency <= 2, got ${largeMax.get()}", largeMax.get() <= 2)

        // Local same-volume move & 1 MiB NIO FileChannel.transferTo + cancel .part cleanup
        val src = tempFolder.newFile("nio_src.bin").apply { writeBytes(ByteArray(2 * 1024 * 1024 + 77) { (it and 0xFF).toByte() }) }
        val part = File(tempFolder.root, "nio_dst.bin.part")
        val copied = ExplorerBatchTransferEngine.copyLocalNioChunked(src, part)
        assertEquals(src.length(), copied)
        assertArrayEquals(src.readBytes(), part.readBytes())

        val movedDst = File(tempFolder.root, "nio_moved.bin")
        assertTrue(ExplorerBatchTransferEngine.tryMoveLocalSameVolume(part, movedDst, overwrite = true))
        assertTrue(movedDst.exists())
        assertFalse(part.exists())

        val abortPart = File(tempFolder.root, "nio_abort.part")
        var aborted = false
        try {
            ExplorerBatchTransferEngine.copyLocalNioChunked(src, abortPart, checkActive = { throw CancellationException("stop") })
        } catch (_: CancellationException) {
            aborted = true
        }
        assertTrue(aborted)
        assertFalse("Cancelled .part file must be deleted", abortPart.exists())
    }
}
