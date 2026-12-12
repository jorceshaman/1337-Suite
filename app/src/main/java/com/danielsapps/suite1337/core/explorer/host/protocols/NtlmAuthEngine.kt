package com.danielsapps.suite1337.core.explorer.host.protocols

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Pure-Kotlin RFC 1320 MD4 message digest (used by NTLMv2 NT hash computation).
 */
internal object Md4Digest {

    fun digest(input: ByteArray): ByteArray {
        val msgLenBits = input.size.toLong() * 8L
        val padMod = (input.size + 1) % 64
        val zeroPadLen = if (padMod <= 56) 56 - padMod else 120 - padMod
        val padded = ByteArray(input.size + 1 + zeroPadLen + 8)
        System.arraycopy(input, 0, padded, 0, input.size)
        padded[input.size] = 0x80.toByte()
        ByteBuffer.wrap(padded, padded.size - 8, 8)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putLong(msgLenBits)

        var a = 0x67452301
        var b = 0xEFCDAB89.toInt()
        var c = 0x98BADCFE.toInt()
        var d = 0x10325476
        val x = IntArray(16)

        var off = 0
        while (off < padded.size) {
            val bb = ByteBuffer.wrap(padded, off, 64).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until 16) x[i] = bb.int

            val aa = a
            val bbVal = b
            val cc = c
            val dd = d

            // Round 1
            a = r1(a, b, c, d, x[0], 3); d = r1(d, a, b, c, x[1], 7); c = r1(c, d, a, b, x[2], 11); b = r1(b, c, d, a, x[3], 19)
            a = r1(a, b, c, d, x[4], 3); d = r1(d, a, b, c, x[5], 7); c = r1(c, d, a, b, x[6], 11); b = r1(b, c, d, a, x[7], 19)
            a = r1(a, b, c, d, x[8], 3); d = r1(d, a, b, c, x[9], 7); c = r1(c, d, a, b, x[10], 11); b = r1(b, c, d, a, x[11], 19)
            a = r1(a, b, c, d, x[12], 3); d = r1(d, a, b, c, x[13], 7); c = r1(c, d, a, b, x[14], 11); b = r1(b, c, d, a, x[15], 19)

            // Round 2
            a = r2(a, b, c, d, x[0], 3); d = r2(d, a, b, c, x[4], 5); c = r2(c, d, a, b, x[8], 9); b = r2(b, c, d, a, x[12], 13)
            a = r2(a, b, c, d, x[1], 3); d = r2(d, a, b, c, x[5], 5); c = r2(c, d, a, b, x[9], 9); b = r2(b, c, d, a, x[13], 13)
            a = r2(a, b, c, d, x[2], 3); d = r2(d, a, b, c, x[6], 5); c = r2(c, d, a, b, x[10], 9); b = r2(b, c, d, a, x[14], 13)
            a = r2(a, b, c, d, x[3], 3); d = r2(d, a, b, c, x[7], 5); c = r2(c, d, a, b, x[11], 9); b = r2(b, c, d, a, x[15], 13)

            // Round 3
            a = r3(a, b, c, d, x[0], 3); d = r3(d, a, b, c, x[8], 9); c = r3(c, d, a, b, x[4], 11); b = r3(b, c, d, a, x[12], 15)
            a = r3(a, b, c, d, x[2], 3); d = r3(d, a, b, c, x[10], 9); c = r3(c, d, a, b, x[6], 11); b = r3(b, c, d, a, x[14], 15)
            a = r3(a, b, c, d, x[1], 3); d = r3(d, a, b, c, x[9], 9); c = r3(c, d, a, b, x[5], 11); b = r3(b, c, d, a, x[13], 15)
            a = r3(a, b, c, d, x[3], 3); d = r3(d, a, b, c, x[11], 9); c = r3(c, d, a, b, x[7], 11); b = r3(b, c, d, a, x[15], 15)

            a += aa
            b += bbVal
            c += cc
            d += dd
            off += 64
        }

