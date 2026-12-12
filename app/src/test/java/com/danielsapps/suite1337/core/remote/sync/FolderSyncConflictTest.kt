package com.danielsapps.suite1337.core.remote.sync

import com.danielsapps.suite1337.core.remote.auth.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Conflict policies (all six resolve without data loss) plus the filter, privacy-guard and vault
 * rules that decide which files take part in a sync at all.
 */
class FolderSyncConflictTest : FolderSyncTestBase() {

    @Test
    fun `all six conflict policies resolve edits deterministically without data loss`() = runBlocking {
        val olderMs = 1_760_000_000_000L
        val newerMs = 1_760_000_120_000L

        // 1. KEEP_BOTH creates timestamped conflict copy on both sides and converges on second pass
        run {
            val h = createHarness()
            h.writeLocal("notes.txt", "local-newer-edit", newerMs)
            h.writeRemote("notes.txt", "remote-older-edit", olderMs)
            val profile = baseProfile(h, FolderSyncMode.TWO_WAY, SyncConflictPolicy.KEEP_BOTH)
            val summary = saveAndRun(h, profile)
            assertEquals(FolderSyncRunStatus.SUCCEEDED, summary.status)
            assertEquals(1, summary.conflictsResolvedCount)
            assertEquals("local-newer-edit", h.localFile("notes.txt").readText())
            assertEquals("local-newer-edit", h.remoteFile("notes.txt").readText())
            val localConflictFile = h.localDir.listFiles()?.firstOrNull {
                it.name == "notes (2).txt" || it.name.contains("_conflict_")
            }
            val remoteConflictFile = h.remoteDir.listFiles()?.firstOrNull {
                it.name == "notes (2).txt" || it.name.contains("_conflict_")
            }
            assertNotNull(localConflictFile)
            assertNotNull(remoteConflictFile)
            assertEquals("remote-older-edit", localConflictFile!!.readText())
            assertEquals("remote-older-edit", remoteConflictFile!!.readText())

            // Second immediate pass must find 0 actions & 0 conflicts
            val second = saveAndRun(h, profile)
            assertEquals(FolderSyncRunStatus.SUCCEEDED, second.status)
            assertEquals(0, second.uploadedCount)
            assertEquals(0, second.downloadedCount)
            assertEquals(0, second.conflictsFlaggedCount)
        }

        // 2. PREFER_NEWER (remote newer wins)
        run {
            val h = createHarness()
            h.writeLocal("doc.txt", "older-local", olderMs)
            h.writeRemote("doc.txt", "newer-remote", newerMs)
            val summary = saveAndRun(h, baseProfile(h, FolderSyncMode.TWO_WAY, SyncConflictPolicy.PREFER_NEWER))
            assertEquals(FolderSyncRunStatus.SUCCEEDED, summary.status)
            assertEquals("newer-remote", h.localFile("doc.txt").readText())
        }

        // 3. PREFER_LARGER (larger local wins even if older)
        run {
            val h = createHarness()
            h.writeLocal("doc.txt", "much-larger-local-content-payload", olderMs)
            h.writeRemote("doc.txt", "tiny", newerMs)
            val summary = saveAndRun(h, baseProfile(h, FolderSyncMode.TWO_WAY, SyncConflictPolicy.PREFER_LARGER))
            assertEquals(FolderSyncRunStatus.SUCCEEDED, summary.status)
            assertEquals("much-larger-local-content-payload", h.remoteFile("doc.txt").readText())
        }

        // 4. PREFER_LOCAL (local wins even when smaller & older)
        run {
            val h = createHarness()
            h.writeLocal("doc.txt", "loc", olderMs)
            h.writeRemote("doc.txt", "remote-newer-and-larger", newerMs)
            val summary = saveAndRun(h, baseProfile(h, FolderSyncMode.TWO_WAY, SyncConflictPolicy.PREFER_LOCAL))
            assertEquals(FolderSyncRunStatus.SUCCEEDED, summary.status)
            assertEquals("loc", h.remoteFile("doc.txt").readText())
        }

        // 5. PREFER_REMOTE (remote wins even when smaller & older)
        run {
            val h = createHarness()
            h.writeLocal("doc.txt", "local-newer-and-larger", newerMs)
            h.writeRemote("doc.txt", "rem", olderMs)
            val summary = saveAndRun(h, baseProfile(h, FolderSyncMode.TWO_WAY, SyncConflictPolicy.PREFER_REMOTE))
            assertEquals(FolderSyncRunStatus.SUCCEEDED, summary.status)
            assertEquals("rem", h.localFile("doc.txt").readText())
        }

        // 6. SKIP_AND_FLAG leaves both untouched and flags conflict
        run {
            val h = createHarness()
            h.writeLocal("doc.txt", "local-v", newerMs)
            h.writeRemote("doc.txt", "remote-v", olderMs)
            val summary = saveAndRun(h, baseProfile(h, FolderSyncMode.TWO_WAY, SyncConflictPolicy.SKIP_AND_FLAG))
            assertEquals(FolderSyncRunStatus.CONFLICTS_FLAGGED, summary.status)
            assertEquals(1, summary.conflictsFlaggedCount)
            assertEquals("local-v", h.localFile("doc.txt").readText())
            assertEquals("remote-v", h.remoteFile("doc.txt").readText())
        }
    }

