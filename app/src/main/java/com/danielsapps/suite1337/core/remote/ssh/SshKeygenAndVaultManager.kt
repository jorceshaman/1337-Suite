package com.danielsapps.suite1337.core.remote.ssh

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.protocols.SftpAuthAndHostKeySupport
import com.danielsapps.suite1337.core.security.BouncyCastleInitializer
import com.danielsapps.suite1337.core.security.SecretVault
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.StringWriter
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PublicKey
import java.security.SecureRandom
import java.security.interfaces.RSAPublicKey
import java.util.Arrays
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.util.PublicKeyFactory
import org.bouncycastle.openssl.jcajce.JcaPEMWriter
import org.bouncycastle.openssl.jcajce.JcaPKCS8Generator
import org.bouncycastle.openssl.jcajce.JceOpenSSLPKCS8EncryptorBuilder
import org.bouncycastle.operator.OperatorCreationException

enum class SshKeyAlgorithm(val label: String, val sshPrefix: String) {
    ED25519("Ed25519", "ssh-ed25519"),
    RSA_4096("RSA-4096", "ssh-rsa");

    companion object {
        fun fromStored(raw: String?): SshKeyAlgorithm =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: ED25519
    }
}

data class SshStoredKeyMeta(
    val keyId: String,
    val label: String,
    val algorithm: SshKeyAlgorithm,
    val publicKeyOpenSsh: String,
    val fingerprintSha256: String,
    val isPassphraseProtected: Boolean,
    val createdAtMs: Long
)

enum class AuthorizedKeysPushOutcome {
    ADDED,
    ALREADY_PRESENT
}

/**
 * On-device `Ed25519` & `RSA-4096` SSH key generator storing PKCS#8 private keys strictly
 * inside Android Keystore-backed [SecretVault], zeroing passphrase `CharArray`s in `finally`,
 * and providing 1-tap idempotent `~/.ssh/authorized_keys` public-key deployment over `SSHJ`.
 */
