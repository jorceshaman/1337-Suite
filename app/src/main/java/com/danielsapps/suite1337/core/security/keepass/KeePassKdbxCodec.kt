package com.danielsapps.suite1337.core.security.keepass

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Arrays

/**
 * Pure-Kotlin + BouncyCastle KeePass `.kdbx` v3.1, v4.0, and v4.1 reader and writer.
 *
 * Supports `Argon2d`, `Argon2id`, and `AES-KDF`, outer `AES-256-CBC` and `ChaCha20`,
 * KDBX4 header SHA-256 + HMAC-SHA256 & HMAC block stream integrity verification, KDBX3.1
 * hashed block stream, GZip XML payload, and inner `ChaCha20` / `Salsa20` secret masking.
 */
object KeePassKdbxCodec {

    private const val SIG_1 = 0x9AA2D903.toInt()
    private const val SIG_2 = 0xB54BFB67.toInt()
    private const val END_OF_HEADER = 0
    private const val FIELD_CIPHER_ID = 2
    private const val FIELD_COMPRESSION_FLAGS = 3
    private const val FIELD_MASTER_SEED = 4
    private const val FIELD_TRANSFORM_SEED = 5
    private const val FIELD_TRANSFORM_ROUNDS = 6
    private const val FIELD_ENCRYPTION_IV = 7
    private const val FIELD_PROTECTED_STREAM_KEY = 8
    private const val FIELD_STREAM_START_BYTES = 9
    private const val FIELD_INNER_RANDOM_STREAM_ID = 10
    private const val FIELD_KDF_PARAMETERS = 11

    private const val INNER_END = 0
    private const val INNER_STREAM_ID = 1
    private const val INNER_STREAM_KEY = 2
    private const val INNER_BINARY = 3

    fun read(
        kdbxBytes: ByteArray,
        masterPassword: CharArray?,
        keyfileBytes: ByteArray? = null
    ): KeePassDatabase {
        val composite = KeePassCryptoPrimitives.deriveCompositeKey(masterPassword, keyfileBytes)
        return try {
            readWithCompositeKey(kdbxBytes, composite)
        } finally {
            Arrays.fill(composite, 0.toByte())
        }
    }

