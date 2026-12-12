package com.danielsapps.suite1337.core.explorer.apk

import android.content.Intent
import android.content.pm.PackageInstaller
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ui.UiText
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SelfApkInstallAndUpdateTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // ---------------------------------------------------------------- staging cache key

    @Test
    fun `staged filename carries size and modified-ms cache key`() {
        assertEquals(
            "1337Suite-arm64-release_227450607_1798577000000.apk",
            ApkStagingCachePolicy.keyedStagingFileName("1337Suite-arm64-release.apk", 227_450_607L, 1_798_577_000_000L)
        )
        // Idempotent under sanitization and always within the 120-char cap even for huge names.
        val long = "x".repeat(300) + ".apk"
        val keyed = ApkStagingCachePolicy.keyedStagingFileName(long, 227_450_607L, 1_798_577_000_000L)
        assertTrue(keyed.length <= 120)
        assertEquals(keyed, ApkStagingCachePolicy.sanitizeStagingFileName(keyed))
        assertTrue(keyed.endsWith("_227450607_1798577000000.apk"))
        assertEquals("1337Suite-arm64-release.apk", ApkStagingCachePolicy.stagingBaseName("1337Suite-arm64-release_227450607_1798577000000.apk"))
        // Names that merely contain digits are not mistaken for keyed copies.
        assertEquals("app_2024_01.apk", ApkStagingCachePolicy.stagingBaseName("app_2024_01.apk"))
    }

    @Test
    fun `two builds with the same name stage to distinct paths and the older copy is pruned`() {
        val stagingDir = tempFolder.newFolder("apk_install_staging")
        val name = "1337Suite-arm64-release.apk"
        val oldName = ApkStagingCachePolicy.keyedStagingFileName(name, 227_450_607L, 1_798_577_000_000L)
        val newName = ApkStagingCachePolicy.keyedStagingFileName(name, 227_468_113L, 1_798_580_600_000L)
        assertNotEquals(oldName, newName)

        val oldApk = File(stagingDir, oldName).apply { writeBytes(ByteArray(64) { 1 }) }
        ApkStagingCachePolicy.recordStagedFile(stagingDir, oldApk, 64L, 1_798_577_000_000L, "smb::/builds/$name")
        val legacy = File(stagingDir, name).apply { writeBytes(ByteArray(32)) }
        val unrelated = File(stagingDir, "other-app_1_1798577000000.apk").apply { writeBytes(ByteArray(8)) }
        val lookalike = File(stagingDir, "1337Suite-arm64-release_2024_01.apk").apply { writeBytes(ByteArray(8)) }

        // The old copy never satisfies a lookup for the new build's (size, modifiedMs).
        assertNull(
            ApkStagingCachePolicy.resolveReusableStagedFile(stagingDir, newName, 227_468_113L, 1_798_580_600_000L, "smb::/builds/$name")
        )
        assertNotNull(
            ApkStagingCachePolicy.resolveReusableStagedFile(stagingDir, oldName, 64L, 1_798_577_000_000L, "smb::/builds/$name")
        )

        val newApk = File(stagingDir, newName).apply { writeBytes(ByteArray(64) { 2 }) }
        ApkStagingCachePolicy.recordStagedFile(stagingDir, newApk, 64L, 1_798_580_600_000L, "smb::/builds/$name")
        val removed = ApkStagingCachePolicy.pruneSupersededCopies(stagingDir, newApk)

        assertEquals(2, removed)
        assertFalse(oldApk.exists())
        assertFalse(ApkStagingCachePolicy.sidecarFileFor(stagingDir, oldName).exists())
        assertFalse(legacy.exists())
        assertTrue(newApk.exists())
        assertTrue(unrelated.exists())
        assertTrue(lookalike.exists())
    }

    // ---------------------------------------------------------------- manifest + FileProvider paths

    private fun moduleFile(relative: String): File =
        listOf(File(relative), File("app/$relative")).first { it.isFile }

    private fun receiverElement(manifest: String, className: String): String {
        val nameIdx = manifest.indexOf("android:name=\"$className\"")
        assertTrue("manifest must declare $className", nameIdx >= 0)
        val start = manifest.lastIndexOf("<receiver", nameIdx)
        val headEnd = manifest.indexOf('>', nameIdx)
        return if (manifest[headEnd - 1] == '/') {
            manifest.substring(start, headEnd + 1)
        } else {
            manifest.substring(start, manifest.indexOf("</receiver>", headEnd) + "</receiver>".length)
        }
    }

    @Test
    fun `manifest declares both receivers non-exported and file_paths covers cache roots`() {
        val manifest = moduleFile("src/main/AndroidManifest.xml").readText()
        val statusClass = "com.danielsapps.suite1337.core.explorer.apk.ApkInstallStatusReceiver"
        val replacedClass = "com.danielsapps.suite1337.core.explorer.apk.SelfUpdateReplacedReceiver"

        val status = receiverElement(manifest, statusClass)
        assertTrue(status.contains("android:exported=\"false\""))
        val replaced = receiverElement(manifest, replacedClass)
        assertTrue(replaced.contains("android:exported=\"false\""))
        assertTrue(replaced.contains("<action android:name=\"android.intent.action.MY_PACKAGE_REPLACED\""))
        assertTrue(manifest.contains("android.permission.USE_FULL_SCREEN_INTENT"))

        // Declared class names resolve to real BroadcastReceivers.
        assertTrue(android.content.BroadcastReceiver::class.java.isAssignableFrom(Class.forName(statusClass)))
        assertTrue(android.content.BroadcastReceiver::class.java.isAssignableFrom(Class.forName(replacedClass)))

        val paths = moduleFile("src/main/res/xml/file_paths.xml").readText()
        listOf("<cache-path", "<external-cache-path", "<files-path", "<external-files-path", "<external-path").forEach {
            assertTrue("file_paths.xml must contain $it", paths.contains(it))
        }
        assertTrue(paths.contains("name=\"app_cache_root\"") && paths.contains("name=\"external_app_cache_root\""))
    }

    // ---------------------------------------------------------------- ApkInstallStatusReceiver dispatch

    private class FakeStatusEnv(
        var hasForeground: Boolean,
        var foregroundThrows: Boolean = false
    ) : ApkInstallStatusEnvironment {
        var foregroundLaunches = 0
        var backgroundLaunches = 0
        var confirmNotifications = 0
        val failureNotifications = ArrayList<UiText>()
        var alertsCleared = 0
        var markerDiscarded = 0

        override fun startFromForegroundActivity(confirmIntent: Intent): Boolean {
            if (!hasForeground) return false
            if (foregroundThrows) throw IllegalStateException("BAL blocked")
            foregroundLaunches++
            return true
        }

        override fun startWithBackgroundLaunchAllowed(confirmIntent: Intent): Boolean {
            backgroundLaunches++
            return true
        }

        override fun postConfirmUpdateNotification(confirmIntent: Intent) { confirmNotifications++ }
        override fun postFailureNotification(message: UiText) { failureNotifications += message }
        override fun clearInstallAlerts() { alertsCleared++ }
        override fun discardSelfUpdateRestartMarker() { markerDiscarded++ }
    }

    private fun handler(env: FakeStatusEnv, events: MutableList<ApkInstallEvent>) =
        ApkInstallStatusHandler(env) { events += it }

    @Test
    fun `pending user action launches from the foreground activity when one is resumed`() {
        val env = FakeStatusEnv(hasForeground = true)
        val events = ArrayList<ApkInstallEvent>()
        val result = handler(env, events).handle(PackageInstaller.STATUS_PENDING_USER_ACTION, null, "", Intent())
        assertEquals(ApkInstallDispatch.FOREGROUND_ACTIVITY, result)
        assertEquals(1, env.foregroundLaunches)
        assertEquals(0, env.backgroundLaunches)
        assertEquals(0, env.confirmNotifications)
        assertEquals(listOf<ApkInstallEvent>(ApkInstallEvent.PendingUserAction), events)
    }

    @Test
    fun `pending user action without a foreground activity uses BAL-allowed launch plus Tap to Confirm notification`() {
        val env = FakeStatusEnv(hasForeground = false)
        val events = ArrayList<ApkInstallEvent>()
        val result = handler(env, events).handle(PackageInstaller.STATUS_PENDING_USER_ACTION, null, "", Intent())
        assertEquals(ApkInstallDispatch.BACKGROUND_WITH_NOTIFICATION, result)
        assertEquals(1, env.backgroundLaunches)
        assertEquals(1, env.confirmNotifications)

        val throwing = FakeStatusEnv(hasForeground = true, foregroundThrows = true)
        assertEquals(
            ApkInstallDispatch.BACKGROUND_WITH_NOTIFICATION,
            handler(throwing, ArrayList()).handle(PackageInstaller.STATUS_PENDING_USER_ACTION, null, "", Intent())
        )
        assertEquals(1, throwing.confirmNotifications)
    }

    @Test
    fun `missing confirmation intent is surfaced as a failure never silently dropped`() {
        val env = FakeStatusEnv(hasForeground = true)
        val events = ArrayList<ApkInstallEvent>()
        val result = handler(env, events).handle(PackageInstaller.STATUS_PENDING_USER_ACTION, null, "", null)
        assertEquals(ApkInstallDispatch.MISSING_CONFIRM_INTENT, result)
        assertEquals(1, events.filterIsInstance<ApkInstallEvent.Failure>().size)
        assertEquals(1, env.failureNotifications.size)
        assertEquals(1, env.markerDiscarded)
    }

    @Test
    fun `every STATUS_FAILURE variant surfaces its message to the bus and a notification`() {
        val expected = mapOf(
            PackageInstaller.STATUS_FAILURE_ABORTED to R.string.apk_install_err_aborted,
            PackageInstaller.STATUS_FAILURE_BLOCKED to R.string.apk_install_err_blocked,
            PackageInstaller.STATUS_FAILURE_CONFLICT to R.string.apk_install_err_conflict,
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE to R.string.apk_install_err_incompatible,
            PackageInstaller.STATUS_FAILURE_INVALID to R.string.apk_install_err_invalid,
            PackageInstaller.STATUS_FAILURE_STORAGE to R.string.apk_install_err_storage
        )
        expected.forEach { (status, resId) ->
            val env = FakeStatusEnv(hasForeground = true)
            val events = ArrayList<ApkInstallEvent>()
            assertEquals(ApkInstallDispatch.FAILURE, handler(env, events).handle(status, "pkg", "", null))
            assertEquals(UiText.StringResource(resId), (events.single() as ApkInstallEvent.Failure).message)
            assertEquals(1, env.failureNotifications.size)
            assertEquals(1, env.markerDiscarded)
        }

        val env = FakeStatusEnv(hasForeground = false)
        val events = ArrayList<ApkInstallEvent>()
        handler(env, events).handle(PackageInstaller.STATUS_FAILURE, null, "INSTALL_FAILED_UPDATE_INCOMPATIBLE: boom", null)
        assertEquals(
            UiText.StringResource(R.string.apk_install_err_generic_detail, "INSTALL_FAILED_UPDATE_INCOMPATIBLE: boom"),
            (events.single() as ApkInstallEvent.Failure).message
        )
        // Known status + raw system message keeps both.
        assertEquals(
            UiText.StringResource(R.string.apk_install_err_status_detail, UiText.StringResource(R.string.apk_install_err_conflict), "dup"),
            ApkInstallStatusHandler.mapFailureStatus(PackageInstaller.STATUS_FAILURE_CONFLICT, "dup")
        )
        assertEquals(
            UiText.StringResource(R.string.apk_install_err_generic),
            ApkInstallStatusHandler.mapFailureStatus(PackageInstaller.STATUS_FAILURE, "")
        )
    }

    @Test
    fun `success clears alerts and emits Success`() {
        val env = FakeStatusEnv(hasForeground = false)
        val events = ArrayList<ApkInstallEvent>()
        assertEquals(ApkInstallDispatch.SUCCESS, handler(env, events).handle(PackageInstaller.STATUS_SUCCESS, "com.danielsapps.suite1337", "", null))
        assertEquals(1, env.alertsCleared)
        assertEquals(listOf<ApkInstallEvent>(ApkInstallEvent.Success("com.danielsapps.suite1337")), events)
    }

    // ---------------------------------------------------------------- SelfUpdateReplacedReceiver relaunch

    private class FakeRelaunch(var relaunchThrows: Boolean = false) : SelfUpdateRelaunchActions {
        var relaunches = 0
        var notifications = 0
        override fun relaunchMainActivity(): Boolean {
            relaunches++
            if (relaunchThrows) throw SecurityException("BAL blocked")
            return true
        }

        override fun postUpdatedNotification() { notifications++ }
    }

    private fun marker(now: Long, ageMs: Long, stagedPath: String?) = SelfUpdateRestartMarker(
        requestedAtMs = now - ageMs,
        previousVersionCode = 1L,
        previousUpdateTimeMs = 1_798_000_000_000L,
        stagedApkPath = stagedPath,
        activeExplorerUri = "primary_local::/storage/emulated/0/Download/KESTREL04 \"builds\""
    )

    @Test
    fun `fresh marker is consumed deletes the staged apk relaunches and posts the fallback notification`() {
        val filesDir = tempFolder.newFolder("files")
        val stagingDir = File(tempFolder.newFolder("cache"), ApkStagingCachePolicy.STAGING_DIR_NAME).apply { mkdirs() }
        val staged = File(stagingDir, "1337Suite-arm64-release_227450607_1798577000000.apk").apply { writeBytes(ByteArray(16)) }
        ApkStagingCachePolicy.recordStagedFile(stagingDir, staged, 16L, 1_798_577_000_000L)
        val now = 1_798_580_000_000L
        val m = marker(now, ageMs = 60_000L, stagedPath = staged.absolutePath)
        assertTrue(SelfUpdateRestartMarkerStore.write(filesDir, m))
        assertEquals(m, SelfUpdateRestartMarkerStore.read(filesDir)) // round-trips quotes / paths

        val actions = FakeRelaunch()
        val outcome = SelfUpdateRelaunchHandler(filesDir, actions) { now }.onMyPackageReplaced()

        assertEquals(SelfUpdateRelaunchOutcome.RELAUNCHED, outcome)
        assertFalse(SelfUpdateRestartMarkerStore.fileIn(filesDir).exists())
        assertFalse(staged.exists())
        assertFalse(ApkStagingCachePolicy.sidecarFileFor(stagingDir, staged.name).exists())
        assertEquals(1, actions.relaunches)
        assertEquals(1, actions.notifications)
    }

    @Test
    fun `blocked background relaunch still leaves the tap to reopen notification`() {
        val filesDir = tempFolder.newFolder("files")
        val now = 1_798_580_000_000L
        SelfUpdateRestartMarkerStore.write(filesDir, marker(now, 1_000L, null))
        val actions = FakeRelaunch(relaunchThrows = true)
        assertEquals(SelfUpdateRelaunchOutcome.RELAUNCHED, SelfUpdateRelaunchHandler(filesDir, actions) { now }.onMyPackageReplaced())
        assertEquals(1, actions.relaunches)
        assertEquals(1, actions.notifications)
    }

    @Test
    fun `expired or absent markers never relaunch and staged apks outside staging are kept`() {
        val filesDir = tempFolder.newFolder("files")
        val now = 1_798_580_000_000L
        val outside = tempFolder.newFile("user-own.apk")

        val expired = FakeRelaunch()
        SelfUpdateRestartMarkerStore.write(filesDir, marker(now, ageMs = 11 * 60_000L, stagedPath = outside.absolutePath))
        assertEquals(SelfUpdateRelaunchOutcome.EXPIRED, SelfUpdateRelaunchHandler(filesDir, expired) { now }.onMyPackageReplaced())
        assertEquals(0, expired.relaunches)
        assertEquals(0, expired.notifications)
        assertFalse(SelfUpdateRestartMarkerStore.fileIn(filesDir).exists())
        assertTrue(outside.exists())

        val absent = FakeRelaunch()
        assertEquals(SelfUpdateRelaunchOutcome.NO_MARKER, SelfUpdateRelaunchHandler(filesDir, absent) { now }.onMyPackageReplaced())
        assertEquals(0, absent.relaunches)

        // A fresh marker pointing at a non-staging path relaunches but never deletes the user's file.
        SelfUpdateRestartMarkerStore.write(filesDir, marker(now, 5_000L, outside.absolutePath))
        val fresh = FakeRelaunch()
        assertEquals(SelfUpdateRelaunchOutcome.RELAUNCHED, SelfUpdateRelaunchHandler(filesDir, fresh) { now }.onMyPackageReplaced())
        assertTrue(outside.exists())
    }
}
