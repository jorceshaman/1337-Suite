package com.danielsapps.suite1337.core.security.filecrypto

import com.danielsapps.suite1337.core.security.BouncyCastleInitializer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Arrays
import java.util.Base64
import org.bouncycastle.asn1.x9.ECNamedCurveTable
import org.bouncycastle.crypto.params.ECDomainParameters
import org.bouncycastle.crypto.params.ECPublicKeyParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.ECDSASigner
import org.bouncycastle.crypto.signers.Ed25519Signer

data class OpenPgpParsedPublicKey(
    val keyVersion: Int,
    val creationTimeSec: Long,
    val algorithmId: Int,
    val algorithmLabel: String,
    val fingerprintHex: String,
    val keyIdHex: String,
    val userId: String?,
    val rsaModulus: BigInteger? = null,
    val rsaExponent: BigInteger? = null,
    val ecCurveName: String? = null,
    val ecPointBytes: ByteArray? = null,
    val ed25519PublicBytes: ByteArray? = null
)

data class OpenPgpParsedSignature(
    val sigVersion: Int,
    val sigType: Int,
    val pubKeyAlgo: Int,
    val hashAlgo: Int,
    val issuerKeyIdHex: String?,
    val issuerFingerprintHex: String?,
    val hashedSubpackets: ByteArray,
    val hashPrefix16: ByteArray,
    val rawTrailer: ByteArray,
    val sigMpis: List<BigInteger>,
    val rawSigBytes: ByteArray? = null
)

/**
 * Pure-Kotlin + BouncyCastle RFC 4880 / RFC 9580 OpenPGP ASCII-armor, key-packet,
 * and detached signature verifier/signer (`RSA`, `ECDSA`, `EdDSA` / `Ed25519`).
 */
object OpenPgpDetachedVerifier {

    private const val TAG_SIGNATURE = 2
    private const val TAG_PUBLIC_KEY = 6
    private const val TAG_USER_ID = 13
    private const val TAG_PUBLIC_SUBKEY = 14
    private const val HASH_SHA1 = 2
    private const val HASH_SHA256 = 8
    private const val HASH_SHA384 = 9
    private const val HASH_SHA512 = 10
    private const val ALGO_RSA = 1
    private const val ALGO_RSA_SIGN = 3
    private const val ALGO_ECDSA = 19
    private const val ALGO_EDDSA_LEGACY = 22
    private const val ALGO_ED25519_RFC9580 = 27
    private const val CHUNK_BYTES = 65_536

