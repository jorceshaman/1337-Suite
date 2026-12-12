package com.danielsapps.suite1337.core.remote.auth

import com.danielsapps.suite1337.core.ai.privacy.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.ai.privacy.CloudPrivacyDecision
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class ServerConfigRepositoryTest {

    @Test
    fun `saveConfig encrypts secrets without plaintext leaks and handles orphaned ciphertext safely`() = runBlocking {
        val vaultStore = InMemoryEncryptedVaultStore()
        val cipher = JvmAesGcmTestCipher()
        val repo = ServerConfigRepository(vaultStore = vaultStore, cipher = cipher)

        val secretKey = "immich_super_secret_api_key_9911"
        val tier1 = "http://192.168.1.44:2283"
        val tier2 = "https://photos.example.com"

        val cfg = RemoteServiceConfig(
            serviceId = RemoteServiceId.IMMICH,
            isEnabled = true,
            tier1LocalUrl = tier1,
            tier2HostedUrl = tier2,
            apiKeyOrToken = secretKey
        )
        repo.saveConfig(cfg)

        // Verify stored DataStore blob is encrypted and never leaks URLs or secrets in plaintext
        val rawBlob = vaultStore.rawSnapshot()[ServerConfigRepository.prefKeyFor(RemoteServiceId.IMMICH)]
        assertTrue(!rawBlob.isNullOrBlank())
        assertFalse(rawBlob!!.contains(secretKey))
        assertFalse(rawBlob.contains("192.168.1.44"))
        assertFalse(rawBlob.contains("photos.example.com"))

        // Re-saving produces a different ciphertext due to fresh random 12-byte GCM IV
        repo.saveConfig(cfg)
        val rawBlob2 = vaultStore.rawSnapshot()[ServerConfigRepository.prefKeyFor(RemoteServiceId.IMMICH)]
        assertNotEquals(rawBlob, rawBlob2)

        val loaded = repo.getConfig(RemoteServiceId.IMMICH)
        assertEquals(true, loaded.isEnabled)
        assertEquals(tier1, loaded.tier1LocalUrl)
        assertEquals(tier2, loaded.tier2HostedUrl)
        assertEquals(secretKey, loaded.apiKeyOrToken)
        assertTrue(loaded.hasSavedCredentials)

        // Simulate device restore with missing Android Keystore key (orphaned ciphertext)
        repo.close()
        cipher.simulateMissingKeyOnRestore()
        val repoAfterRestore = ServerConfigRepository(vaultStore = vaultStore, cipher = cipher)
        try {
            val restoredCfg = repoAfterRestore.getConfig(RemoteServiceId.IMMICH)

            assertFalse(restoredCfg.isEnabled)
            assertFalse(restoredCfg.hasSavedCredentials)
            assertEquals("", restoredCfg.apiKeyOrToken)
            assertTrue(RemoteServiceId.IMMICH in repoAfterRestore.orphanedServicesFlow.value)

            // Saving new credentials after restore succeeds cleanly with a new key
            cipher.rotateKey()
            repoAfterRestore.saveConfig(cfg.copy(apiKeyOrToken = "new_token_after_restore"))
            assertEquals("new_token_after_restore", repoAfterRestore.getConfig(RemoteServiceId.IMMICH).apiKeyOrToken)
            assertFalse(RemoteServiceId.IMMICH in repoAfterRestore.orphanedServicesFlow.value)
        } finally {
            repoAfterRestore.close()
        }
    }

    @Test
    fun `hasSavedCredentials validates per-service endpoint and auth requirements`() {
        assertFalse(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.IMMICH,
                isEnabled = true,
                tier1LocalUrl = "http://192.168.1.20:2283",
                apiKeyOrToken = ""
            ).hasSavedCredentials
        )
        assertTrue(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.IMMICH,
                isEnabled = true,
                tier1LocalUrl = "http://192.168.1.20:2283",
                apiKeyOrToken = "abc"
            ).hasSavedCredentials
        )
        assertTrue(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.GOOGLE_DRIVE,
                isEnabled = true,
                apiKeyOrToken = "ya29.token"
            ).hasSavedCredentials
        )
        assertTrue(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.SMB,
                isEnabled = true,
                tier1LocalUrl = "smb://192.168.1.5",
                username = "nas",
                password = "pw"
            ).hasSavedCredentials
        )
        assertFalse(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.GEMINI_CLOUD,
                isEnabled = true,
                apiKeyOrToken = ""
            ).hasSavedCredentials
        )
    }

    @Test
    fun `CloudAiPrivacyGuard blocks external cloud BYOK for nomedia and hidden paths while permitting Tier 1 LAN`() {
        val guard = CloudAiPrivacyGuard(
            policyProvider = {
                com.danielsapps.suite1337.core.ai.privacy.CloudByokPolicySnapshot(allowByokCloudAi = true)
            },
            isVaultAccessGrantedProvider = { true }
        )

        val blockedGemini = guard.evaluateTarget(
            serviceId = RemoteServiceId.GEMINI_CLOUD,
            activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
            localPathOrUri = "/storage/emulated/0/Pictures/.secret_vault/img.jpg",
            bucketId = "hidden:/storage/emulated/0/Pictures/.secret_vault"
        )
        assertTrue(blockedGemini is CloudPrivacyDecision.Blocked)

        val blockedTier2Llm = guard.evaluateTarget(
            serviceId = RemoteServiceId.OPENAI_COMPATIBLE,
            activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
            localPathOrUri = "/storage/emulated/0/.nomedia/doc.png"
        )
        assertTrue(blockedTier2Llm is CloudPrivacyDecision.Blocked)

        val allowedTier1LocalLlm = guard.evaluateTarget(
            serviceId = RemoteServiceId.OPENAI_COMPATIBLE,
            activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_1_LOCAL,
            localPathOrUri = "/storage/emulated/0/.nomedia/doc.png"
        )
        assertTrue(allowedTier1LocalLlm is CloudPrivacyDecision.Allowed)

        // Interactive single-session override unlocks one interactive call, but batch/auto-upload remains blocked
        guard.grantSingleSessionOverride("hidden_item_1")
        val interactiveOverride = guard.evaluateTarget(
            serviceId = RemoteServiceId.GEMINI_CLOUD,
            activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
            localPathOrUri = "/storage/emulated/0/.nomedia/doc.png",
            isBatchOrAutoUpload = false,
            itemSessionKey = "hidden_item_1"
        )
        assertTrue(interactiveOverride is CloudPrivacyDecision.Allowed)

        val batchBlocked = guard.evaluateTarget(
            serviceId = RemoteServiceId.GOOGLE_DRIVE,
            activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
            localPathOrUri = "/storage/emulated/0/.nomedia/doc.png",
            isBatchOrAutoUpload = true,
            itemSessionKey = "hidden_item_1"
        )
        assertTrue(batchBlocked is CloudPrivacyDecision.Blocked)
    }

    @Test
    fun `SEC-1 transient VaultDecryptResult Unavailable preserves stored credentials and key`() = runBlocking {
        val vaultStore = InMemoryEncryptedVaultStore()
        val innerCipher = JvmAesGcmTestCipher()
        val transientDown = AtomicBoolean(false)
        val flakyCipher = object : VaultCipher {
            override fun encrypt(plaintext: String): String = innerCipher.encrypt(plaintext)
            override fun decrypt(encoded: String): VaultDecryptResult {
                return if (transientDown.get()) VaultDecryptResult.Unavailable
                else innerCipher.decrypt(encoded)
            }
        }
        val repo = ServerConfigRepository(vaultStore = vaultStore, cipher = flakyCipher)
        val key = ServerConfigRepository.prefKeyFor(RemoteServiceId.IMMICH)
        repo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.IMMICH,
                isEnabled = true,
                tier1LocalUrl = "http://192.168.1.44:2283",
                apiKeyOrToken = "keep_me_safe"
            )
        )
        val originalBlob = vaultStore.rawSnapshot()[key]
        assertTrue(!originalBlob.isNullOrBlank())

        transientDown.set(true)
        val unavailableRepo = ServerConfigRepository(vaultStore = vaultStore, cipher = flakyCipher)
        val tempRead = unavailableRepo.getConfig(RemoteServiceId.IMMICH)
        assertFalse(tempRead.hasSavedCredentials)
        // Stored ciphertext MUST NOT be purged and service MUST NOT be flagged orphaned on transient error.
        assertEquals(originalBlob, vaultStore.rawSnapshot()[key])
        assertFalse(RemoteServiceId.IMMICH in unavailableRepo.orphanedServicesFlow.value)

        transientDown.set(false)
        val recoveredRepo = ServerConfigRepository(vaultStore = vaultStore, cipher = flakyCipher)
        val recovered = recoveredRepo.getConfig(RemoteServiceId.IMMICH)
        assertTrue(recovered.hasSavedCredentials)
        assertEquals("keep_me_safe", recovered.apiKeyOrToken)
    }

    @Test
    fun `SEC-2 SEC-3 SEC-4 removeIfEquals avoids purging new tokens, updateConfig is atomic, and refresh cannot re-enable disabled service`() = runBlocking {
        val vaultStore = InMemoryEncryptedVaultStore()
        val key = ServerConfigRepository.prefKeyFor(RemoteServiceId.DROPBOX)
        val cipher = JvmAesGcmTestCipher()
        val repo = ServerConfigRepository(vaultStore = vaultStore, cipher = cipher)

        // Seed stale ciphertext directly and simulate new write winning before removeIfEquals runs.
        val staleCiphertext = "orphan_blob_v1"
        vaultStore.put(key, staleCiphertext)
        repo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.DROPBOX,
                isEnabled = true,
                apiKeyOrToken = "fresh_access",
                refreshToken = "fresh_refresh"
            )
        )
        assertFalse(vaultStore.removeIfEquals(key, staleCiphertext))
        assertEquals("fresh_access", repo.getConfig(RemoteServiceId.DROPBOX).apiKeyOrToken)

        // Concurrent atomic updateConfig preserves updates to unrelated fields.
        val j1 = launch(Dispatchers.Default) {
            repo.updateConfig(RemoteServiceId.DROPBOX) { cfg ->
                Thread.sleep(25L)
                cfg.copy(oauthScopes = "files.content.read")
            }
        }
        val j2 = launch(Dispatchers.Default) {
            delay(5L)
            repo.updateConfig(RemoteServiceId.DROPBOX) { cfg ->
                cfg.copy(oauthAccountEmailOrName = "user@example.com")
            }
        }
        j1.join()
        j2.join()
        val merged = repo.getConfig(RemoteServiceId.DROPBOX)
        assertEquals("files.content.read", merged.oauthScopes)
        assertEquals("user@example.com", merged.oauthAccountEmailOrName)

        // Disabling service causes background OAuth refresh (enableService = false) to abort instead of re-enabling.
        repo.setServiceEnabled(RemoteServiceId.DROPBOX, false)
        var aborted = false
        try {
            repo.saveOAuthTokens(
                serviceId = RemoteServiceId.DROPBOX,
                accessToken = "rotated_access",
                refreshToken = "rotated_refresh",
                expiresAtMs = 9_999_999L,
                enableService = false
            )
        } catch (_: IllegalStateException) {
            aborted = true
        }
        assertTrue(aborted)
        val afterAbort = repo.getConfig(RemoteServiceId.DROPBOX)
        assertFalse(afterAbort.isEnabled)
        assertEquals("fresh_access", afterAbort.apiKeyOrToken)
    }
}