        return ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(a).putInt(b).putInt(c).putInt(d)
            .array()
    }

    private fun f(x: Int, y: Int, z: Int): Int = (x and y) or (x.inv() and z)
    private fun g(x: Int, y: Int, z: Int): Int = (x and y) or (x and z) or (y and z)
    private fun h(x: Int, y: Int, z: Int): Int = x xor y xor z

    private fun r1(a: Int, b: Int, c: Int, d: Int, xk: Int, s: Int): Int =
        Integer.rotateLeft(a + f(b, c, d) + xk, s)

    private fun r2(a: Int, b: Int, c: Int, d: Int, xk: Int, s: Int): Int =
        Integer.rotateLeft(a + g(b, c, d) + xk + 0x5A827999, s)

    private fun r3(a: Int, b: Int, c: Int, d: Int, xk: Int, s: Int): Int =
        Integer.rotateLeft(a + h(b, c, d) + xk + 0x6ED9EBA1, s)
}

internal object Aes128Cmac {
    private val ZERO_BLOCK = ByteArray(16)

    fun compute(key16: ByteArray, message: ByteArray): ByteArray {
        val k = if (key16.size == 16) key16 else key16.copyOf(16)
        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(k, "AES"))

        val l = cipher.doFinal(ZERO_BLOCK)
        val k1 = doubleSubkey(l)
        val k2 = doubleSubkey(k1)

        val n = if (message.isEmpty()) 1 else (message.size + 15) / 16
        val lastComplete = message.isNotEmpty() && (message.size % 16 == 0)

        val lastBlock = ByteArray(16)
        val lastStart = (n - 1) * 16
        val rem = message.size - lastStart
        if (lastComplete) {
            System.arraycopy(message, lastStart, lastBlock, 0, 16)
            xorInPlace(lastBlock, k1)
        } else {
            if (rem > 0) System.arraycopy(message, lastStart, lastBlock, 0, rem)
            lastBlock[rem] = 0x80.toByte()
            xorInPlace(lastBlock, k2)
        }

        var x = ByteArray(16)
        val block = ByteArray(16)
        for (i in 0 until n - 1) {
            System.arraycopy(message, i * 16, block, 0, 16)
            xorInPlace(block, x)
            x = cipher.doFinal(block)
        }
        xorInPlace(lastBlock, x)
        return cipher.doFinal(lastBlock)
    }

    fun kdfCounterMode128(ki: ByteArray, labelWithNull: ByteArray, contextWithNull: ByteArray): ByteArray {
        val totalSize = 4 + labelWithNull.size + 1 + contextWithNull.size + 4
        val input = ByteBuffer.allocate(totalSize).order(ByteOrder.BIG_ENDIAN)
            .putInt(1)
            .put(labelWithNull)
            .put(0x00)
            .put(contextWithNull)
            .putInt(128)
            .array()
        return compute(ki, input)
    }

    private fun doubleSubkey(input: ByteArray): ByteArray {
        val out = ByteArray(16)
        var carry = 0
        for (i in 15 downTo 0) {
            val v = input[i].toInt() and 0xFF
            out[i] = (((v shl 1) or carry) and 0xFF).toByte()
            carry = (v ushr 7) and 1
        }
        if ((input[0].toInt() and 0x80) != 0) {
            out[15] = (out[15].toInt() xor 0x87).toByte()
        }
        return out
    }

    private fun xorInPlace(target: ByteArray, mask: ByteArray) {
        for (i in 0 until 16) {
            target[i] = (target[i].toInt() xor mask[i].toInt()).toByte()
        }
    }
}

data class NtlmAuthOutcome(
    val authenticated: Boolean,
    val isGuestReadOnly: Boolean,
    val username: String,
    val sessionKey16: ByteArray?,
    val responseToken: ByteArray
)

/**
 * Pure-Kotlin NTLMv2 + SPNEGO authentication and SMB2/SMB3 packet signing engine.
 */
object NtlmAuthEngine {

    private val NTLMSSP_SIG = byteArrayOf(
        'N'.code.toByte(), 'T'.code.toByte(), 'L'.code.toByte(), 'M'.code.toByte(),
        'S'.code.toByte(), 'S'.code.toByte(), 'P'.code.toByte(), 0x00
    )

    // SPNEGO NTLMSSP OID: 1.3.6.1.4.1.311.2.2.10
    private val NTLMSSP_OID_TLV = byteArrayOf(
        0x06, 0x0A, 0x2B, 0x06, 0x01, 0x04, 0x01, 0x82.toByte(), 0x37, 0x02, 0x02, 0x0A
    )