    private val OID_ED25519_LEGACY = byteArrayOf(0x2B, 0x06, 0x01, 0x04, 0x01, 0xDA.toByte(), 0x47, 0x0F, 0x01)
    private val OID_NIST_P256 = byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x03, 0x01, 0x07)
    private val OID_NIST_P384 = byteArrayOf(0x2B, 0x81.toByte(), 0x04, 0x00, 0x22)
    private val OID_NIST_P521 = byteArrayOf(0x2B, 0x81.toByte(), 0x04, 0x00, 0x23)
    private val OID_SECP256K1 = byteArrayOf(0x2B, 0x81.toByte(), 0x04, 0x00, 0x0A)

    fun parseArmorIfPresent(raw: ByteArray): Pair<String?, ByteArray> {
        val text = runCatching { String(raw, Charsets.US_ASCII) }.getOrNull().orEmpty()
        val beginIdx = text.indexOf("-----BEGIN PGP ")
        if (beginIdx < 0) return null to raw
        val headerLineEnd = text.indexOf('\n', beginIdx)
        if (headerLineEnd < 0) return null to raw
        val armorHeader = text.substring(beginIdx, headerLineEnd).trim()
        val endIdx = text.indexOf("-----END PGP ", headerLineEnd)
        if (endIdx < 0) throw FileCryptoException("Malformed OpenPGP armor: missing END marker.")
        val bodyBlock = text.substring(headerLineEnd + 1, endIdx)
        val lines = bodyBlock.lines()
        val dataStart = lines.indexOfFirst { it.isBlank() }.let { if (it >= 0) it + 1 else 0 }
        val b64Sb = StringBuilder()
        var crcLine: String? = null
        for (i in dataStart until lines.size) {
            val line = lines[i].trim()
            if (line.isEmpty()) continue
            if (line.startsWith("=")) {
                crcLine = line.removePrefix("=")
                break
            }
            b64Sb.append(line)
        }
        val decoded = Base64.getDecoder().decode(b64Sb.toString())
        if (crcLine != null && crcLine.length == 4) {
            val expectedCrcBytes = Base64.getDecoder().decode(crcLine)
            val expectedCrc = ((expectedCrcBytes[0].toInt() and 0xFF) shl 16) or
                ((expectedCrcBytes[1].toInt() and 0xFF) shl 8) or
                (expectedCrcBytes[2].toInt() and 0xFF)
            val actualCrc = crc24(decoded)
            if (expectedCrc != actualCrc) {
                throw FileCryptoException("OpenPGP ASCII armor CRC24 checksum mismatch.")
            }
        }
        return armorHeader to decoded
    }

    fun parsePublicKeys(raw: ByteArray): List<OpenPgpParsedPublicKey> {
        val (_, binary) = parseArmorIfPresent(raw)
        val packets = parsePackets(binary)
        val out = mutableListOf<OpenPgpParsedPublicKey>()
        var lastUid: String? = null
        for ((tag, body) in packets) {
            when (tag) {
                TAG_USER_ID -> lastUid = String(body, Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
                TAG_PUBLIC_KEY, TAG_PUBLIC_SUBKEY -> {
                    val parsed = runCatching { parsePublicKeyPacket(body, lastUid) }.getOrNull()
                    if (parsed != null) out += parsed
                }
            }
        }
        if (out.isNotEmpty() && lastUid != null) {
            return out.map { if (it.userId == null) it.copy(userId = lastUid) else it }
        }
        return out
    }

    fun parseDetachedSignature(raw: ByteArray): OpenPgpParsedSignature {
        val (_, binary) = parseArmorIfPresent(raw)
        val packets = parsePackets(binary)
        val sigBody = packets.firstOrNull { it.first == TAG_SIGNATURE }?.second
            ?: throw FileCryptoException("No OpenPGP signature packet (tag 2) found.")
        return parseSignaturePacket(sigBody)
    }

    fun verifyDetachedStreaming(
        payloadStream: InputStream,
        signature: OpenPgpParsedSignature,
        candidateKeys: List<OpenPgpParsedPublicKey>
    ): Pair<Boolean, OpenPgpParsedPublicKey?> {
        BouncyCastleInitializer.ensureInstalled()
        val matchingKey = selectMatchingKey(signature, candidateKeys) ?: return false to null
        val hashJca = hashAlgoToJca(signature.hashAlgo)
        val md = MessageDigest.getInstance(hashJca)
        val buf = ByteArray(CHUNK_BYTES)
        while (true) {
            val n = payloadStream.read(buf)
            if (n <= 0) break
            md.update(buf, 0, n)
        }
        md.update(signature.rawTrailer)
        val digest = md.digest()
        val ok = verifyDigestWithKey(digest, hashJca, signature, matchingKey)
        return ok to matchingKey
    }

    fun signDetachedEd25519(
        payloadStream: InputStream,
        ed25519Seed: ByteArray,
        armored: Boolean = true,
        creationTimeSec: Long = System.currentTimeMillis() / 1000L
    ): Pair<ByteArray, String> {
        BouncyCastleInitializer.ensureInstalled()
        val priv = Ed25519PrivateKeyParameters(ed25519Seed, 0)
        val pub = priv.generatePublicKey().encoded
        val pubPacketBody = buildEd25519V4PubKeyBody(pub, creationTimeSec)
        val fpBytes = computeV4Fingerprint(pubPacketBody)
        val fpHex = fpBytes.joinToString("") { "%02X".format(it) }
        val keyIdBytes = fpBytes.copyOfRange(12, 20)

        val hashedSubs = ByteArrayOutputStream().apply {
            // Subpacket 2: creation time (length = 5)
            write(5); write(2)
            write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(creationTimeSec.toInt()).array())
            // Subpacket 33: issuer fingerprint (v4 = 0x04 || 20B fp, length = 22)
            write(22); write(33); write(4); write(fpBytes)
        }.toByteArray()

        val unhashedSubs = ByteArrayOutputStream().apply {
            // Subpacket 16: issuer key ID (length = 9)
            write(9); write(16); write(keyIdBytes)
        }.toByteArray()

        val header = ByteBuffer.allocate(6 + hashedSubs.size).order(ByteOrder.BIG_ENDIAN).apply {
            put(4) // v4
            put(0) // binary document
            put(ALGO_EDDSA_LEGACY.toByte())
            put(HASH_SHA256.toByte())
            putShort(hashedSubs.size.toShort())
            put(hashedSubs)
        }.array()
        val trailer = header + ByteBuffer.allocate(6).order(ByteOrder.BIG_ENDIAN)
            .put(0x04).put(0xFF.toByte()).putInt(header.size).array()

        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(CHUNK_BYTES)
        while (true) {
            val n = payloadStream.read(buf)
            if (n <= 0) break
            md.update(buf, 0, n)
        }
        md.update(trailer)
        val digest = md.digest()

        val signer = Ed25519Signer().apply { init(true, priv); update(digest, 0, digest.size) }
        val sig64 = signer.generateSignature()
        val rBytes = encodeMpi(BigInteger(1, sig64.copyOfRange(0, 32)))
        val sBytes = encodeMpi(BigInteger(1, sig64.copyOfRange(32, 64)))

        val sigBody = ByteArrayOutputStream().apply {
            write(header)
            write(ByteBuffer.allocate(2).order(ByteOrder.BIG_ENDIAN).putShort(unhashedSubs.size.toShort()).array())
            write(unhashedSubs)
            write(digest, 0, 2)
            write(rBytes)
            write(sBytes)
        }.toByteArray()

        val packet = encodeNewFormatPacket(TAG_SIGNATURE, sigBody)
        val outBytes = if (armored) {
            formatArmor("PGP SIGNATURE", packet).toByteArray(Charsets.US_ASCII)
        } else packet
        return outBytes to fpHex
    }

    fun exportEd25519PublicKeyArmor(
        rawPublicKey: ByteArray,
        userId: String = "1337 Suite User",
        creationTimeSec: Long = System.currentTimeMillis() / 1000L
    ): String {
        val pubBody = buildEd25519V4PubKeyBody(rawPublicKey, creationTimeSec)
        val out = ByteArrayOutputStream().apply {
            write(encodeNewFormatPacket(TAG_PUBLIC_KEY, pubBody))
            write(encodeNewFormatPacket(TAG_USER_ID, userId.toByteArray(Charsets.UTF_8)))
        }.toByteArray()
        return formatArmor("PGP PUBLIC KEY BLOCK", out)
    }

    private fun buildEd25519V4PubKeyBody(rawPub: ByteArray, creationTimeSec: Long): ByteArray {
        val mpiPoint = encodeMpi(BigInteger(1, byteArrayOf(0x40) + rawPub))
        return ByteArrayOutputStream().apply {
            write(4)
            write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(creationTimeSec.toInt()).array())
            write(ALGO_EDDSA_LEGACY)
            write(OID_ED25519_LEGACY.size)
            write(OID_ED25519_LEGACY)
            write(mpiPoint)
        }.toByteArray()
    }

    private fun selectMatchingKey(sig: OpenPgpParsedSignature, keys: List<OpenPgpParsedPublicKey>): OpenPgpParsedPublicKey? {
        sig.issuerFingerprintHex?.let { fp ->
            keys.firstOrNull { it.fingerprintHex.equals(fp, ignoreCase = true) }?.let { return it }
        }
        sig.issuerKeyIdHex?.let { id ->
            keys.firstOrNull { it.keyIdHex.equals(id, ignoreCase = true) }?.let { return it }
        }
        return keys.firstOrNull {
            (sig.pubKeyAlgo == ALGO_RSA || sig.pubKeyAlgo == ALGO_RSA_SIGN) && it.rsaModulus != null ||
                sig.pubKeyAlgo == ALGO_ECDSA && it.ecPointBytes != null ||
                (sig.pubKeyAlgo == ALGO_EDDSA_LEGACY || sig.pubKeyAlgo == ALGO_ED25519_RFC9580) && it.ed25519PublicBytes != null
        } ?: keys.firstOrNull()
    }

    private fun verifyDigestWithKey(
        digest: ByteArray,
        hashJca: String,
        sig: OpenPgpParsedSignature,
        key: OpenPgpParsedPublicKey
    ): Boolean = runCatching {
        when (sig.pubKeyAlgo) {
            ALGO_EDDSA_LEGACY -> {
                val pubBytes = key.ed25519PublicBytes ?: return false
                if (sig.sigMpis.size < 2) return false
                val sig64 = ByteArray(64)
                copyFixed(sig.sigMpis[0], sig64, 0, 32)
                copyFixed(sig.sigMpis[1], sig64, 32, 32)
                val verifier = Ed25519Signer().apply {
                    init(false, Ed25519PublicKeyParameters(pubBytes, 0))
                    update(digest, 0, digest.size)
                }
                verifier.verifySignature(sig64)
            }
            ALGO_ED25519_RFC9580 -> {
                val pubBytes = key.ed25519PublicBytes ?: return false
                val sigBytes = sig.rawSigBytes?.takeIf { it.size == 64 } ?: return false
                val verifier = Ed25519Signer().apply {
                    init(false, Ed25519PublicKeyParameters(pubBytes, 0))
                    update(digest, 0, digest.size)
                }
                verifier.verifySignature(sigBytes)
            }
            ALGO_RSA, ALGO_RSA_SIGN -> {
                val mod = key.rsaModulus ?: return false
                val exp = key.rsaExponent ?: return false
                val m = sig.sigMpis.firstOrNull() ?: return false
                val pub = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(mod, exp))
                val modBytes = (mod.bitLength() + 7) / 8
                val sigBytes = ByteArray(modBytes)
                copyFixed(m, sigBytes, 0, modBytes)
                // Verify raw DigestInfo-wrapped PKCS#1 v1.5 signature over precomputed hash
                val oidBytes = digestInfoPrefix(hashJca)
                val verifier = Signature.getInstance("NONEwithRSA").apply {
                    initVerify(pub)
                    update(oidBytes + digest)
                }
                verifier.verify(sigBytes)
            }
            ALGO_ECDSA -> {
                val curveName = key.ecCurveName ?: return false
                val pointBytes = key.ecPointBytes ?: return false
                if (sig.sigMpis.size < 2) return false
                val params = ECNamedCurveTable.getByName(curveName) ?: return false
                val domain = ECDomainParameters(params.curve, params.g, params.n, params.h)
                val q = params.curve.decodePoint(pointBytes)
                val verifier = ECDSASigner().apply { init(false, ECPublicKeyParameters(q, domain)) }
                verifier.verifySignature(digest, sig.sigMpis[0], sig.sigMpis[1])
            }
            else -> false
        }
    }.getOrDefault(false)

    private fun parsePublicKeyPacket(body: ByteArray, userId: String?): OpenPgpParsedPublicKey {
        val buf = ByteBuffer.wrap(body).order(ByteOrder.BIG_ENDIAN)
        val version = buf.get().toInt() and 0xFF
        if (version != 4 && version != 6) throw FileCryptoException("Unsupported OpenPGP key version: v$version")
        val creation = buf.int.toLong() and 0xFFFFFFFFL
        val algo = buf.get().toInt() and 0xFF
        val fpBytes = computeV4Fingerprint(body)
        val fpHex = fpBytes.joinToString("") { "%02X".format(it) }
        val keyIdHex = fpHex.takeLast(16)
        return when (algo) {
            ALGO_RSA, ALGO_RSA_SIGN -> {
                val n = readMpi(buf)
                val e = readMpi(buf)
                OpenPgpParsedPublicKey(version, creation, algo, "OpenPGP RSA-${n.bitLength()}", fpHex, keyIdHex, userId, rsaModulus = n, rsaExponent = e)
            }
            ALGO_ECDSA -> {
                val oidLen = buf.get().toInt() and 0xFF
                val oid = ByteArray(oidLen).also { buf.get(it) }
                val point = readMpiBytes(buf)
                val curve = when {
                    oid.contentEquals(OID_NIST_P256) -> "secp256r1"
                    oid.contentEquals(OID_NIST_P384) -> "secp384r1"
                    oid.contentEquals(OID_NIST_P521) -> "secp521r1"
                    oid.contentEquals(OID_SECP256K1) -> "secp256k1"
                    else -> null
                }
                OpenPgpParsedPublicKey(version, creation, algo, "OpenPGP ECDSA (${curve ?: "unknown"})", fpHex, keyIdHex, userId, ecCurveName = curve, ecPointBytes = point)
            }
            ALGO_EDDSA_LEGACY -> {
                val oidLen = buf.get().toInt() and 0xFF
                val oid = ByteArray(oidLen).also { buf.get(it) }
                val point = readMpiBytes(buf)
                val raw32 = when {
                    point.size == 33 && point[0] == 0x40.toByte() -> point.copyOfRange(1, 33)
                    point.size == 32 -> point
                    else -> null
                }
                if (!oid.contentEquals(OID_ED25519_LEGACY) || raw32 == null) {
                    throw FileCryptoException("Unsupported EdDSA curve OID.")
                }
                OpenPgpParsedPublicKey(version, creation, algo, "OpenPGP EdDSA (Ed25519)", fpHex, keyIdHex, userId, ed25519PublicBytes = raw32)
            }
            ALGO_ED25519_RFC9580 -> {
                val raw32 = ByteArray(32).also { buf.get(it) }
                OpenPgpParsedPublicKey(version, creation, algo, "OpenPGP Ed25519 (RFC 9580)", fpHex, keyIdHex, userId, ed25519PublicBytes = raw32)
            }
            else -> throw FileCryptoException("Unsupported OpenPGP public key algorithm: $algo")
        }
    }

    private fun parseSignaturePacket(body: ByteArray): OpenPgpParsedSignature {
        val buf = ByteBuffer.wrap(body).order(ByteOrder.BIG_ENDIAN)
        val ver = buf.get().toInt() and 0xFF
        if (ver != 4) throw FileCryptoException("Only OpenPGP v4 signatures are supported (got v$ver).")
        val sigType = buf.get().toInt() and 0xFF
        val pubAlgo = buf.get().toInt() and 0xFF
        val hashAlgo = buf.get().toInt() and 0xFF
        val hashedLen = buf.short.toInt() and 0xFFFF
        val hashedBytes = ByteArray(hashedLen).also { buf.get(it) }
        val unhashedLen = buf.short.toInt() and 0xFFFF
        val unhashedBytes = ByteArray(unhashedLen).also { buf.get(it) }
        val hashPrefix = ByteArray(2).also { buf.get(it) }

        val (fpH, idH) = parseIssuerSubpackets(hashedBytes)
        val (fpU, idU) = parseIssuerSubpackets(unhashedBytes)
        val headerSlice = body.copyOfRange(0, 6 + hashedLen)
        val trailer = headerSlice + ByteBuffer.allocate(6).order(ByteOrder.BIG_ENDIAN)
            .put(0x04).put(0xFF.toByte()).putInt(headerSlice.size).array()

        val mpis = mutableListOf<BigInteger>()
        var rawSig: ByteArray? = null
        if (pubAlgo == ALGO_ED25519_RFC9580) {
            rawSig = ByteArray(buf.remaining()).also { buf.get(it) }
        } else {
            while (buf.remaining() >= 2) {
                mpis += readMpi(buf)
            }
        }
        return OpenPgpParsedSignature(
            sigVersion = ver, sigType = sigType, pubKeyAlgo = pubAlgo, hashAlgo = hashAlgo,
            issuerKeyIdHex = idH ?: idU, issuerFingerprintHex = fpH ?: fpU,
            hashedSubpackets = hashedBytes, hashPrefix16 = hashPrefix, rawTrailer = trailer,
            sigMpis = mpis, rawSigBytes = rawSig
        )
    }

    private fun parseIssuerSubpackets(data: ByteArray): Pair<String?, String?> {
        var fp: String? = null
        var keyId: String? = null
        var pos = 0
        while (pos < data.size) {
            val first = data[pos++].toInt() and 0xFF
            val len = when {
                first < 192 -> first
                first < 255 -> {
                    if (pos >= data.size) break
                    ((first - 192) shl 8) + (data[pos++].toInt() and 0xFF) + 192
                }
                else -> {
                    if (pos + 4 > data.size) break
                    ByteBuffer.wrap(data, pos, 4).order(ByteOrder.BIG_ENDIAN).int.also { pos += 4 }
                }
            }
            if (len <= 0 || pos + len > data.size) break
            val type = data[pos].toInt() and 0x7F
            val bodyStart = pos + 1
            val bodyLen = len - 1
            if (type == 16 && bodyLen == 8) {
                keyId = data.copyOfRange(bodyStart, bodyStart + 8).joinToString("") { "%02X".format(it) }
            } else if (type == 33 && bodyLen == 21 && data[bodyStart] == 4.toByte()) {
                fp = data.copyOfRange(bodyStart + 1, bodyStart + 21).joinToString("") { "%02X".format(it) }
            }
            pos += len
        }
        return fp to keyId
    }

    private fun parsePackets(binary: ByteArray): List<Pair<Int, ByteArray>> {
        val packets = mutableListOf<Pair<Int, ByteArray>>()
        var pos = 0
        while (pos < binary.size) {
            val ctb = binary[pos++].toInt() and 0xFF
            if ((ctb and 0x80) == 0) break
            if ((ctb and 0x40) != 0) {
                // New-format packet
                val tag = ctb and 0x3F
                val first = binary[pos++].toInt() and 0xFF
                val len = when {
                    first < 192 -> first
                    first < 224 -> ((first - 192) shl 8) + (binary[pos++].toInt() and 0xFF) + 192
                    first == 255 -> ByteBuffer.wrap(binary, pos, 4).order(ByteOrder.BIG_ENDIAN).int.also { pos += 4 }
                    else -> throw FileCryptoException("Partial body length OpenPGP packets are not supported.")
                }
                if (len < 0 || pos + len > binary.size) break
                packets += tag to binary.copyOfRange(pos, pos + len)
                pos += len
            } else {
                // Old-format packet
                val tag = (ctb shr 2) and 0x0F
                val lenType = ctb and 0x03
                val len = when (lenType) {
                    0 -> binary[pos++].toInt() and 0xFF
                    1 -> ByteBuffer.wrap(binary, pos, 2).order(ByteOrder.BIG_ENDIAN).short.toInt().also { pos += 2 } and 0xFFFF
                    2 -> ByteBuffer.wrap(binary, pos, 4).order(ByteOrder.BIG_ENDIAN).int.also { pos += 4 }
                    else -> binary.size - pos
                }
                if (len < 0 || pos + len > binary.size) break
                packets += tag to binary.copyOfRange(pos, pos + len)
                pos += len
            }
        }
        return packets
    }

    private fun computeV4Fingerprint(pubKeyBody: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-1")
        md.update(0x99.toByte())
        md.update(ByteBuffer.allocate(2).order(ByteOrder.BIG_ENDIAN).putShort(pubKeyBody.size.toShort()).array())
        md.update(pubKeyBody)
        return md.digest()
    }

    private fun readMpi(buf: ByteBuffer): BigInteger = BigInteger(1, readMpiBytes(buf))

    private fun readMpiBytes(buf: ByteBuffer): ByteArray {
        val bitLen = buf.short.toInt() and 0xFFFF
        val byteLen = (bitLen + 7) / 8
        if (byteLen < 0 || byteLen > buf.remaining()) throw FileCryptoException("Invalid OpenPGP MPI length.")
        return ByteArray(byteLen).also { buf.get(it) }
    }

    private fun encodeMpi(v: BigInteger): ByteArray {
        val raw = v.toByteArray().let { if (it.size > 1 && it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it }
        val bitLen = v.bitLength().coerceAtLeast(1)
        return ByteBuffer.allocate(2 + raw.size).order(ByteOrder.BIG_ENDIAN).putShort(bitLen.toShort()).put(raw).array()
    }

    private fun encodeNewFormatPacket(tag: Int, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0xC0 or (tag and 0x3F))
        val len = body.size
        when {
            len < 192 -> out.write(len)
            len < 8384 -> {
                val adj = len - 192
                out.write((adj shr 8) + 192)
                out.write(adj and 0xFF)
            }
            else -> {
                out.write(255)
                out.write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(len).array())
            }
        }
        out.write(body)
        return out.toByteArray()
    }

    private fun formatArmor(label: String, payload: ByteArray): String {
        val crc = crc24(payload)
        val crcBytes = byteArrayOf(((crc shr 16) and 0xFF).toByte(), ((crc shr 8) and 0xFF).toByte(), (crc and 0xFF).toByte())
        val b64 = Base64.getEncoder().encodeToString(payload)
        return buildString {
            append("-----BEGIN ").append(label).append("-----\n\n")
            b64.chunked(64).forEach { append(it).append('\n') }
            append('=').append(Base64.getEncoder().encodeToString(crcBytes)).append('\n')
            append("-----END ").append(label).append("-----\n")
        }
    }

    internal fun crc24(data: ByteArray): Int {
        var crc = 0xB704CE
        for (b in data) {
            crc = crc xor ((b.toInt() and 0xFF) shl 16)
            repeat(8) {
                crc = crc shl 1
                if ((crc and 0x1000000) != 0) crc = crc xor 0x1864CFB
            }
        }
        return crc and 0xFFFFFF
    }

    private fun hashAlgoToJca(id: Int): String = when (id) {
        HASH_SHA1 -> "SHA-1"
        HASH_SHA256 -> "SHA-256"
        HASH_SHA384 -> "SHA-384"
        HASH_SHA512 -> "SHA-512"
        else -> throw FileCryptoException("Unsupported OpenPGP hash algorithm id: $id")
    }

    private fun digestInfoPrefix(hashJca: String): ByteArray = when (hashJca) {
        "SHA-1" -> byteArrayOf(0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2B, 0x0E, 0x03, 0x02, 0x1A, 0x05, 0x00, 0x04, 0x14)
        "SHA-256" -> byteArrayOf(0x30, 0x31, 0x30, 0x0D, 0x06, 0x09, 0x60, 0x86.toByte(), 0x48, 0x01, 0x65, 0x03, 0x04, 0x02, 0x01, 0x05, 0x00, 0x04, 0x20)
        "SHA-384" -> byteArrayOf(0x30, 0x41, 0x30, 0x0D, 0x06, 0x09, 0x60, 0x86.toByte(), 0x48, 0x01, 0x65, 0x03, 0x04, 0x02, 0x02, 0x05, 0x00, 0x04, 0x30)
        "SHA-512" -> byteArrayOf(0x30, 0x51, 0x30, 0x0D, 0x06, 0x09, 0x60, 0x86.toByte(), 0x48, 0x01, 0x65, 0x03, 0x04, 0x02, 0x03, 0x05, 0x00, 0x04, 0x40)
        else -> throw FileCryptoException("Unsupported RSA DigestInfo hash: $hashJca")
    }

    private fun copyFixed(value: BigInteger, dest: ByteArray, offset: Int, length: Int) {
        val raw = value.toByteArray()
        val trimmed = if (raw.size > 1 && raw[0] == 0.toByte()) raw.copyOfRange(1, raw.size) else raw
        val copyLen = minOf(trimmed.size, length)
        System.arraycopy(trimmed, trimmed.size - copyLen, dest, offset + length - copyLen, copyLen)
    }
}
