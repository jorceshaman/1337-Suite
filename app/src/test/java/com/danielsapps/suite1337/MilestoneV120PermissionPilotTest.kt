package com.danielsapps.suite1337

import com.danielsapps.suite1337.core.backup.SuiteBackupSettingsCodec
import com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.system.permissions.ApkBinaryManifestDecoder
import com.danielsapps.suite1337.core.system.permissions.AppPermissionRecord
import com.danielsapps.suite1337.core.system.permissions.AppProfileKind
import com.danielsapps.suite1337.core.system.permissions.AppRequestedPermission
import com.danielsapps.suite1337.core.system.permissions.AppSpecialAccessEntry
import com.danielsapps.suite1337.core.system.permissions.OverviewCardKind
import com.danielsapps.suite1337.core.system.permissions.PermissionAuditFormat
import com.danielsapps.suite1337.core.system.permissions.PermissionAuditFormatter
import com.danielsapps.suite1337.core.system.permissions.PermissionCatalogBuilder
import com.danielsapps.suite1337.core.system.permissions.PermissionClassifier
import com.danielsapps.suite1337.core.system.permissions.PermissionInstallSource
import com.danielsapps.suite1337.core.system.permissions.PermissionOverviewAggregator
import com.danielsapps.suite1337.core.system.permissions.PermissionPrivilegedController
import com.danielsapps.suite1337.core.system.permissions.PermissionSnapshotDiffEngine
import com.danielsapps.suite1337.core.system.permissions.PermissionWatcherEventType
import com.danielsapps.suite1337.core.system.permissions.PermissionWatcherRepository
import com.danielsapps.suite1337.core.system.permissions.PermissionWatcherStore
import com.danielsapps.suite1337.core.system.permissions.SpecialAccessGrantState
import com.danielsapps.suite1337.core.system.permissions.SpecialAccessKind
import com.danielsapps.suite1337.core.system.permissions.AppOpsModeChoice
import com.danielsapps.suite1337.data.local.PackagePermissionSnapshotEntity
import com.danielsapps.suite1337.data.local.PermissionWatcherEventEntity
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MilestoneV120PermissionPilotTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // --- (a) Watcher Snapshot Diffing ---

    @Test
    fun watcherDiffsInstalledUpdatedPermissionChangedAndRemoved() = runBlocking {
        val store = InMemoryWatcherStore()
        val repo = PermissionWatcherRepository(store, clockMs = { 1_700_000_000_000L })

        val baseApp = sampleApp(
            packageName = "org.example.alpha",
            label = "Alpha",
            versionName = "1.0",
            versionCode = 1L,
            perms = listOf(
                perm("android.permission.CAMERA", granted = true),
                perm("android.permission.READ_CONTACTS", granted = false),
                perm("android.permission.READ_CALENDAR", granted = true)
            )
        )

        // First scan seeds baseline with zero events.
        val baselineEvents = repo.syncFullScan(listOf(baseApp), nowMs = 1_000L)
        assertTrue(baselineEvents.isEmpty())
        assertEquals(1, store.snapshots.size)

        // INSTALLED: add beta app
        val betaApp = sampleApp(
            packageName = "org.example.beta",
            label = "Beta",
            versionName = "2.0",
            versionCode = 2L,
            perms = listOf(perm("android.permission.RECORD_AUDIO", granted = true))
        )
        val installedEvents = repo.syncFullScan(listOf(baseApp, betaApp), nowMs = 2_000L)
        assertEquals(1, installedEvents.size)
        assertEquals(PermissionWatcherEventType.INSTALLED.name, installedEvents[0].eventType)
        assertEquals("org.example.beta", installedEvents[0].packageName)

        // UPDATED (+2 added, -1 removed)
        val alphaUpdated = baseApp.copy(
            versionName = "1.1",
            versionCode = 2L,
            requestedPermissions = listOf(
                perm("android.permission.CAMERA", granted = true),
                perm("android.permission.READ_CONTACTS", granted = false),
                perm("android.permission.RECORD_AUDIO", granted = false),
                perm("android.permission.ACCESS_FINE_LOCATION", granted = false)
            )
        )
        val updatedEvents = repo.syncFullScan(listOf(alphaUpdated, betaApp), nowMs = 3_000L)
        assertEquals(1, updatedEvents.size)
        val upd = updatedEvents[0]
        assertEquals(PermissionWatcherEventType.UPDATED.name, upd.eventType)
        assertEquals("1.0", upd.oldVersionName)
        assertEquals("1.1", upd.newVersionName)
        assertEquals(
            setOf("android.permission.RECORD_AUDIO", "android.permission.ACCESS_FINE_LOCATION"),
            PermissionSnapshotDiffEngine.decodeSet(upd.addedPermsCsv)
        )
        assertEquals(setOf("android.permission.READ_CALENDAR"), PermissionSnapshotDiffEngine.decodeSet(upd.removedPermsCsv))
        assertEquals(2, upd.addedDangerousCount)

        // PERMISSION_CHANGED (+1 granted, -1 revoked) with same version
        val alphaToggled = alphaUpdated.copy(
            requestedPermissions = listOf(
                perm("android.permission.CAMERA", granted = false),
                perm("android.permission.READ_CONTACTS", granted = true),
                perm("android.permission.RECORD_AUDIO", granted = false),
                perm("android.permission.ACCESS_FINE_LOCATION", granted = false)
            )
        )
        val toggleEvents = repo.syncFullScan(listOf(alphaToggled, betaApp), nowMs = 4_000L)
        assertEquals(1, toggleEvents.size)
        val chg = toggleEvents[0]
        assertEquals(PermissionWatcherEventType.PERMISSION_CHANGED.name, chg.eventType)
        assertEquals(setOf("android.permission.READ_CONTACTS"), PermissionSnapshotDiffEngine.decodeSet(chg.grantedPermsCsv))
        assertEquals(setOf("android.permission.CAMERA"), PermissionSnapshotDiffEngine.decodeSet(chg.revokedPermsCsv))

        // Replacing broadcast must NOT emit REMOVED
        val ignoredReplace = repo.recordBroadcastChange(
            action = PermissionWatcherRepository.ACTION_PACKAGE_REMOVED,
            packageName = "org.example.beta",
            isReplacing = true,
            currentRecord = null,
            nowMs = 4_500L
        )
        assertNull(ignoredReplace)

        // REMOVED: beta disappears
        val removedEvents = repo.syncFullScan(listOf(alphaToggled), nowMs = 5_000L)
        assertEquals(1, removedEvents.size)
        assertEquals(PermissionWatcherEventType.REMOVED.name, removedEvents[0].eventType)
        assertEquals("org.example.beta", removedEvents[0].packageName)
        assertEquals(1, store.snapshots.size)
    }

    // --- (b) Binary AXML Manifest Decoder ---

    @Test
    fun binaryManifestDecoderHandlesUtf8AndUtf16AndProducesValidXml() {
        val utf8Bytes = buildSyntheticAxml(utf8 = true)
        val utf8Xml = ApkBinaryManifestDecoder.decode(utf8Bytes)
        val utf8Doc = parseXml(utf8Xml)
        assertEquals("manifest", utf8Doc.documentElement.tagName)
        assertEquals("org.example.audit", utf8Doc.documentElement.getAttribute("package"))
        assertEquals("42", utf8Doc.documentElement.getAttribute("android:versionCode"))
        assertEquals("1.2 & \"beta\"", utf8Doc.documentElement.getAttribute("android:versionName"))
        val appNode = utf8Doc.getElementsByTagName("application").item(0)
        assertNotNull(appNode)
        assertEquals("true", appNode.attributes.getNamedItem("android:usesCleartextTraffic").nodeValue)
        assertEquals("@0x7f0e0001", appNode.attributes.getNamedItem("android:icon").nodeValue)

        val utf16Bytes = buildSyntheticAxml(utf8 = false)
        val utf16Xml = ApkBinaryManifestDecoder.decode(utf16Bytes)
        val utf16Doc = parseXml(utf16Xml)
        assertEquals("org.example.audit", utf16Doc.documentElement.getAttribute("package"))
        assertEquals("android.permission.CAMERA", utf16Doc.getElementsByTagName("uses-permission").item(0).attributes.getNamedItem("android:name").nodeValue)

        // Round-trip through APK ZipFile entry
        val apkFile = File(tempFolder.root, "sample.apk")
        ZipOutputStream(apkFile.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write(utf8Bytes)
            zos.closeEntry()
        }
        val fromApk = ApkBinaryManifestDecoder.decodeFromApk(apkFile).getOrThrow()
        assertEquals("manifest", parseXml(fromApk).documentElement.tagName)

        // Truncated/invalid magic fails gracefully
        assertTrue(ApkBinaryManifestDecoder.decodeFromApk(File(tempFolder.root, "missing.apk")).isFailure)
        val corrupt = runCatching { ApkBinaryManifestDecoder.decode(byteArrayOf(0x01, 0x02, 0x03, 0x04, 0, 0, 0, 0)) }
        assertTrue(corrupt.isFailure)
    }

    // --- (c) Overview Aggregation & Catalog ---

    @Test
    fun overviewAggregatorAndCatalogCountProfilesSourcesAndSensitiveCards() {
        val apps = listOf(
            sampleApp(
                packageName = "org.example.play",
                label = "Play User",
                isSystem = false,
                profile = AppProfileKind.ACTIVE_PERSONAL,
                source = PermissionInstallSource.GOOGLE_PLAY,
                perms = listOf(perm("android.permission.CAMERA", true), perm("org.example.CUSTOM_SYNC", true)),
                internet = true,
                batteryUnrestricted = true,
                special = setOf(SpecialAccessKind.MANAGE_EXTERNAL_STORAGE, SpecialAccessKind.BATTERY_UNRESTRICTED)
            ),
            sampleApp(
                packageName = "org.example.foss",
                label = "Foss User",
                isSystem = false,
                profile = AppProfileKind.ACTIVE_PERSONAL,
                source = PermissionInstallSource.FOSS_STORE,
                perms = listOf(perm("android.permission.ACCESS_FINE_LOCATION", true), perm("android.permission.RECORD_AUDIO", true)),
                internet = false
            ),
            sampleApp(
                packageName = "org.example.oem",
                label = "OEM User",
                isSystem = false,
                profile = AppProfileKind.ACTIVE_PERSONAL,
                source = PermissionInstallSource.OEM_STORE,
                perms = listOf(perm("android.permission.READ_CONTACTS", true))
            ),
            sampleApp(
                packageName = "org.example.side",
                label = "Side User",
                isSystem = false,
                profile = AppProfileKind.ACTIVE_PERSONAL,
                source = PermissionInstallSource.SIDELOADED,
                perms = listOf(perm("android.permission.CAMERA", false)),
                special = setOf(SpecialAccessKind.SYSTEM_ALERT_WINDOW)
            ),
            sampleApp(
                packageName = "com.android.sys",
                label = "Sys App",
                isSystem = true,
                profile = AppProfileKind.ACTIVE_PERSONAL,
                source = PermissionInstallSource.SYSTEM_PREINSTALLED,
                perms = listOf(perm("android.permission.CAMERA", true), perm("android.permission.READ_CONTACTS", true)),
                sharedUid = "android.uid.system",
                batteryUnrestricted = true,
                special = setOf(SpecialAccessKind.BATTERY_UNRESTRICTED)
            ),
            sampleApp(
                packageName = "org.example.work",
                label = "Work App",
                isSystem = false,
                profile = AppProfileKind.MANAGED_WORK,
                profileUserId = 10,
                source = PermissionInstallSource.GOOGLE_PLAY,
                perms = listOf(perm("android.permission.CAMERA", true))
            ),
            sampleApp(
                packageName = "org.example.clone",
                label = "Clone App",
                isSystem = false,
                profile = AppProfileKind.CLONED_OR_PRIVATE,
                profileUserId = 11,
                source = PermissionInstallSource.SIDELOADED
            )
        )

        val stats = PermissionOverviewAggregator.aggregate(apps, "Pixel Test", "17", 37)
        assertEquals(4, stats.activeProfileCounts.userCount)
        assertEquals(1, stats.activeProfileCounts.systemCount)
        assertEquals(5, stats.profileCounts[AppProfileKind.ACTIVE_PERSONAL])
        assertEquals(1, stats.profileCounts[AppProfileKind.MANAGED_WORK])
        assertEquals(1, stats.profileCounts[AppProfileKind.CLONED_OR_PRIVATE])

        assertEquals(1, stats.installSourceCounts[PermissionInstallSource.GOOGLE_PLAY])
        assertEquals(1, stats.installSourceCounts[PermissionInstallSource.FOSS_STORE])
        assertEquals(1, stats.installSourceCounts[PermissionInstallSource.OEM_STORE])
        assertEquals(1, stats.installSourceCounts[PermissionInstallSource.SIDELOADED])
        assertEquals(1, stats.installSourceCounts[PermissionInstallSource.SYSTEM_PREINSTALLED])

        assertEquals(1, stats.cardCounts[OverviewCardKind.CAMERA]?.userCount)
        assertEquals(1, stats.cardCounts[OverviewCardKind.CAMERA]?.systemCount)
        assertEquals(1, stats.cardCounts[OverviewCardKind.LOCATION]?.userCount)
        assertEquals(1, stats.cardCounts[OverviewCardKind.MICROPHONE]?.userCount)
        assertEquals(1, stats.cardCounts[OverviewCardKind.CONTACTS]?.userCount)
        assertEquals(1, stats.cardCounts[OverviewCardKind.CONTACTS]?.systemCount)
        assertEquals(1, stats.cardCounts[OverviewCardKind.ALL_FILES_ACCESS]?.userCount)
        assertEquals(2, stats.cardCounts[OverviewCardKind.SPECIAL_ACCESS]?.userCount)
        assertEquals(1, stats.cardCounts[OverviewCardKind.SHARED_UID_OR_INTERNET]?.userCount)
        assertEquals(1, stats.cardCounts[OverviewCardKind.SHARED_UID_OR_INTERNET]?.systemCount)
        assertEquals(1, stats.cardCounts[OverviewCardKind.BATTERY_UNRESTRICTED]?.userCount)
        assertEquals(1, stats.cardCounts[OverviewCardKind.BATTERY_UNRESTRICTED]?.systemCount)

        // Catalog splits custom and standard permissions cleanly
        val customGroups = PermissionCatalogBuilder.buildCatalog(apps, onlyCustom = true)
        assertEquals(1, customGroups.size)
        assertEquals("org.example.CUSTOM_SYNC", customGroups[0].entries[0].permissionName)
        assertEquals(1, customGroups[0].entries[0].grantedUserCount)

        val camGroups = PermissionCatalogBuilder.buildCatalog(apps, query = "CAMERA")
        val camEntry = camGroups.single().entries.single()
        assertEquals(2, camEntry.grantedUserCount) // Play User + Work App
        assertEquals(1, camEntry.grantedSystemCount) // Sys App
        assertEquals(1, camEntry.deniedUserCount) // Side User
    }

    // --- (d) Audit Export Formatting (.md, RFC 4180 .csv, .json) ---

    @Test
    fun auditExporterFormatsMarkdownRfc4180CsvAndJson() {
        val trickyApp = sampleApp(
            packageName = "org.example.quote",
            label = "Notes, \"Pro\"\nTool",
            isSystem = false,
            perms = listOf(perm("android.permission.CAMERA", true)),
            internet = true,
            localNet = true,
            sharedUid = "org.shared"
        )
        val appsMd = PermissionAuditFormatter.formatApps(listOf(trickyApp), PermissionAuditFormat.MARKDOWN, 0L)
        assertTrue(appsMd.contains("# Permission Pilot — Apps Audit"))
        assertTrue(appsMd.contains("`org.example.quote`"))

        val appsCsv = PermissionAuditFormatter.formatApps(listOf(trickyApp), PermissionAuditFormat.CSV, 0L)
        assertTrue(appsCsv.contains("\r\n"))
        assertTrue(appsCsv.contains("\"Notes, \"\"Pro\"\"\nTool\""))

        val appsJson = PermissionAuditFormatter.formatApps(listOf(trickyApp), PermissionAuditFormat.JSON, 0L)
        assertTrue(appsJson.contains("\"appLabel\": \"Notes, \\\"Pro\\\"\\nTool\""))
        assertTrue(appsJson.contains("\"hasLocalNetwork\": true"))

        val catalog = PermissionCatalogBuilder.buildCatalog(listOf(trickyApp))
        assertTrue(PermissionAuditFormatter.formatPermissions(catalog, PermissionAuditFormat.MARKDOWN, 0L).contains("## CAMERA"))
        assertTrue(PermissionAuditFormatter.formatPermissions(catalog, PermissionAuditFormat.CSV, 0L).contains("android.permission.CAMERA"))
        assertTrue(PermissionAuditFormatter.formatPermissions(catalog, PermissionAuditFormat.JSON, 0L).contains("\"scope\": \"permissions\""))

        val events = listOf(
            PermissionWatcherEventEntity(
                id = 1L,
                profileKey = "0:org.example.quote",
                packageName = "org.example.quote",
                appLabel = "Notes, \"Pro\"",
                eventType = PermissionWatcherEventType.UPDATED.name,
                oldVersionName = "1.0",
                newVersionName = "2.0",
                oldVersionCode = 1L,
                newVersionCode = 2L,
                addedPermsCsv = "android.permission.RECORD_AUDIO",
                removedPermsCsv = "",
                grantedPermsCsv = "",
                revokedPermsCsv = "",
                addedDangerousCount = 1,
                occurredAtMs = 0L
            )
        )
        assertTrue(PermissionAuditFormatter.formatWatcher(events, PermissionAuditFormat.MARKDOWN, 0L).contains("+1 | -0"))
        assertTrue(PermissionAuditFormatter.formatWatcher(events, PermissionAuditFormat.CSV, 0L).contains("\"Notes, \"\"Pro\"\"\""))
        assertTrue(PermissionAuditFormatter.formatWatcher(events, PermissionAuditFormat.JSON, 0L).contains("\"addedDangerousCount\": 1"))
    }

    // --- (e) Settings Backup, Feature Visibility & AppOps Parser ---

    @Test
    fun backupCodecFeatureVisibilityAndAppOpsParserWork() {
        val original = AppSettings(
            showAllFeatures = false,
            hiddenFeatureIds = setOf(AppFeature.PERMISSION_PILOT.id),
            permissionWatcherSilentAlertsEnabled = true
        )
        val decoded = SuiteBackupSettingsCodec.decodeAppSettings(SuiteBackupSettingsCodec.encodeAppSettings(original))
        assertTrue(decoded.permissionWatcherSilentAlertsEnabled)
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("permission_pilot?tab=overview&pkg=", decoded))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("permission_pilot?tab=overview&pkg=", AppSettings()))

        val parsed = PermissionPrivilegedController.parseAppOpsGetOutput(
            """
            Uid mode: COARSE_LOCATION: foreground
            MANAGE_EXTERNAL_STORAGE: allow; time=+2m1s ago
            SYSTEM_ALERT_WINDOW: ignore
            PICTURE_IN_PICTURE: default
            """.trimIndent()
        )
        assertEquals(AppOpsModeChoice.ALLOW, parsed[SpecialAccessKind.MANAGE_EXTERNAL_STORAGE])
        assertEquals(AppOpsModeChoice.IGNORE, parsed[SpecialAccessKind.SYSTEM_ALERT_WINDOW])
        assertEquals(AppOpsModeChoice.DEFAULT, parsed[SpecialAccessKind.PICTURE_IN_PICTURE])
        assertEquals(PermissionInstallSource.FOSS_STORE, PermissionClassifier.classifyInstallSource("app.accrescent.client", false))
    }

    private fun perm(name: String, granted: Boolean) = AppRequestedPermission(
        name = name,
        category = PermissionClassifier.classifyCategory(name),
        isGranted = granted,
        isDangerous = PermissionClassifier.isDangerousRuntimePermission(name),
        isCustom = PermissionClassifier.isCustomPermission(name)
    )

    private fun sampleApp(
        packageName: String,
        label: String,
        versionName: String = "1.0",
        versionCode: Long = 1L,
        isSystem: Boolean = false,
        profile: AppProfileKind = AppProfileKind.ACTIVE_PERSONAL,
        profileUserId: Int = 0,
        source: PermissionInstallSource = PermissionInstallSource.GOOGLE_PLAY,
        perms: List<AppRequestedPermission> = emptyList(),
        internet: Boolean = false,
        localNet: Boolean = false,
        sharedUid: String? = null,
        batteryUnrestricted: Boolean = false,
        special: Set<SpecialAccessKind> = emptySet()
    ) = AppPermissionRecord(
        packageName = packageName,
        appLabel = label,
        versionName = versionName,
        versionCode = versionCode,
        minSdkVersion = 31,
        targetSdkVersion = 37,
        isSystemApp = isSystem,
        profileKind = profile,
        profileUserId = profileUserId,
        installerPackageName = null,
        installSource = source,
        baseApkPath = "",
        firstInstallTimeMs = 100L,
        lastUpdateTimeMs = 200L,
        uid = 10123,
        sharedUserId = sharedUid,
        hasInternetPermission = internet,
        hasLocalNetworkPermission = localNet,
        usesCleartextTraffic = false,
        isBatteryUnrestricted = batteryUnrestricted,
        primaryCertSha256 = "AA:BB",
        requestedPermissions = perms,
        specialAccesses = SpecialAccessKind.entries.map { kind ->
            AppSpecialAccessEntry(
                kind = kind,
                state = if (kind in special) SpecialAccessGrantState.GRANTED else SpecialAccessGrantState.DENIED,
                isRequestedOrBound = kind in special
            )
        }
    )

    private fun parseXml(xml: String) =
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = false }
            .newDocumentBuilder()
            .parse(ByteArrayInputStream(xml.toByteArray(StandardCharsets.UTF_8)))

    private fun buildSyntheticAxml(utf8: Boolean): ByteArray {
        val strings = listOf(
            "versionCode",             // 0 -> resId 0x0101021b
            "versionName",             // 1 -> resId 0x0101021c
            "name",                    // 2 -> resId 0x01010003
            "icon",                    // 3 -> resId 0x01010002
            "usesCleartextTraffic",    // 4 -> resId 0x010104ec
            "android",                 // 5
            "http://schemas.android.com/apk/res/android", // 6
            "manifest",                // 7
            "package",                 // 8
            "org.example.audit",       // 9
            "1.2 & \"beta\"",          // 10
            "uses-permission",         // 11
            "android.permission.CAMERA", // 12
            "application"              // 13
        )
        val body = ByteArrayOutputStream()
        body.write(encodeStringPool(strings, utf8))
        body.write(encodeResourceMap(intArrayOf(0x0101021b, 0x0101021c, 0x01010003, 0x01010002, 0x010104ec)))
        body.write(encodeNamespace(0x0100, prefixIdx = 5, uriIdx = 6))
        body.write(
            encodeStartElement(
                nsIdx = -1,
                nameIdx = 7,
                attrs = listOf(
                    AxmlAttr(-1, 8, 9, 0x03, 9),
                    AxmlAttr(6, 0, -1, 0x10, 42),
                    AxmlAttr(6, 1, 10, 0x03, 10)
                )
            )
        )
        body.write(
            encodeStartElement(
                nsIdx = -1,
                nameIdx = 11,
                attrs = listOf(AxmlAttr(6, 2, 12, 0x03, 12))
            )
        )
        body.write(encodeEndElement(-1, 11))
        body.write(
            encodeStartElement(
                nsIdx = -1,
                nameIdx = 13,
                attrs = listOf(
                    AxmlAttr(6, 3, -1, 0x01, 0x7f0e0001),
                    AxmlAttr(6, 4, -1, 0x12, -1)
                )
            )
        )
        body.write(encodeEndElement(-1, 13))
        body.write(encodeEndElement(-1, 7))
        body.write(encodeNamespace(0x0101, prefixIdx = 5, uriIdx = 6))

        val bodyBytes = body.toByteArray()
        val bb = ByteBuffer.allocate(8 + bodyBytes.size).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(0x0003)
        bb.putShort(8)
        bb.putInt(8 + bodyBytes.size)
        bb.put(bodyBytes)
        return bb.array()
    }

    private data class AxmlAttr(val nsIdx: Int, val nameIdx: Int, val rawValIdx: Int, val dataType: Int, val data: Int)

    private fun encodeStringPool(strings: List<String>, utf8: Boolean): ByteArray {
        val data = ByteArrayOutputStream()
        val offsets = IntArray(strings.size)
        strings.forEachIndexed { idx, s ->
            offsets[idx] = data.size()
            if (utf8) {
                val enc = s.toByteArray(StandardCharsets.UTF_8)
                data.write(s.length)
                data.write(enc.size)
                data.write(enc)
                data.write(0)
            } else {
                val enc = s.toByteArray(StandardCharsets.UTF_16LE)
                data.write(s.length and 0xFF)
                data.write((s.length shr 8) and 0xFF)
                data.write(enc)
                data.write(0)
                data.write(0)
            }
        }
        while (data.size() % 4 != 0) data.write(0)
        val stringsStart = 28 + strings.size * 4
        val chunkSize = stringsStart + data.size()
        val bb = ByteBuffer.allocate(chunkSize).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(0x0001)
        bb.putShort(28)
        bb.putInt(chunkSize)
        bb.putInt(strings.size)
        bb.putInt(0)
        bb.putInt(if (utf8) 0x0100 else 0)
        bb.putInt(stringsStart)
        bb.putInt(0)
        offsets.forEach { bb.putInt(it) }
        bb.put(data.toByteArray())
        return bb.array()
    }

    private fun encodeResourceMap(resIds: IntArray): ByteArray {
        val size = 8 + resIds.size * 4
        val bb = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(0x0180.toShort())
        bb.putShort(8)
        bb.putInt(size)
        resIds.forEach { bb.putInt(it) }
        return bb.array()
    }

    private fun encodeNamespace(type: Int, prefixIdx: Int, uriIdx: Int): ByteArray {
        val bb = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(type.toShort())
        bb.putShort(16)
        bb.putInt(24)
        bb.putInt(1)
        bb.putInt(-1)
        bb.putInt(prefixIdx)
        bb.putInt(uriIdx)
        return bb.array()
    }

    private fun encodeStartElement(nsIdx: Int, nameIdx: Int, attrs: List<AxmlAttr>): ByteArray {
        val size = 36 + attrs.size * 20
        val bb = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(0x0102)
        bb.putShort(16)
        bb.putInt(size)
        bb.putInt(1)
        bb.putInt(-1)
        bb.putInt(nsIdx)
        bb.putInt(nameIdx)
        bb.putShort(20)
        bb.putShort(20)
        bb.putShort(attrs.size.toShort())
        bb.putShort(0)
        bb.putShort(0)
        bb.putShort(0)
        attrs.forEach { a ->
            bb.putInt(a.nsIdx)
            bb.putInt(a.nameIdx)
            bb.putInt(a.rawValIdx)
            bb.putShort(8)
            bb.put(0)
            bb.put(a.dataType.toByte())
            bb.putInt(a.data)
        }
        return bb.array()
    }

    private fun encodeEndElement(nsIdx: Int, nameIdx: Int): ByteArray {
        val bb = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(0x0103)
        bb.putShort(16)
        bb.putInt(24)
        bb.putInt(1)
        bb.putInt(-1)
        bb.putInt(nsIdx)
        bb.putInt(nameIdx)
        return bb.array()
    }

    private class InMemoryWatcherStore : PermissionWatcherStore {
        val snapshots = LinkedHashMap<String, PackagePermissionSnapshotEntity>()
        private val eventsFlow = MutableStateFlow<List<PermissionWatcherEventEntity>>(emptyList())
        private var nextId = 1L

        override suspend fun getAllSnapshots(): List<PackagePermissionSnapshotEntity> = snapshots.values.toList()
        override suspend fun getSnapshot(profileKey: String): PackagePermissionSnapshotEntity? = snapshots[profileKey]
        override suspend fun upsertSnapshot(snapshot: PackagePermissionSnapshotEntity) { snapshots[snapshot.profileKey] = snapshot }
        override suspend fun upsertSnapshots(snapshots: List<PackagePermissionSnapshotEntity>) { snapshots.forEach { this.snapshots[it.profileKey] = it } }
        override suspend fun deleteSnapshot(profileKey: String) { snapshots.remove(profileKey) }
        override suspend fun deleteSnapshotsChunked(profileKeys: List<String>) { profileKeys.forEach { snapshots.remove(it) } }
        override fun observeEvents(limit: Int): Flow<List<PermissionWatcherEventEntity>> = eventsFlow.map { it.take(limit) }
        override suspend fun getRecentEvents(limit: Int): List<PermissionWatcherEventEntity> = eventsFlow.value.take(limit)
        override suspend fun insertEvent(event: PermissionWatcherEventEntity) {
            eventsFlow.value = listOf(event.copy(id = nextId++)) + eventsFlow.value
        }
        override suspend fun insertEvents(events: List<PermissionWatcherEventEntity>) {
            val stamped = events.map { it.copy(id = nextId++) }.reversed()
            eventsFlow.value = stamped + eventsFlow.value
        }
        override suspend fun clearEvents() { eventsFlow.value = emptyList() }
        override suspend fun pruneEventsBefore(beforeMs: Long): Int {
            val before = eventsFlow.value.size
            eventsFlow.value = eventsFlow.value.filter { it.occurredAtMs >= beforeMs }
            return before - eventsFlow.value.size
        }
    }
}