    private const val NTLMSSP_NEGOTIATE_UNICODE = 0x00000001
    private const val NTLMSSP_REQUEST_TARGET = 0x00000004
    private const val NTLMSSP_NEGOTIATE_SIGN = 0x00000010
    private const val NTLMSSP_NEGOTIATE_NTLM = 0x00000200
    private const val NTLMSSP_NEGOTIATE_ALWAYS_SIGN = 0x00008000
    private const val NTLMSSP_TARGET_TYPE_SERVER = 0x00020000
    private const val NTLMSSP_NEGOTIATE_EXTENDED_SESSIONSECURITY = 0x00080000
    private const val NTLMSSP_NEGOTIATE_TARGET_INFO = 0x00800000
    private const val NTLMSSP_NEGOTIATE_128 = 0x20000000
    private const val NTLMSSP_NEGOTIATE_KEY_EXCH = 0x40000000
    private const val NTLMSSP_NEGOTIATE_56 = 0x80000000.toInt()

    fun isNtlmType1(secBlob: ByteArray): Boolean {
        val ntlm = extractNtlmPayload(secBlob) ?: return false
        return ntlm.size >= 12 && readLeInt(ntlm, 8) == 1
    }

    fun isNtlmType3(secBlob: ByteArray): Boolean {
        val ntlm = extractNtlmPayload(secBlob) ?: return false
        return ntlm.size >= 12 && readLeInt(ntlm, 8) == 3
    }

    fun buildNegHintsSpnego(): ByteArray {
        // Minimal SPNEGO NegTokenInit hinting NTLMSSP OID
        val mechList = derWrap(0x30, NTLMSSP_OID_TLV)
        val taggedMechList = derWrap(0xA0, mechList)
        val seq = derWrap(0x30, taggedMechList)
        val negTokenInit = derWrap(0xA0, seq)
        val spnegoOid = byteArrayOf(0x06, 0x06, 0x2B, 0x06, 0x01, 0x05, 0x05, 0x02)
        return derWrap(0x60, spnegoOid + negTokenInit)
    }

    fun buildChallengeResponse(
        incomingBlob: ByteArray,
        serverChallenge8: ByteArray,
        serverName: String = "SUITE1337"
    ): ByteArray {
        val ntlmIn = extractNtlmPayload(incomingBlob)
        val usesSpnego = !isRawNtlm(incomingBlob)
        val clientFlags = if (ntlmIn != null && ntlmIn.size >= 16) readLeInt(ntlmIn, 12) else 0

        val challengeFlags = NTLMSSP_NEGOTIATE_UNICODE or
            NTLMSSP_REQUEST_TARGET or
            NTLMSSP_NEGOTIATE_SIGN or
            NTLMSSP_NEGOTIATE_NTLM or
            NTLMSSP_NEGOTIATE_ALWAYS_SIGN or
            NTLMSSP_TARGET_TYPE_SERVER or
            NTLMSSP_NEGOTIATE_EXTENDED_SESSIONSECURITY or
            NTLMSSP_NEGOTIATE_TARGET_INFO or
            NTLMSSP_NEGOTIATE_128 or
            (clientFlags and NTLMSSP_NEGOTIATE_KEY_EXCH) or
            (clientFlags and NTLMSSP_NEGOTIATE_56)

        val targetNameBytes = serverName.toByteArray(StandardCharsets.UTF_16LE)
        val targetInfoBytes = buildTargetInfoAvPairs(serverName)

        val headerLen = 56
        val targetNameOffset = headerLen
        val targetInfoOffset = targetNameOffset + targetNameBytes.size
        val totalLen = targetInfoOffset + targetInfoBytes.size

        val out = ByteBuffer.allocate(totalLen).order(ByteOrder.LITTLE_ENDIAN)
        out.put(NTLMSSP_SIG)
        out.putInt(2) // Type 2 Challenge
        // TargetNameFields (len, maxLen, offset)
        out.putShort(targetNameBytes.size.toShort())
        out.putShort(targetNameBytes.size.toShort())
        out.putInt(targetNameOffset)
        out.putInt(challengeFlags)
        out.put(serverChallenge8, 0, 8)
        out.putLong(0L) // Reserved
        // TargetInfoFields (len, maxLen, offset)
        out.putShort(targetInfoBytes.size.toShort())
        out.putShort(targetInfoBytes.size.toShort())
        out.putInt(targetInfoOffset)
        // Version (8 bytes: Win10-style placeholder)
        out.put(byteArrayOf(10, 0, 0, 0, 0, 0, 0, 15))
        out.put(targetNameBytes)
        out.put(targetInfoBytes)

        val rawType2 = out.array()
        return if (usesSpnego) wrapSpnegoAcceptIncomplete(rawType2) else rawType2
    }

