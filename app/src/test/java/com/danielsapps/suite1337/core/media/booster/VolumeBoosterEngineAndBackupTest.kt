package com.danielsapps.suite1337.core.media.booster

import android.media.AudioManager
import android.media.audiofx.AudioEffect
import com.danielsapps.suite1337.core.backup.BackupRestoreMode
import com.danielsapps.suite1337.core.backup.SuiteBackupDataSource
import com.danielsapps.suite1337.core.backup.SuiteBackupManager
import com.danielsapps.suite1337.core.media.dsp.AudioOutputProfileType
import com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.data.local.SyncProfileEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumeBoosterEngineAndBackupTest {

    private class FakeHandle(
        val sessionId: Int,
        private val failApply: Boolean = false
    ) : BoostSessionEffectHandle {
        var lastGainMb: Int = -1
        var lastLimiterEnabled: Boolean = false
        var released: Boolean = false
        override var isLimiterActive: Boolean = false

        override fun apply(targetGainMb: Int, limiterEnabled: Boolean): Boolean {
            if (failApply) return false
            lastGainMb = targetGainMb
            lastLimiterEnabled = limiterEnabled
            isLimiterActive = limiterEnabled && targetGainMb > 0
            return true
        }

        override fun release() {
            released = true
            isLimiterActive = false
        }
    }

    @Test
    fun gainCurvesAndSafetyCap_clampProperlyAndRequireWarnings() {
        assertEquals(0, VolumeBoosterMath.computeGainMillibels(0, 60, VolumeBoostCurve.LINEAR_DB))
        assertEquals(450, VolumeBoosterMath.computeGainMillibels(30, 60, VolumeBoostCurve.LINEAR_DB))
        assertEquals(900, VolumeBoosterMath.computeGainMillibels(85, 60, VolumeBoostCurve.LINEAR_DB))
        assertEquals(1500, VolumeBoosterMath.computeGainMillibels(100, 100, VolumeBoostCurve.LINEAR_DB))

        // Non-uniform curve is gentler at low levels and strictly monotonic to +1500 mB
        val nonUniformLow = VolumeBoosterMath.computeGainMillibels(25, 100, VolumeBoostCurve.NON_UNIFORM)
        val linearLow = VolumeBoosterMath.computeGainMillibels(25, 100, VolumeBoostCurve.LINEAR_DB)
        assertTrue("Non-uniform curve must be gentler at 25%", nonUniformLow < linearLow)
        assertEquals(1500, VolumeBoosterMath.computeGainMillibels(100, 100, VolumeBoostCurve.NON_UNIFORM))

        assertEquals(10, VolumeBoosterMath.clampMaxCapPercent(1))
        assertEquals(100, VolumeBoosterMath.clampMaxCapPercent(140))

        val fresh = VolumeBoosterConfig()
        assertTrue(VolumeBoosterMath.requiresFirstBoostWarning(fresh, 15))
        assertFalse(VolumeBoosterMath.requiresFirstBoostWarning(fresh, 0))
        assertTrue(VolumeBoosterMath.requiresHighCapWarning(fresh, 70))
        assertFalse(VolumeBoosterMath.requiresHighCapWarning(fresh, 60))
    }

    @Test
    fun threeTierAttachment_externalSessionTracking_globalMixFallback_andZeroIdleTeardown() {
        val createdHandles = mutableListOf<FakeHandle>()
        var failGlobalMix = false
        var serviceRunningRequested: Boolean? = null

        val engine = VolumeBoosterEngine(
            ownPackageName = "com.danielsapps.suite1337",
            effectFactory = { sessionId, _ ->
                if (sessionId == 0 && failGlobalMix) {
                    throw UnsupportedOperationException("OEM HAL blocked session 0")
                }
                FakeHandle(sessionId).also { createdHandles += it }
            },
            onSyncService = { running -> serviceRunningRequested = running }
        )

        // First boost blocked until safety warning accepted
        assertFalse(engine.setBoostPercent(30))
        assertEquals(0, engine.state.value.boostPercent)

        // Enable boost + external apps with zero active sessions -> attaches Global Mix session 0
        assertTrue(engine.setBoostPercent(30, forceAcceptSafety = true))
        engine.setBoostExternalApps(true)
        assertEquals(true, serviceRunningRequested)
        assertEquals(VolumeBoosterScopeStatus.GLOBAL_MIX_ACTIVE, engine.state.value.scopeStatus)
        assertTrue(engine.state.value.globalMixAttached)
        assertEquals(450, createdHandles.last().lastGainMb)
        assertTrue(createdHandles.last().lastLimiterEnabled)

        // External app opens session 42 -> attaches Tier 2, releases session 0; own package is ignored
        ExternalAudioSessionReceiver.dispatchAction(
            action = AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION,
            sessionId = 99,
            packageName = "com.danielsapps.suite1337",
            ownPackageName = "com.danielsapps.suite1337",
            onSessionOpen = engine::onExternalAudioSessionOpened,
            onSessionClose = engine::onExternalAudioSessionClosed,
            onBecomingNoisy = engine::onAudioBecomingNoisy
        )
        assertTrue(engine.state.value.activeExternalSessions.isEmpty())

        ExternalAudioSessionReceiver.dispatchAction(
            action = AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION,
            sessionId = 42,
            packageName = "org.example.musicplayer",
            ownPackageName = "com.danielsapps.suite1337",
            onSessionOpen = engine::onExternalAudioSessionOpened,
            onSessionClose = engine::onExternalAudioSessionClosed,
            onBecomingNoisy = engine::onAudioBecomingNoisy
        )
        assertEquals(VolumeBoosterScopeStatus.IN_APP_AND_EXTERNAL_SESSIONS, engine.state.value.scopeStatus)
        assertEquals(setOf(42), engine.state.value.activeExternalSessions.keys)
        val extHandle = createdHandles.last { it.sessionId == 42 }
        assertFalse(extHandle.released)
        assertTrue(createdHandles.first { it.sessionId == 0 }.released)

        // Close external session -> handle released immediately; global mix fallback fails gracefully
        failGlobalMix = true
        ExternalAudioSessionReceiver.dispatchAction(
            action = AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION,
            sessionId = 42,
            packageName = "org.example.musicplayer",
            ownPackageName = "com.danielsapps.suite1337",
            onSessionOpen = engine::onExternalAudioSessionOpened,
            onSessionClose = engine::onExternalAudioSessionClosed,
            onBecomingNoisy = engine::onAudioBecomingNoisy
        )
        assertTrue(extHandle.released)
        assertFalse(engine.state.value.globalMixAttached)
        assertTrue(engine.state.value.globalMixBlockedByHal)
        assertEquals(VolumeBoosterScopeStatus.GLOBAL_MIX_FALLBACK_IN_APP_ONLY, engine.state.value.scopeStatus)

        // Tier 1 in-app session attaches directly
        engine.attachInAppSession("media_viewer", sessionId = 77, isPlaying = true)
        assertEquals(setOf(77), engine.state.value.activeInAppSessionIds)
        val inAppHandle = createdHandles.last { it.sessionId == 77 }
        assertFalse(inAppHandle.released)

        // Drop boost to 0% -> strict zero-idle teardown releases ALL handles and stops service
        assertTrue(engine.setBoostPercent(0))
        assertEquals(false, serviceRunningRequested)
        assertEquals(VolumeBoosterScopeStatus.OFF, engine.state.value.scopeStatus)
        assertTrue(createdHandles.all { it.released })
    }

    @Test
    fun speakerToHeadsetSafetyReset_andPerOutputBoostMemory_behaveCorrectly() {
        val handles = mutableListOf<FakeHandle>()
        val engine = VolumeBoosterEngine(
            effectFactory = { sid, _ -> FakeHandle(sid).also { handles += it } }
        )
        engine.attachInAppSession("player", 12, true)
        assertTrue(engine.setBoostPercent(40, forceAcceptSafety = true))

        // Hard auto-reset mode: Speaker -> Wired Headset drops boost to 0%
        engine.onOutputRouteChanged(AudioOutputProfileType.WIRED_HEADSET)
        assertEquals(0, engine.state.value.boostPercent)
        assertNotNull(engine.state.value.lastSafetyResetReason)
        assertTrue(handles.all { it.released })

        // Switch back to Speaker, enable Per-Output Memory, set 35% on Speaker
        engine.clearSafetyResetNotice()
        engine.onOutputRouteChanged(AudioOutputProfileType.SPEAKER)
        engine.setPerOutputBoostMemoryEnabled(true)
        assertTrue(engine.setBoostPercent(35))

        // Move to Bluetooth -> switches to saved Bluetooth level (safe 0% default)
        engine.onOutputRouteChanged(AudioOutputProfileType.BLUETOOTH)
        assertEquals(0, engine.state.value.boostPercent)

        // Move back to Speaker -> restores saved 35%
        engine.onOutputRouteChanged(AudioOutputProfileType.SPEAKER)
        assertEquals(35, engine.state.value.boostPercent)

        // ACTION_AUDIO_BECOMING_NOISY resets when per-output memory is off
        engine.setPerOutputBoostMemoryEnabled(false)
        engine.onOutputRouteChanged(AudioOutputProfileType.WIRED_HEADSET)
        assertEquals(0, engine.state.value.boostPercent)
        assertTrue(engine.setBoostPercent(25))
        ExternalAudioSessionReceiver.dispatchAction(
            action = AudioManager.ACTION_AUDIO_BECOMING_NOISY,
            sessionId = -1,
            packageName = "",
            ownPackageName = "com.danielsapps.suite1337",
            onSessionOpen = engine::onExternalAudioSessionOpened,
            onSessionClose = engine::onExternalAudioSessionClosed,
            onBecomingNoisy = engine::onAudioBecomingNoisy
        )
        assertEquals(0, engine.state.value.boostPercent)
        assertNotNull(engine.state.value.lastSafetyResetReason)
    }

    @Test
    fun backupV2RoundTripsVolumeBoosterSettings_andDrawerHonorsHiddenFeatureIds() = runBlocking {
        val sourceSettings = AppSettings(
            volumeBoosterBoostPercent = 45,
            volumeBoosterMaxCapPercent = 80,
            volumeBoosterCurve = VolumeBoostCurve.NON_UNIFORM.name,
            volumeBoosterExternalApps = true,
            volumeBoosterAntiClipEnabled = false,
            volumeBoosterAutoResetHeadset = true,
            volumeBoosterPerOutputMemory = true,
            volumeBoosterSavedPerOutputJson = """{"SPEAKER":45,"BLUETOOTH":10}""",
            volumeBoosterSafetyAccepted = true,
            volumeBoosterHighCapAccepted = true,
            volumeBoosterLastNonZeroPercent = 45
        )
        val source = SimpleSettingsBackupDataSource(sourceSettings)
        val target = SimpleSettingsBackupDataSource(AppSettings())
        val archive = SuiteBackupManager(source).exportBackupBytes(
            passphrase = "BoosterBackupPassword!".toCharArray(),
            includeServerCredentials = false,
            argon2MemoryKiB = 8_192,
            argon2Iterations = 1,
            argon2Lanes = 1
        )
        SuiteBackupManager(target).restoreBackupBytes(
            archiveBytes = archive,
            passphrase = "BoosterBackupPassword!".toCharArray(),
            restoreMode = BackupRestoreMode.REPLACE,
            importServerCredentials = false
        )
        assertEquals(45, target.settings.volumeBoosterBoostPercent)
        assertEquals(80, target.settings.volumeBoosterMaxCapPercent)
        assertEquals("NON_UNIFORM", target.settings.volumeBoosterCurve)
        assertTrue(target.settings.volumeBoosterExternalApps)
        assertFalse(target.settings.volumeBoosterAntiClipEnabled)
        assertTrue(target.settings.volumeBoosterAutoResetHeadset)
        assertTrue(target.settings.volumeBoosterPerOutputMemory)
        assertEquals(mapOf("SPEAKER" to 45, "BLUETOOTH" to 10), VolumeBoosterMath.deserializePerOutputMap(target.settings.volumeBoosterSavedPerOutputJson))
        assertTrue(target.settings.volumeBoosterSafetyAccepted)
        assertTrue(target.settings.volumeBoosterHighCapAccepted)
        assertEquals(45, target.settings.volumeBoosterLastNonZeroPercent)

        // Drawer & route access pruning when VOLUME_BOOSTER is hidden
        val hiddenSettings = AppSettings(showAllFeatures = false, hiddenFeatureIds = setOf(AppFeature.VOLUME_BOOSTER.id))
        val boosterItem = DrawerDestinationRegistry.findItemByRouteOrId(DrawerDestinationRegistry.ITEM_VOLUME_BOOSTER)
        assertNotNull(boosterItem)
        assertFalse(DrawerDestinationRegistry.isItemVisible(boosterItem!!, hiddenSettings))
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("volume_booster", hiddenSettings))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("volume_booster", AppSettings()))
    }

    private class SimpleSettingsBackupDataSource(var settings: AppSettings) : SuiteBackupDataSource {
        override suspend fun readAppSettings(): AppSettings = settings
        override suspend fun writeAppSettings(restored: AppSettings, mergeCollections: Boolean) { settings = restored }
        override suspend fun readSyncProfiles(): List<SyncProfileEntity> = emptyList()
        override suspend fun writeSyncProfiles(profiles: List<SyncProfileEntity>, merge: Boolean): Int = 0
        override suspend fun exportEnhancerPresets(): ImmichJsonArray = ImmichJsonArray(emptyList())
        override suspend fun importEnhancerPresets(array: ImmichJsonArray, merge: Boolean): Int = 0
        override suspend fun exportMediaPresets(): ImmichJsonObject = ImmichJsonObject(emptyMap())
        override suspend fun importMediaPresets(obj: ImmichJsonObject, merge: Boolean): Int = 0
        override suspend fun exportCustomModelsManifest(): ImmichJsonArray = ImmichJsonArray(emptyList())
        override suspend fun importCustomModelsManifest(array: ImmichJsonArray, merge: Boolean): Int = 0
        override suspend fun listMissingCustomModelWeights(): List<String> = emptyList()
        override suspend fun exportWorkflowPresets(): ImmichJsonArray = ImmichJsonArray(emptyList())
        override suspend fun importWorkflowPresets(array: ImmichJsonArray, merge: Boolean): Int = 0
        override suspend fun readServerConfigs(): List<RemoteServiceConfig> = emptyList()
        override suspend fun writeServerConfigs(configs: List<RemoteServiceConfig>, merge: Boolean): Int = 0
    }
}
