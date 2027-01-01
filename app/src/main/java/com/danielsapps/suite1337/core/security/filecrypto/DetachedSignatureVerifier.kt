package com.danielsapps.suite1337.core.security.filecrypto

import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.security.BouncyCastleInitializer
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Locale
import org.bouncycastle.crypto.digests.Blake2bDigest
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer

enum class SignatureVerificationStatus {
    VERIFIED_AUTHENTIC,
    SIGNATURE_MISMATCH,
    MISSING_PUBLIC_KEY,
    INVALID_OR_UNSUPPORTED
}

data class SignatureVerificationResult(
    val status: SignatureVerificationStatus,
    val algorithmLabel: String,
    val fingerprintHex: String? = null,
    val keyIdHex: String? = null,
    val signerIdentity: String? = null,
    val bytesVerified: Long = 0L,
    val detailMessage: String? = null
) {
    val isAuthentic: Boolean get() = status == SignatureVerificationStatus.VERIFIED_AUTHENTIC
}

/**
 * Streaming `64 KiB` detached signature verifier & signer supporting:
 * - OpenPGP (`.asc` / `.sig` — RSA, ECDSA, EdDSA/Ed25519)
 * - Raw / Base64 / Hex / PEM `Ed25519` `.sig`
 * - Minisign `.minisig` (`ED` BLAKE2b-512 & `Ed` Ed25519)
 * - X.509 certificate / PEM SPKI `RSA` & `ECDSA` signatures
 */
class DetachedSignatureVerifier {

    fun verifyStreaming(
        openPayload: () -> InputStream,
        signatureBytes: ByteArray,
        publicKeyBytes: ByteArray?,
        payloadFileName: String = ""
    ): SignatureVerificationResult = runCatching {
        BouncyCastleInitializer.ensureInstalled()
        val sigText = runCatching { String(signatureBytes, Charsets.UTF_8) }.getOrNull().orEmpty()

        // 1. OpenPGP ASCII-armored or binary signature packet (Tag 2)
        if (sigText.contains("-----BEGIN PGP SIGNATURE-----") || looksLikeBinaryOpenPgpSig(signatureBytes)) {
            val parsedSig = OpenPgpDetachedVerifier.parseDetachedSignature(signatureBytes)
            if (publicKeyBytes == null || publicKeyBytes.isEmpty()) {
                return@runCatching SignatureVerificationResult(
                    status = SignatureVerificationStatus.MISSING_PUBLIC_KEY,
                    algorithmLabel = "OpenPGP (algo ${parsedSig.pubKeyAlgo})",
                    keyIdHex = parsedSig.issuerKeyIdHex,
                    fingerprintHex = parsedSig.issuerFingerprintHex,
                    detailMessage = "Provide matching OpenPGP public key (.asc / .gpg / .pgp)."
                )
            }
            val keys = OpenPgpDetachedVerifier.parsePublicKeys(publicKeyBytes)
            if (keys.isEmpty()) {
                return@runCatching SignatureVerificationResult(
                    status = SignatureVerificationStatus.INVALID_OR_UNSUPPORTED,
                    algorithmLabel = "OpenPGP",
                    detailMessage = "No valid OpenPGP public key found."
                )
            }
            var bytesRead = 0L
            val (ok, matchedKey) = openPayload().use { rawIn ->
                val counting = CountingInputStream(rawIn)
                val res = OpenPgpDetachedVerifier.verifyDetachedStreaming(counting, parsedSig, keys)
                bytesRead = counting.bytesRead
                res
            }
            return@runCatching SignatureVerificationResult(
                status = if (ok) SignatureVerificationStatus.VERIFIED_AUTHENTIC else SignatureVerificationStatus.SIGNATURE_MISMATCH,
                algorithmLabel = matchedKey?.algorithmLabel ?: "OpenPGP",
                fingerprintHex = matchedKey?.fingerprintHex ?: parsedSig.issuerFingerprintHex,
                keyIdHex = matchedKey?.keyIdHex ?: parsedSig.issuerKeyIdHex,
                signerIdentity = matchedKey?.userId,
                bytesVerified = bytesRead
            )
        }

        // 2. Minisign (.minisig)
        if (sigText.contains("untrusted comment:") && sigText.lines().size >= 2) {
            return@runCatching verifyMinisign(openPayload, sigText, publicKeyBytes)
        }

        // 3. Raw / Base64 / Hex Ed25519 or X.509 RSA / ECDSA detached signature
        val decodedSig = decodeRawSignatureBytes(signatureBytes, sigText)
        if (publicKeyBytes == null || publicKeyBytes.isEmpty()) {
            return@runCatching SignatureVerificationResult(
                status = SignatureVerificationStatus.MISSING_PUBLIC_KEY,
                algorithmLabel = "Detached Signature (${decodedSig.size} B)",
                detailMessage = "Provide a matching public key or X.509 certificate (.pem / .pub / .crt)."
            )
        }
        val keyText = runCatching { String(publicKeyBytes, Charsets.UTF_8) }.getOrNull().orEmpty()
        // Ed25519 public key (raw 32B, Base64/Hex, ssh-ed25519, or OpenPGP/PEM SPKI)
        val rawEdPub = tryExtractEd25519PublicKey(publicKeyBytes, keyText)
        if (rawEdPub != null && decodedSig.size == 64) {
            return@runCatching verifyRawEd25519Streaming(openPayload, decodedSig, rawEdPub)
        }

        // X.509 certificate or PEM SPKI (RSA / ECDSA / Ed25519)
        val (pubKey, signerUid, fpHex) = parseX509OrSpkiKey(publicKeyBytes, keyText)
            ?: return@runCatching SignatureVerificationResult(
                status = SignatureVerificationStatus.INVALID_OR_UNSUPPORTED,
                algorithmLabel = "Unknown Key Format",
                detailMessage = "Could not parse public key or certificate for $payloadFileName."
            )
        val jcaSigAlgo = when (pubKey.algorithm.uppercase(Locale.US)) {
            "RSA" -> "SHA256withRSA"
            "EC", "ECDSA" -> "SHA256withECDSA"
            "ED25519", "EDDSA" -> "Ed25519"
            else -> return@runCatching SignatureVerificationResult(
                status = SignatureVerificationStatus.INVALID_OR_UNSUPPORTED,
                algorithmLabel = pubKey.algorithm
            )
        }
        val verifier = Signature.getInstance(jcaSigAlgo)
        verifier.initVerify(pubKey)
        var bytesRead = 0L
        openPayload().use { inp ->
            val buf = ByteArray(CHUNK_BYTES)
            while (true) {
                val n = inp.read(buf)
                if (n <= 0) break
                verifier.update(buf, 0, n)
                bytesRead += n
            }
        }
        val ok = runCatching { verifier.verify(decodedSig) }.getOrDefault(false)
        SignatureVerificationResult(
            status = if (ok) SignatureVerificationStatus.VERIFIED_AUTHENTIC else SignatureVerificationStatus.SIGNATURE_MISMATCH,
            algorithmLabel = "X.509 $jcaSigAlgo",
            fingerprintHex = fpHex,
            keyIdHex = fpHex.takeLast(16),
            signerIdentity = signerUid,
            bytesVerified = bytesRead
        )
    }.getOrElse { err ->
        SignatureVerificationResult(
            status = SignatureVerificationStatus.INVALID_OR_UNSUPPORTED,
            algorithmLabel = "Error",
            detailMessage = err.message ?: err.javaClass.simpleName
        )
    }

