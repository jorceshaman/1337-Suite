package com.danielsapps.suite1337.core.remote.discovery

import java.nio.charset.StandardCharsets

data class NetBiosNameEntry(
    val name: String,
    val suffix: Int,
    val isGroup: Boolean
)

/**
 * Pure-Kotlin RFC 1002 NetBIOS Name Service (`UDP :137`) Node Status (`NBSTAT`) encoder/parser
 * used to resolve Windows, Samba, and TrueNAS hostnames like `KESTREL04` on a LAN subnet.
 */
object NetBiosNodeStatusCodec {
    const val NETBIOS_NS_PORT = 137
    private const val QTYPE_NBSTAT = 0x0021
    private const val QCLASS_IN = 0x0001
    private const val SUFFIX_WORKSTATION = 0x00
    private const val SUFFIX_FILE_SERVER = 0x20
    private const val GROUP_NAME_FLAG = 0x8000

    /**
     * Builds a 50-byte NBSTAT wildcard query packet targeting `*<00>...`.
     */
    fun buildQueryPacket(transactionId: Int = 0x1337): ByteArray {
        val out = ByteArray(50)
        // Header (12 bytes)
        out[0] = ((transactionId ushr 8) and 0xFF).toByte()
        out[1] = (transactionId and 0xFF).toByte()
        // Flags = 0x0000 (standard query)
        // QDCOUNT = 1
        out[4] = 0x00
        out[5] = 0x01
        // ANCOUNT/NSCOUNT/ARCOUNT = 0

        // Question: length byte 0x20 (32) + first-level encoded '*' + 15 null bytes
        out[12] = 0x20
        val rawName = ByteArray(16)
        rawName[0] = '*'.code.toByte()
        var idx = 13
        for (b in rawName) {
            val unsigned = b.toInt() and 0xFF
            out[idx++] = ('A'.code + ((unsigned ushr 4) and 0x0F)).toByte()
            out[idx++] = ('A'.code + (unsigned and 0x0F)).toByte()
        }
        out[idx++] = 0x00 // root label terminator
        // QTYPE = NBSTAT (0x0021)
        out[idx++] = ((QTYPE_NBSTAT ushr 8) and 0xFF).toByte()
        out[idx++] = (QTYPE_NBSTAT and 0xFF).toByte()
        // QCLASS = IN (0x0001)
        out[idx++] = ((QCLASS_IN ushr 8) and 0xFF).toByte()
        out[idx] = (QCLASS_IN and 0xFF).toByte()
        return out
    }

    /**
     * Parses all NetBIOS names from an NBSTAT UDP response packet.
     */
    fun parseEntries(packet: ByteArray, expectedTransactionId: Int? = null): List<NetBiosNameEntry> {
        if (packet.size < 12) return emptyList()
        val txId = readU16BE(packet, 0)
        if (expectedTransactionId != null && txId != (expectedTransactionId and 0xFFFF)) {
            return emptyList()
        }
        val flags = readU16BE(packet, 2)
        val isResponse = (flags and 0x8000) != 0
        if (!isResponse) return emptyList()
        val qdCount = readU16BE(packet, 4)
        val anCount = readU16BE(packet, 6)
        if (anCount <= 0) return emptyList()

        var offset = 12
        repeat(qdCount) {
            offset = skipDnsName(packet, offset)
            if (offset < 0 || offset + 4 > packet.size) return emptyList()
            offset += 4 // QTYPE + QCLASS
        }

        val entries = ArrayList<NetBiosNameEntry>()
        repeat(anCount) {
            offset = skipDnsName(packet, offset)
            if (offset < 0 || offset + 10 > packet.size) return entries
            val rrType = readU16BE(packet, offset)
            // skip class (2) + ttl (4)
            val rdLength = readU16BE(packet, offset + 8)
            offset += 10
            if (offset + rdLength > packet.size) return entries

            if (rrType == QTYPE_NBSTAT && rdLength >= 1) {
                val numNames = packet[offset].toInt() and 0xFF
                var entryOffset = offset + 1
                val maxEntries = minOf(numNames, (rdLength - 1) / 18)
                repeat(maxEntries) {
                    if (entryOffset + 18 <= offset + rdLength) {
                        val rawName = String(packet, entryOffset, 15, StandardCharsets.US_ASCII)
                            .substringBefore('\u0000')
                            .trim()
                        val suffix = packet[entryOffset + 15].toInt() and 0xFF
                        val nameFlags = readU16BE(packet, entryOffset + 16)
                        val isGroup = (nameFlags and GROUP_NAME_FLAG) != 0
                        if (rawName.isNotEmpty() && !rawName.equals("__MSBROWSE__", ignoreCase = true)) {
                            entries += NetBiosNameEntry(
                                name = rawName,
                                suffix = suffix,
                                isGroup = isGroup
                            )
                        }
                    }
                    entryOffset += 18
                }
            }
            offset += rdLength
        }
        return entries
    }

