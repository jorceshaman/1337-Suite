package com.danielsapps.suite1337.core.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import java.io.IOException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.IllegalBlockSizeException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface SecretVault {
    suspend fun getSecret(key: String): String?
    suspend fun putSecret(key: String, value: String)
    suspend fun removeSecret(key: String)
}

private val Context.vaultSecretsDataStore by preferencesDataStore(
    name = "vault_secrets_preferences",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

/**
 * Android Keystore AES-256-GCM + DataStore encrypted secret store (zero `EncryptedSharedPreferences`).
 *
 * Gracefully cleans up orphaned ciphertext if the Android Keystore key is missing or invalidated
 * after backup/restore or lockscreen reset so callers never crash.
 */
class AndroidKeystoreSecretVault(
    private val context: Context
) : SecretVault {

    private val mutex = Mutex()

    override suspend fun getSecret(key: String): String? = mutex.withLock {
        val prefKey = stringPreferencesKey(key)
        val encoded = runCatching {
            context.vaultSecretsDataStore.data
                .catch { err -> if (err is IOException) emit(emptyPreferences()) else throw err }
                .first()[prefKey]
        }.getOrNull()
            ?: return@withLock null
        val blob = runCatching { Base64.getDecoder().decode(encoded) }.getOrNull()
        if (blob == null || blob.size <= IV_LENGTH_BYTES) {
            cleanupOrphanedEntry(prefKey)
            return@withLock null
        }

        val existingKey = when (val lookup = loadExistingAesKey()) {
            is KeyLookup.Found -> lookup.key
            KeyLookup.MissingOrPermanentlyInvalid -> {
                cleanupOrphanedEntryIfMatches(prefKey, encoded)
                return@withLock null
            }
            KeyLookup.TransientUnavailable -> return@withLock null
        }

        val buffer = ByteBuffer.wrap(blob)
        val iv = ByteArray(IV_LENGTH_BYTES)
        buffer.get(iv)
        val cipherBytes = ByteArray(buffer.remaining())
        buffer.get(cipherBytes)

        return@withLock try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, existingKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(cipherBytes), StandardCharsets.UTF_8)
        } catch (_: KeyPermanentlyInvalidatedException) {
            deleteAliasSilently()
            cleanupOrphanedEntryIfMatches(prefKey, encoded)
            null
        } catch (_: UnrecoverableKeyException) {
            deleteAliasSilently()
            cleanupOrphanedEntryIfMatches(prefKey, encoded)
            null
        } catch (_: AEADBadTagException) {
            cleanupOrphanedEntryIfMatches(prefKey, encoded)
            null
        } catch (_: BadPaddingException) {
            cleanupOrphanedEntryIfMatches(prefKey, encoded)
            null
        } catch (_: IllegalBlockSizeException) {
            cleanupOrphanedEntryIfMatches(prefKey, encoded)
            null
        } catch (_: InvalidKeyException) {
            null
        } catch (_: Throwable) {
            null
        }
    }

    override suspend fun putSecret(key: String, value: String) {
        mutex.withLock {
            val combined = try {
                encryptWithKey(getOrCreateAesKey(), value)
            } catch (e: Throwable) {
                if (e is KeyPermanentlyInvalidatedException || e is UnrecoverableKeyException) {
                    deleteAliasSilently()
                    encryptWithKey(getOrCreateAesKey(forceCreate = true), value)
                } else {
                    throw e
                }
            }
            val encoded = Base64.getEncoder().encodeToString(combined)
            val prefKey = stringPreferencesKey(key)
            context.vaultSecretsDataStore.edit { prefs ->
                prefs[prefKey] = encoded
            }
        }
    }

    override suspend fun removeSecret(key: String) {
        mutex.withLock {
            val prefKey = stringPreferencesKey(key)
            cleanupOrphanedEntry(prefKey)
        }
    }

    private fun encryptWithKey(secretKey: SecretKey, plaintext: String): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        val cipherBytes = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
        return ByteBuffer.allocate(iv.size + cipherBytes.size)
            .put(iv)
            .put(cipherBytes)
            .array()
    }

    private sealed interface KeyLookup {
        data class Found(val key: SecretKey) : KeyLookup
        data object MissingOrPermanentlyInvalid : KeyLookup
        data object TransientUnavailable : KeyLookup
    }

    private suspend fun cleanupOrphanedEntry(prefKey: androidx.datastore.preferences.core.Preferences.Key<String>) {
        runCatching {
            context.vaultSecretsDataStore.edit { prefs ->
                prefs.remove(prefKey)
            }
        }
    }

    private suspend fun cleanupOrphanedEntryIfMatches(
        prefKey: androidx.datastore.preferences.core.Preferences.Key<String>,
        expectedEncoded: String
    ) {
        runCatching {
            context.vaultSecretsDataStore.edit { prefs ->
                if (prefs[prefKey] == expectedEncoded) {
                    prefs.remove(prefKey)
                }
            }
        }
    }

    private fun loadExistingAesKey(): KeyLookup {
        return try {
            val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
            if (!keyStore.containsAlias(KEY_ALIAS)) return KeyLookup.MissingOrPermanentlyInvalid
            val key = (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
                ?: return KeyLookup.MissingOrPermanentlyInvalid
            KeyLookup.Found(key)
        } catch (_: UnrecoverableKeyException) {
            deleteAliasSilently()
            KeyLookup.MissingOrPermanentlyInvalid
        } catch (_: KeyPermanentlyInvalidatedException) {
            deleteAliasSilently()
            KeyLookup.MissingOrPermanentlyInvalid
        } catch (_: Throwable) {
            KeyLookup.TransientUnavailable
        }
    }

    private fun getOrCreateAesKey(forceCreate: Boolean = false): SecretKey {
        if (!forceCreate) {
            when (val lookup = loadExistingAesKey()) {
                is KeyLookup.Found -> return lookup.key
                KeyLookup.TransientUnavailable -> throw IOException("Android Keystore temporarily unavailable")
                KeyLookup.MissingOrPermanentlyInvalid -> Unit
            }
        }
        deleteAliasSilently()
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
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
            val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
            if (keyStore.containsAlias(KEY_ALIAS)) {
                keyStore.deleteEntry(KEY_ALIAS)
            }
        }
    }

    companion object {
        private const val ANDROID_KEY_STORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "suite1337_secret_vault_aes256"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH_BYTES = 12
        private const val GCM_TAG_BITS = 128
    }
}

/**
 * Pure JVM-testable in-memory vault implementation.
 */
class InMemorySecretVault : SecretVault {
    private val map = ConcurrentHashMap<String, String>()

    override suspend fun getSecret(key: String): String? = map[key]

    override suspend fun putSecret(key: String, value: String) {
        map[key] = value
    }

    override suspend fun removeSecret(key: String) {
        map.remove(key)
    }
}