    fun authenticateType3(
        incomingBlob: ByteArray,
        serverChallenge8: ByteArray,
        expectedUsername: String,
        expectedPassword: String,
        allowAnonymousRead: Boolean
    ): NtlmAuthOutcome {
        val usesSpnego = !isRawNtlm(incomingBlob)
        val ntlm = extractNtlmPayload(incomingBlob)
            ?: return NtlmAuthOutcome(false, false, "", null, ByteArray(0))
        if (ntlm.size < 64 || readLeInt(ntlm, 8) != 3) {
            return NtlmAuthOutcome(false, false, "", null, ByteArray(0))
        }

        val ntResp = readSecBuffer(ntlm, 20)
        val domainBytes = readSecBuffer(ntlm, 28)
        val userBytes = readSecBuffer(ntlm, 36)
        val encryptedRandomSessionKey = readSecBuffer(ntlm, 52)
        val flags = readLeInt(ntlm, 60)

        val unicode = (flags and NTLMSSP_NEGOTIATE_UNICODE) != 0
        val charset = if (unicode) StandardCharsets.UTF_16LE else StandardCharsets.US_ASCII
        val user = String(userBytes, charset).trimEnd('\u0000')
        val domain = String(domainBytes, charset).trimEnd('\u0000')

        // Guest / anonymous read-only check when enabled
        val isGuestAttempt = user.isEmpty() || (user.equals("guest", ignoreCase = true) && expectedUsername != "guest")
        if (isGuestAttempt && allowAnonymousRead) {
            val doneToken = if (usesSpnego) wrapSpnegoAcceptCompleted() else ByteArray(0)
            return NtlmAuthOutcome(
                authenticated = true,
                isGuestReadOnly = true,
                username = "anonymous (RO)",
                sessionKey16 = null,
                responseToken = doneToken
            )
        }

        val expectedDigest = MessageDigest.getInstance("SHA-256")
            .digest(expectedUsername.lowercase(Locale.ROOT).toByteArray(StandardCharsets.UTF_8))
        val actualDigest = MessageDigest.getInstance("SHA-256")
            .digest(user.lowercase(Locale.ROOT).toByteArray(StandardCharsets.UTF_8))
        if (!MessageDigest.isEqual(expectedDigest, actualDigest)) {
            return NtlmAuthOutcome(false, false, user, null, ByteArray(0))
        }

        // NTLMv2 response must have at least 16-byte NTProofStr + client blob
        if (ntResp.size < 44) {
            return NtlmAuthOutcome(false, false, user, null, ByteArray(0))
        }
        val ntProofStr = ntResp.copyOfRange(0, 16)
        val clientBlob = ntResp.copyOfRange(16, ntResp.size)

        val ntHash = computeNtHash(expectedPassword)
        val responseKeyNt = hmacMd5(ntHash, (user.uppercase(Locale.US) + domain).toByteArray(StandardCharsets.UTF_16LE))
        val challengePlusBlob = ByteArray(8 + clientBlob.size)
        System.arraycopy(serverChallenge8, 0, challengePlusBlob, 0, 8)
        System.arraycopy(clientBlob, 0, challengePlusBlob, 8, clientBlob.size)

        val expectedProof = hmacMd5(responseKeyNt, challengePlusBlob)
        if (!MessageDigest.isEqual(ntProofStr, expectedProof)) {
            return NtlmAuthOutcome(false, false, user, null, ByteArray(0))
        }

        val sessionBaseKey = hmacMd5(responseKeyNt, ntProofStr)
        val exportedSessionKey = if ((flags and NTLMSSP_NEGOTIATE_KEY_EXCH) != 0 && encryptedRandomSessionKey.size == 16) {
            rc4Transform(sessionBaseKey, encryptedRandomSessionKey)
        } else {
            sessionBaseKey
        }

        val doneToken = if (usesSpnego) wrapSpnegoAcceptCompleted() else ByteArray(0)
        return NtlmAuthOutcome(
            authenticated = true,
            isGuestReadOnly = false,
            username = user,
            sessionKey16 = exportedSessionKey.copyOf(16),
            responseToken = doneToken
        )
    }

