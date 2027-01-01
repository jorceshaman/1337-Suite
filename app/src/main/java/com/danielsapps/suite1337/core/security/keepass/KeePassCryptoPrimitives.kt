package com.danielsapps.suite1337.core.security.keepass

import com.danielsapps.suite1337.core.security.BouncyCastleInitializer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.CharBuffer
import java.security.MessageDigest
import java.util.Arrays
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.bouncycastle.crypto.engines.ChaCha7539Engine
import org.bouncycastle.crypto.engines.Salsa20Engine
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV

internal object KeePassCryptoPrimitives {

    private const val MIN_ARGON2_MEMORY_KIB = 8
    private const val MAX_ARGON2_MEMORY_KIB = 524_288
    private const val MAX_ARGON2_ITERATIONS = 64L
    private const val MAX_ARGON2_LANES = 16
    private const val MAX_AES_KDF_ROUNDS = 20_000_000L
    private const val MAX_BLOCK_SIZE_BYTES = 64 * 1024 * 1024
    private const val VARIANT_DICT_VERSION: Short = 0x0100

    private val SALSA20_FIXED_IV = byteArrayOf(
        0xE8.toByte(), 0x30, 0x09, 0x4B, 0x97.toByte(), 0x20, 0x5D, 0x2A
    )

    fun deriveCompositeKey(masterPassword: CharArray?, keyfileBytes: ByteArray?): ByteArray {
        val parts = mutableListOf<ByteArray>()
        return try {
            if (masterPassword != null) {
                val cb = CharBuffer.wrap(masterPassword)
                val bb = Charsets.UTF_8.encode(cb)
                val pwBytes = ByteArray(bb.remaining())
                bb.get(pwBytes)
                if (bb.hasArray()) Arrays.fill(bb.array(), 0.toByte())
                try {
                    parts += sha256(pwBytes)
                } finally {
                    Arrays.fill(pwBytes, 0.toByte())
                }
            }
            if (keyfileBytes != null && keyfileBytes.isNotEmpty()) {
                parts += parseKeyfileComponent(keyfileBytes)
            }
            if (parts.isEmpty()) {
                parts += sha256(ByteArray(0))
            }
            val md = MessageDigest.getInstance("SHA-256")
            parts.forEach { md.update(it) }
            md.digest()
        } finally {
            parts.forEach { Arrays.fill(it, 0.toByte()) }
        }
    }

    internal fun parseKeyfileComponent(raw: ByteArray): ByteArray {
        // Attempt KeePass XML keyfile v1.0 / v2.0 first
        val xmlParsed = runCatching { parseXmlKeyfile(raw) }.getOrNull()
        if (xmlParsed != null) return xmlParsed

        if (raw.size == 32) return raw.copyOf()
        val ascii = runCatching { String(raw, Charsets.US_ASCII).trim() }.getOrNull()
        if (ascii != null && ascii.length == 64 && ascii.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            return hexToBytes(ascii)
        }
        return sha256(raw)
    }

    private fun parseXmlKeyfile(raw: ByteArray): ByteArray? {
        val dbf = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            isExpandEntityReferences = false
            runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        val doc = dbf.newDocumentBuilder().parse(ByteArrayInputStream(raw))
        val versionText = doc.getElementsByTagName("Version").item(0)?.textContent?.trim().orEmpty()
        val dataNode = doc.getElementsByTagName("Data").item(0) ?: return null
        val dataText = dataNode.textContent?.trim().orEmpty()
        if (dataText.isEmpty()) return null

        return if (versionText.startsWith("2")) {
            val keyBytes = hexToBytes(dataText.replace(Regex("\\s+"), ""))
            val expectedHashHex = dataNode.attributes?.getNamedItem("Hash")?.nodeValue?.trim().orEmpty()
            if (expectedHashHex.length == 8) {
                val computedPrefix = bytesToHexUpper(sha256(keyBytes).copyOfRange(0, 4))
                if (!computedPrefix.equals(expectedHashHex, ignoreCase = true)) {
                    Arrays.fill(keyBytes, 0.toByte())
                    throw KeePassIntegrityException("Keyfile v2.0 hash verification failed.")
                }
            }
            keyBytes
        } else {
            Base64.getDecoder().decode(dataText.replace(Regex("\\s+"), ""))
        }
    }

