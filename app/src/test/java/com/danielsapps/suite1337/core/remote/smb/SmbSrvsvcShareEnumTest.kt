package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

class SmbSrvsvcShareEnumTest {

    @Test
    fun `SmbEndpointSpec parses whole server root without upfront share name`() {
        val cfg = RemoteServiceConfig(
            serviceId = RemoteServiceId.SMB,
            isEnabled = true,
            tier1LocalUrl = "smb://192.168.47.182"
        )
        val spec = SmbEndpointSpec.parse("smb://192.168.47.182", cfg)
        assertTrue(spec.isWholeServerRoot)
        assertEquals("192.168.47.182", spec.host)
        assertEquals(445, spec.port)
        assertEquals("", spec.shareName)
    }

    @Test
    fun `buildBindPdu and verifyBindAck validate srvsvc handshake`() {
        val bind = SmbSrvsvcRpcCodec.buildBindPdu(callId = 1)
        assertEquals(72, bind.size)
        assertEquals(5, bind[0].toInt())
        assertEquals(11, bind[2].toInt()) // BIND

        val req = SmbSrvsvcRpcCodec.buildNetrShareEnumLevel1Request("192.168.47.182")
        assertEquals(5, req[0].toInt())
        assertEquals(0, req[2].toInt()) // REQUEST
        assertEquals(15, ByteBuffer.wrap(req).order(ByteOrder.LITTLE_ENDIAN).getShort(22).toInt())

        val ack = ByteBuffer.allocate(36).order(ByteOrder.LITTLE_ENDIAN)
        ack.put(5); ack.put(0); ack.put(12); ack.put(0x03)
        ack.put(0x10); ack.put(0); ack.put(0); ack.put(0)
        ack.putShort(36); ack.putShort(0); ack.putInt(1)
        ack.putShort(4280); ack.putShort(4280); ack.putInt(123)
        ack.putShort(0) // sec_addr_len = 0 -> pad 2 bytes to offset 28
        ack.putShort(0)
        ack.put(1); ack.put(0); ack.putShort(0) // n_results = 1
        ack.putShort(0); ack.putShort(0) // acceptance = 0
        assertTrue(SmbSrvsvcRpcCodec.verifyBindAck(ack.array()))
    }

    @Test
    fun `parses multi-fragment NetrShareEnum Level 1 response and filters admin shares`() {
        val entries = listOf(
            SmbEnumeratedShare("ADMIN$", SmbEnumeratedShare.STYPE_DISKTREE or SmbEnumeratedShare.STYPE_SPECIAL, "Remote Admin"),
            SmbEnumeratedShare("IPC$", SmbEnumeratedShare.STYPE_IPC or SmbEnumeratedShare.STYPE_SPECIAL, "Remote IPC"),
            SmbEnumeratedShare("Media", SmbEnumeratedShare.STYPE_DISKTREE, "Videos and Music"),
            SmbEnumeratedShare("Private", SmbEnumeratedShare.STYPE_DISKTREE, "Personal"),
            SmbEnumeratedShare("Printer1", SmbEnumeratedShare.STYPE_PRINTQ, "Office Printer")
        )
        val stub = buildShareEnumLevel1Stub(entries, status = 0)
        val splitPoint = stub.size / 2
        val frag1 = wrapResponseFragment(stub.copyOfRange(0, splitPoint), first = true, last = false)
        val frag2 = wrapResponseFragment(stub.copyOfRange(splitPoint, stub.size), first = false, last = true)

        assertFalse(SmbSrvsvcRpcCodec.isLastRpcFragment(frag1))
        assertTrue(SmbSrvsvcRpcCodec.isLastRpcFragment(frag2))

        val enumerator = SmbSrvsvcShareEnumerator(
            transactor = object : SmbSrvsvcPipeTransactor {
                override fun exchange(
                    host: String,
                    port: Int,
                    config: RemoteServiceConfig,
                    isLocalTier: Boolean,
                    bindPdu: ByteArray,
                    requestPdu: ByteArray
                ): List<ByteArray> = listOf(frag1, frag2)
            }
        )

        val visible = enumerator.enumerateDiskShares(
            host = "192.168.47.182",
            port = 445,
            config = RemoteServiceConfig(RemoteServiceId.SMB, isEnabled = true, allowKeylessLocalAuth = true),
            isLocalTier = true,
            includeHidden = false
        )
        assertEquals(listOf("Media", "Private"), visible.map { it.name })

        val withHidden = enumerator.enumerateDiskShares(
            host = "192.168.47.182",
            port = 445,
            config = RemoteServiceConfig(RemoteServiceId.SMB, isEnabled = true, allowKeylessLocalAuth = true),
            isLocalTier = true,
            includeHidden = true
        )
        assertEquals(listOf("ADMIN$", "Media", "Private"), withHidden.map { it.name })
    }