    fun computeNtlmv2ProofForClient(
        username: String,
        domain: String,
        password: String,
        serverChallenge8: ByteArray,
        clientBlob: ByteArray
    ): Pair<ByteArray, ByteArray> {
        val ntHash = computeNtHash(password)
        val responseKeyNt = hmacMd5(ntHash, (username.uppercase(Locale.US) + domain).toByteArray(StandardCharsets.UTF_16LE))
        val challengePlusBlob = ByteArray(8 + clientBlob.size)
        System.arraycopy(serverChallenge8, 0, challengePlusBlob, 0, 8)
        System.arraycopy(clientBlob, 0, challengePlusBlob, 8, clientBlob.size)
        val proof = hmacMd5(responseKeyNt, challengePlusBlob)
        val sessionBaseKey = hmacMd5(responseKeyNt, proof)
        return proof to sessionBaseKey
    }

    fun deriveSmbSigningKey(
        dialect: Int,
        sessionKey16: ByteArray,
        preauthIntegrityHash64: ByteArray
    ): ByteArray {
        return when {
            dialect == 0x0311 -> kdfCounterHmacSha256_128(
                ki = sessionKey16,
                labelNullTerminated = "SMBSigningKey\u0000".toByteArray(StandardCharsets.US_ASCII),
                context = preauthIntegrityHash64
            )
            dialect >= 0x0300 -> kdfCounterHmacSha256_128(
                ki = sessionKey16,
                labelNullTerminated = "SMB2AESCMAC\u0000".toByteArray(StandardCharsets.US_ASCII),
                context = "SmbSign\u0000".toByteArray(StandardCharsets.US_ASCII)
            )
            else -> sessionKey16.copyOf(16)
        }
    }