    fun transformCompositeKey(compositeKey: ByteArray, kdf: KeePassKdfConfig): ByteArray {
        require(compositeKey.size == 32) { "Expected 32-byte composite key" }
        BouncyCastleInitializer.ensureInstalled()
        return when (kdf) {
            is KeePassKdfConfig.Argon2 -> {
                val memKiB = kdf.memoryBytes / 1024L
                if (memKiB < MIN_ARGON2_MEMORY_KIB || memKiB > MAX_ARGON2_MEMORY_KIB ||
                    kdf.iterations !in 1L..MAX_ARGON2_ITERATIONS ||
                    kdf.parallelism !in 1..MAX_ARGON2_LANES
                ) {
                    throw KeePassException("Refusing KDBX with unsafe Argon2 parameters.")
                }
                val type = if (kdf.isArgon2id) Argon2Parameters.ARGON2_id else Argon2Parameters.ARGON2_d
                val builder = Argon2Parameters.Builder(type)
                    .withVersion(kdf.version)
                    .withSalt(kdf.salt)
                    .withMemoryAsKB(memKiB.toInt())
                    .withIterations(kdf.iterations.toInt())
                    .withParallelism(kdf.parallelism)
                kdf.secretKey?.takeIf { it.isNotEmpty() }?.let { builder.withSecret(it) }
                kdf.assocData?.takeIf { it.isNotEmpty() }?.let { builder.withAdditional(it) }
                val params = builder.build()
                val out = ByteArray(32)
                try {
                    Argon2BytesGenerator().apply {
                        init(params)
                        generateBytes(compositeKey, out)
                    }
                    out
                } finally {
                    params.clear()
                }
            }
            is KeePassKdfConfig.AesKdf -> {
                if (kdf.seed.size != 32 || kdf.rounds !in 1L..MAX_AES_KDF_ROUNDS) {
                    throw KeePassException("Refusing KDBX with unsafe AES-KDF parameters.")
                }
                val buf = compositeKey.copyOf()
                try {
                    val cipher = Cipher.getInstance("AES/ECB/NoPadding")
                    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(kdf.seed, "AES"))
                    var r = 0L
                    while (r < kdf.rounds) {
                        cipher.update(buf, 0, 16, buf, 0)
                        cipher.update(buf, 16, 16, buf, 16)
                        r++
                    }
                    sha256(buf)
                } finally {
                    Arrays.fill(buf, 0.toByte())
                }
            }
        }
    }

    fun deriveCipherKey(masterSeed: ByteArray, transformedKey: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(masterSeed)
        md.update(transformedKey)
        return md.digest()
    }

    fun deriveHmacKey64(masterSeed: ByteArray, transformedKey: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-512")
        md.update(masterSeed)
        md.update(transformedKey)
        md.update(0x01.toByte())
        return md.digest()
    }

    fun computeKdbx4BlockHmacKey(blockIndex: Long, hmacKey64: ByteArray): ByteArray {
        val leIdx = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(blockIndex).array()
        val md = MessageDigest.getInstance("SHA-512")
        md.update(leIdx)
        md.update(hmacKey64)
        return md.digest()
    }

    fun computeKdbx4HeaderHmac(rawHeaderBytes: ByteArray, hmacKey64: ByteArray): ByteArray {
        val key = computeKdbx4BlockHmacKey(-1L, hmacKey64)
        return try {
            hmacSha256(key, rawHeaderBytes)
        } finally {
            Arrays.fill(key, 0.toByte())
        }
    }

    fun readKdbx4HmacBlockStream(input: InputStream, hmacKey64: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var blockIndex = 0L
        while (true) {
            val expectedHmac = readExact(input, 32)
            val lenBytes = readExact(input, 4)
            val blockSize = ByteBuffer.wrap(lenBytes).order(ByteOrder.LITTLE_ENDIAN).int
            if (blockSize < 0 || blockSize > MAX_BLOCK_SIZE_BYTES) {
                throw KeePassIntegrityException("Invalid HMAC block size: $blockSize")
            }
            val blockData = if (blockSize == 0) ByteArray(0) else readExact(input, blockSize)
            val blockKey = computeKdbx4BlockHmacKey(blockIndex, hmacKey64)
            try {
                val idxBytes = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(blockIndex).array()
                val mac = Mac.getInstance("HmacSHA256")
                mac.init(SecretKeySpec(blockKey, "HmacSHA256"))
                mac.update(idxBytes)
                mac.update(lenBytes)
                if (blockData.isNotEmpty()) mac.update(blockData)
                val actualHmac = mac.doFinal()
                if (!MessageDigest.isEqual(actualHmac, expectedHmac)) {
                    throw KeePassIntegrityException("HMAC mismatch at KDBX4 block $blockIndex.")
                }
            } finally {
                Arrays.fill(blockKey, 0.toByte())
            }
            if (blockSize == 0) break
            out.write(blockData)
            blockIndex++
        }
        return out.toByteArray()
    }

    fun writeKdbx4HmacBlockStream(plaintextOrCipher: ByteArray, hmacKey64: ByteArray, blockSize: Int = 1024 * 1024): ByteArray {
        val out = ByteArrayOutputStream()
        var offset = 0
        var blockIndex = 0L
        while (offset < plaintextOrCipher.size) {
            val chunkLen = minOf(blockSize, plaintextOrCipher.size - offset)
            val chunk = plaintextOrCipher.copyOfRange(offset, offset + chunkLen)
            appendHmacBlock(out, blockIndex, chunk, hmacKey64)
            offset += chunkLen
            blockIndex++
        }
        appendHmacBlock(out, blockIndex, ByteArray(0), hmacKey64)
        return out.toByteArray()
    }

    private fun appendHmacBlock(out: ByteArrayOutputStream, blockIndex: Long, data: ByteArray, hmacKey64: ByteArray) {
        val idxBytes = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(blockIndex).array()
        val lenBytes = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(data.size).array()
        val blockKey = computeKdbx4BlockHmacKey(blockIndex, hmacKey64)
        val hmac = try {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(blockKey, "HmacSHA256"))
            mac.update(idxBytes)
            mac.update(lenBytes)
            if (data.isNotEmpty()) mac.update(data)
            mac.doFinal()
        } finally {
            Arrays.fill(blockKey, 0.toByte())
        }
        out.write(hmac)
        out.write(lenBytes)
        if (data.isNotEmpty()) out.write(data)
    }

    fun readKdbx3HashedBlockStream(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        var expectedIndex = 0
        while (true) {
            val idx = ByteBuffer.wrap(readExact(input, 4)).order(ByteOrder.LITTLE_ENDIAN).int
            if (idx != expectedIndex) {
                throw KeePassIntegrityException("KDBX3 block index mismatch: expected $expectedIndex, got $idx")
            }
            val expectedHash = readExact(input, 32)
            val size = ByteBuffer.wrap(readExact(input, 4)).order(ByteOrder.LITTLE_ENDIAN).int
            if (size < 0 || size > MAX_BLOCK_SIZE_BYTES) {
                throw KeePassIntegrityException("Invalid KDBX3 block size: $size")
            }
            if (size == 0) {
                if (expectedHash.any { it.toInt() != 0 }) {
                    throw KeePassIntegrityException("Invalid KDBX3 terminal block hash.")
                }
                break
            }
            val data = readExact(input, size)
            val actualHash = sha256(data)
            if (!MessageDigest.isEqual(actualHash, expectedHash)) {
                throw KeePassIntegrityException("KDBX3 block SHA-256 mismatch at block $idx.")
            }
            out.write(data)
            expectedIndex++
        }
        return out.toByteArray()
    }

    fun writeKdbx3HashedBlockStream(data: ByteArray, blockSize: Int = 1024 * 1024): ByteArray {
        val out = ByteArrayOutputStream()
        var offset = 0
        var index = 0
        while (offset < data.size) {
            val len = minOf(blockSize, data.size - offset)
            val chunk = data.copyOfRange(offset, offset + len)
            out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(index).array())
            out.write(sha256(chunk))
            out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(len).array())
            out.write(chunk)
            offset += len
            index++
        }
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(index).array())
        out.write(ByteArray(32))
        out.write(ByteArray(4))
        return out.toByteArray()
    }

    fun encryptOuter(data: ByteArray, cipherType: KeePassOuterCipher, key: ByteArray, iv: ByteArray): ByteArray =
        when (cipherType) {
            KeePassOuterCipher.AES_256_CBC -> {
                val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
                c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
                c.doFinal(data)
            }
            KeePassOuterCipher.CHACHA20 -> {
                BouncyCastleInitializer.ensureInstalled()
                val engine = ChaCha7539Engine()
                engine.init(true, ParametersWithIV(KeyParameter(key), iv))
                ByteArray(data.size).also { out -> engine.processBytes(data, 0, data.size, out, 0) }
            }
        }

    fun decryptOuter(data: ByteArray, cipherType: KeePassOuterCipher, key: ByteArray, iv: ByteArray): ByteArray =
        when (cipherType) {
            KeePassOuterCipher.AES_256_CBC -> {
                val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
                c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
                c.doFinal(data)
            }
            KeePassOuterCipher.CHACHA20 -> {
                BouncyCastleInitializer.ensureInstalled()
                val engine = ChaCha7539Engine()
                engine.init(false, ParametersWithIV(KeyParameter(key), iv))
                ByteArray(data.size).also { out -> engine.processBytes(data, 0, data.size, out, 0) }
            }
        }

    class InnerRandomStream(
        val cipher: KeePassInnerStreamCipher,
        keySeed: ByteArray
    ) : AutoCloseable {
        private val chacha: ChaCha7539Engine?
        private val salsa: Salsa20Engine?
        private val derivedKey: ByteArray

        init {
            BouncyCastleInitializer.ensureInstalled()
            when (cipher) {
                KeePassInnerStreamCipher.NONE -> {
                    chacha = null
                    salsa = null
                    derivedKey = ByteArray(0)
                }
                KeePassInnerStreamCipher.CHACHA20 -> {
                    val hash = sha512(keySeed)
                    derivedKey = hash.copyOfRange(0, 32)
                    val nonce = hash.copyOfRange(32, 44)
                    Arrays.fill(hash, 0.toByte())
                    chacha = ChaCha7539Engine().apply {
                        init(true, ParametersWithIV(KeyParameter(derivedKey), nonce))
                    }
                    Arrays.fill(nonce, 0.toByte())
                    salsa = null
                }
                KeePassInnerStreamCipher.SALSA20 -> {
                    derivedKey = sha256(keySeed)
                    salsa = Salsa20Engine().apply {
                        init(true, ParametersWithIV(KeyParameter(derivedKey), SALSA20_FIXED_IV))
                    }
                    chacha = null
                }
            }
        }

        fun transform(input: ByteArray): ByteArray {
            if (input.isEmpty() || cipher == KeePassInnerStreamCipher.NONE) return input.copyOf()
            val out = ByteArray(input.size)
            when (cipher) {
                KeePassInnerStreamCipher.CHACHA20 -> chacha!!.processBytes(input, 0, input.size, out, 0)
                KeePassInnerStreamCipher.SALSA20 -> salsa!!.processBytes(input, 0, input.size, out, 0)
                KeePassInnerStreamCipher.NONE -> Unit
            }
            return out
        }

        override fun close() {
            Arrays.fill(derivedKey, 0.toByte())
            chacha?.reset()
            salsa?.reset()
        }
    }

    fun serializeVariantDictionary(entries: Map<String, Any>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(VARIANT_DICT_VERSION).array())
        for ((key, value) in entries) {
            val keyBytes = key.toByteArray(Charsets.UTF_8)
            val (typeByte, valBytes) = when (value) {
                is Boolean -> 0x08.toByte() to byteArrayOf(if (value) 1 else 0)
                is Int -> 0x04.toByte() to ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
                is Long -> 0x05.toByte() to ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array()
                is String -> 0x18.toByte() to value.toByteArray(Charsets.UTF_8)
                is ByteArray -> 0x42.toByte() to value
                else -> throw KeePassException("Unsupported VariantDictionary value type: ${value.javaClass.simpleName}")
            }
            out.write(byteArrayOf(typeByte))
            out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(keyBytes.size).array())
            out.write(keyBytes)
            out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(valBytes.size).array())
            out.write(valBytes)
        }
        out.write(0)
        return out.toByteArray()
    }

    fun parseVariantDictionary(raw: ByteArray): Map<String, Any> {
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        if (buf.remaining() < 3) throw KeePassException("Truncated VariantDictionary.")
        val version = buf.short.toInt() and 0xFFFF
        if ((version and 0xFF00) > (VARIANT_DICT_VERSION.toInt() and 0xFF00)) {
            throw KeePassException("Unsupported VariantDictionary version: $version")
        }
        val map = LinkedHashMap<String, Any>()
        while (buf.hasRemaining()) {
            val type = buf.get().toInt() and 0xFF
            if (type == 0) break
            val keyLen = buf.int
            if (keyLen < 0 || keyLen > buf.remaining()) throw KeePassException("Invalid VariantDictionary key length.")
            val keyBytes = ByteArray(keyLen).also { buf.get(it) }
            val key = String(keyBytes, Charsets.UTF_8)
            val valLen = buf.int
            if (valLen < 0 || valLen > buf.remaining()) throw KeePassException("Invalid VariantDictionary value length.")
            val valBytes = ByteArray(valLen).also { buf.get(it) }
            val parsed: Any = when (type) {
                0x04 -> ByteBuffer.wrap(valBytes).order(ByteOrder.LITTLE_ENDIAN).int
                0x05, 0x0D -> ByteBuffer.wrap(valBytes).order(ByteOrder.LITTLE_ENDIAN).long
                0x08 -> valBytes.firstOrNull()?.toInt() != 0
                0x0C -> ByteBuffer.wrap(valBytes).order(ByteOrder.LITTLE_ENDIAN).int
                0x18 -> String(valBytes, Charsets.UTF_8)
                0x42 -> valBytes
                else -> valBytes
            }
            map[key] = parsed
        }
        return map
    }

    fun kdfToVariantDictionary(kdf: KeePassKdfConfig): ByteArray = when (kdf) {
        is KeePassKdfConfig.Argon2 -> serializeVariantDictionary(
            buildMap {
                put("\$UUID", hexToBytes(if (kdf.isArgon2id) KeePassKdfConfig.ARGON2ID_UUID_HEX else KeePassKdfConfig.ARGON2D_UUID_HEX))
                put("S", kdf.salt)
                put("P", kdf.parallelism)
                put("I", kdf.iterations)
                put("M", kdf.memoryBytes)
                put("V", kdf.version)
                kdf.secretKey?.takeIf { it.isNotEmpty() }?.let { put("K", it) }
                kdf.assocData?.takeIf { it.isNotEmpty() }?.let { put("A", it) }
            }
        )
        is KeePassKdfConfig.AesKdf -> serializeVariantDictionary(
            mapOf(
                "\$UUID" to hexToBytes(KeePassKdfConfig.AES_KDF_V4_UUID_HEX),
                "S" to kdf.seed,
                "R" to kdf.rounds
            )
        )
    }

    fun parseKdfVariantDictionary(raw: ByteArray): KeePassKdfConfig {
        val map = parseVariantDictionary(raw)
        val uuidBytes = map["\$UUID"] as? ByteArray ?: throw KeePassException("Missing KDF UUID.")
        val hex = bytesToHexUpper(uuidBytes)
        return when (hex) {
            KeePassKdfConfig.ARGON2D_UUID_HEX, KeePassKdfConfig.ARGON2ID_UUID_HEX -> KeePassKdfConfig.Argon2(
                isArgon2id = hex == KeePassKdfConfig.ARGON2ID_UUID_HEX,
                salt = map["S"] as? ByteArray ?: throw KeePassException("Missing Argon2 salt."),
                memoryBytes = (map["M"] as? Number)?.toLong() ?: throw KeePassException("Missing Argon2 memory."),
                iterations = (map["I"] as? Number)?.toLong() ?: throw KeePassException("Missing Argon2 iterations."),
                parallelism = (map["P"] as? Number)?.toInt() ?: throw KeePassException("Missing Argon2 parallelism."),
                version = (map["V"] as? Number)?.toInt() ?: 0x13,
                secretKey = map["K"] as? ByteArray,
                assocData = map["A"] as? ByteArray
            )
            KeePassKdfConfig.AES_KDF_V4_UUID_HEX, KeePassKdfConfig.AES_KDF_V3_UUID_HEX -> KeePassKdfConfig.AesKdf(
                seed = map["S"] as? ByteArray ?: throw KeePassException("Missing AES-KDF seed."),
                rounds = (map["R"] as? Number)?.toLong() ?: throw KeePassException("Missing AES-KDF rounds.")
            )
            else -> throw KeePassException("Unsupported KDF UUID: $hex")
        }
    }

    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)
    fun sha512(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-512").digest(data)

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    internal fun readExact(input: InputStream, count: Int): ByteArray {
        val out = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val n = input.read(out, offset, count - offset)
            if (n <= 0) throw KeePassIntegrityException("Unexpected EOF while reading KDBX stream.")
            offset += n
        }
        return out
    }
}
