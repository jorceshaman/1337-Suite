package com.danielsapps.suite1337.core.media.booster

import android.media.audiofx.AudioEffect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.danielsapps.suite1337.core.backup.BackupRestoreMode
import com.danielsapps.suite1337.core.backup.SuiteBackupDataSource
import com.danielsapps.suite1337.core.backup.SuiteBackupManager
import com.danielsapps.suite1337.core.media.dsp.AudioOutputProfileType
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.OpenedMediaBrightnessMode
import com.danielsapps.suite1337.data.local.SyncProfileEntity
import com.danielsapps.suite1337.ui.gallery.viewer.OpenedMediaBrightnessPolicy
import com.danielsapps.suite1337.ui.gallery.viewer.ViewerVolumeBoostMath
import com.danielsapps.suite1337.ui.viewer.ViewerGestureEngine
import com.danielsapps.suite1337.ui.viewer.ViewerZoomPanState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveLevelerAndVlcViewerUpgradeTest {

    private class FakeUnifiedHandle(val sessionId: Int) : BoostSessionEffectHandle {
        var lastGainMb: Int = -1
        var lastMode: LiveLevelerMode = LiveLevelerMode.OFF
        var released: Boolean = false
        override var isLimiterActive: Boolean = false
        override var isLevelerActive: Boolean = false
        override var usedHardwareDp: Boolean = true

        override fun apply(targetGainMb: Int, limiterEnabled: Boolean): Boolean {
            lastGainMb = targetGainMb
            isLimiterActive = limiterEnabled && targetGainMb > 0
            return true
        }

        override fun applyUnified(
            spec: LiveLevelerGraphSpec,
            targetGainMb: Int,
            limiterEnabled: Boolean
        ): Boolean {
            lastGainMb = targetGainMb
            lastMode = spec.mode
            isLevelerActive = spec.mode != LiveLevelerMode.OFF
            isLimiterActive = spec.limiter.enabled
            return true
        }

        override fun release() {
            released = true
            isLimiterActive = false
            isLevelerActive = false
        }
    }

    @Test
    fun liveAudioLevelerProfiles_4BandMbcMathNoiseGateAndVlcMapping_matchSpecAcrossAll5Modes() {
        val offSpec = LiveAudioLevelerProfiles.buildGraphSpec(LiveLevelerMode.OFF, strengthPercent = 70, voiceClarityLift = true)
        assertFalse(offSpec.mbcEnabled)
        assertFalse(offSpec.preEqEnabled)
        assertFalse(offSpec.limiter.enabled)
        assertEquals(4, offSpec.mbcBands.size)
        val offVlc = LiveAudioLevelerProfiles.computeVlcCompressorParams(LiveLevelerMode.OFF)
        assertFalse(offVlc.enabled)
        assertTrue(offVlc.toLibVlcArgs().isEmpty())
        assertTrue(offVlc.toMediaOptions().isEmpty())

        val activeModes = LiveLevelerMode.entries.filter { it != LiveLevelerMode.OFF }
        activeModes.forEach { mode ->
            listOf(25, 70, 100).forEach { strength ->
                val withVoice = LiveAudioLevelerProfiles.buildGraphSpec(mode, strength, voiceClarityLift = true, boostGainMb = 600)
                val withoutVoice = LiveAudioLevelerProfiles.buildGraphSpec(mode, strength, voiceClarityLift = false, boostGainMb = 600)

                assertTrue("$mode/$strength must enable MBC", withVoice.mbcEnabled)
                assertEquals(6.0f, withVoice.inputGainDb, 0.001f)
                assertTrue(withVoice.limiter.enabled)
                assertEquals(-0.8f, withVoice.limiter.thresholdDb, 0.001f)
                assertEquals(4, withVoice.mbcBands.size)

                // Every band shares the -58 dBFS noise gate & 1.5x expander ratio
                withVoice.mbcBands.forEach { band ->
                    assertEquals(-58.0f, band.noiseGateThresholdDb, 0.001f)
                    assertEquals(1.5f, band.expanderRatio, 0.001f)
                }

                val subBand = withVoice.mbcBands[0]
                assertEquals(150f, subBand.cutoffHz, 0.001f)
                assertEquals(5.0f, subBand.attackMs, 0.001f)
                assertTrue("$mode/$strength sub ratio ${subBand.ratio}", subBand.ratio in 4.0f..6.0f)
                assertTrue("$mode/$strength sub postGain must tame downward", subBand.postGainDb <= 0f)

                val speechBand = withVoice.mbcBands[2]
                assertEquals(3500f, speechBand.cutoffHz, 0.001f)
                assertEquals(2.2f, speechBand.ratio, 0.001f)
                assertTrue("$mode/$strength speech makeup must lift upward", speechBand.postGainDb > 0f)
                assertTrue(
                    "Voice Clarity Lift must raise speech makeup gain for $mode/$strength",
                    speechBand.postGainDb > withoutVoice.mbcBands[2].postGainDb
                )
                assertTrue(withVoice.preEqEnabled)
                assertFalse(withoutVoice.preEqEnabled)

                val highBand = withVoice.mbcBands[3]
                assertEquals(20000f, highBand.cutoffHz, 0.001f)
                assertEquals(2.0f, highBand.attackMs, 0.001f)
                assertEquals(3.5f, highBand.ratio, 0.001f)
                assertTrue("$mode/$strength high postGain must tame transients", highBand.postGainDb <= 0f)

                val vlcWithVoice = LiveAudioLevelerProfiles.computeVlcCompressorParams(mode, strength, voiceClarityLift = true)
                val vlcNoVoice = LiveAudioLevelerProfiles.computeVlcCompressorParams(mode, strength, voiceClarityLift = false)
                assertTrue(vlcWithVoice.enabled)
                assertTrue(vlcWithVoice.thresholdDb.isFinite() && vlcWithVoice.thresholdDb < 0f)
                assertTrue(vlcWithVoice.ratio in 2.0f..7.0f)
                assertTrue(vlcWithVoice.makeupGainDb > vlcNoVoice.makeupGainDb)
                val args = vlcWithVoice.toLibVlcArgs()
                val opts = vlcWithVoice.toMediaOptions()
                assertTrue(args.contains("--audio-filter=compressor"))
                assertTrue(opts.contains(":audio-filter=compressor"))
            }
        }
    }

    @Test
    fun levelerServiceLifecycle_runsLevelerOnly_filtersExcludedPackages_andZeroIdleTeardown() {
        val handles = mutableListOf<FakeUnifiedHandle>()
        var serviceRunning: Boolean? = null

        val engine = VolumeBoosterEngine(
            ownPackageName = "com.danielsapps.suite1337",
            effectFactory = { sid, _ -> FakeUnifiedHandle(sid).also { handles += it } },
            onSyncService = { running -> serviceRunning = running }
        )

        // External leveler ON with boost == 0% -> service MUST run!
        engine.setBoostExternalApps(true)
        engine.setLevelerMode(LiveLevelerMode.MOVIE_NIGHT)
        assertTrue(VolumeBoosterMath.shouldRunBackgroundService(engine.state.value.config, featureVisible = true))
        assertEquals(true, serviceRunning)
        assertEquals(VolumeBoosterScopeStatus.GLOBAL_MIX_ACTIVE, engine.state.value.scopeStatus)

        // Exclude a Hi-Fi music app -> opening it must NOT attach a handle AND must NOT fall back to session 0
        engine.setLevelerExcludedPackages(setOf("com.example.hifimusic"))
        ExternalAudioSessionReceiver.dispatchAction(
            action = AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION,
            sessionId = 55,
            packageName = "com.example.hifimusic",
            ownPackageName = "com.danielsapps.suite1337",
            onSessionOpen = engine::onExternalAudioSessionOpened,
            onSessionClose = engine::onExternalAudioSessionClosed,
            onBecomingNoisy = engine::onAudioBecomingNoisy
        )
        assertTrue(engine.state.value.activeExternalSessions.isEmpty())
        assertEquals(setOf(55), engine.state.value.excludedActiveExternalSessions.keys)
        assertFalse(engine.state.value.globalMixAttached)
        assertTrue(handles.filter { it.sessionId == 55 }.isEmpty())
        assertTrue(handles.filter { it.sessionId == 0 }.all { it.released })

        // Non-excluded video app opens session 66 -> attaches unified handle with MOVIE_NIGHT
        ExternalAudioSessionReceiver.dispatchAction(
            action = AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION,
            sessionId = 66,
            packageName = "com.example.videoapp",
            ownPackageName = "com.danielsapps.suite1337",
            onSessionOpen = engine::onExternalAudioSessionOpened,
            onSessionClose = engine::onExternalAudioSessionClosed,
            onBecomingNoisy = engine::onAudioBecomingNoisy
        )
        assertEquals(setOf(66), engine.state.value.activeExternalSessions.keys)
        val videoHandle = handles.last { it.sessionId == 66 }
        assertFalse(videoHandle.released)
        assertEquals(LiveLevelerMode.MOVIE_NIGHT, videoHandle.lastMode)

        // Adding video app to excluded list while playing releases its handle immediately
        engine.toggleExcludedPackage("com.example.videoapp")
        assertTrue(videoHandle.released)
        assertTrue(engine.state.value.activeExternalSessions.isEmpty())

        // Turn OFF leveler with boost already 0% -> strict zero-idle teardown stops service & frees all handles
        engine.setLevelerMode(LiveLevelerMode.OFF)
        assertEquals(false, serviceRunning)
        assertEquals(VolumeBoosterScopeStatus.OFF, engine.state.value.scopeStatus)
        assertTrue(handles.all { it.released })
    }

    @Test
    fun autoVideoLeveler_inViewerBoost_headphoneReset_andHiddenFeaturePruning() {
        val handles = mutableListOf<FakeUnifiedHandle>()
        var serviceRunning: Boolean? = null
        val engine = VolumeBoosterEngine(
            effectFactory = { sid, _ -> FakeUnifiedHandle(sid).also { handles += it } },
            onSyncService = { serviceRunning = it }
        )
        engine.setAutoEnableLevelerForInAppVideos(true)
        assertEquals(LiveLevelerMode.OFF, engine.resolveEffectiveInAppLevelerMode(isVideoPlayback = false))
        assertEquals(LiveLevelerMode.MOVIE_NIGHT, engine.resolveEffectiveInAppLevelerMode(isVideoPlayback = true))

        // In-viewer 150% boost applies strictly in-app without starting external service
        engine.attachInAppSession("media_viewer", sessionId = 88, isPlaying = true, isVideo = true)
        engine.setInViewerSessionBoostPercent("media_viewer", 50)
        assertEquals(50, engine.state.value.inViewerBoostPercent)
        assertEquals(null, serviceRunning)
        val viewerHandle = handles.last { it.sessionId == 88 }
        assertEquals(750, viewerHandle.lastGainMb)
        assertEquals(LiveLevelerMode.MOVIE_NIGHT, viewerHandle.lastMode)

        // Connecting headphones clears >100% transient boost
        engine.onOutputRouteChanged(AudioOutputProfileType.BLUETOOTH)
        assertEquals(0, engine.state.value.inViewerBoostPercent)

        // Hiding VOLUME_BOOSTER feature disables both leveler and boost cleanly
        engine.setBoostExternalApps(true)
        engine.setLevelerMode(LiveLevelerMode.DIALOGUE_WHISPER_LIFT)
        assertEquals(true, serviceRunning)
        engine.setFeatureVisible(false)
        assertEquals(LiveLevelerMode.OFF, engine.state.value.levelerMode)
        assertEquals(0, engine.state.value.boostPercent)
        assertEquals(false, serviceRunning)
        assertTrue(handles.all { it.released })
    }

    @Test
    fun vlcVolumeBoostRamp_zoomOutBounds_openedBrightnessPolicy_andBackupV2RoundTrip() = runBlocking {
        // 0%..200% upward & downward ramp (ramps boost 200% -> 100% first before dropping STREAM_MUSIC)
        val upTo100 = ViewerVolumeBoostMath.applyDelta(currentTotalPercent = 80f, deltaPercent = 20f, maxStreamVol = 15)
        assertEquals(15, upTo100.targetStreamVolume)
        assertEquals(0, upTo100.boostPercent)
        assertEquals(100, upTo100.vlcVolume)

        val upTo160 = ViewerVolumeBoostMath.applyDelta(currentTotalPercent = 100f, deltaPercent = 60f, maxStreamVol = 15)
        assertEquals(15, upTo160.targetStreamVolume)
        assertEquals(60, upTo160.boostPercent)
        assertEquals(900, upTo160.boostMillibels)
        assertEquals(160, upTo160.vlcVolume)

        val downTo120 = ViewerVolumeBoostMath.applyDelta(currentTotalPercent = 160f, deltaPercent = -40f, maxStreamVol = 15)
        assertEquals(15, downTo120.targetStreamVolume)
        assertEquals(20, downTo120.boostPercent)
        assertEquals(120, downTo120.vlcVolume)

        val downTo90 = ViewerVolumeBoostMath.applyDelta(currentTotalPercent = 120f, deltaPercent = -30f, maxStreamVol = 15)
        assertEquals(0, downTo90.boostPercent)
        assertTrue(downTo90.targetStreamVolume < 15)
        assertEquals(90, downTo90.vlcVolume)

        // Volume-Up key +10% stepping above 100%
        val keyUp = ViewerVolumeBoostMath.stepHardwareVolumeKey(
            isVolumeUp = true,
            currentStreamVol = 15,
            maxStreamVol = 15,
            currentBoostPercent = 0,
            allowBoostOver100 = true
        )
        assertTrue(keyUp.handled)
        assertEquals(10, keyUp.nextStep?.boostPercent)

        val keyDown = ViewerVolumeBoostMath.stepHardwareVolumeKey(
            isVolumeUp = false,
            currentStreamVol = 15,
            maxStreamVol = 15,
            currentBoostPercent = 20,
            allowBoostOver100 = true
        )
        assertTrue(keyDown.handled)
        assertEquals(10, keyDown.nextStep?.boostPercent)

        val resetHeadset = ViewerVolumeBoostMath.onHeadphonesConnected(currentTotalPercent = 175f, maxStreamVol = 15)
        assertEquals(100f, resetHeadset.totalPercent, 0.001f)
        assertEquals(0, resetHeadset.boostPercent)
        assertEquals(100, resetHeadset.vlcVolume)

        // 0.25x..8.0x zoom-out clamping, chip visibility, double-tap recovery, and single-tap preservation
        assertEquals(0.25f, ViewerGestureEngine.clampZoomScale(0.10f), 0.001f)
        assertEquals(0.65f, ViewerGestureEngine.clampZoomScale(0.65f), 0.001f)
        assertEquals(8.0f, ViewerGestureEngine.clampZoomScale(12.0f), 0.001f)
        assertFalse(ViewerGestureEngine.shouldShowResetZoomChip(1.0f))
        assertFalse(ViewerGestureEngine.shouldShowResetZoomChip(0.99f))
        assertTrue(ViewerGestureEngine.shouldShowResetZoomChip(0.97f))
        assertTrue(ViewerGestureEngine.shouldShowResetZoomChip(1.03f))
        assertEquals(1.0f, ViewerGestureEngine.nextDoubleTapScale(0.5f), 0.001f)
        assertEquals(
            Offset.Zero,
            ViewerGestureEngine.clampPanOffset(Offset(200f, -150f), 0.5f, IntSize(1080, 2400), androidx.compose.ui.geometry.Size(1080f, 1920f))
        )
        val (_, _, preserved) = ViewerGestureEngine.toggleOverlayOnSingleTap(
            chromeVisible = true,
            slideshowActive = false,
            zoomPan = ViewerZoomPanState(scale = 0.5f, panOffset = Offset.Zero)
        )
        assertEquals(0.5f, preserved.scale, 0.001f)

        // OpenedMediaBrightnessMode policy mapping & exit restoration
        assertEquals(-1f, OpenedMediaBrightnessPolicy.resolveInitialWindowBrightness(OpenedMediaBrightnessMode.SYSTEM_DEFAULT, 40, 60), 0.001f)
        assertEquals(1.0f, OpenedMediaBrightnessPolicy.resolveInitialWindowBrightness(OpenedMediaBrightnessMode.ALWAYS_100_PERCENT, 40, 60), 0.001f)
        assertEquals(0.40f, OpenedMediaBrightnessPolicy.resolveInitialWindowBrightness(OpenedMediaBrightnessMode.CUSTOM_FIXED_LEVEL, 40, 60), 0.001f)
        assertEquals(0.60f, OpenedMediaBrightnessPolicy.resolveInitialWindowBrightness(OpenedMediaBrightnessMode.REMEMBER_LAST_VIEWER_LEVEL, 40, 60), 0.001f)
        assertEquals(-1f, OpenedMediaBrightnessPolicy.resolveInitialWindowBrightness(OpenedMediaBrightnessMode.REMEMBER_LAST_VIEWER_LEVEL, 40, -1), 0.001f)
        assertEquals(-1f, OpenedMediaBrightnessPolicy.applyLeftEdgeBrightnessDrag(0.08f, -0.06f), 0.001f)
        assertEquals(-1f, OpenedMediaBrightnessPolicy.BRIGHTNESS_AUTO, 0.001f)

        // .1337backup v2 round-trip of all new leveler, brightness, and VLC viewer preferences
        val src = SimpleBackupSource(
            AppSettings(
                openedMediaBrightnessMode = OpenedMediaBrightnessMode.CUSTOM_FIXED_LEVEL,
                openedMediaCustomBrightnessPercent = 72,
                rememberedViewerBrightnessPercent = 55,
                videoHorizontalDragSeekEnabled = false,
                allowVolumeKeyBoostOver100 = true,
                volumeBoosterLevelerMode = LiveLevelerMode.ADS_AND_EXPLOSION_TAMER.name,
                volumeBoosterLastActiveLevelerMode = LiveLevelerMode.DIALOGUE_WHISPER_LIFT.name,
                volumeBoosterLevelerStrengthPercent = 85,
                volumeBoosterVoiceClarityLift = false,
                volumeBoosterAutoVideoLeveler = true,
                volumeBoosterExcludedPackages = setOf("com.example.hifimusic", "org.example.lossless")
            )
        )
        val dst = SimpleBackupSource(AppSettings())
        val bytes = SuiteBackupManager(src).exportBackupBytes(
            passphrase = "LevelerBackupPassword!".toCharArray(),
            includeServerCredentials = false,
            argon2MemoryKiB = 8_192,
            argon2Iterations = 1,
            argon2Lanes = 1
        )
        SuiteBackupManager(dst).restoreBackupBytes(
            archiveBytes = bytes,
            passphrase = "LevelerBackupPassword!".toCharArray(),
            restoreMode = BackupRestoreMode.REPLACE,
            importServerCredentials = false
        )
        val r = dst.settings
        assertEquals(OpenedMediaBrightnessMode.CUSTOM_FIXED_LEVEL, r.openedMediaBrightnessMode)
        assertEquals(72, r.openedMediaCustomBrightnessPercent)
        assertEquals(55, r.rememberedViewerBrightnessPercent)
        assertFalse(r.videoHorizontalDragSeekEnabled)
        assertTrue(r.allowVolumeKeyBoostOver100)
        assertEquals(LiveLevelerMode.ADS_AND_EXPLOSION_TAMER.name, r.volumeBoosterLevelerMode)
        assertEquals(LiveLevelerMode.DIALOGUE_WHISPER_LIFT.name, r.volumeBoosterLastActiveLevelerMode)
        assertEquals(85, r.volumeBoosterLevelerStrengthPercent)
        assertFalse(r.volumeBoosterVoiceClarityLift)
        assertTrue(r.volumeBoosterAutoVideoLeveler)
        assertEquals(setOf("com.example.hifimusic", "org.example.lossless"), r.volumeBoosterExcludedPackages)
    }

    private class SimpleBackupSource(var settings: AppSettings) : SuiteBackupDataSource {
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