    /**
     * Picks the best display hostname (preferring unique File Server `<20>`, then Workstation `<00>`).
     */
    fun parseBestHostname(packet: ByteArray, expectedTransactionId: Int? = null): String? {
        val entries = parseEntries(packet, expectedTransactionId)
        return entries.firstOrNull { !it.isGroup && it.suffix == SUFFIX_FILE_SERVER }?.name
            ?: entries.firstOrNull { !it.isGroup && it.suffix == SUFFIX_WORKSTATION }?.name
            ?: entries.firstOrNull { !it.isGroup }?.name
    }

    /**
     * Builds an RFC 1002 NetBIOS Name Query (`UDP :137`) packet for resolving a bare hostname
     * (e.g. `KESTREL04<20>`) to an IPv4 address via broadcast on a local subnet.
     */
    fun buildNameQueryPacket(
        netBiosName: String,
        suffix: Int = SUFFIX_FILE_SERVER,
        transactionId: Int = 0x1338
    ): ByteArray {
        val cleaned = netBiosName.substringBefore('\u0000')
            .trim()
            .substringBefore('.')
            .uppercase(java.util.Locale.US)
            .take(15)
        val rawName = ByteArray(16) { ' '.code.toByte() }
        val ascii = cleaned.toByteArray(StandardCharsets.US_ASCII)
        val copyLen = minOf(ascii.size, 15)
        System.arraycopy(ascii, 0, rawName, 0, copyLen)
        rawName[15] = (suffix and 0xFF).toByte()

        val out = ByteArray(50)
        out[0] = ((transactionId ushr 8) and 0xFF).toByte()
        out[1] = (transactionId and 0xFF).toByte()
        // RD = 1 (recursion desired), B = 1 (broadcast) -> 0x0110
        out[2] = 0x01
        out[3] = 0x10
        // QDCOUNT = 1
        out[4] = 0x00
        out[5] = 0x01
        out[12] = 0x20
        var idx = 13
        for (b in rawName) {
            val unsigned = b.toInt() and 0xFF
            out[idx++] = ('A'.code + ((unsigned ushr 4) and 0x0F)).toByte()
            out[idx++] = ('A'.code + (unsigned and 0x0F)).toByte()
        }
        out[idx++] = 0x00
        // QTYPE = NB (0x0020)
        out[idx++] = 0x00
        out[idx++] = 0x20
        // QCLASS = IN (0x0001)
        out[idx++] = 0x00
        out[idx] = 0x01
        return out
    }

    /**
     * Parses a positive RFC 1002 NetBIOS Name Query (`NB = 0x0020`) response and returns the first
     * IPv4 address from the trailing 4 bytes of its `NB` RDATA.
     */
    fun parseNameQueryIpv4(packet: ByteArray, expectedTransactionId: Int? = null): String? {
        if (packet.size < 12) return null
        val txId = readU16BE(packet, 0)
        if (expectedTransactionId != null && txId != (expectedTransactionId and 0xFFFF)) {
            return null
        }
        val flags = readU16BE(packet, 2)
        val isResponse = (flags and 0x8000) != 0
        val rcode = flags and 0x000F
        if (!isResponse || rcode != 0) return null
        val qdCount = readU16BE(packet, 4)
        val anCount = readU16BE(packet, 6)
        if (anCount <= 0) return null

        var offset = 12
        repeat(qdCount) {
            offset = skipDnsName(packet, offset)
            if (offset < 0 || offset + 4 > packet.size) return null
            offset += 4
        }

        repeat(anCount) {
            offset = skipDnsName(packet, offset)
            if (offset < 0 || offset + 10 > packet.size) return null
            val rrType = readU16BE(packet, offset)
            val rdLength = readU16BE(packet, offset + 8)
            offset += 10
            if (offset + rdLength > packet.size) return null
            if (rrType == 0x0020 && rdLength >= 6) {
                val ipStart = offset + 2
                val a = packet[ipStart].toInt() and 0xFF
                val b = packet[ipStart + 1].toInt() and 0xFF
                val c = packet[ipStart + 2].toInt() and 0xFF
                val d = packet[ipStart + 3].toInt() and 0xFF
                if (!(a == 0 && b == 0 && c == 0 && d == 0)) {
                    return "$a.$b.$c.$d"
                }
            }
            offset += rdLength
        }
        return null
    }

    private fun skipDnsName(packet: ByteArray, startOffset: Int): Int {
        var idx = startOffset
        var guard = 0
        while (idx < packet.size && guard < 128) {
            val len = packet[idx].toInt() and 0xFF
            if (len == 0) return idx + 1
            if ((len and 0xC0) == 0xC0) {
                return if (idx + 2 <= packet.size) idx + 2 else -1
            }
            idx += 1 + len
            guard++
        }
        return -1
    }

    private fun readU16BE(buf: ByteArray, offset: Int): Int =
        ((buf[offset].toInt() and 0xFF) shl 8) or (buf[offset + 1].toInt() and 0xFF)
}
