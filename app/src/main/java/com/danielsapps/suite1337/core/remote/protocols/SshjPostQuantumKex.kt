package com.danielsapps.suite1337.core.remote.protocols

import com.danielsapps.suite1337.core.security.BouncyCastleInitializer
import java.math.BigInteger
import java.security.GeneralSecurityException
import java.security.PublicKey
import java.security.SecureRandom
import java.util.Arrays
import net.schmizz.sshj.Config
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.common.DisconnectReason
import net.schmizz.sshj.common.Factory
import net.schmizz.sshj.common.Message
import net.schmizz.sshj.common.SSHPacket
import net.schmizz.sshj.transport.Transport
import net.schmizz.sshj.transport.TransportException
import net.schmizz.sshj.transport.digest.SHA512
import net.schmizz.sshj.transport.kex.KeyExchange
import net.schmizz.sshj.transport.kex.KeyExchangeBase
import net.schmizz.sshj.transport.kex.MLKEM768X25519SHA256
import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.generators.X25519KeyPairGenerator
import org.bouncycastle.crypto.params.X25519KeyGenerationParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.pqc.crypto.ntruprime.SNTRUPrimeKEMExtractor
import org.bouncycastle.pqc.crypto.ntruprime.SNTRUPrimeKEMGenerator
import org.bouncycastle.pqc.crypto.ntruprime.SNTRUPrimeKeyGenerationParameters
import org.bouncycastle.pqc.crypto.ntruprime.SNTRUPrimeKeyPairGenerator
import org.bouncycastle.pqc.crypto.ntruprime.SNTRUPrimeParameters
import org.bouncycastle.pqc.crypto.ntruprime.SNTRUPrimePrivateKeyParameters
import org.bouncycastle.pqc.crypto.ntruprime.SNTRUPrimePublicKeyParameters

/**
 * Hybrid post-quantum SSH key exchange implementing `sntrup761x25519-sha512` (IANA) and
 * `sntrup761x25519-sha512@openssh.com` (OpenSSH) using BouncyCastle 1.87:
 * - Client init (`SSH_MSG_KEX_ECDH_INIT`, 30): `Q_C = Q_C_sntrup761(1158B) || Q_C_x25519(32B)`
 * - Server reply (`SSH_MSG_KEX_ECDH_REPLY`, 31): `Q_S = C_S_sntrup761(1039B) || Q_S_x25519(32B)`
 * - Shared secret `K = SHA-512(K_sntrup761(32B) || K_x25519(32B))` encoded as an SSH `string`
 *   via [putSharedSecret] matching OpenSSH 9.x and `SSHJ 0.50.0`'s [MLKEM768X25519SHA256].
 */
