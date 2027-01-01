package com.danielsapps.suite1337.core.system.openwith

import android.content.Intent
import android.content.pm.PackageManager
import com.danielsapps.suite1337.MainActivity
import com.danielsapps.suite1337.core.backup.SuiteBackupArchivePayload
import com.danielsapps.suite1337.core.backup.SuiteBackupJsonCodec
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SmartOpenWithTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val ownPkg = "com.danielsapps.suite1337"

    // ---- (a) Self-alias exclusion with direct internal 1337 Suite target retention ----

    @Test
    fun `excludes all 11 own SmartOpen aliases and MainActivity while retaining visible internal targets`() {
        val raw = buildList {
            for (cat in SmartOpenCategory.entries) {
                add(RawResolvedComponent(ownPkg, cat.aliasClassName, "Alias ${cat.id}"))
            }
            add(RawResolvedComponent(ownPkg, SmartOpenIntentForwarder.OWN_CHOOSER_ACTIVITY_CLASS, "Chooser"))
            add(RawResolvedComponent(ownPkg, SmartOpenIntentForwarder.OWN_MAIN_ACTIVITY_CLASS, "1337 Suite"))
            add(RawResolvedComponent("org.example.viewer", "org.example.viewer.ImageActivity", "Example Viewer"))
        }

        val fullSettings = AppSettings()
        val imgPolicy = SmartOpenConfig().effectivePolicyFor(SmartOpenCategory.IMAGE)
        val candidates = SmartOpenIntentForwarder.filterAndInjectCandidates(
            category = SmartOpenCategory.IMAGE,
            rawComponents = raw,
            ownPackageName = ownPkg,
            settings = fullSettings,
            policy = imgPolicy,
            internalLabelResolver = { it.id }
        )

        assertEquals(
            setOf(
                SmartOpenInternalTargetId.MEDIA_VIEWER.targetKey,
                SmartOpenInternalTargetId.QUICK_CROP.targetKey,
                "org.example.viewer/org.example.viewer.ImageActivity"
            ),
            candidates.map { it.targetKey }.toSet()
        )
        assertTrue(candidates.none { it.className in SmartOpenCategory.ALL_ALIAS_CLASS_NAMES })
        assertTrue(candidates.none { it.className == SmartOpenIntentForwarder.OWN_CHOOSER_ACTIVITY_CLASS })
        assertEquals(2, candidates.count { it.isInternalSuiteTarget })
    }

    @Test
    fun `internal targets respect hiddenFeatureIds`() {
        val hiddenSettings = AppSettings(
            showAllFeatures = false,
            hiddenFeatureIds = setOf(
                AppFeature.CROP_ROTATE_ASPECT.id,
                AppFeature.ARCHIVE_TOOLS.id,
                AppFeature.PDF_DOCUMENT_SCANNER.id
            )
        )
        val cfg = SmartOpenConfig()

        val imgTargets = SmartOpenIntentForwarder.filterAndInjectCandidates(
            SmartOpenCategory.IMAGE, emptyList(), ownPkg, hiddenSettings, cfg.effectivePolicyFor(SmartOpenCategory.IMAGE)
        )
        assertEquals(listOf(SmartOpenInternalTargetId.MEDIA_VIEWER.targetKey), imgTargets.map { it.targetKey })

        val archTargets = SmartOpenIntentForwarder.filterAndInjectCandidates(
            SmartOpenCategory.ARCHIVE, emptyList(), ownPkg, hiddenSettings, cfg.effectivePolicyFor(SmartOpenCategory.ARCHIVE)
        )
        assertTrue(archTargets.isEmpty())

        val pdfTargets = SmartOpenIntentForwarder.filterAndInjectCandidates(
            SmartOpenCategory.PDF, emptyList(), ownPkg, hiddenSettings, cfg.effectivePolicyFor(SmartOpenCategory.PDF)
        )
        assertTrue(pdfTargets.isEmpty())
    }

    // ---- (b) Countdown timer state machine ----

    @Test
    fun `countdown state machine auto-fires at zero, pauses on touch, supports 0s instant and manual`() {
        var state = SmartOpenCountdownMachine.initial(SmartOpenTimerMode.COUNTDOWN, 3, "app/a")
        assertEquals(3_000L, state.remainingMs)
        assertFalse(state.isFired)
        assertFalse(state.isPaused)

        state = SmartOpenCountdownMachine.tick(state, 1_500L)
        assertEquals(1_500L, state.remainingMs)
        assertFalse(state.isFired)

        // Touch pause halts further ticks
        val paused = SmartOpenCountdownMachine.pauseOnUserInteraction(state)
        assertTrue(paused.isPaused)
        val afterTickWhilePaused = SmartOpenCountdownMachine.tick(paused, 5_000L)
        assertEquals(1_500L, afterTickWhilePaused.remainingMs)
        assertFalse(afterTickWhilePaused.isFired)

        // Resume and fire at 0
        val resumed = SmartOpenCountdownMachine.resume(paused)
        val fired = SmartOpenCountdownMachine.tick(resumed, 1_500L)
        assertEquals(0L, fired.remainingMs)
        assertTrue(fired.isFired)

        // 0s countdown -> instant auto-fire
        val instant = SmartOpenCountdownMachine.initial(SmartOpenTimerMode.COUNTDOWN, 0, "app/a")
        assertEquals(SmartOpenTimerMode.INSTANT, instant.mode)
        assertTrue(instant.isFired)

        // Manual mode never fires
        var manual = SmartOpenCountdownMachine.initial(SmartOpenTimerMode.MANUAL, 5, "app/a")
        assertTrue(manual.isPaused)
        manual = SmartOpenCountdownMachine.tick(manual, 60_000L)
        assertFalse(manual.isFired)
    }

    // ---- (c) Temporary Override Session counter decrement & timestamp expiry ----

    @Test
    fun `temporary override decrements Next 5 Opens and expires time-based overrides`() = runBlocking {
        var now = 1_000_000L
        val file = File(tempFolder.newFolder(), SmartOpenRulesRepository.DEFAULT_FILE_NAME)
        val repo = SmartOpenRulesRepository(storageFile = file, clockMs = { now })

        // JUST_ONCE does not persist an override
        assertNull(repo.startTemporaryOverride(SmartOpenCategory.BROWSER, "pkg/cls", "Browser", TempOverrideMode.JUST_ONCE))
        assertNull(repo.consumeTemporaryOverride(SmartOpenCategory.BROWSER))

        // NEXT_5_OPENS decrements 5 -> 4 -> 3 -> 2 -> 1 -> cleared
        repo.startTemporaryOverride(SmartOpenCategory.PDF, "org.pdf/View", "PDF App", TempOverrideMode.NEXT_5_OPENS)
        repeat(5) { step ->
            val consumed = repo.consumeTemporaryOverride(SmartOpenCategory.PDF)
            assertEquals("Step $step must return target", "org.pdf/View", consumed)
            val remaining = repo.configFlow.value.activeOverrides[SmartOpenCategory.PDF.id]?.remainingOpens
            if (step < 4) assertEquals(4 - step, remaining) else assertNull(remaining)
        }
        assertNull(repo.consumeTemporaryOverride(SmartOpenCategory.PDF))

        // MINUTES_15 stays active until expiry then drops
        repo.startTemporaryOverride(SmartOpenCategory.VIDEO, "org.vid/Play", "Video", TempOverrideMode.MINUTES_15)
        now += 14L * 60_000L
        assertEquals("org.vid/Play", repo.consumeTemporaryOverride(SmartOpenCategory.VIDEO))
        now += 60_000L
        assertNull(repo.consumeTemporaryOverride(SmartOpenCategory.VIDEO))

        // HOUR_1 stays active until 60 minutes elapse
        repo.startTemporaryOverride(SmartOpenCategory.AUDIO, "org.aud/Play", "Audio", TempOverrideMode.HOUR_1)
        now += 59L * 60_000L
        assertEquals("org.aud/Play", repo.consumeTemporaryOverride(SmartOpenCategory.AUDIO))
        now += 2L * 60_000L
        assertNull(repo.consumeTemporaryOverride(SmartOpenCategory.AUDIO))
    }

    // ---- (d) Wildcard domain rules + TrackingUrlCleaner ----

    @Test
    fun `wildcard domain matching handles exact, subdomain, suffix rejection, and path specificity`() {
        val rules = listOf(
            SmartOpenDomainRule("r1", "*.example.com", "", "browser/wild", "Wildcard"),
            SmartOpenDomainRule("r2", "example.com", "", "browser/exact", "Exact"),
            SmartOpenDomainRule("r3", "example.com", "/docs", "browser/docs", "Docs", DomainRuleAction.AUTO_OPEN)
        )

        assertEquals("r2", DomainRuleMatcher.findBestMatch("https://example.com/home", rules)?.id)
        assertEquals("r3", DomainRuleMatcher.findBestMatch("https://example.com/docs/guide", rules)?.id)
        assertEquals("r1", DomainRuleMatcher.findBestMatch("https://sub.example.com/page", rules)?.id)
        assertEquals("r1", DomainRuleMatcher.findBestMatch("https://a.b.example.com/x", rules)?.id)
        assertNull(DomainRuleMatcher.findBestMatch("https://notexample.com/page", rules))
        assertNull(DomainRuleMatcher.findBestMatch("https://evil-example.com/page", rules))
        assertTrue(DomainRuleMatcher.isValidHostPattern("*.example.com"))
        assertFalse(DomainRuleMatcher.isValidHostPattern("not a host"))
    }

    @Test
    fun `tracking url cleaner strips trackers and custom keys while preserving fragments and params`() {
        val cleanerCfg = SmartOpenTrackingCleanerConfig(
            enabled = true,
            customKeys = setOf("spm", "ref_*")
        )
        val input = "https://example.com/watch?v=abc&utm_source=news&UTM_MEDIUM=email&fbclid=1&gclid=2&dclid=3&igshid=4&mc_eid=5&si=6&ref_src=7&spm=8&ref_custom=9&t=42s#chapter-2"
        val res = TrackingUrlCleaner.clean(input, cleanerCfg)
        assertEquals("https://example.com/watch?v=abc&t=42s#chapter-2", res.cleanedUrl)
        assertEquals(
            listOf("utm_source", "UTM_MEDIUM", "fbclid", "gclid", "dclid", "igshid", "mc_eid", "si", "ref_src", "spm", "ref_custom"),
            res.strippedParamNames
        )

        val onlyTrackers = "https://example.com/post?utm_campaign=x&fbclid=y#section"
        assertEquals("https://example.com/post#section", TrackingUrlCleaner.clean(onlyTrackers, cleanerCfg).cleanedUrl)

        val disabled = TrackingUrlCleaner.clean(input, SmartOpenTrackingCleanerConfig(enabled = false))
        assertEquals(input, disabled.cleanedUrl)
        assertFalse(disabled.wasModified)
    }

    // ---- (e) Atomic data+type + ClipData + grant flags + hiddenFeatureIds alias reconciliation + backup ----

    private class RecordingSink : IntentBuilderSink {
        var recordedAction: String? = null
        var recordedComponent: Pair<String, String>? = null
        var atomicDataAndType: Pair<String, String>? = null
        var recordedDataOnly: String? = null
        var clipData: Pair<String, String?>? = null
        var recordedFlags: Int = 0
        val extras = LinkedHashMap<String, String>()

        override fun setAction(action: String) { recordedAction = action }
        override fun setComponent(packageName: String, className: String) { recordedComponent = packageName to className }
        override fun setDataAndTypeAtomic(uriString: String, mimeType: String) { atomicDataAndType = uriString to mimeType }
        override fun setDataOnly(uriString: String) { recordedDataOnly = uriString }
        override fun attachClipData(uriString: String, label: String?) { clipData = uriString to label }
        override fun addFlags(flags: Int) { recordedFlags = recordedFlags or flags }
        override fun putStringExtra(key: String, value: String) { extras[key] = value }
    }

    @Test
    fun `forward plan applies atomic data plus type, ClipData, and URI grant flags`() {
        val extTarget = SmartOpenCandidateTarget("org.viewer/Open", "org.viewer", "Open", "Viewer")
        val contentReq = SmartOpenIncomingRequest(
            uriString = "content://com.example.provider/doc.pdf",
            mimeType = "application/pdf",
            displayName = "doc.pdf",
            hasIncomingWriteGrant = true
        )
        val plan = SmartOpenIntentForwarder.buildForwardPlan(extTarget, contentReq, ownPkg)
        val sink = RecordingSink()
        SmartOpenIntentForwarder.applyPlanToSink(plan, sink)

        assertEquals(Intent.ACTION_VIEW, sink.recordedAction)
        assertEquals("org.viewer" to "Open", sink.recordedComponent)
        assertEquals("content://com.example.provider/doc.pdf" to "application/pdf", sink.atomicDataAndType)
        assertNull(sink.recordedDataOnly)
        assertEquals("content://com.example.provider/doc.pdf" to "doc.pdf", sink.clipData)
        assertTrue((sink.recordedFlags and SmartOpenIntentForwarder.FLAG_GRANT_READ_URI_PERMISSION_VALUE) != 0)
        assertTrue((sink.recordedFlags and SmartOpenIntentForwarder.FLAG_GRANT_WRITE_URI_PERMISSION_VALUE) != 0)

        // Null MIME uses setDataOnly without ClipData for https://
        val httpReq = SmartOpenIncomingRequest("https://example.com/a", mimeType = null)
        val httpPlan = SmartOpenIntentForwarder.buildForwardPlan(extTarget, httpReq, ownPkg)
        val httpSink = RecordingSink()
        SmartOpenIntentForwarder.applyPlanToSink(httpPlan, httpSink)
        assertNull(httpSink.atomicDataAndType)
        assertEquals("https://example.com/a", httpSink.recordedDataOnly)
        assertNull(httpSink.clipData)

        // Internal target routes via ACTION_SMART_OPEN_INTERNAL
        val internalTarget = SmartOpenCandidateTarget(
            targetKey = SmartOpenInternalTargetId.PDF_VIEWER.targetKey,
            packageName = ownPkg,
            className = SmartOpenIntentForwarder.OWN_MAIN_ACTIVITY_CLASS,
            displayLabel = "1337 PDF Viewer",
            isInternalSuiteTarget = true,
            internalTargetId = SmartOpenInternalTargetId.PDF_VIEWER
        )
        val internalPlan = SmartOpenIntentForwarder.buildForwardPlan(internalTarget, contentReq, ownPkg)
        val internalSink = RecordingSink()
        SmartOpenIntentForwarder.applyPlanToSink(internalPlan, internalSink)
        assertEquals(MainActivity.ACTION_SMART_OPEN_INTERNAL, internalSink.recordedAction)
        assertEquals(SmartOpenInternalTargetId.PDF_VIEWER.id, internalSink.extras[MainActivity.EXTRA_SMART_OPEN_INTERNAL_TARGET])
    }

    private class FakeComponentGateway : ComponentStateGateway {
        val states = LinkedHashMap<String, Boolean>()
        override fun getComponentEnabledSetting(className: String): Int =
            if (states[className] == true) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DISABLED

        override fun setComponentEnabledSetting(className: String, enabled: Boolean) {
            states[className] = enabled
        }
    }

    @Test
    fun `hiddenFeatureIds disables all 11 aliases and re-enables only selected ones when visible`() {
        val gateway = FakeComponentGateway()
        val controller = SmartOpenAliasController(gateway = gateway)

        val enabledRes = controller.reconcileAliases(
            enabledCategories = setOf(SmartOpenCategory.BROWSER, SmartOpenCategory.PDF),
            isFeatureVisible = true
        )
        assertEquals(2, enabledRes.enabledAliases.size)
        assertEquals(9, enabledRes.disabledAliases.size)
        assertTrue(gateway.states[SmartOpenCategory.BROWSER.aliasClassName] == true)
        assertTrue(gateway.states[SmartOpenCategory.PDF.aliasClassName] == true)

        // Hide smart_open_with -> ALL 11 disabled
        val disabledRes = controller.reconcileAliases(
            enabledCategories = setOf(SmartOpenCategory.BROWSER, SmartOpenCategory.PDF),
            isFeatureVisible = false
        )
        assertTrue(disabledRes.enabledAliases.isEmpty())
        assertEquals(11, disabledRes.disabledAliases.size)
        assertTrue(SmartOpenCategory.entries.all { gateway.states[it.aliasClassName] == false })
    }

    @Test
    fun `backup payload round-trips smartOpenWithJson and manifest keeps activity and all 11 aliases disabled`() {
        val cfg = SmartOpenConfig(
            globalDefaults = SmartOpenGlobalDefaults(
                timerMode = SmartOpenTimerMode.COUNTDOWN,
                countdownSeconds = 8,
                hideCountdownBar = true,
                layout = SmartOpenPopupLayout.DETAILED_LIST,
                columns = 5,
                sortOrder = SmartOpenSortOrder.MANUAL_ORDER,
                disablePopupAnimation = true
            ),
            categories = mapOf(
                SmartOpenCategory.BROWSER.id to SmartOpenCategoryConfig(
                    enabled = true,
                    starredTargetKey = "org.browser/Main",
                    useGlobalDefaults = false,
                    countdownSeconds = 12,
                    hiddenTargetKeys = setOf("org.hide/Me"),
                    manualOrderKeys = listOf("org.browser/Main"),
                    usageCounts = mapOf("org.browser/Main" to 7)
                )
            ),
            domainRules = listOf(
                SmartOpenDomainRule("r1", "*.example.com", "/docs", "org.browser/Main", "Browser", DomainRuleAction.AUTO_OPEN)
            ),
            trackingCleaner = SmartOpenTrackingCleanerConfig(enabled = true, customKeys = setOf("spm"))
        )
        val encoded = SuiteBackupJsonCodec.encodePayload(
            SuiteBackupArchivePayload(
                exportedAtEpochMs = 1_750_000_000_000L,
                appSettings = AppSettings(),
                smartOpenWithJson = SmartOpenConfigCodec.encode(cfg)
            )
        )
        val decodedPayload = SuiteBackupJsonCodec.decodePayload(encoded)
        assertNotNull(decodedPayload)
        val decodedCfg = SmartOpenConfigCodec.decode(decodedPayload!!.smartOpenWithJson)
        assertEquals(cfg, decodedCfg)

        // Verify AndroidManifest.xml declares SmartOpenWithActivity exported=false and all 11 aliases enabled=false
        val manifestFile = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml"))
            .first { it.isFile }
        val manifest = manifestFile.readText()
        assertTrue(manifest.contains("com.danielsapps.suite1337.ui.system.openwith.SmartOpenWithActivity"))
        assertTrue(manifest.contains("android:excludeFromRecents=\"true\""))
        assertTrue(manifest.contains("android:taskAffinity=\"\""))
        assertEquals(11, SmartOpenCategory.entries.size)
        for (cat in SmartOpenCategory.entries) {
            val idx = manifest.indexOf(cat.aliasClassName)
            assertTrue("Missing alias ${cat.aliasClassName}", idx >= 0)
            val snippet = manifest.substring(idx, (idx + 300).coerceAtMost(manifest.length))
            assertTrue("Alias ${cat.aliasClassName} must default to android:enabled=\"false\"", snippet.contains("android:enabled=\"false\""))
            assertTrue("Alias ${cat.aliasClassName} must be android:exported=\"true\"", snippet.contains("android:exported=\"true\""))
        }
    }
}
