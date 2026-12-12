package com.danielsapps.suite1337.core.remote.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.SecureRandom
import java.security.UnrecoverableKeyException
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.IllegalBlockSizeException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

sealed interface VaultDecryptResult {
    data class Plaintext(val value: String) : VaultDecryptResult
    data object OrphanedOrCorrupt : VaultDecryptResult
    data object Unavailable : VaultDecryptResult
}

interface VaultCipher {
    fun encrypt(plaintext: String): String
    fun decrypt(encoded: String): VaultDecryptResult
}

/**
 * Production Android Keystore AES-256-GCM cipher.
 *
 * Prepends a 1-byte format version + 12-byte random GCM IV before ciphertext so restored/orphaned
 * blobs without matching Keystore keys return [VaultDecryptResult.OrphanedOrCorrupt] safely.
 */
class AndroidKeystoreAesGcmCipher(
    private val keyAlias: String = DEFAULT_KEY_ALIAS
) : VaultCipher {

    override fun encrypt(plaintext: String): String {
        val blob = try {
            encryptWithKey(getOrCreateKey(forceRecreate = false), plaintext)
        } catch (e: Throwable) {
            if (e is KeyPermanentlyInvalidatedException || e is UnrecoverableKeyException) {
                deleteAliasSilently()
                encryptWithKey(getOrCreateKey(forceRecreate = true), plaintext)
            } else {
                throw e
            }
        }
        return Base64.getEncoder().encodeToString(blob)
    }

    override fun decrypt(encoded: String): VaultDecryptResult {
        val blob = runCatching { Base64.getDecoder().decode(encoded) }.getOrNull()
            ?: return VaultDecryptResult.OrphanedOrCorrupt
        if (blob.size <= 1 + IV_LENGTH_BYTES || blob[0] != FORMAT_VERSION) {
            return VaultDecryptResult.OrphanedOrCorrupt
        }
        val key = when (val lookup = loadExistingKey()) {
            is KeyLookup.Found -> lookup.key
            KeyLookup.MissingOrPermanentlyInvalid -> return VaultDecryptResult.OrphanedOrCorrupt
            KeyLookup.TransientUnavailable -> return VaultDecryptResult.Unavailable
        }

        val buf = ByteBuffer.wrap(blob)
        buf.get() // version
        val iv = ByteArray(IV_LENGTH_BYTES)
        buf.get(iv)
        val cipherBytes = ByteArray(buf.remaining())
        buf.get(cipherBytes)

        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            val plain = String(cipher.doFinal(cipherBytes), StandardCharsets.UTF_8)
            VaultDecryptResult.Plaintext(plain)
        } catch (e: KeyPermanentlyInvalidatedException) {
            deleteAliasSilently()
            VaultDecryptResult.OrphanedOrCorrupt
        } catch (e: UnrecoverableKeyException) {
            deleteAliasSilently()
            VaultDecryptResult.OrphanedOrCorrupt
        } catch (e: AEADBadTagException) {
            VaultDecryptResult.OrphanedOrCorrupt
        } catch (e: BadPaddingException) {
            VaultDecryptResult.OrphanedOrCorrupt
        } catch (e: IllegalBlockSizeException) {
            VaultDecryptResult.OrphanedOrCorrupt
        } catch (e: InvalidKeyException) {
            // Permanent invalidation is handled above; transient InvalidKeyException must not delete alias/ciphertext.
            VaultDecryptResult.Unavailable
        } catch (_: Throwable) {
            VaultDecryptResult.Unavailable
        }
    }

    private sealed interface KeyLookup {
        data class Found(val key: SecretKey) : KeyLookup
        data object MissingOrPermanentlyInvalid : KeyLookup
        data object TransientUnavailable : KeyLookup
    }

    private fun encryptWithKey(key: SecretKey, plaintext: String): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val cipherBytes = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
        return ByteBuffer.allocate(1 + iv.size + cipherBytes.size)
            .put(FORMAT_VERSION)
            .put(iv)
            .put(cipherBytes)
            .array()
    }

    private fun loadExistingKey(): KeyLookup {
        return try {
            val ks = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
            if (!ks.containsAlias(keyAlias)) return KeyLookup.MissingOrPermanentlyInvalid
            val key = (ks.getEntry(keyAlias, null) as? KeyStore.SecretKeyEntry)?.secretKey
                ?: return KeyLookup.MissingOrPermanentlyInvalid
            KeyLookup.Found(key)
        } catch (_: KeyPermanentlyInvalidatedException) {
            deleteAliasSilently()
            KeyLookup.MissingOrPermanentlyInvalid
        } catch (_: UnrecoverableKeyException) {
            deleteAliasSilently()
            KeyLookup.MissingOrPermanentlyInvalid
        } catch (_: Throwable) {
            KeyLookup.TransientUnavailable
        }
    }

    private fun getOrCreateKey(forceRecreate: Boolean): SecretKey {
        if (!forceRecreate) {
            when (val lookup = loadExistingKey()) {
                is KeyLookup.Found -> return lookup.key
                KeyLookup.TransientUnavailable -> throw IOException("Android Keystore temporarily unavailable")
                KeyLookup.MissingOrPermanentlyInvalid -> Unit
            }
        }
        deleteAliasSilently()
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun deleteAliasSilently() {
        runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
            if (ks.containsAlias(keyAlias)) {
                ks.deleteEntry(keyAlias)
            }
        }
    }

    companion object {
        private const val ANDROID_KEY_STORE = "AndroidKeyStore"
        const val DEFAULT_KEY_ALIAS = "suite1337_remote_server_vault_aes256"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val FORMAT_VERSION: Byte = 1
        private const val IV_LENGTH_BYTES = 12
        private const val GCM_TAG_BITS = 128
    }
}