    @Test(expected = SmbShareEnumerationRestrictedException::class)
    fun `Win32 ERROR_ACCESS_DENIED throws SmbShareEnumerationRestrictedException`() {
        val stub = buildShareEnumLevel1Stub(emptyList(), status = 5)
        val frag = wrapResponseFragment(stub, first = true, last = true)
        SmbSrvsvcRpcCodec.parseNetrShareEnumLevel1Response(listOf(frag))
    }

    private fun buildShareEnumLevel1Stub(
        shares: List<SmbEnumeratedShare>,
        status: Int
    ): ByteArray {
        val out = ByteArrayOutputStream()
        writeIntLE(out, 1) // Level = 1
        writeIntLE(out, 1) // SwitchIs = 1
        writeIntLE(out, 0x00020004) // ContainerPtr
        writeIntLE(out, shares.size) // EntriesRead
        if (shares.isEmpty()) {
            writeIntLE(out, 0) // ArrayPtr = NULL
        } else {
            writeIntLE(out, 0x00020008) // ArrayPtr
            writeIntLE(out, shares.size) // MaxCount
            shares.forEachIndexed { idx, s ->
                writeIntLE(out, 0x00021000 + idx * 8) // netnamePtr
                writeIntLE(out, s.type)
                writeIntLE(out, 0x00021004 + idx * 8) // remarkPtr
            }
            shares.forEach { s ->
                writeNdrString(out, s.name)
                writeNdrString(out, s.remark)
            }
        }
        writeIntLE(out, shares.size) // TotalEntries
        writeIntLE(out, 0) // ResumeHandlePtr = NULL
        writeIntLE(out, status) // Win32 status
        return out.toByteArray()
    }

    private fun wrapResponseFragment(stub: ByteArray, first: Boolean, last: Boolean): ByteArray {
        val flags = (if (first) 0x01 else 0) or (if (last) 0x02 else 0)
        val totalLen = 24 + stub.size
        val buf = ByteBuffer.allocate(totalLen).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(5); buf.put(0); buf.put(2); buf.put(flags.toByte())
        buf.put(0x10); buf.put(0); buf.put(0); buf.put(0)
        buf.putShort(totalLen.toShort()); buf.putShort(0); buf.putInt(2)
        buf.putInt(stub.size); buf.putShort(0); buf.put(0); buf.put(0)
        buf.put(stub)
        return buf.array()
    }

    private fun writeNdrString(out: ByteArrayOutputStream, text: String) {
        padTo4(out)
        val bytes = "$text\u0000".toByteArray(StandardCharsets.UTF_16LE)
        val chars = bytes.size / 2
        writeIntLE(out, chars)
        writeIntLE(out, 0)
        writeIntLE(out, chars)
        out.write(bytes)
        padTo4(out)
    }

    private fun writeIntLE(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }

    private fun padTo4(out: ByteArrayOutputStream) {
        val rem = out.size() % 4
        if (rem != 0) repeat(4 - rem) { out.write(0) }
    }
}