    @Test
    fun `globs, regex, size bounds, nomedia, dotfile, cloud privacy guard, and vault locks are enforced`() = runBlocking {
        // 1. Filters preserve excluded destination files even under UPLOAD_MIRROR
        run {
            val h = createHarness()
            h.writeLocal("keep.jpg", "0123456789") // 10 bytes (in [5..50])
            h.writeLocal("too_small.jpg", "12") // < 5 bytes
            h.writeLocal("cache/skip.jpg", "0123456789") // excluded by glob
            h.writeLocal("debug_log.txt", "0123456789") // excluded by regex & includeGlobs
            h.writeRemote("debug_remote.txt", "filtered-out-must-not-be-deleted")

            val profile = baseProfile(h, FolderSyncMode.UPLOAD_MIRROR).copy(
                includeGlobs = listOf("*.jpg"),
                excludeGlobs = listOf("cache/**"),
                excludeRegex = "debug_.*",
                minSizeBytes = 5L,
                maxSizeBytes = 50L
            )
            val summary = saveAndRun(h, profile)
            assertEquals(FolderSyncRunStatus.SUCCEEDED, summary.status)
            assertEquals(1, summary.uploadedCount)
            assertEquals(0, summary.deletedRemoteCount)
            assertTrue(h.remoteFile("keep.jpg").exists())
            assertFalse(h.remoteFile("too_small.jpg").exists())
            assertFalse(h.remoteFile("cache/skip.jpg").exists())
            assertTrue(h.remoteFile("debug_remote.txt").exists())
        }

        // 2. .nomedia & CloudAiPrivacyGuard: external Cloud Drive always blocks .nomedia / hidden dotfiles
        run {
            val h = createHarness(serviceId = RemoteServiceId.GOOGLE_DRIVE)
            h.writeLocal("public/ok.jpg", "public-photo")
            h.writeLocal("secret/.nomedia", "")
            h.writeLocal("secret/hidden_pic.jpg", "private-photo")
            h.writeLocal(".hidden_file.jpg", "dot-photo")

            // Even with permissive settings on a Cloud provider, CloudAiPrivacyGuard blocks hidden/.nomedia items
            val cloudPermissiveProfile = baseProfile(h, FolderSyncMode.UPLOAD_ONLY).copy(
                hiddenDotfileRule = HiddenDotfileSyncRule.INCLUDE_DOTFILES,
                nomediaRule = NomediaSyncRule.INCLUDE_NOMEDIA_IF_PERMITTED
            )
            val summary = saveAndRun(h, cloudPermissiveProfile)
            assertEquals(FolderSyncRunStatus.SUCCEEDED, summary.status)
            assertEquals(1, summary.uploadedCount)
            assertTrue(summary.protectedSkippedCount >= 2)
            assertTrue(h.remoteFile("public/ok.jpg").exists())
            assertFalse(h.remoteFile("secret/hidden_pic.jpg").exists())
            assertFalse(h.remoteFile(".hidden_file.jpg").exists())
        }

        // 3. App-private paths and privacy-locked vault directories
        run {
            val h = createHarness()
            h.writeLocal("vault.jpg", "secret-vault-data")

            val blockedPrivateProfile = baseProfile(h, FolderSyncMode.UPLOAD_ONLY)
            val appPrivateBlocked = h.engine.executeSync(
                profile = blockedPrivateProfile,
                vaultContext = PrivacyVaultContext(appPrivateBlockedPaths = setOf(h.localDir.absolutePath)),
                forceCellularOverride = true
            )
            assertEquals(FolderSyncRunStatus.FAILED, appPrivateBlocked.status)

            // Protected bucket requires explicit profile authorization AND unlocked vault
            val vaultContextLocked = PrivacyVaultContext(
                requirePrivacyAuth = true,
                isPrivacyUnlocked = false,
                protectedBucketIds = setOf(h.localDir.name)
            )
            val unauthorizedResult = h.engine.executeSync(
                profile = blockedPrivateProfile.copy(authorizeProtectedVaultFolders = false),
                vaultContext = vaultContextLocked,
                forceCellularOverride = true
            )
            assertEquals(FolderSyncRunStatus.FAILED, unauthorizedResult.status)

            val lockedVaultResult = h.engine.executeSync(
                profile = blockedPrivateProfile.copy(authorizeProtectedVaultFolders = true),
                vaultContext = vaultContextLocked,
                forceCellularOverride = true
            )
            assertEquals(FolderSyncRunStatus.FAILED, lockedVaultResult.status)

            val authorizedUnlockedResult = h.engine.executeSync(
                profile = blockedPrivateProfile.copy(authorizeProtectedVaultFolders = true),
                vaultContext = vaultContextLocked.copy(isPrivacyUnlocked = true),
                forceCellularOverride = true
            )
            assertEquals(FolderSyncRunStatus.SUCCEEDED, authorizedUnlockedResult.status)
            assertEquals(1, authorizedUnlockedResult.uploadedCount)
        }
    }
}