    fun readWithCompositeKey(kdbxBytes: ByteArray, compositeKey: ByteArray): KeePassDatabase {
        if (kdbxBytes.size < 16) throw KeePassException("File is too small to be a valid .kdbx database.")
        val headerOut = ByteArrayOutputStream()
        val input = ByteArrayInputStream(kdbxBytes)

        val sigHeader = KeePassCryptoPrimitives.readExact(input, 12)
        headerOut.write(sigHeader)
        val sigBuf = ByteBuffer.wrap(sigHeader).order(ByteOrder.LITTLE_ENDIAN)
        val sig1 = sigBuf.int
        val sig2 = sigBuf.int
        if (sig1 != SIG_1 || sig2 != SIG_2) {
            throw KeePassException("Invalid KDBX magic signature.")
        }
        val version = KeePassFormatVersion.fromVersionInt(sigBuf.int)

        var outerCipher = KeePassOuterCipher.AES_256_CBC
        var compressed = true
        var masterSeed = ByteArray(0)
        var encryptionIv = ByteArray(0)
        var transformSeed = ByteArray(0)
        var transformRounds = 60_000L
        var streamKey = ByteArray(0)
        var streamStartBytes = ByteArray(0)
        var innerStreamCipher = KeePassInnerStreamCipher.SALSA20
        var kdfParamsRaw: ByteArray? = null

        while (true) {
            val idByte = input.read()
            if (idByte < 0) throw KeePassIntegrityException("Truncated KDBX outer header.")
            headerOut.write(idByte)
            val lenRaw = KeePassCryptoPrimitives.readExact(input, if (version.isV4) 4 else 2)
            headerOut.write(lenRaw)
            val len = if (version.isV4) {
                ByteBuffer.wrap(lenRaw).order(ByteOrder.LITTLE_ENDIAN).int
            } else {
                ByteBuffer.wrap(lenRaw).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
            }
            if (len < 0 || len > 16 * 1024 * 1024) throw KeePassIntegrityException("Invalid KDBX header field length: $len")
            val data = if (len == 0) ByteArray(0) else KeePassCryptoPrimitives.readExact(input, len)
            headerOut.write(data)
            when (idByte) {
                END_OF_HEADER -> break
                FIELD_CIPHER_ID -> outerCipher = KeePassOuterCipher.fromUuidBytes(data)
                FIELD_COMPRESSION_FLAGS -> compressed = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).int != 0
                FIELD_MASTER_SEED -> masterSeed = data
                FIELD_TRANSFORM_SEED -> transformSeed = data
                FIELD_TRANSFORM_ROUNDS -> transformRounds = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).long
                FIELD_ENCRYPTION_IV -> encryptionIv = data
                FIELD_PROTECTED_STREAM_KEY -> streamKey = data
                FIELD_STREAM_START_BYTES -> streamStartBytes = data
                FIELD_INNER_RANDOM_STREAM_ID -> innerStreamCipher =
                    KeePassInnerStreamCipher.fromId(ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).int)
                FIELD_KDF_PARAMETERS -> kdfParamsRaw = data
            }
        }

        val rawHeader = headerOut.toByteArray()
        val kdfConfig = if (version.isV4) {
            val rawKdf = kdfParamsRaw ?: throw KeePassException("Missing KDBX4 KDF parameters.")
            KeePassCryptoPrimitives.parseKdfVariantDictionary(rawKdf)
        } else {
            KeePassKdfConfig.AesKdf(seed = transformSeed, rounds = transformRounds)
        }

        val transformed = KeePassCryptoPrimitives.transformCompositeKey(compositeKey, kdfConfig)
        val cipherKey = KeePassCryptoPrimitives.deriveCipherKey(masterSeed, transformed)
        val hmacKey64 = if (version.isV4) KeePassCryptoPrimitives.deriveHmacKey64(masterSeed, transformed) else ByteArray(0)
        return try {
            if (version.isV4) {
                val expectedHeaderHash = KeePassCryptoPrimitives.readExact(input, 32)
                val actualHeaderHash = KeePassCryptoPrimitives.sha256(rawHeader)
                if (!MessageDigest.isEqual(actualHeaderHash, expectedHeaderHash)) {
                    throw KeePassIntegrityException("KDBX4 header SHA-256 mismatch (header tampered).")
                }
                val expectedHeaderHmac = KeePassCryptoPrimitives.readExact(input, 32)
                val actualHeaderHmac = KeePassCryptoPrimitives.computeKdbx4HeaderHmac(rawHeader, hmacKey64)
                if (!MessageDigest.isEqual(actualHeaderHmac, expectedHeaderHmac)) {
                    throw KeePassInvalidCredentialsException("Wrong master password/keyfile or tampered KDBX4 header.")
                }
                val encryptedStream = KeePassCryptoPrimitives.readKdbx4HmacBlockStream(input, hmacKey64)
                val decrypted = try {
                    KeePassCryptoPrimitives.decryptOuter(encryptedStream, outerCipher, cipherKey, encryptionIv)
                } catch (e: Exception) {
                    throw KeePassInvalidCredentialsException("Failed to decrypt KDBX4 payload.", e)
                }
                val payload = if (compressed) KeePassXmlCodec.gunzip(decrypted) else decrypted
                val (innerCipher, innerKey, binaries, xmlOffset) = parseKdbx4InnerHeader(payload)
                val xmlBytes = payload.copyOfRange(xmlOffset, payload.size)
                KeePassCryptoPrimitives.InnerRandomStream(innerCipher, innerKey).use { innerStream ->
                    try {
                        KeePassXmlCodec.parseXmlPayload(
                            xmlBytes = xmlBytes,
                            formatVersion = version,
                            outerCipher = outerCipher,
                            innerStreamCipher = innerCipher,
                            compressed = compressed,
                            kdfConfig = kdfConfig,
                            innerStream = innerStream,
                            innerBinaries = binaries
                        )
                    } finally {
                        Arrays.fill(innerKey, 0.toByte())
                        Arrays.fill(xmlBytes, 0.toByte())
                        Arrays.fill(payload, 0.toByte())
                        Arrays.fill(decrypted, 0.toByte())
                    }
                }
            } else {
                val remaining = input.readBytes()
                val decrypted = try {
                    KeePassCryptoPrimitives.decryptOuter(remaining, outerCipher, cipherKey, encryptionIv)
                } catch (e: Exception) {
                    throw KeePassInvalidCredentialsException("Wrong master password/keyfile for KDBX3.1 vault.", e)
                }
                if (decrypted.size < 32 || !MessageDigest.isEqual(decrypted.copyOfRange(0, 32), streamStartBytes)) {
                    Arrays.fill(decrypted, 0.toByte())
                    throw KeePassInvalidCredentialsException("Wrong master password/keyfile (start bytes mismatch).")
                }
                val blockBytes = KeePassCryptoPrimitives.readKdbx3HashedBlockStream(
                    ByteArrayInputStream(decrypted, 32, decrypted.size - 32)
                )
                val xmlBytes = if (compressed) KeePassXmlCodec.gunzip(blockBytes) else blockBytes
                KeePassCryptoPrimitives.InnerRandomStream(innerStreamCipher, streamKey).use { innerStream ->
                    try {
                        KeePassXmlCodec.parseXmlPayload(
                            xmlBytes = xmlBytes,
                            formatVersion = version,
                            outerCipher = outerCipher,
                            innerStreamCipher = innerStreamCipher,
                            compressed = compressed,
                            kdfConfig = kdfConfig,
                            innerStream = innerStream,
                            innerBinaries = emptyList()
                        )
                    } finally {
                        Arrays.fill(xmlBytes, 0.toByte())
                        Arrays.fill(blockBytes, 0.toByte())
                        Arrays.fill(decrypted, 0.toByte())
                    }
                }
            }
        } finally {
            Arrays.fill(transformed, 0.toByte())
            Arrays.fill(cipherKey, 0.toByte())
            Arrays.fill(hmacKey64, 0.toByte())
            Arrays.fill(streamKey, 0.toByte())
        }
    }

    fun write(
        db: KeePassDatabase,
        masterPassword: CharArray?,
        keyfileBytes: ByteArray? = null,
        secureRandom: SecureRandom = SecureRandom()
    ): ByteArray {
        val composite = KeePassCryptoPrimitives.deriveCompositeKey(masterPassword, keyfileBytes)
        return try {
            writeWithCompositeKey(db, composite, secureRandom)
        } finally {
            Arrays.fill(composite, 0.toByte())
        }
    }

    fun writeWithCompositeKey(
        db: KeePassDatabase,
        compositeKey: ByteArray,
        secureRandom: SecureRandom = SecureRandom()
    ): ByteArray {
        val version = db.formatVersion
        val masterSeed = ByteArray(32).also { secureRandom.nextBytes(it) }
        val encryptionIv = ByteArray(db.outerCipher.ivLength).also { secureRandom.nextBytes(it) }
        val innerStreamCipher = if (version.isV4) db.innerStreamCipher else {
            if (db.innerStreamCipher == KeePassInnerStreamCipher.CHACHA20) KeePassInnerStreamCipher.SALSA20 else db.innerStreamCipher
        }
        val innerStreamKey = ByteArray(if (innerStreamCipher == KeePassInnerStreamCipher.CHACHA20) 64 else 32)
            .also { secureRandom.nextBytes(it) }
        val startBytes = ByteArray(32).also { secureRandom.nextBytes(it) }

        val freshKdf: KeePassKdfConfig = when (val cur = db.kdfConfig) {
            is KeePassKdfConfig.Argon2 -> if (version.isV4) {
                cur.copy(salt = ByteArray(cur.salt.size.coerceAtLeast(32)).also { secureRandom.nextBytes(it) })
            } else {
                KeePassKdfConfig.AesKdf(ByteArray(32).also { secureRandom.nextBytes(it) }, 60_000L)
            }
            is KeePassKdfConfig.AesKdf -> cur.copy(seed = ByteArray(32).also { secureRandom.nextBytes(it) })
        }

        val headerOut = ByteArrayOutputStream()
        headerOut.write(
            ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(SIG_1).putInt(SIG_2).putInt(version.versionInt).array()
        )
        fun writeField(id: Int, data: ByteArray) {
            headerOut.write(id)
            val lenBytes = if (version.isV4) {
                ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(data.size).array()
            } else {
                ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(data.size.toShort()).array()
            }
            headerOut.write(lenBytes)
            headerOut.write(data)
        }

        writeField(FIELD_CIPHER_ID, db.outerCipher.uuidBytes)
        writeField(FIELD_COMPRESSION_FLAGS, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(if (db.compressed) 1 else 0).array())
        writeField(FIELD_MASTER_SEED, masterSeed)
        if (version.isV4) {
            writeField(FIELD_ENCRYPTION_IV, encryptionIv)
            writeField(FIELD_KDF_PARAMETERS, KeePassCryptoPrimitives.kdfToVariantDictionary(freshKdf))
        } else {
            val aes = freshKdf as KeePassKdfConfig.AesKdf
            writeField(FIELD_TRANSFORM_SEED, aes.seed)
            writeField(FIELD_TRANSFORM_ROUNDS, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(aes.rounds).array())
            writeField(FIELD_ENCRYPTION_IV, encryptionIv)
            writeField(FIELD_PROTECTED_STREAM_KEY, innerStreamKey)
            writeField(FIELD_STREAM_START_BYTES, startBytes)
            writeField(FIELD_INNER_RANDOM_STREAM_ID, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(innerStreamCipher.id).array())
        }
        writeField(END_OF_HEADER, byteArrayOf(0x0D, 0x0A, 0x0D, 0x0A))

        val rawHeader = headerOut.toByteArray()
        val transformed = KeePassCryptoPrimitives.transformCompositeKey(compositeKey, freshKdf)
        val cipherKey = KeePassCryptoPrimitives.deriveCipherKey(masterSeed, transformed)
        val hmacKey64 = if (version.isV4) KeePassCryptoPrimitives.deriveHmacKey64(masterSeed, transformed) else ByteArray(0)

        return try {
            KeePassCryptoPrimitives.InnerRandomStream(innerStreamCipher, innerStreamKey).use { innerStream ->
                val (xmlBytes, binaries) = KeePassXmlCodec.writeXmlPayload(db, innerStream)
                if (version.isV4) {
                    val innerHeaderOut = ByteArrayOutputStream()
                    fun writeInner(id: Int, data: ByteArray) {
                        innerHeaderOut.write(id)
                        innerHeaderOut.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(data.size).array())
                        innerHeaderOut.write(data)
                    }
                    writeInner(INNER_STREAM_ID, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(innerStreamCipher.id).array())
                    writeInner(INNER_STREAM_KEY, innerStreamKey)
                    binaries.forEach { (isProtected, bytes) ->
                        val flagged = ByteArray(1 + bytes.size)
                        flagged[0] = if (isProtected) 1 else 0
                        System.arraycopy(bytes, 0, flagged, 1, bytes.size)
                        writeInner(INNER_BINARY, flagged)
                    }
                    writeInner(INNER_END, ByteArray(0))

                    val rawPayload = ByteArrayOutputStream().apply {
                        write(innerHeaderOut.toByteArray())
                        write(xmlBytes)
                    }.toByteArray()
                    val body = if (db.compressed) KeePassXmlCodec.gzip(rawPayload) else rawPayload
                    val encryptedBody = KeePassCryptoPrimitives.encryptOuter(body, db.outerCipher, cipherKey, encryptionIv)
                    val blockStream = KeePassCryptoPrimitives.writeKdbx4HmacBlockStream(encryptedBody, hmacKey64)
                    val out = ByteArrayOutputStream()
                    out.write(rawHeader)
                    out.write(KeePassCryptoPrimitives.sha256(rawHeader))
                    out.write(KeePassCryptoPrimitives.computeKdbx4HeaderHmac(rawHeader, hmacKey64))
                    out.write(blockStream)
                    Arrays.fill(xmlBytes, 0.toByte())
                    Arrays.fill(rawPayload, 0.toByte())
                    out.toByteArray()
                } else {
                    val body = if (db.compressed) KeePassXmlCodec.gzip(xmlBytes) else xmlBytes
                    val blocks = KeePassCryptoPrimitives.writeKdbx3HashedBlockStream(body)
                    val plain = ByteArrayOutputStream().apply {
                        write(startBytes)
                        write(blocks)
                    }.toByteArray()
                    val encrypted = KeePassCryptoPrimitives.encryptOuter(plain, db.outerCipher, cipherKey, encryptionIv)
                    val out = ByteArrayOutputStream()
                    out.write(rawHeader)
                    out.write(encrypted)
                    Arrays.fill(xmlBytes, 0.toByte())
                    Arrays.fill(plain, 0.toByte())
                    out.toByteArray()
                }
            }
        } finally {
            Arrays.fill(transformed, 0.toByte())
            Arrays.fill(cipherKey, 0.toByte())
            Arrays.fill(hmacKey64, 0.toByte())
            Arrays.fill(innerStreamKey, 0.toByte())
        }
    }

    private data class ParsedInnerHeader(
        val innerCipher: KeePassInnerStreamCipher,
        val innerKey: ByteArray,
        val binaries: List<Pair<Boolean, ByteArray>>,
        val xmlOffset: Int
    )

    private fun parseKdbx4InnerHeader(payload: ByteArray): ParsedInnerHeader {
        val input = ByteArrayInputStream(payload)
        var consumed = 0
        var innerCipher = KeePassInnerStreamCipher.CHACHA20
        var innerKey = ByteArray(0)
        val binaries = mutableListOf<Pair<Boolean, ByteArray>>()
        while (true) {
            val id = input.read()
            if (id < 0) throw KeePassIntegrityException("Truncated KDBX4 inner header.")
            val lenRaw = KeePassCryptoPrimitives.readExact(input, 4)
            val len = ByteBuffer.wrap(lenRaw).order(ByteOrder.LITTLE_ENDIAN).int
            if (len < 0 || len > 64 * 1024 * 1024) throw KeePassIntegrityException("Invalid KDBX4 inner header length: $len")
            val data = if (len == 0) ByteArray(0) else KeePassCryptoPrimitives.readExact(input, len)
            consumed += 1 + 4 + len
            when (id) {
                INNER_END -> break
                INNER_STREAM_ID -> innerCipher =
                    KeePassInnerStreamCipher.fromId(ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).int)
                INNER_STREAM_KEY -> innerKey = data
                INNER_BINARY -> {
                    if (data.isNotEmpty()) {
                        val isProtected = (data[0].toInt() and 0x01) != 0
                        binaries += isProtected to data.copyOfRange(1, data.size)
                    }
                }
            }
        }
        return ParsedInnerHeader(innerCipher, innerKey, binaries, consumed)
    }
}