class Sntrup761X25519Sha512KeyExchange(
    private val secureRandom: SecureRandom = SecureRandom()
) : KeyExchangeBase(SHA512()) {

    private var sntrupPrivateKey: SNTRUPrimePrivateKeyParameters? = null
    private var x25519PrivateKey: X25519PrivateKeyParameters? = null
    private var cInit: ByteArray? = null
    private var kEncoded: ByteArray? = null

    override fun init(
        trans: Transport,
        V_S: String,
        V_C: String,
        I_S: ByteArray,
        I_C: ByteArray
    ) {
        BouncyCastleInitializer.ensureInstalled()
        super.init(trans, V_S, V_C, I_S, I_C)
        digest.init()

        val sntrupGen = SNTRUPrimeKeyPairGenerator()
        sntrupGen.init(SNTRUPrimeKeyGenerationParameters(secureRandom, SNTRUPrimeParameters.sntrup761))
        val sntrupPair = sntrupGen.generateKeyPair()
        val sntrupPub = (sntrupPair.public as SNTRUPrimePublicKeyParameters).encoded
        val sntrupPriv = sntrupPair.private as SNTRUPrimePrivateKeyParameters
        sntrupPrivateKey = sntrupPriv

        val x25519Gen = X25519KeyPairGenerator()
        x25519Gen.init(X25519KeyGenerationParameters(secureRandom))
        val x25519Pair = x25519Gen.generateKeyPair()
        val x25519Pub = (x25519Pair.public as X25519PublicKeyParameters).encoded
        val x25519Priv = x25519Pair.private as X25519PrivateKeyParameters
        x25519PrivateKey = x25519Priv

        require(sntrupPub.size == SNTRUP_PUB_BYTES) { "Unexpected sntrup761 public key size: ${sntrupPub.size}" }
        require(x25519Pub.size == X25519_KEY_BYTES) { "Unexpected X25519 public key size: ${x25519Pub.size}" }

        val initBytes = ByteArray(SNTRUP_PUB_BYTES + X25519_KEY_BYTES)
        System.arraycopy(sntrupPub, 0, initBytes, 0, SNTRUP_PUB_BYTES)
        System.arraycopy(x25519Pub, 0, initBytes, SNTRUP_PUB_BYTES, X25519_KEY_BYTES)
        cInit = initBytes

        trans.write(SSHPacket(Message.KEXDH_INIT).putBytes(initBytes) as SSHPacket)
    }

    override fun next(msg: Message, buffer: SSHPacket): Boolean {
        if (msg != Message.KEXDH_31) {
            throw TransportException(DisconnectReason.KEY_EXCHANGE_FAILED, "Unexpected KEX packet: $msg")
        }
        val kS = buffer.readBytes()
        val sReply = buffer.readBytes()
        val sig = buffer.readBytes()

        hostKey = try {
            Buffer.PlainBuffer(kS).readPublicKey()
        } catch (be: Buffer.BufferException) {
            throw TransportException(be)
        }

        if (sReply.size != SERVER_REPLY_BYTES) {
            throw TransportException(
                DisconnectReason.KEY_EXCHANGE_FAILED,
                "sntrup761x25519-sha512 S_REPLY length must be $SERVER_REPLY_BYTES bytes, got ${sReply.size}"
            )
        }

        val sntrupPriv = sntrupPrivateKey
            ?: throw TransportException(DisconnectReason.KEY_EXCHANGE_FAILED, "Missing sntrup761 ephemeral key")
        val x25519Priv = x25519PrivateKey
            ?: throw TransportException(DisconnectReason.KEY_EXCHANGE_FAILED, "Missing X25519 ephemeral key")

        val sntrupCiphertext = sReply.copyOfRange(0, SNTRUP_CIPHERTEXT_BYTES)
        val serverX25519Pub = sReply.copyOfRange(SNTRUP_CIPHERTEXT_BYTES, SERVER_REPLY_BYTES)

        val pqSecret = SNTRUPrimeKEMExtractor(sntrupPriv).extractSecret(sntrupCiphertext)
        val x25519Secret = ByteArray(X25519_KEY_BYTES)
        try {
            val agreement = X25519Agreement()
            agreement.init(x25519Priv)
            agreement.calculateAgreement(X25519PublicKeyParameters(serverX25519Pub, 0), x25519Secret, 0)
            if (isAllZero(x25519Secret)) {
                throw TransportException(
                    DisconnectReason.KEY_EXCHANGE_FAILED,
                    "X25519 key agreement produced an all-zero shared secret"
                )
            }

            val combined = deriveCombinedSecret(pqSecret, x25519Secret)
            kEncoded = combined

            val exchangeBuf = initializedBuffer()
                .putString(kS)
                .putString(cInit)
                .putString(sReply)
                .putString(combined)
            digest.init()
            digest.update(exchangeBuf.array(), exchangeBuf.rpos(), exchangeBuf.available())
            H = digest.digest()

            val verifier = trans.hostKeyAlgorithm.newSignature()
            val rawHostKey: PublicKey = hostKey
            if (rawHostKey is com.hierynomus.sshj.userauth.certificate.Certificate<*>) {
                verifier.initVerify(rawHostKey.key)
            } else {
                verifier.initVerify(rawHostKey)
            }
            verifier.update(H, 0, H.size)
            if (!verifier.verify(sig)) {
                throw TransportException(
                    DisconnectReason.KEY_EXCHANGE_FAILED,
                    "KeyExchange signature verification failed"
                )
            }
            return true
        } finally {
            Arrays.fill(pqSecret, 0.toByte())
            Arrays.fill(x25519Secret, 0.toByte())
            sntrupPrivateKey = null
            x25519PrivateKey = null
        }
    }

    override fun putSharedSecret(buffer: Buffer.PlainBuffer) {
        val secret = kEncoded ?: throw IllegalStateException("Shared secret has not been computed yet.")
        buffer.putString(secret)
    }

    override fun getK(): BigInteger {
        throw UnsupportedOperationException("K is a fixed-length string for hybrid KEX; use putSharedSecret(...)")
    }

    companion object {
        const val NAME_IANA = "sntrup761x25519-sha512"
        const val NAME_OPENSSH = "sntrup761x25519-sha512@openssh.com"
        const val NAME_MLKEM = "mlkem768x25519-sha256"

        val SNTRUP_PUB_BYTES: Int = SNTRUPrimeParameters.sntrup761.publicKeyBytes
        val SNTRUP_CIPHERTEXT_BYTES: Int = SNTRUPrimeParameters.sntrup761.encapsulationLength
        const val X25519_KEY_BYTES: Int = 32
        val SERVER_REPLY_BYTES: Int = SNTRUP_CIPHERTEXT_BYTES + X25519_KEY_BYTES

        fun ianaFactory(): Factory.Named<KeyExchange> = object : Factory.Named<KeyExchange> {
            override fun getName(): String = NAME_IANA
            override fun create(): KeyExchange = Sntrup761X25519Sha512KeyExchange()
        }

        fun openSshFactory(): Factory.Named<KeyExchange> = object : Factory.Named<KeyExchange> {
            override fun getName(): String = NAME_OPENSSH
            override fun create(): KeyExchange = Sntrup761X25519Sha512KeyExchange()
        }

        fun deriveCombinedSecret(pqSecret: ByteArray, x25519Secret: ByteArray): ByteArray {
            val sha512 = SHA512()
            sha512.init()
            sha512.update(pqSecret, 0, pqSecret.size)
            sha512.update(x25519Secret, 0, x25519Secret.size)
            return sha512.digest()
        }

        /**
         * Executes an in-memory client/server `sntrup761x25519-sha512` encapsulation + decapsulation
         * agreement for pure-JVM unit testing.
         */
        @Throws(GeneralSecurityException::class)
        fun performSelfTestAgreement(
            tamperCiphertext: Boolean = false,
            secureRandom: SecureRandom = SecureRandom()
        ): Pair<ByteArray, ByteArray> {
            BouncyCastleInitializer.ensureInstalled()
            val sntrupGen = SNTRUPrimeKeyPairGenerator()
            sntrupGen.init(SNTRUPrimeKeyGenerationParameters(secureRandom, SNTRUPrimeParameters.sntrup761))
            val clientSntrup = sntrupGen.generateKeyPair()
            val clientSntrupPub = clientSntrup.public as SNTRUPrimePublicKeyParameters
            val clientSntrupPriv = clientSntrup.private as SNTRUPrimePrivateKeyParameters

            val x25519Gen = X25519KeyPairGenerator()
            x25519Gen.init(X25519KeyGenerationParameters(secureRandom))
            val clientXPair = x25519Gen.generateKeyPair()
            val serverXPair = x25519Gen.generateKeyPair()

            val serverEncap = SNTRUPrimeKEMGenerator(secureRandom).generateEncapsulated(clientSntrupPub)
            val serverPqSecret = serverEncap.secret.copyOf()
            val ciphertext = serverEncap.encapsulation.copyOf()
            if (tamperCiphertext && ciphertext.isNotEmpty()) {
                ciphertext[0] = (ciphertext[0].toInt() xor 0xFF).toByte()
            }

            val clientPqSecret = SNTRUPrimeKEMExtractor(clientSntrupPriv).extractSecret(ciphertext)

            val serverXSecret = ByteArray(X25519_KEY_BYTES)
            val clientXSecret = ByteArray(X25519_KEY_BYTES)
            try {
                X25519Agreement().apply {
                    init(serverXPair.private)
                    calculateAgreement(clientXPair.public, serverXSecret, 0)
                }
                X25519Agreement().apply {
                    init(clientXPair.private)
                    calculateAgreement(serverXPair.public, clientXSecret, 0)
                }
                val serverCombined = deriveCombinedSecret(serverPqSecret, serverXSecret)
                val clientCombined = deriveCombinedSecret(clientPqSecret, clientXSecret)
                return clientCombined to serverCombined
            } finally {
                Arrays.fill(serverPqSecret, 0.toByte())
                Arrays.fill(clientPqSecret, 0.toByte())
                Arrays.fill(serverXSecret, 0.toByte())
                Arrays.fill(clientXSecret, 0.toByte())
                runCatching { serverEncap.destroy() }
            }
        }

        private fun isAllZero(bytes: ByteArray): Boolean {
            var acc = 0
            for (b in bytes) acc = acc or b.toInt()
            return acc == 0
        }
    }
}