/**
 * Pure JVM AES-256-GCM cipher for deterministic JUnit testing (supports simulating missing/rotated Keystore keys).
 */
class JvmAesGcmTestCipher(
    initialKey: SecretKey = generateAes256Key()
) : VaultCipher {
    @Volatile
    private var secretKey: SecretKey? = initialKey

    private val random = SecureRandom()

    override fun encrypt(plaintext: String): String {
        val key = secretKey ?: generateAes256Key().also { secretKey = it }
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val cipherBytes = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
        val combined = ByteBuffer.allocate(1 + iv.size + cipherBytes.size)
            .put(1.toByte())
            .put(iv)
            .put(cipherBytes)
            .array()
        return Base64.getEncoder().encodeToString(combined)
    }

    override fun decrypt(encoded: String): VaultDecryptResult {
        val key = secretKey ?: return VaultDecryptResult.OrphanedOrCorrupt
        val blob = runCatching { Base64.getDecoder().decode(encoded) }.getOrNull()
            ?: return VaultDecryptResult.OrphanedOrCorrupt
        if (blob.size <= 13 || blob[0] != 1.toByte()) {
            return VaultDecryptResult.OrphanedOrCorrupt
        }
        val buf = ByteBuffer.wrap(blob)
        buf.get()
        val iv = ByteArray(12)
        buf.get(iv)
        val cipherBytes = ByteArray(buf.remaining())
        buf.get(cipherBytes)
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            VaultDecryptResult.Plaintext(String(cipher.doFinal(cipherBytes), StandardCharsets.UTF_8))
        }.getOrElse { VaultDecryptResult.OrphanedOrCorrupt }
    }

    fun simulateMissingKeyOnRestore() {
        secretKey = null
    }

    fun rotateKey() {
        secretKey = generateAes256Key()
    }

    companion object {
        fun generateAes256Key(): SecretKey {
            val gen = KeyGenerator.getInstance("AES")
            gen.init(256)
            return gen.generateKey()
        }
    }
}

interface EncryptedVaultStore {
    val entriesFlow: Flow<Map<String, String>>
    suspend fun put(key: String, ciphertext: String)
    suspend fun remove(key: String)
    suspend fun removeIfEquals(key: String, expectedCiphertext: String): Boolean
}

private val Context.remoteServerVaultDataStore by preferencesDataStore(
    name = ServerConfigRepository.DATASTORE_NAME,
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

class DataStoreEncryptedVaultStore(
    private val context: Context
) : EncryptedVaultStore {

    override val entriesFlow: Flow<Map<String, String>> =
        context.remoteServerVaultDataStore.data
            .catch { err ->
                if (err is IOException) emit(emptyPreferences()) else throw err
            }
            .map { prefs ->
            buildMap {
                prefs.asMap().forEach { (key, value) ->
                    if (value is String) {
                        put(key.name, value)
                    }
                }
            }
        }

    override suspend fun put(key: String, ciphertext: String) {
        val prefKey = stringPreferencesKey(key)
        context.remoteServerVaultDataStore.edit { prefs ->
            prefs[prefKey] = ciphertext
        }
    }

    override suspend fun remove(key: String) {
        val prefKey = stringPreferencesKey(key)
        context.remoteServerVaultDataStore.edit { prefs ->
            prefs.remove(prefKey)
        }
    }

    override suspend fun removeIfEquals(key: String, expectedCiphertext: String): Boolean {
        val prefKey = stringPreferencesKey(key)
        var removed = false
        context.remoteServerVaultDataStore.edit { prefs ->
            if (prefs[prefKey] == expectedCiphertext) {
                prefs.remove(prefKey)
                removed = true
            }
        }
        return removed
    }
}

class InMemoryEncryptedVaultStore(
    initialEntries: Map<String, String> = emptyMap()
) : EncryptedVaultStore {
    private val state = MutableStateFlow(initialEntries)
    override val entriesFlow: Flow<Map<String, String>> = state

    override suspend fun put(key: String, ciphertext: String) {
        state.update { it + (key to ciphertext) }
    }

    override suspend fun remove(key: String) {
        state.update { it - key }
    }

    override suspend fun removeIfEquals(key: String, expectedCiphertext: String): Boolean {
        var removed = false
        state.update { current ->
            if (current[key] == expectedCiphertext) {
                removed = true
                current - key
            } else {
                current
            }
        }
        return removed
    }

    fun rawSnapshot(): Map<String, String> = state.value
}
