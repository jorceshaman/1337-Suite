package com.danielsapps.suite1337.core.explorer.apk

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ApkPackageInstallerAndSplitBundleTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `classifyApkInstallComparison covers all 5 install classification states`() {
        val certA = "AA:BB:CC:DD:11:22"
        val certB = "FF:EE:DD:CC:99:88"

        assertEquals(
            ApkInstallClassification.NEW_INSTALL,
            ApkPackageComparison.classifyApkInstallComparison(10L, setOf(certA), null, emptySet())
        )
        assertEquals(
            ApkInstallClassification.UPGRADE,
            ApkPackageComparison.classifyApkInstallComparison(12L, setOf(certA), 10L, setOf("aabbccdd1122"))
        )
        assertEquals(
            ApkInstallClassification.SAME_VERSION,
            ApkPackageComparison.classifyApkInstallComparison(10L, setOf(certA), 10L, setOf(certA))
        )
        assertEquals(
            ApkInstallClassification.DOWNGRADE_WARNING,
            ApkPackageComparison.classifyApkInstallComparison(9L, setOf(certA), 10L, setOf(certA))
        )
        assertEquals(
            ApkInstallClassification.SIGNATURE_MISMATCH_WARNING,
            ApkPackageComparison.classifyApkInstallComparison(99L, setOf(certB), 10L, setOf(certA))
        )
    }

    @Test
    fun `planSplitApkSelection selects arm64-v8a base and config splits for apks and xapk bundles`() {
        val apksEntries = listOf(
            "splits/base-master.apk",
            "splits/base-arm64_v8a.apk",
            "splits/base-armeabi_v7a.apk",
            "splits/base-x86_64.apk",
            "splits/base-xxhdpi.apk",
            "splits/base-en.apk"
        )
        val apksPlan = ApkSplitBundlePlanner.planSplitApkSelection(
            entryNames = apksEntries,
            deviceSupportedAbis = listOf("arm64-v8a", "armeabi-v7a"),
            fileNameHint = "suite_bundle.apks"
        )
        assertEquals(ApkContainerKind.APKS_BUNDLE, apksPlan.containerKind)
        assertEquals("splits/base-master.apk", apksPlan.baseEntryName)
        assertEquals("arm64-v8a", apksPlan.selectedAbi)
        assertFalse(apksPlan.hasIncompatibleAbiOnly)
        assertTrue("splits/base-arm64_v8a.apk" in apksPlan.selectedApkEntries)
        assertTrue("splits/base-xxhdpi.apk" in apksPlan.selectedApkEntries)
        assertTrue("splits/base-en.apk" in apksPlan.selectedApkEntries)
        assertTrue("splits/base-armeabi_v7a.apk" in apksPlan.skippedApkEntries)
        assertTrue("splits/base-x86_64.apk" in apksPlan.skippedApkEntries)

        val xapkManifest = """
            {"split_apks":[
                {"file":"com.example.app.apk","id":"base"},
                {"file":"config.arm64_v8a.apk","id":"config.arm64_v8a"},
                {"file":"config.x86.apk","id":"config.x86"},
                {"file":"config.en.apk","id":"config.en"}
            ]}
        """.trimIndent()
        val xapkEntries = listOf(
            "com.example.app.apk",
            "config.arm64_v8a.apk",
            "config.x86.apk",
            "config.en.apk",
            "Android/obb/com.example.app/main.100.com.example.app.obb",
            "icon.png"
        )
        val xapkPlan = ApkSplitBundlePlanner.planSplitApkSelection(
            entryNames = xapkEntries,
            deviceSupportedAbis = listOf("arm64-v8a"),
            xapkManifestJson = xapkManifest,
            fileNameHint = "game.xapk"
        )
        assertEquals(ApkContainerKind.XAPK_BUNDLE, xapkPlan.containerKind)
        assertEquals("com.example.app.apk", xapkPlan.baseEntryName)
        assertEquals(listOf("Android/obb/com.example.app/main.100.com.example.app.obb"), xapkPlan.obbEntryNames)
        assertTrue("config.arm64_v8a.apk" in xapkPlan.selectedApkEntries)
        assertTrue("config.x86.apk" in xapkPlan.skippedApkEntries)

        // Incompatible ABI-only bundle flagged accurately
        val x86OnlyPlan = ApkSplitBundlePlanner.planSplitApkSelection(
            entryNames = listOf("base.apk", "split_config.x86_64.apk"),
            deviceSupportedAbis = listOf("arm64-v8a"),
            fileNameHint = "desktop.apks"
        )
        assertTrue(x86OnlyPlan.hasIncompatibleAbiOnly)
        assertNull(x86OnlyPlan.selectedAbi)
    }

    @Test
    fun `remote staging cache reuses matching size and mtime and invalidates on change`() {
        val stagingDir = tempFolder.newFolder("apk_install_staging")
        val apkName = "1337Suite-arm64-release.apk"
        val stagedFile = File(stagingDir, apkName).apply { writeBytes(ByteArray(2048) { 0x50 }) }
        val sourceId = "smb_kestrel::/Private/1337 Suite/Release APK/$apkName"
        val remoteMtime = 1_760_000_000_000L

        ApkStagingCachePolicy.recordStagedFile(
            stagingDir = stagingDir,
            stagedFile = stagedFile,
            sizeBytes = 2048L,
            remoteModifiedMs = remoteMtime,
            sourceId = sourceId,
            nowMs = 1_765_000_000_000L
        )

        // Exact match -> cache hit
        assertNotNull(
            ApkStagingCachePolicy.resolveReusableStagedFile(stagingDir, apkName, 2048L, remoteMtime, sourceId)
        )
        // Different remote size -> invalidate
        assertNull(
            ApkStagingCachePolicy.resolveReusableStagedFile(stagingDir, apkName, 4096L, remoteMtime, sourceId)
        )
        // Different remote mtime -> invalidate
        assertNull(
            ApkStagingCachePolicy.resolveReusableStagedFile(stagingDir, apkName, 2048L, remoteMtime + 5000L, sourceId)
        )
        // Different SMB source -> invalidate
        assertNull(
            ApkStagingCachePolicy.resolveReusableStagedFile(stagingDir, apkName, 2048L, remoteMtime, "smb_other::/$apkName")
        )
    }

    @Test
    fun `unknown sources install gate auto resumes pending install after settings return`() {
        val gate = UnknownSourcesInstallGateStateMachine<String>()
        val target = "1337Suite-arm64-release.apk"

        // Permission missing -> store pending & redirect to Settings
        val blocked = gate.evaluateInstallAttempt(target, canRequestPackageInstalls = false)
        assertTrue(blocked is UnknownSourcesGateAction.RequestPermissionInSettings)
        assertEquals(target, gate.peekPending())

        // User grants permission -> auto resume exact target
        val resumed = gate.onSettingsActivityReturned(canRequestPackageInstalls = true)
        assertTrue(resumed is UnknownSourcesResumeAction.AutoResumeInstall)
        assertEquals(target, (resumed as UnknownSourcesResumeAction.AutoResumeInstall).request)
        assertNull(gate.peekPending())

        // Subsequent return with no pending item is a no-op
        assertEquals(UnknownSourcesResumeAction.NoPendingInstall, gate.onSettingsActivityReturned(true))

        // Denied on return clears pending and reports StillDenied
        gate.evaluateInstallAttempt(target, canRequestPackageInstalls = false)
        val denied = gate.onSettingsActivityReturned(canRequestPackageInstalls = false)
        assertTrue(denied is UnknownSourcesResumeAction.StillDenied)
        assertNull(gate.peekPending())
    }

    @Test
    fun `pruneExpiredStagingFiles keeps fresh self update files and removes entries older than 24h`() {
        val stagingDir = tempFolder.newFolder("apk_install_staging_prune")
        val nowMs = 2_000_000_000_000L
        val freshAgeMs = 2L * 60L * 60L * 1000L // 2h ago
        val staleAgeMs = 26L * 60L * 60L * 1000L // 26h ago

        val freshApk = File(stagingDir, "1337Suite-arm64-release.apk").apply { writeBytes(ByteArray(64)) }
        ApkStagingCachePolicy.recordStagedFile(stagingDir, freshApk, 64L, 1_900_000_000_000L, "smb://KESTREL04/a", nowMs - freshAgeMs)

        val staleApk = File(stagingDir, "old_app.apk").apply { writeBytes(ByteArray(64)) }
        ApkStagingCachePolicy.recordStagedFile(stagingDir, staleApk, 64L, 1_800_000_000_000L, "smb://192.168.47.182/b", nowMs - staleAgeMs)

        val orphanMeta = File(stagingDir, ".ghost.apk${ApkStagingCachePolicy.SIDECAR_SUFFIX}").apply {
            writeText("{}")
            setLastModified(nowMs - freshAgeMs)
        }

        val deletedCount = ApkStagingCachePolicy.pruneExpiredStagingFiles(stagingDir, nowMs = nowMs)
        assertTrue(freshApk.exists())
        assertTrue(ApkStagingCachePolicy.sidecarFileFor(stagingDir, freshApk.name).exists())
        assertFalse(staleApk.exists())
        assertFalse(ApkStagingCachePolicy.sidecarFileFor(stagingDir, staleApk.name).exists())
        assertFalse(orphanMeta.exists())
        assertEquals(3, deletedCount)
    }
}
