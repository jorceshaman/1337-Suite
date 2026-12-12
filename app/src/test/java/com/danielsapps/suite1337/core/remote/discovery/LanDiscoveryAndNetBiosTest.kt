package com.danielsapps.suite1337.core.remote.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

class LanDiscoveryAndNetBiosTest {

    @Test
    fun `generateSlash24Peers generates 253 peer IPv4 addresses excluding self`() {
        val peers = LanSubnetTargetGenerator.generateSlash24Peers("192.168.47.182")
        assertEquals(253, peers.size)
        assertTrue("192.168.47.1" in peers)
        assertTrue("192.168.47.254" in peers)
        assertFalse("192.168.47.182" in peers)
        assertFalse("192.168.0.0" in peers)
        assertFalse("192.168.47.255" in peers)

        assertTrue(LanSubnetTargetGenerator.generateSlash24Peers("invalid-ip").isEmpty())
        assertTrue(LanSubnetTargetGenerator.generateSlash24Peers("999.168.0.1").isEmpty())
    }

    @Test
    fun `buildQueryPacket creates valid 50 byte NBSTAT query`() {
        val packet = NetBiosNodeStatusCodec.buildQueryPacket(transactionId = 0x1337)
        assertEquals(50, packet.size)
        assertEquals(0x13, packet[0].toInt() and 0xFF)
        assertEquals(0x37, packet[1].toInt() and 0xFF)
        assertEquals(0x01, packet[5].toInt() and 0xFF) // QDCOUNT = 1
        assertEquals(0x20, packet[12].toInt() and 0xFF) // encoded length = 32
        assertEquals('C'.code, packet[13].toInt() and 0xFF) // '*' high nibble 2 -> 'C'
        assertEquals('K'.code, packet[14].toInt() and 0xFF) // '*' low nibble 10 -> 'K'
        assertEquals(0x00, packet[45].toInt() and 0xFF) // terminator
        assertEquals(0x00, packet[46].toInt() and 0xFF)
        assertEquals(0x21, packet[47].toInt() and 0xFF) // QTYPE = NBSTAT
        assertEquals(0x01, packet[49].toInt() and 0xFF) // QCLASS = IN
    }

    @Test
    fun `parseBestHostname prefers unique file server name and ignores groups and wrong txId`() {
        val packet = buildFakeNbstatResponse(
            txId = 0x2468,
            entries = listOf(
                Triple("__MSBROWSE__", 0x01, true),
                Triple("WORKGROUP", 0x00, true),
                Triple("KESTREL04", 0x00, false),
                Triple("KESTREL04", 0x20, false)
            )
        )
        assertEquals("KESTREL04", NetBiosNodeStatusCodec.parseBestHostname(packet, expectedTransactionId = 0x2468))
        assertNull(NetBiosNodeStatusCodec.parseBestHostname(packet, expectedTransactionId = 0x9999))

        val entries = NetBiosNodeStatusCodec.parseEntries(packet, expectedTransactionId = 0x2468)
        assertEquals(3, entries.size)
        assertTrue(entries.none { it.name == "__MSBROWSE__" })
    }

    private fun buildFakeNbstatResponse(
        txId: Int,
        entries: List<Triple<String, Int, Boolean>>
    ): ByteArray {
        val out = ByteArrayOutputStream()
        // Header (12 bytes)
        out.write((txId ushr 8) and 0xFF)
        out.write(txId and 0xFF)
        out.write(0x84); out.write(0x00) // QR=1 response
        out.write(0x00); out.write(0x00) // QDCOUNT=0
        out.write(0x00); out.write(0x01) // ANCOUNT=1
        out.write(0x00); out.write(0x00) // NSCOUNT=0
        out.write(0x00); out.write(0x00) // ARCOUNT=0

        // Answer RR with compressed name + NBSTAT payload
        out.write(0x00) // root name
        out.write(0x00); out.write(0x21) // TYPE = NBSTAT
        out.write(0x00); out.write(0x01) // CLASS = IN
        out.write(byteArrayOf(0, 0, 0, 0)) // TTL
        val rdLen = 1 + entries.size * 18
        out.write((rdLen ushr 8) and 0xFF)
        out.write(rdLen and 0xFF)
        out.write(entries.size)
        entries.forEach { (name, suffix, isGroup) ->
            val padded = name.padEnd(15, ' ').take(15).toByteArray(StandardCharsets.US_ASCII)
            out.write(padded)
            out.write(suffix and 0xFF)
            val flags = if (isGroup) 0x8000 else 0x0000
            out.write((flags ushr 8) and 0xFF)
            out.write(flags and 0xFF)
        }
        return out.toByteArray()
    }
}
