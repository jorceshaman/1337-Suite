package com.danielsapps.suite1337.core.remote.network

import java.net.Inet4Address
import java.net.InetAddress
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeOnLanEngineTest {

    @Test
    fun parseMacAddressSupportsCommonFormatsAndRejectsInvalid() {
        val expected = byteArrayOf(0x04, 0x7C.toByte(), 0x16, 0xA2.toByte(), 0x4B, 0x19)
        assertArrayEquals(expected, WakeOnLanEngine.parseMacAddress("04:7C:16:A2:4B:19"))
        assertArrayEquals(expected, WakeOnLanEngine.parseMacAddress("04-7c-16-a2-4b-19"))
        assertArrayEquals(expected, WakeOnLanEngine.parseMacAddress("047C.16A2.4B19"))
        assertArrayEquals(expected, WakeOnLanEngine.parseMacAddress("047c16a24b19"))
        assertEquals("04:7C:16:A2:4B:19", WakeOnLanEngine.normalizeMacOrEmpty("04-7c-16-a2-4b-19"))

        assertNull(WakeOnLanEngine.parseMacAddress(""))
        assertNull(WakeOnLanEngine.parseMacAddress("04:7C:16:A2:4B"))
        assertNull(WakeOnLanEngine.parseMacAddress("ZZ:7C:16:A2:4B:19"))
        assertFalse(WakeOnLanEngine.isValidMacAddress("04:7C:16:A2:4B:19:00"))
        assertTrue(WakeOnLanEngine.isValidMacAddress("04:7C:16:A2:4B:19"))
    }

    @Test
    fun buildMagicPacketProducesExact102ByteLayout() {
        val mac = WakeOnLanEngine.parseMacAddress("04:7C:16:A2:4B:19")
        assertNotNull(mac)
        val packet = WakeOnLanEngine.buildMagicPacket(mac!!)
        assertEquals(102, packet.size)
        for (i in 0 until 6) {
            assertEquals("Header byte $i must be 0xFF", 0xFF.toByte(), packet[i])
        }
        for (rep in 0 until 16) {
            val start = 6 + rep * 6
            val slice = packet.copyOfRange(start, start + 6)
            assertArrayEquals("Repetition $rep mismatch", mac, slice)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun buildMagicPacketRejectsWrongLengthMac() {
        WakeOnLanEngine.buildMagicPacket(byteArrayOf(0x01, 0x02, 0x03))
    }

    @Test
    fun deriveIpv4DirectedBroadcastUsesSubnetMask() {
        val ip = InetAddress.getByName("192.168.47.182") as Inet4Address
        assertEquals("192.168.47.255", WakeOnLanEngine.deriveIpv4DirectedBroadcast(ip, 24).hostAddress)
        assertEquals("192.168.255.255", WakeOnLanEngine.deriveIpv4DirectedBroadcast(ip, 16).hostAddress)
        assertEquals("192.168.47.191", WakeOnLanEngine.deriveIpv4DirectedBroadcast(ip, 26).hostAddress)
    }
}