class SshKeygenAndVaultManager(
    private val metaFile: File,
    private val secretVault: SecretVault,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private val mutex = Mutex()
    private val _keysFlow = MutableStateFlow<List<SshStoredKeyMeta>>(emptyList())
    val keysFlow: StateFlow<List<SshStoredKeyMeta>> = _keysFlow.asStateFlow()

    suspend fun loadKeys(): List<SshStoredKeyMeta> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val loaded = readMetaLocked()
            _keysFlow.value = loaded
            loaded
        }
    }

    suspend fun generateKeyPair(
        label: String,
        algorithm: SshKeyAlgorithm,
        passphraseChars: CharArray? = null
    ): SshStoredKeyMeta = withContext(Dispatchers.IO) {
        val cleanLabel = label.trim().ifBlank { "${algorithm.label.lowercase()}-suite1337" }
        val pwCopy = passphraseChars?.takeIf { it.isNotEmpty() }?.copyOf()
        try {
            BouncyCastleInitializer.ensureInstalled()
            val random = SecureRandom()
            val kp = when (algorithm) {
                SshKeyAlgorithm.ED25519 -> {
                    val gen = KeyPairGenerator.getInstance("Ed25519", "BC")
                    gen.generateKeyPair()
                }
                SshKeyAlgorithm.RSA_4096 -> {
                    val gen = KeyPairGenerator.getInstance("RSA", "BC")
                    gen.initialize(4096, random)
                    gen.generateKeyPair()
                }
            }
            val privatePem = encodePrivateKeyPkcs8Pem(kp.private, pwCopy, random)
            val blob = encodeOpenSshPublicKeyBlob(kp.public, algorithm)
            val openSshPub = "${algorithm.sshPrefix} ${Base64.getEncoder().encodeToString(blob)} ${cleanLabel.replace(' ', '_')}"
            val fp = "SHA256:${Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(blob))}"
            val keyId = "sshk_${UUID.randomUUID().toString().replace("-", "").take(12)}"

            val meta = SshStoredKeyMeta(
                keyId = keyId,
                label = cleanLabel,
                algorithm = algorithm,
                publicKeyOpenSsh = openSshPub,
                fingerprintSha256 = fp,
                isPassphraseProtected = pwCopy != null,
                createdAtMs = clockMs()
            )
            secretVault.putSecret(vaultKeyFor(keyId), privatePem)
            mutex.withLock {
                val updated = listOf(meta) + readMetaLocked()
                writeMetaLocked(updated)
                _keysFlow.value = updated
            }
            meta
        } finally {
            pwCopy?.let { Arrays.fill(it, '\u0000') }
        }
    }

    suspend fun readPrivateKeyPem(keyId: String): String? = withContext(Dispatchers.IO) {
        secretVault.getSecret(vaultKeyFor(keyId))
    }

    suspend fun deleteKey(keyId: String) = withContext(Dispatchers.IO) {
        secretVault.removeSecret(vaultKeyFor(keyId))
        mutex.withLock {
            val updated = readMetaLocked().filterNot { it.keyId == keyId }
            writeMetaLocked(updated)
            _keysFlow.value = updated
        }
    }

    suspend fun applyKeyToProfile(
        keyId: String,
        targetConfig: RemoteServiceConfig,
        extraProfileId: String?,
        passphraseChars: CharArray? = null,
        serverConfigRepository: ServerConfigRepository
    ): Boolean = withContext(Dispatchers.IO) {
        val pem = secretVault.getSecret(vaultKeyFor(keyId)) ?: return@withContext false
        val pwString = passphraseChars?.takeIf { it.isNotEmpty() }?.let { String(it) }.orEmpty()
        try {
            val updated = targetConfig.copy(
                sshPrivateKeyPem = pem,
                sshPrivateKeyPassphrase = pwString,
                updatedAtMs = clockMs()
            )
            if (extraProfileId.isNullOrBlank()) {
                serverConfigRepository.saveConfig(updated)
            } else {
                serverConfigRepository.saveExtraProfile(extraProfileId, updated)
            }
            true
        } finally {
            passphraseChars?.let { Arrays.fill(it, '\u0000') }
        }
    }

    /**
     * Connects over `SSHJ` (hybrid PQC KEX + LAN socket binder + pinned host key) and idempotently
     * appends [publicKeyOpenSsh] into `~/.ssh/authorized_keys` (`chmod 700 ~/.ssh`, `chmod 600`).
     */
    suspend fun pushPublicKeyToAuthorizedKeys(
        config: RemoteServiceConfig,
        publicKeyOpenSsh: String,
        serverConfigRepository: ServerConfigRepository
    ): Result<AuthorizedKeysPushOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanPub = publicKeyOpenSsh.trim().lineSequence().first().trim()
            require(cleanPub.startsWith("ssh-ed25519 ") || cleanPub.startsWith("ssh-rsa ")) {
                "Unsupported OpenSSH public key format."
            }
            val rawUrl = config.tier1LocalUrl.ifBlank { config.effectiveTier2Url }
            val spec = SftpAuthAndHostKeySupport.parseSpec(rawUrl, config, defaultPort = 22)
            val isLocalTier = config.tier1LocalUrl.isNotBlank()
            val ssh = SftpAuthAndHostKeySupport.connectSshClient(
                spec = spec,
                config = config,
                isLocalTier = isLocalTier,
                serverConfigRepository = serverConfigRepository
            )
            try {
                val b64Pub = Base64.getEncoder().encodeToString(cleanPub.toByteArray(StandardCharsets.UTF_8))
                val remoteCmd = "umask 077; mkdir -p ~/.ssh && chmod 700 ~/.ssh; " +
                    "touch ~/.ssh/authorized_keys; chmod 600 ~/.ssh/authorized_keys; " +
                    "KEY=\$(printf '%s' '$b64Pub' | base64 -d); " +
                    "if grep -qxF \"\$KEY\" ~/.ssh/authorized_keys; then echo __ALREADY__; " +
                    "else printf '\\n%s\\n' \"\$KEY\" >> ~/.ssh/authorized_keys && echo __ADDED__; fi"
                ssh.startSession().use { session ->
                    val cmd = session.exec(remoteCmd)
                    val stdout = cmd.inputStream.bufferedReader(StandardCharsets.UTF_8).readText()
                    cmd.join(15, TimeUnit.SECONDS)
                    if (stdout.contains("__ALREADY__")) AuthorizedKeysPushOutcome.ALREADY_PRESENT
                    else AuthorizedKeysPushOutcome.ADDED
                }
            } finally {
                runCatching { ssh.disconnect() }
                runCatching { ssh.close() }
            }
        }
    }

    private fun readMetaLocked(): List<SshStoredKeyMeta> {
        if (!metaFile.isFile) return emptyList()
        val raw = runCatching { metaFile.readText(StandardCharsets.UTF_8) }.getOrNull() ?: return emptyList()
        val arr = ImmichJson.parseObjectOrNull(raw)?.array("keys") ?: return emptyList()
        return arr.objects().mapNotNull { o ->
            val id = o.nonBlankString("keyId") ?: return@mapNotNull null
            val pub = o.nonBlankString("publicKeyOpenSsh") ?: return@mapNotNull null
            val fp = o.nonBlankString("fingerprintSha256") ?: return@mapNotNull null
            SshStoredKeyMeta(
                keyId = id,
                label = o.nonBlankString("label") ?: id,
                algorithm = SshKeyAlgorithm.fromStored(o.string("algorithm")),
                publicKeyOpenSsh = pub,
                fingerprintSha256 = fp,
                isPassphraseProtected = o.boolean("isPassphraseProtected") ?: false,
                createdAtMs = o.long("createdAtMs") ?: 0L
            )
        }
    }

    private fun writeMetaLocked(items: List<SshStoredKeyMeta>) {
        metaFile.parentFile?.mkdirs()
        val root = ImmichJson.obj(
            "keys" to ImmichJson.arr(items.map { k ->
                ImmichJson.obj(
                    "keyId" to k.keyId,
                    "label" to k.label,
                    "algorithm" to k.algorithm.name,
                    "publicKeyOpenSsh" to k.publicKeyOpenSsh,
                    "fingerprintSha256" to k.fingerprintSha256,
                    "isPassphraseProtected" to k.isPassphraseProtected,
                    "createdAtMs" to k.createdAtMs
                )
            })
        )
        val tmp = File(metaFile.parentFile, "${metaFile.name}.1337part")
        tmp.writeText(ImmichJson.stringify(root), StandardCharsets.UTF_8)
        Files.move(tmp.toPath(), metaFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    companion object {
        private fun vaultKeyFor(keyId: String): String = "ssh_priv_pem_$keyId"

        @Throws(OperatorCreationException::class)
        private fun encodePrivateKeyPkcs8Pem(
            privateKey: java.security.PrivateKey,
            passphrase: CharArray?,
            random: SecureRandom
        ): String {
            val encryptor = if (passphrase != null && passphrase.isNotEmpty()) {
                JceOpenSSLPKCS8EncryptorBuilder(org.bouncycastle.asn1.nist.NISTObjectIdentifiers.id_aes256_CBC)
                    .setProvider("BC")
                    .setRandom(random)
                    .setPassword(passphrase)
                    .build()
            } else {
                null
            }
            val gen = JcaPKCS8Generator(privateKey, encryptor)
            return StringWriter().use { sw ->
                JcaPEMWriter(sw).use { pw -> pw.writeObject(gen) }
                sw.toString()
            }
        }

        private fun encodeOpenSshPublicKeyBlob(publicKey: PublicKey, algorithm: SshKeyAlgorithm): ByteArray {
            val baos = ByteArrayOutputStream()
            val dos = DataOutputStream(baos)
            fun writeSshBytes(bytes: ByteArray) {
                dos.writeInt(bytes.size)
                dos.write(bytes)
            }
            fun writeMpInt(value: BigInteger) {
                writeSshBytes(value.toByteArray())
            }
            when (algorithm) {
                SshKeyAlgorithm.ED25519 -> {
                    val keyInfo = org.bouncycastle.asn1.x509.SubjectPublicKeyInfo.getInstance(publicKey.encoded)
                    val rawKey = (PublicKeyFactory.createKey(keyInfo) as Ed25519PublicKeyParameters).encoded
                    writeSshBytes("ssh-ed25519".toByteArray(StandardCharsets.US_ASCII))
                    writeSshBytes(rawKey)
                }
                SshKeyAlgorithm.RSA_4096 -> {
                    val rsa = publicKey as RSAPublicKey
                    writeSshBytes("ssh-rsa".toByteArray(StandardCharsets.US_ASCII))
                    writeMpInt(rsa.publicExponent)
                    writeMpInt(rsa.modulus)
                }
            }
            dos.flush()
            return baos.toByteArray()
        }
    }
}
