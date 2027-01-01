package com.danielsapps.suite1337.core.backup.telephony

import com.danielsapps.suite1337.core.backup.telephony.role.SmsRolePurpose
import com.danielsapps.suite1337.core.backup.telephony.role.TemporarySmsRoleController
import com.danielsapps.suite1337.core.conversion.FormatConversionRegistry
import com.danielsapps.suite1337.core.explorer.archive.ArchivePasswordRequiredException
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.system.openwith.ComponentStateGateway
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.AesVersion
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TelephonyBackupPackagingRetentionAndExportTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `archive merge deduplicates rcs prefixes and preserves existing mms media`() {
        val workDir = tempFolder.newFolder("archive_merge")
        val existingXml = File(workDir, "sms-archive.xml")
        val imgBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)

        FileOutputStream(existingXml).use { fos ->
            SyncTechXmlStreamWriter.writeSmses(
                output = fos,
                count = 2,
                type = TelephonyBackupType.ARCHIVE,
                smsSequence = sequenceOf(SmsMessageRecord(address = "+15550100", dateMs = 1000L, body = "Old SMS")),
                mmsSequence = sequenceOf(
                    MmsMessageRecord(
                        dateMs = 2000L,
                        trId = "proto:dup_tr_1",
                        address = "+15550100",
                        parts = listOf(MmsPartRecord(seq = 0, contentType = "image/jpeg", contentLocation = "pic.jpg", binarySource = MmsBinarySource.InlineBytes(imgBytes)))
                    )
                )
            )
        }

        val outXml = File(workDir, "sms-archive-merged.xml")
        val stats = TelephonyArchivePackaging.mergeArchiveSmsXml(
            existingXml = existingXml,
            newSms = listOf(
                SmsMessageRecord(address = "+15550100", dateMs = 1000L, body = "Old SMS"),
                SmsMessageRecord(address = "+15550100", dateMs = 3000L, body = "New SMS")
            ),
            newMms = listOf(
                // Same canonical tr_id with smsbr- prefix -> MUST be skipped as duplicate
                MmsMessageRecord(dateMs = 2000L, trId = "smsbr-dup_tr_1", address = "+15550100"),
                MmsMessageRecord(dateMs = 4000L, trId = "proto:brand_new_2", address = "+15550100")
            ),
            outputXml = outXml,
            includeMmsMedia = true,
            workTempDir = workDir
        )

        assertEquals(4, stats.totalWritten)
        assertEquals(2, stats.existingPreserved)
        assertEquals(2, stats.newlyAppended)
        assertEquals(2, stats.skippedDuplicates)

        val partsDir = File(workDir, "verify_parts")
        val readMms = mutableListOf<MmsMessageRecord>()
        outXml.inputStream().use { inp ->
            SyncTechXmlStreamReader.readSmses(inp, partTempDir = partsDir, onMms = { readMms += it })
        }
        assertEquals(2, readMms.size)
        val preservedBytes = (readMms[0].parts[0].binarySource as MmsBinarySource.TempFile).file.readBytes()
        assertArrayEquals(imgBytes, preservedBytes)
    }

    @Test
    fun `retention pruning separates sms and calls, ignores unrelated files, and keeps newest`() {
        val nowMs = 1_735_000_000_000L
        fun daysAgo(d: Long) = nowMs - TimeUnit.DAYS.toMillis(d)
        val files = listOf(
            BackupRetentionCandidate("/b/sms-1.xml", "sms-20250101.xml", daysAgo(1)),
            BackupRetentionCandidate("/b/sms-2.xml", "sms-20241220.xml", daysAgo(12)),
            BackupRetentionCandidate("/b/sms-3.xml", "sms-20241101.xml", daysAgo(60)),
            BackupRetentionCandidate("/b/calls-1.xml", "calls-20250101.xml", daysAgo(1)),
            BackupRetentionCandidate("/b/calls-2.xml", "calls-20241101.xml", daysAgo(60)),
            BackupRetentionCandidate("/b/notes.txt", "notes.txt", daysAgo(400))
        )

        val pruneByDays = TelephonyBackupRetentionPruner.selectFilesToPrune(files, TelephonyRetentionMode.KEEP_DAYS, 30, 7, nowMs)
        assertEquals(setOf("sms-20241101.xml", "calls-20241101.xml"), pruneByDays.map { it.fileName }.toSet())

        val pruneByCount = TelephonyBackupRetentionPruner.selectFilesToPrune(files, TelephonyRetentionMode.KEEP_LATEST_COUNT, 30, 1, nowMs)
        assertEquals(setOf("sms-20241220.xml", "sms-20241101.xml", "calls-20241101.xml"), pruneByCount.map { it.fileName }.toSet())
    }

    @Test
    fun `winzip ae2 aes256 zip and 1337enc round trip enforce password and decrypt faithfully`() = runBlocking {
        val workDir = tempFolder.newFolder("pkg_crypto")
        val xmlFile = File(workDir, "sms-20250101000000.xml")
        FileOutputStream(xmlFile).use { fos ->
            SyncTechXmlStreamWriter.writeSmses(
                output = fos,
                count = 1,
                smsSequence = sequenceOf(SmsMessageRecord(address = "+15550199", dateMs = 5000L, body = "Secret OTP 482910"))
            )
        }

        val ae2Artifact = TelephonyArchivePackaging.packageBackupFile(
            xmlFile = xmlFile,
            format = TelephonyBackupPackageFormat.ENCRYPTED_ZIP_AE2,
            outputDir = workDir,
            finalFileName = "sms-20250101000000.zip",
            passphrase = "CorrectHorseBatteryStaple!".toCharArray()
        )
        assertTrue(ae2Artifact.file.isFile)
        assertEquals(64, ae2Artifact.sha256Hex.length)

        // Verify true WinZip AE-2 AES-256 header
        val header = ZipFile(ae2Artifact.file).fileHeaders.single()
        assertTrue(header.isEncrypted)
        assertEquals(AesVersion.TWO, header.aesExtraDataRecord.aesVersion)
        assertEquals(AesKeyStrength.KEY_STRENGTH_256, header.aesExtraDataRecord.aesKeyStrength)

        // Wrong password rejected
        var rejectedWrongPwd = false
        try {
            TelephonyArchivePackaging.openBackupXmlStream(
                sourceFile = ae2Artifact.file,
                passphrase = "WrongPassword!".toCharArray(),
                tempDir = workDir
            ).use { it.inputStream.readBytes() }
        } catch (_: ArchivePasswordRequiredException) {
            rejectedWrongPwd = true
        }
        assertTrue("Wrong password must throw ArchivePasswordRequiredException", rejectedWrongPwd)

        // Correct password reads exact content
        val readBody = TelephonyArchivePackaging.openBackupXmlStream(
            sourceFile = ae2Artifact.file,
            passphrase = "CorrectHorseBatteryStaple!".toCharArray(),
            tempDir = workDir
        ).use { handle ->
            val list = mutableListOf<SmsMessageRecord>()
            SyncTechXmlStreamReader.readSmses(handle.inputStream, onSms = { list += it })
            list.single().body
        }
        assertEquals("Secret OTP 482910", readBody)

        // .1337enc Argon2id + AES-256-GCM round-trip
        val encArtifact = TelephonyArchivePackaging.packageBackupFile(
            xmlFile = xmlFile,
            format = TelephonyBackupPackageFormat.ENCRYPTED_1337ENC,
            outputDir = workDir,
            finalFileName = "sms-20250101000000.xml.1337enc",
            passphrase = "SuitePass1337!".toCharArray()
        )
        val encReadBody = TelephonyArchivePackaging.openBackupXmlStream(
            sourceFile = encArtifact.file,
            passphrase = "SuitePass1337!".toCharArray(),
            tempDir = workDir
        ).use { handle ->
            val list = mutableListOf<SmsMessageRecord>()
            SyncTechXmlStreamReader.readSmses(handle.inputStream, onSms = { list += it })
            list.single().body
        }
        assertEquals("Secret OTP 482910", encReadBody)
    }

    @Test
    fun `mms media extraction restores parent timestamp and exporters produce valid pdf html csv json`() = runBlocking {
        val workDir = tempFolder.newFolder("extract_export")
        val xmlFile = File(workDir, "sms-20250102000000.xml")
        val expectedTs = 1_700_000_000_000L
        val payload = "FAKE_IMAGE_BYTES_12345".toByteArray(StandardCharsets.UTF_8)
        FileOutputStream(xmlFile).use { fos ->
            SyncTechXmlStreamWriter.writeSmses(
                output = fos,
                count = 1,
                mmsSequence = sequenceOf(
                    MmsMessageRecord(
                        dateMs = expectedTs,
                        msgBox = 1,
                        address = "+15550177",
                        contactName = "Kestrel",
                        parts = listOf(
                            MmsPartRecord(seq = 0, contentType = "text/plain", text = "Photo attached \uD83D\uDE00"),
                            MmsPartRecord(seq = 1, contentType = "image/jpeg", contentLocation = "kestrel_photo.jpg", binarySource = MmsBinarySource.InlineBytes(payload))
                        )
                    )
                )
            )
        }

        val extractDir = File(workDir, "extracted")
        val summary = TelephonyMmsMediaExtractor.extractAllMedia(xmlFile, extractDir)
        assertEquals(1, summary.extractedCount)
        val extracted = summary.files.single()
        assertEquals("kestrel_photo.jpg", extracted.name)
        assertArrayEquals(payload, extracted.readBytes())
        assertEquals(expectedTs, extracted.lastModified())

        val msgs = listOf(
            TelephonyConversationMessage(false, false, "+15550177", "Kestrel", expectedTs, "Hello there! \uD83D\uDE00"),
            TelephonyConversationMessage(true, true, "+15550177", "Kestrel", expectedTs + 60_000L, "Got it!", listOf("kestrel_photo.jpg"))
        )
        val pdfBytes = ByteArrayOutputStream().also { TelephonyConversationExporter.exportMessagesToPdf(null, "Chat Export", msgs, it) }.toByteArray()
        PDDocument.load(pdfBytes).use { doc ->
            assertTrue("Generated PDF must have at least 1 page", doc.numberOfPages >= 1)
        }
        val html = ByteArrayOutputStream().also { TelephonyConversationExporter.exportMessagesToHtml("Chat Export", msgs, it) }.toString(StandardCharsets.UTF_8)
        assertTrue(html.contains("Hello there!"))
        assertTrue(html.contains("kestrel_photo.jpg"))
        val csv = ByteArrayOutputStream().also { TelephonyConversationExporter.exportMessagesToCsv(msgs, it) }.toString(StandardCharsets.UTF_8)
        assertTrue(csv.contains("direction,kind,date_ms"))
        assertTrue(csv.contains("\"Got it!\""))
        val json = ByteArrayOutputStream().also { TelephonyConversationExporter.exportMessagesToJson(msgs, it) }.toString(StandardCharsets.UTF_8)
        assertTrue(json.contains("\"count\":2"))
    }

    @Test
    fun `format conversion registry gates telephony targets and role controller toggles all 4 components`() {
        val source = com.danielsapps.suite1337.core.conversion.ConversionSourceRef(
            uriString = "file:///sms-20250101.xml",
            displayName = "sms-20250101.xml",
            mimeType = "application/xml"
        )
        val visibleIds = FormatConversionRegistry.resolveTargets(listOf(source), AppSettings(showAllFeatures = true)).map { it.id }.toSet()
        assertTrue(FormatConversionRegistry.TELEPHONY_PDF in visibleIds)
        assertTrue(FormatConversionRegistry.TELEPHONY_HTML in visibleIds)
        assertTrue(FormatConversionRegistry.TELEPHONY_CSV in visibleIds)
        assertTrue(FormatConversionRegistry.TELEPHONY_JSON in visibleIds)

        val hidden = AppSettings(showAllFeatures = false, hiddenFeatureIds = setOf(AppFeature.SMS_CALL_BACKUP.id))
        assertTrue(FormatConversionRegistry.resolveTargets(listOf(source), hidden).isEmpty())

        // Non-SyncTech XML stays generic structured data
        val genericXml = source.copy(displayName = "config.xml")
        val genericIds = FormatConversionRegistry.resolveTargets(listOf(genericXml), AppSettings(showAllFeatures = true)).map { it.id }.toSet()
        assertFalse(FormatConversionRegistry.TELEPHONY_PDF in genericIds)

        // ROLE_SMS component lifecycle
        val states = HashMap<String, Boolean>()
        val fakeGateway = object : ComponentStateGateway {
            override fun getComponentEnabledSetting(className: String): Int =
                if (states[className] == true) 1 else 2 // ENABLED=1, DISABLED=2
            override fun setComponentEnabledSetting(className: String, enabled: Boolean) {
                states[className] = enabled
            }
        }
        val controller = TemporarySmsRoleController(fakeGateway, appContext = null, isRoleHeldProbe = { false })
        controller.enableComponentsAndPrepareRoleRequest(SmsRolePurpose.RESTORE_MESSAGES)
        assertEquals(4, states.count { it.value })
        assertTrue(controller.areAnyComponentsEnabled())
        assertTrue(controller.releaseAndDisableComponents(forceDisable = false))
        assertEquals(0, states.count { it.value })
        assertFalse(controller.areAnyComponentsEnabled())
    }

    @Test
    fun `incremental coordinator advances cursors, exports only newer rows, rewrites proto tr_id and skips cross-prefix duplicates`() = runBlocking {
        val backupDir = tempFolder.newFolder("coord_inc_backup")
        val stageDir = tempFolder.newFolder("coord_inc_stage")
        val cfgFile = File(tempFolder.newFolder("coord_cfg"), "telephony_backup_config.json")
        val localFs = com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem("local_primary", "Local", backupDir)
        val mountReg = com.danielsapps.suite1337.core.explorer.fs.MountRegistry.forTesting(
            listOf(
                com.danielsapps.suite1337.core.explorer.fs.ExplorerMount(
                    "local_primary", "Local", "", com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType.LOCAL_DIRECT, localFs.rootPath
                ) to localFs
            )
        )
        val configRepo = TelephonyBackupConfigRepository(context = null, secretVault = null, explicitConfigFile = cfgFile)

        val srcSms = mutableListOf(
            SmsMessageRecord(address = "+15550101", dateMs = 1_000L, body = "Msg 1"),
            SmsMessageRecord(address = "+15550101", dateMs = 2_000L, body = "Msg 2")
        )
        val srcMms = mutableListOf(
            MmsMessageRecord(dateMs = 2_500L, trId = "proto:inc_1", address = "+15550101")
        )
        val srcCalls = mutableListOf(
            CallLogRecord(number = "+15550101", durationSec = 42L, dateMs = 3_000L, type = 1)
        )

        class FakeGateway(
            val sms: MutableList<SmsMessageRecord> = mutableListOf(),
            val mms: MutableList<MmsMessageRecord> = mutableListOf(),
            val calls: MutableList<CallLogRecord> = mutableListOf()
        ) : TelephonyStoreGateway {
            override fun countSms(filter: TelephonyBackupFilter, minDateExclusiveMs: Long) =
                sms.count { filter.matchesDate(it.dateMs, minDateExclusiveMs.takeIf { d -> d > 0L }) }
            override fun streamSms(filter: TelephonyBackupFilter, minDateExclusiveMs: Long, onItem: (SmsMessageRecord) -> Unit) {
                sms.filter { filter.matchesDate(it.dateMs, minDateExclusiveMs.takeIf { d -> d > 0L }) }.forEach(onItem)
            }
            override fun countMms(filter: TelephonyBackupFilter, minDateExclusiveMs: Long) =
                mms.count { filter.matchesDate(it.dateMs, minDateExclusiveMs.takeIf { d -> d > 0L }) }
            override fun streamMms(filter: TelephonyBackupFilter, minDateExclusiveMs: Long, includeMedia: Boolean, onItem: (MmsMessageRecord) -> Unit) {
                mms.filter { filter.matchesDate(it.dateMs, minDateExclusiveMs.takeIf { d -> d > 0L }) }.forEach(onItem)
            }
            override fun countCalls(filter: TelephonyBackupFilter, minDateExclusiveMs: Long) =
                calls.count { filter.matchesDate(it.dateMs, minDateExclusiveMs.takeIf { d -> d > 0L }) }
            override fun streamCalls(filter: TelephonyBackupFilter, minDateExclusiveMs: Long, onItem: (CallLogRecord) -> Unit) {
                calls.filter { filter.matchesDate(it.dateMs, minDateExclusiveMs.takeIf { d -> d > 0L }) }.forEach(onItem)
            }
            override fun buildExistingDedupIndex(includeMessages: Boolean, includeCalls: Boolean) = TelephonyDedupIndex().apply {
                if (includeMessages) { sms.forEach(::addSms); mms.forEach(::addMms) }
                if (includeCalls) calls.forEach(::addCall)
            }
            override fun restoreSmsBatch(records: List<SmsMessageRecord>, dedupIndex: TelephonyDedupIndex): Pair<Int, Int> {
                var ins = 0; var sk = 0
                records.forEach { if (dedupIndex.containsSms(it)) sk++ else { sms += it; dedupIndex.addSms(it); ins++ } }
                return ins to sk
            }
            override fun restoreMmsRecord(record: MmsMessageRecord, dedupIndex: TelephonyDedupIndex): Boolean {
                if (dedupIndex.containsMms(record)) return false
                val rewritten = record.copy(trId = TelephonyBackupRules.rewriteProtoTrIdForRestore(record.trId))
                mms += rewritten
                dedupIndex.addMms(rewritten)
                return true
            }
            override fun restoreCallBatch(records: List<CallLogRecord>, dedupIndex: TelephonyDedupIndex): Pair<Int, Int> {
                var ins = 0; var sk = 0
                records.forEach { if (dedupIndex.containsCall(it)) sk++ else { calls += it; dedupIndex.addCall(it); ins++ } }
                return ins to sk
            }
            override fun deleteSmsAndMmsOlderThan(cutoffEpochMs: Long) = 0 to 0
            override fun deleteCallsOlderThan(cutoffEpochMs: Long) = 0
        }

        val srcGateway = FakeGateway(srcSms, srcMms, srcCalls)
        val target = TelephonyBackupTargetRef("local_primary", backupDir.absolutePath, "Local", "Local")
        var clock = 1_735_100_000_000L
        val coordinator = TelephonyBackupCoordinator(
            context = null,
            storeGateway = srcGateway,
            configRepository = configRepo,
            mountRegistry = mountReg,
            stagingRootDir = stageDir,
            clockMs = { clock }
        )

        val run1Cfg = TelephonyBackupConfig(
            backupType = TelephonyBackupType.INCREMENTAL,
            packageFormat = TelephonyBackupPackageFormat.PLAIN_XML,
            targets = listOf(target)
        )
        val run1 = coordinator.runBackup(run1Cfg)
        assertEquals(2, run1.smsBackedUp)
        assertEquals(1, run1.mmsBackedUp)
        assertEquals(1, run1.callsBackedUp)
        assertEquals(64, run1.smsSha256.length)
        val afterRun1 = configRepo.awaitLoadedConfig()
        assertEquals(2_000L, afterRun1.lastSmsMaxDateMs)
        assertEquals(2_500L, afterRun1.lastMmsMaxDateMs)
        assertEquals(3_000L, afterRun1.lastCallMaxDateMs)

        // Add newer rows and run INCREMENTAL again
        srcSms += SmsMessageRecord(address = "+15550101", dateMs = 4_000L, body = "Msg 3")
        srcCalls += CallLogRecord(number = "+15550101", durationSec = 99L, dateMs = 5_000L, type = 2)
        clock += 10_000L
        val run2 = coordinator.runBackup(
            afterRun1.copy(
                backupType = TelephonyBackupType.INCREMENTAL,
                packageFormat = TelephonyBackupPackageFormat.PLAIN_XML,
                targets = listOf(target)
            )
        )
        assertEquals(1, run2.smsBackedUp)
        assertEquals(0, run2.mmsBackedUp)
        assertEquals(1, run2.callsBackedUp)
        val afterRun2 = configRepo.awaitLoadedConfig()
        assertEquals(4_000L, afterRun2.lastSmsMaxDateMs)
        assertEquals(2_500L, afterRun2.lastMmsMaxDateMs)
        assertEquals(5_000L, afterRun2.lastCallMaxDateMs)

        // Restore run1 SMS XML into fresh gateway -> verify proto:inc_1 rewritten to smsbr-inc_1
        val dstGateway = FakeGateway()
        val restoreCoord = TelephonyBackupCoordinator(
            context = null,
            storeGateway = dstGateway,
            configRepository = configRepo,
            mountRegistry = mountReg,
            stagingRootDir = stageDir
        )
        val firstRestore = restoreCoord.restoreFromBackupFile(run1.localSmsFile!!)
        assertEquals(2, firstRestore.smsRestored)
        assertEquals(1, firstRestore.mmsRestored)
        assertEquals("smsbr-inc_1", dstGateway.mms.single().trId)

        // Repeat restore -> all items skipped as duplicates (including cross-prefix proto: vs smsbr-)
        val secondRestore = restoreCoord.restoreFromBackupFile(run1.localSmsFile!!)
        assertEquals(0, secondRestore.smsRestored)
        assertEquals(2, secondRestore.smsSkippedDuplicates)
        assertEquals(0, secondRestore.mmsRestored)
        assertEquals(1, secondRestore.mmsSkippedDuplicates)
    }
}