/**
 * Configures `SSHJ 0.50.0` with hybrid post-quantum KEX priority:
 * 1. `mlkem768x25519-sha256` (built into SSHJ 0.50.0 + BC 1.87)
 * 2. `sntrup761x25519-sha512` (IANA)
 * 3. `sntrup761x25519-sha512@openssh.com` (OpenSSH)
 * 4. Classical fallbacks (`curve25519-sha256`, `ecdh-sha2-nistp*`, `diffie-hellman-group*`)
 *
 * When [useLegacySshKex] is `true`, all PQ hybrid KEX factories are excluded.
 */
object SshjConfigFactory {

    val PQ_KEX_NAMES_ORDERED: List<String> = listOf(
        Sntrup761X25519Sha512KeyExchange.NAME_MLKEM,
        Sntrup761X25519Sha512KeyExchange.NAME_IANA,
        Sntrup761X25519Sha512KeyExchange.NAME_OPENSSH
    )

    fun create(useLegacySshKex: Boolean = false): Config {
        BouncyCastleInitializer.ensureInstalled()
        val config = DefaultConfig()
        val existingFactories = config.keyExchangeFactories.orEmpty()
        val classicalFactories = existingFactories.filterNot { factory ->
            val lower = factory.name.lowercase()
            lower.startsWith("mlkem") || lower.startsWith("sntrup")
        }

        val ordered = if (useLegacySshKex) {
            classicalFactories
        } else {
            val pqFactories = buildList<Factory.Named<KeyExchange>> {
                if (MLKEM768X25519SHA256.isSupported()) {
                    add(MLKEM768X25519SHA256.Factory())
                }
                add(Sntrup761X25519Sha512KeyExchange.ianaFactory())
                add(Sntrup761X25519Sha512KeyExchange.openSshFactory())
            }
            val seenNames = HashSet<String>()
            (pqFactories + classicalFactories).filter { seenNames.add(it.name) }
        }
        config.setKeyExchangeFactories(ordered)
        return config
    }

    fun proposedKexNames(useLegacySshKex: Boolean = false): List<String> =
        create(useLegacySshKex).keyExchangeFactories.map { it.name }

    fun describeConfiguredKex(useLegacySshKex: Boolean = false): String {
        val names = proposedKexNames(useLegacySshKex)
        return if (useLegacySshKex) {
            names.firstOrNull() ?: "classical-kex"
        } else {
            val top = names.firstOrNull() ?: Sntrup761X25519Sha512KeyExchange.NAME_MLKEM
            "PQ ($top)"
        }
    }
}