    fun signDetachedRawEd25519(payloadStream: InputStream, ed25519Seed: ByteArray): Pair<ByteArray, String> {
        BouncyCastleInitializer.ensureInstalled()
        val priv = Ed25519PrivateKeyParameters(ed25519Seed, 0)
        val pub = priv.generatePublicKey().encoded
        val fp = sha256Hex(pub)
        val signer = Ed25519Signer().apply { init(true, priv) }
        val buf = ByteArray(CHUNK_BYTES)
        while (true) {
            val n = payloadStream.read(buf)
            if (n <= 0) break
            signer.update(buf, 0, n)
        }
        return signer.generateSignature() to fp
    }

    suspend fun findSiblingPayloadPath(fs: ExplorerFileSystem, signaturePath: String): String? {
        val parent = ExplorerPathUtils.parentPath(signaturePath, fs.rootPath) ?: fs.rootPath
        val sigName = signaturePath.substringAfterLast('/')
        val lower = sigName.lowercase(Locale.US)
        val candidateNames = SIGNATURE_EXTENSIONS.mapNotNull { ext ->
            if (lower.endsWith(ext)) sigName.dropLast(ext.length) else null
        }.distinct()
        for (name in candidateNames) {
            val candidatePath = ExplorerPathUtils.joinPath(parent, name)
            if (runCatching { fs.stat(candidatePath) != null }.getOrDefault(false)) return candidatePath
        }
        return null
    }

    suspend fun findSiblingSignaturePath(fs: ExplorerFileSystem, payloadPath: String): String? {
        val parent = ExplorerPathUtils.parentPath(payloadPath, fs.rootPath) ?: fs.rootPath
        val name = payloadPath.substringAfterLast('/')
        for (ext in SIGNATURE_EXTENSIONS) {
            val candidate = ExplorerPathUtils.joinPath(parent, "$name$ext")
            if (runCatching { fs.stat(candidate) != null }.getOrDefault(false)) return candidate
        }
        return null
    }

