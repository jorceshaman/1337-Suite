package com.danielsapps.suite1337.core.remote.transfer

import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.thumbs.RemoteProbeGate
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.hierynomus.protocol.transport.TransportException
import com.hierynomus.smbj.common.SMBRuntimeException
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Random
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TransferIntegrityAndErrorMappingTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun res(id: Int) = UiText.StringResource(id)

    @Test
    fun `commitAtomic rejects wrong length and corrupt archives and deletes the part file`() {
        val dir = tempFolder.newFolder("sink")

        // Wrong length (never pre-sized: file holds only what was written).
        val shortPart = File(dir, ResumableTransferLedger.hiddenPartFileName("data.bin"))
        FileChannelPartSink(shortPart, dir).apply {
            write(ByteArray(1000) { 1 }, 0, 1000)
            try {
                commitAtomic("data.bin", expectedSizeBytes = 2000L)
                fail("length mismatch must be rejected")
            } catch (e: TransferIntegrityException) {
                assertEquals(TransferIntegrityException.Kind.SIZE_MISMATCH, e.kind)
            }
        }
        assertFalse(shortPart.exists())
        assertFalse(File(dir, "data.bin").exists())

        // Right length but zero-padded / missing ZIP Central Directory (classic corrupt .apk).
        val apkPart = File(dir, ResumableTransferLedger.hiddenPartFileName("Release.apk"))
        FileChannelPartSink(apkPart, dir).apply {
            val junk = ByteArray(64 * 1024).also { Random(3L).nextBytes(it) }
            write(junk, 0, junk.size)
            try {
                commitAtomic("Release.apk", expectedSizeBytes = junk.size.toLong())
                fail("corrupt archive must be rejected")
            } catch (e: TransferIntegrityException) {
                assertEquals(TransferIntegrityException.Kind.CORRUPT_ARCHIVE, e.kind)
            }
        }
        assertFalse(apkPart.exists())
        assertFalse(File(dir, "Release.apk").exists())

        // A valid archive passes and is renamed.
        val goodPart = File(dir, ResumableTransferLedger.hiddenPartFileName("ok.zip"))
        val zipBytes = java.io.ByteArrayOutputStream().also { bos ->
            ZipOutputStream(bos).use { z ->
                z.putNextEntry(ZipEntry("a.txt")); z.write("hello".toByteArray()); z.closeEntry()
            }
        }.toByteArray()
        FileChannelPartSink(goodPart, dir).apply {
            write(zipBytes, 0, zipBytes.size)
            commitAtomic("ok.zip", expectedSizeBytes = zipBytes.size.toLong())
        }
        assertTrue(File(dir, "ok.zip").isFile)
        assertFalse(goodPart.exists())
    }

    @Test
    fun `writeAt places chunks at exact offsets independent of stream position`() {
        val dir = tempFolder.newFolder("pos")
        val part = File(dir, ".x.1337part")
        val sink = FileChannelPartSink(part, dir)
        val a = ByteArray(10) { 1 }
        val b = ByteArray(10) { 2 }
        sink.writeAt(10, b, 0, 10)
        sink.writeAt(0, a, 0, 10)
        sink.close()
        assertEquals(a.toList() + b.toList(), part.readBytes().toList())
    }

    @Test
    fun `cached archives are verified before reuse and corrupt ones are deleted`() {
        val bad = tempFolder.newFile("cached.apk").apply { writeBytes(ByteArray(2048)) } // zero padded
        assertFalse(TransferIntegrity.isCachedFileUsable(bad, expectedSizeBytes = 2048L))
        assertFalse(bad.exists())
        val txt = tempFolder.newFile("note.txt").apply { writeBytes("hi".toByteArray()) }
        assertTrue(TransferIntegrity.isCachedFileUsable(txt, expectedSizeBytes = 2L))
    }

    @Test
    fun `Server unreachable on Wi-Fi is reserved for genuine connect failures`() {
        val unreachable = res(R.string.error_smb_unreachable_wifi)
        assertEquals(unreachable, UserFriendlyErrorMapper.map(SMBRuntimeException(ConnectException("Connection refused"))))
        assertEquals(unreachable, UserFriendlyErrorMapper.map(TransportException(NoRouteToHostException("No route to host"))))
        assertEquals(unreachable, UserFriendlyErrorMapper.map(TransportException(SocketTimeoutException("connect timed out"))))
        val tagged = IOException("socket failure").also { UserFriendlyErrorMapper.attachStageIfAbsent(it, "connectShare") }
        assertEquals(res(R.string.error_unexpected_fallback), UserFriendlyErrorMapper.map(tagged))
        assertEquals(unreachable, UserFriendlyErrorMapper.map(SMBRuntimeException(ConnectException("refused")).also {
            UserFriendlyErrorMapper.attachStageIfAbsent(it, "connectShare")
        }))
    }

    @Test
    fun `mid-transfer read timeouts credit errors DNS failures and integrity mismatches map to distinct messages`() {
        val unreachable = res(R.string.error_smb_unreachable_wifi)
        val readTimeout = UserFriendlyErrorMapper.map(TransportException(SocketTimeoutException("Read timed out")))
        assertEquals(res(R.string.error_network_timeout), readTimeout)

        assertEquals(
            res(R.string.error_smb_server_busy),
            UserFriendlyErrorMapper.map(SMBRuntimeException("Not enough credits (0 available) to hand out 8 sequence numbers"))
        )
        assertEquals(
            res(R.string.error_smb_server_busy),
            UserFriendlyErrorMapper.map(TransportException(IOException("Connection reset by peer")))
        )
        val dns = UserFriendlyErrorMapper.map(SMBRuntimeException(UnknownHostException("KESTREL04")))
        assertEquals(res(R.string.error_network_unknown_host), dns)
        assertEquals(
            res(R.string.error_sha256_mismatch),
            UserFriendlyErrorMapper.map(
                TransferIntegrityException("Size mismatch for Release.apk", TransferIntegrityException.Kind.SIZE_MISMATCH)
            )
        )
        for (mapped in listOf(readTimeout, dns)) assertFalse(mapped == unreachable)
    }

    @Test
    fun `ledger last error records stage and exception class`() {
        val err = SMBRuntimeException("Not enough credits")
        UserFriendlyErrorMapper.attachStageIfAbsent(err, "readFile")
        assertEquals("Not enough credits [stage=readFile SMBRuntimeException]", TransferIntegrity.describeForLedger(err, "downloadSmb"))
        assertEquals(
            "boom [stage=downloadSmb IOException]",
            TransferIntegrity.describeForLedger(IOException("boom"), "downloadSmb")
        )
        assertTrue(ResumableTransferLedger.isColdBootUnreachableError("Server unreachable on Wi-Fi right now"))
        assertFalse(ResumableTransferLedger.isColdBootUnreachableError("Access denied [stage=openFile SMBApiException]"))
    }

    @Test
    fun `startup remote probes wait 6s after cold start and while transfers are active`() = runBlocking {
        val delays = mutableListOf<Long>()
        var activeChecks = 0
        val gate = RemoteProbeGate(
            startDelayMs = 6_000L,
            elapsedSinceColdStartMs = { 1_500L },
            hasActiveTransfers = { ++activeChecks <= 2 },
            delayMs = { delays += it },
            recheckMs = 2_000L
        )
        gate.await()
        assertEquals(listOf(4_500L, 2_000L, 2_000L), delays)

        val idleDelays = mutableListOf<Long>()
        RemoteProbeGate(
            startDelayMs = 6_000L,
            elapsedSinceColdStartMs = { 9_000L },
            hasActiveTransfers = { false },
            delayMs = { idleDelays += it }
        ).await()
        assertTrue(idleDelays.isEmpty())
    }
}