    private fun kdfCounterHmacSha256_128(
        ki: ByteArray,
        labelNullTerminated: ByteArray,
        context: ByteArray
    ): ByteArray {
        val totalSize = 4 + labelNullTerminated.size + 1 + context.size + 4
        val input = ByteBuffer.allocate(totalSize).order(ByteOrder.BIG_ENDIAN)
            .putInt(1)
            .put(labelNullTerminated)
            .put(0x00)
            .put(context)
            .putInt(128)
            .array()
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(ki, "HmacSHA256"))
        return mac.doFinal(input).copyOf(16)
    }

    fun signSmb2Packet(
        dialect: Int,
        signingKey16: ByteArray,
        packetBytes: ByteArray,
        packetOffset: Int = 0,
        packetLength: Int = packetBytes.size - packetOffset
    ): ByteArray {
        val copy = packetBytes.copyOfRange(packetOffset, packetOffset + packetLength)
        // Zero signature field (bytes 48..63) before signing
        for (i in 48 until 64) {
            if (i < copy.size) copy[i] = 0
        }
        return if (dialect >= 0x0300) {
            Aes128Cmac.compute(signingKey16, copy)
        } else {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(signingKey16, "HmacSHA256"))
            mac.doFinal(copy).copyOf(16)
        }
    }

    fun updatePreauthHash(current64: ByteArray, messageBytes: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-512")
        md.update(current64)
        md.update(messageBytes)
        return md.digest()
    }

    private fun computeNtHash(password: String): ByteArray =
        Md4Digest.digest(password.toByteArray(StandardCharsets.UTF_16LE))

    private fun hmacMd5(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacMD5")
        mac.init(SecretKeySpec(key, "HmacMD5"))
        return mac.doFinal(data)
    }

    private fun rc4Transform(key: ByteArray, data: ByteArray): ByteArray {
        val s = IntArray(256) { it }
        var j = 0
        for (i in 0 until 256) {
            j = (j + s[i] + (key[i % key.size].toInt() and 0xFF)) and 0xFF
            val tmp = s[i]; s[i] = s[j]; s[j] = tmp
        }
        val out = ByteArray(data.size)
        var i = 0
        j = 0
        for (k in data.indices) {
            i = (i + 1) and 0xFF
            j = (j + s[i]) and 0xFF
            val tmp = s[i]; s[i] = s[j]; s[j] = tmp
            val keyByte = s[(s[i] + s[j]) and 0xFF]
            out[k] = (data[k].toInt() xor keyByte).toByte()
        }
        return out
    }

    private fun buildTargetInfoAvPairs(serverName: String): ByteArray {
        val nbName = serverName.toByteArray(StandardCharsets.UTF_16LE)
        val dnsName = "suite1337.local".toByteArray(StandardCharsets.UTF_16LE)
        // Windows FILETIME: 100ns ticks since 1601-01-01
        val fileTime = (System.currentTimeMillis() + 11_644_473_600_000L) * 10_000L
        val timeBytes = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(fileTime).array()

        val size = (4 + nbName.size) + (4 + nbName.size) + (4 + dnsName.size) + (4 + 8) + 4
        val bb = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        // MsvAvNbComputerName (1)
        bb.putShort(1); bb.putShort(nbName.size.toShort()); bb.put(nbName)
        // MsvAvNbDomainName (2)
        bb.putShort(2); bb.putShort(nbName.size.toShort()); bb.put(nbName)
        // MsvAvDnsComputerName (3)
        bb.putShort(3); bb.putShort(dnsName.size.toShort()); bb.put(dnsName)
        // MsvAvTimestamp (7)
        bb.putShort(7); bb.putShort(8); bb.put(timeBytes)
        // MsvAvEOL (0)
        bb.putShort(0); bb.putShort(0)
        return bb.array()
    }

    private fun isRawNtlm(blob: ByteArray): Boolean {
        if (blob.size < NTLMSSP_SIG.size) return false
        for (i in NTLMSSP_SIG.indices) {
            if (blob[i] != NTLMSSP_SIG[i]) return false
        }
        return true
    }

    private fun extractNtlmPayload(blob: ByteArray): ByteArray? {
        for (i in 0..(blob.size - NTLMSSP_SIG.size)) {
            var matched = true
            for (j in NTLMSSP_SIG.indices) {
                if (blob[i + j] != NTLMSSP_SIG[j]) {
                    matched = false
                    break
                }
            }
            if (matched) {
                return blob.copyOfRange(i, blob.size)
            }
        }
        return null
    }

    private fun readSecBuffer(msg: ByteArray, offset: Int): ByteArray {
        if (offset + 8 > msg.size) return ByteArray(0)
        val len = readLeShort(msg, offset)
        val bufOffset = readLeInt(msg, offset + 4)
        if (len <= 0 || bufOffset < 0 || bufOffset + len > msg.size) return ByteArray(0)
        return msg.copyOfRange(bufOffset, bufOffset + len)
    }

    private fun readLeShort(arr: ByteArray, off: Int): Int =
        (arr[off].toInt() and 0xFF) or ((arr[off + 1].toInt() and 0xFF) shl 8)

    private fun readLeInt(arr: ByteArray, off: Int): Int =
        (arr[off].toInt() and 0xFF) or
            ((arr[off + 1].toInt() and 0xFF) shl 8) or
            ((arr[off + 2].toInt() and 0xFF) shl 16) or
            ((arr[off + 3].toInt() and 0xFF) shl 24)

    private fun wrapSpnegoAcceptIncomplete(ntlmChallenge: ByteArray): ByteArray {
        val negState = derWrap(0xA0, byteArrayOf(0x0A, 0x01, 0x01)) // accept-incomplete(1)
        val supportedMech = derWrap(0xA1, NTLMSSP_OID_TLV)
        val responseToken = derWrap(0xA2, derWrap(0x04, ntlmChallenge))
        val seq = derWrap(0x30, negState + supportedMech + responseToken)
        return derWrap(0xA1, seq)
    }

    private fun wrapSpnegoAcceptCompleted(): ByteArray {
        val negState = derWrap(0xA0, byteArrayOf(0x0A, 0x01, 0x00)) // accept-completed(0)
        val seq = derWrap(0x30, negState)
        return derWrap(0xA1, seq)
    }

    private fun derWrap(tag: Int, content: ByteArray): ByteArray {
        val lenBytes = when {
            content.size < 128 -> byteArrayOf(content.size.toByte())
            content.size <= 0xFF -> byteArrayOf(0x81.toByte(), content.size.toByte())
            else -> byteArrayOf(
                0x82.toByte(),
                ((content.size ushr 8) and 0xFF).toByte(),
                (content.size and 0xFF).toByte()
            )
        }
        return byteArrayOf(tag.toByte()) + lenBytes + content
    }
}