    suspend fun findSiblingPublicKeyPath(fs: ExplorerFileSystem, refPath: String): String? {
        val parent = ExplorerPathUtils.parentPath(refPath, fs.rootPath) ?: fs.rootPath
        val list = runCatching { fs.listDirectory(parent, includeHidden = false) }.getOrDefault(emptyList())
        return list.firstOrNull { node ->
            !node.isDirectory && PUBLIC_KEY_EXTENSIONS.any { node.name.endsWith(it, ignoreCase = true) }
        }?.path
    }

    private fun verifyRawEd25519Streaming(
        openPayload: () -> InputStream,
        sig64: ByteArray,
        pub32: ByteArray
    ): SignatureVerificationResult {
        val fp = sha256Hex(pub32)
        val verifier = Ed25519Signer().apply { init(false, Ed25519PublicKeyParameters(pub32, 0)) }
        var total = 0L
        openPayload().use { inp ->
            val buf = ByteArray(CHUNK_BYTES)
            while (true) {
                val n = inp.read(buf)
                if (n <= 0) break
                verifier.update(buf, 0, n)
                total += n
            }
        }
        val ok = verifier.verifySignature(sig64)
        return SignatureVerificationResult(
            status = if (ok) SignatureVerificationStatus.VERIFIED_AUTHENTIC else SignatureVerificationStatus.SIGNATURE_MISMATCH,
            algorithmLabel = "Ed25519",
            fingerprintHex = fp,
            keyIdHex = fp.takeLast(16),
            bytesVerified = total
        )
    }

    private fun verifyMinisign(
        openPayload: () -> InputStream,
        sigText: String,
        pubKeyBytes: ByteArray?
    ): SignatureVerificationResult {
        val sigLines = sigText.lines().filter { it.isNotBlank() }
        val sigBlob = Base64.getDecoder().decode(sigLines[1].trim())
        if (sigBlob.size != 74) {
            return SignatureVerificationResult(SignatureVerificationStatus.INVALID_OR_UNSUPPORTED, "Minisign")
        }
        val alg = String(sigBlob, 0, 2, Charsets.US_ASCII)
        val keyIdHex = sigBlob.copyOfRange(2, 10).joinToString("") { "%02X".format(it) }
        val sig64 = sigBlob.copyOfRange(10, 74)
        if (pubKeyBytes == null || pubKeyBytes.isEmpty()) {
            return SignatureVerificationResult(
                status = SignatureVerificationStatus.MISSING_PUBLIC_KEY,
                algorithmLabel = "Minisign ($alg)",
                keyIdHex = keyIdHex
            )
        }
        val pubText = String(pubKeyBytes, Charsets.UTF_8)
        val pubLine = pubText.lines().firstOrNull { !it.startsWith("untrusted") && it.isNotBlank() }?.trim()
            ?: return SignatureVerificationResult(SignatureVerificationStatus.INVALID_OR_UNSUPPORTED, "Minisign")
        val pubBlob = Base64.getDecoder().decode(pubLine)
        if (pubBlob.size != 42) return SignatureVerificationResult(SignatureVerificationStatus.INVALID_OR_UNSUPPORTED, "Minisign")
        val pub32 = pubBlob.copyOfRange(10, 42)
        val fp = sha256Hex(pub32)
        val verifier = Ed25519Signer().apply { init(false, Ed25519PublicKeyParameters(pub32, 0)) }
        var total = 0L
        if (alg == "ED") {
            val blake = Blake2bDigest(512)
            openPayload().use { inp ->
                val buf = ByteArray(CHUNK_BYTES)
                while (true) {
                    val n = inp.read(buf)
                    if (n <= 0) break
                    blake.update(buf, 0, n)
                    total += n
                }
            }
            val digest = ByteArray(64).also { blake.doFinal(it, 0) }
            verifier.update(digest, 0, digest.size)
        } else {
            openPayload().use { inp ->
                val buf = ByteArray(CHUNK_BYTES)
                while (true) {
                    val n = inp.read(buf)
                    if (n <= 0) break
                    verifier.update(buf, 0, n)
                    total += n
                }
            }
        }
        val ok = verifier.verifySignature(sig64)
        return SignatureVerificationResult(
            status = if (ok) SignatureVerificationStatus.VERIFIED_AUTHENTIC else SignatureVerificationStatus.SIGNATURE_MISMATCH,
            algorithmLabel = if (alg == "ED") "Minisign (BLAKE2b-512 + Ed25519)" else "Minisign (Ed25519)",
            fingerprintHex = fp,
            keyIdHex = keyIdHex,
            bytesVerified = total
        )
    }

    private fun tryExtractEd25519PublicKey(raw: ByteArray, text: String): ByteArray? {
        if (raw.size == 32) return raw
        val trimmed = text.trim()
        if (trimmed.startsWith("ssh-ed25519 ")) {
            val b64 = trimmed.split(Regex("\\s+")).getOrNull(1) ?: return null
            val blob = runCatching { Base64.getDecoder().decode(b64) }.getOrNull() ?: return null
            return if (blob.size >= 32) blob.copyOfRange(blob.size - 32, blob.size) else null
        }
        if (trimmed.contains("-----BEGIN PUBLIC KEY-----")) {
            val b64 = trimmed.substringAfter("-----BEGIN PUBLIC KEY-----")
                .substringBefore("-----END PUBLIC KEY-----")
                .replace(Regex("\\s+"), "")
            val der = runCatching { Base64.getDecoder().decode(b64) }.getOrNull() ?: return null
            if (der.size == 44 && der.copyOfRange(0, 12).contentEquals(ED25519_SPKI_PREFIX)) {
                return der.copyOfRange(12, 44)
            }
        }
        if (trimmed.length == 64 && trimmed.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            return ByteArray(32) { i -> trimmed.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        }
        val b64Try = runCatching { Base64.getDecoder().decode(trimmed.replace(Regex("\\s+"), "")) }.getOrNull()
        if (b64Try != null && b64Try.size == 32) return b64Try
        return null
    }

    private fun parseX509OrSpkiKey(raw: ByteArray, text: String): Triple<PublicKey, String?, String>? {
        runCatching {
            val cert = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(raw)) as X509Certificate
            val fp = sha256Hex(cert.encoded)
            return Triple(cert.publicKey, cert.subjectX500Principal?.name, fp)
        }
        val der = if (text.contains("-----BEGIN PUBLIC KEY-----")) {
            val b64 = text.substringAfter("-----BEGIN PUBLIC KEY-----")
                .substringBefore("-----END PUBLIC KEY-----")
                .replace(Regex("\\s+"), "")
            runCatching { Base64.getDecoder().decode(b64) }.getOrNull() ?: return null
        } else raw
        for (algo in listOf("RSA", "EC", "Ed25519")) {
            runCatching {
                val key = KeyFactory.getInstance(algo).generatePublic(X509EncodedKeySpec(der))
                return Triple(key, null, sha256Hex(der))
            }
        }
        return null
    }

    private fun decodeRawSignatureBytes(raw: ByteArray, text: String): ByteArray {
        val trimmed = text.trim()
        if (trimmed.length == 128 && trimmed.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            return ByteArray(64) { i -> trimmed.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        }
        if (raw.size != 64 && trimmed.isNotEmpty() && trimmed.all { it.isLetterOrDigit() || it in "+/=\r\n" }) {
            val dec = runCatching { Base64.getDecoder().decode(trimmed.replace(Regex("\\s+"), "")) }.getOrNull()
            if (dec != null && dec.size >= 64) return dec
        }
        return raw
    }

    private fun looksLikeBinaryOpenPgpSig(bytes: ByteArray): Boolean {
        if (bytes.size < 10) return false
        val first = bytes[0].toInt() and 0xFF
        if ((first and 0x80) == 0) return false
        val tag = if ((first and 0x40) != 0) first and 0x3F else (first shr 2) and 0x0F
        return tag == 2
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02X".format(it) }

    private class CountingInputStream(private val delegate: InputStream) : InputStream() {
        var bytesRead: Long = 0L
            private set

        override fun read(): Int = delegate.read().also { if (it >= 0) bytesRead++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            delegate.read(b, off, len).also { if (it > 0) bytesRead += it }
        override fun close() = delegate.close()
    }

    companion object {
        private const val CHUNK_BYTES = 65_536
        val SIGNATURE_EXTENSIONS = listOf(".sig", ".asc", ".minisig")
        val PUBLIC_KEY_EXTENSIONS = listOf(".pub", ".pem", ".asc", ".gpg", ".pgp", ".crt", ".cer")
        private val ED25519_SPKI_PREFIX = byteArrayOf(
            0x30, 0x2A, 0x30, 0x05, 0x06, 0x03, 0x2B, 0x65, 0x70, 0x03, 0x21, 0x00
        )

        fun isSignatureFileName(name: String): Boolean =
            SIGNATURE_EXTENSIONS.any { name.endsWith(it, ignoreCase = true) }

        fun isEncryptedFileName(name: String): Boolean =
            name.endsWith(".1337enc", ignoreCase = true)

        fun isKeepassFileName(name: String): Boolean =
            name.endsWith(".kdbx", ignoreCase = true)
    }
}
