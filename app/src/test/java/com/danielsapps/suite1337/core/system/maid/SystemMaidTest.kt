package com.danielsapps.suite1337.core.system.maid

import com.danielsapps.suite1337.core.backup.SuiteBackupArchivePayload
import com.danielsapps.suite1337.core.backup.SuiteBackupJsonCodec
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.privileged.ProcMountEntry
import com.danielsapps.suite1337.core.explorer.privileged.RootShellResult
import com.danielsapps.suite1337.core.explorer.privileged.RootShellBridge
import com.danielsapps.suite1337.core.explorer.privileged.ShizukuGateway
import com.danielsapps.suite1337.core.explorer.privileged.ShizukuRemoteEntry
import com.danielsapps.suite1337.core.explorer.privileged.ShizukuRemotePosix
import com.danielsapps.suite1337.core.explorer.thumbs.HashListEntry
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec
import com.danielsapps.suite1337.core.explorer.thumbs.PackWriteItem
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbPackFormatCode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.data.local.StorageFreeSnapshotEntity
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SystemMaidTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // ---- (a) CorpseFinderScanner, Safety Guard & Mirrored Store Pruning ----

    @Test
    fun `corpse finder preserves active and work profile apps, flags remnants across tiers, and honors exclusions`() = runBlocking {
        val root = tempFolder.newFolder("shared")
        val thumbRoot = tempFolder.newFolder("thumbs")
        val apkBackupRoot = tempFolder.newFolder("apk_backups")
        val vaultDir = File(root, "MyVault").apply { mkdirs(); File(this, "vault.cryptomator").writeText("v") }
        val trashDir = File(root, ".1337trash").apply { mkdirs(); File(this, "com.old.trashed").mkdirs() }

        // Installed on primary or managed work profile -> MUST NOT be flagged
        File(root, "Android/data/com.work.installed").apply { mkdirs(); File(this, "a.bin").writeBytes(ByteArray(100)) }
        File(root, "Telegram").apply { mkdirs(); File(this, "msg.db").writeBytes(ByteArray(200)) }

        // Uninstalled remnants -> MUST be flagged
        val orphanedKnown = File(root, "WhatsApp").apply { mkdirs(); File(this, "old.bak").writeBytes(ByteArray(512)) }
        val orphanedPkg = File(root, "Android/obb/com.removed.game").apply { mkdirs(); File(this, "main.obb").writeBytes(ByteArray(1024)) }
        val excludedPkgDir = File(root, "Android/data/com.keep.excluded").apply { mkdirs(); File(this, "save.dat").writeBytes(ByteArray(64)) }

        // Unconditionally protected dirs -> MUST NOT be flagged even with package-like names
        File(thumbRoot, "com.removed.thumb").apply { mkdirs(); File(this, "x.jpg").writeBytes(ByteArray(64)) }
        File(apkBackupRoot, "com.removed.backup").apply { mkdirs(); File(this, "a.apk").writeBytes(ByteArray(64)) }
        File(vaultDir, "com.removed.in_vault").apply { mkdirs(); File(this, "c.c9r").writeBytes(ByteArray(64)) }
        assertTrue(trashDir.isDirectory)

        val pkgProvider = object : InstalledPackageProvider {
            override fun getAllInstalledPackageNames(): Set<String> = setOf(
                "com.work.installed",
                "org.telegram.messenger"
            )
        }

        val rootNorm = MaidSafetyGuard.normalize(root.absolutePath).trimEnd('/')
        val fakeShizuku = FakeShizukuGateway(
            entriesByDir = mapOf(
                "$rootNorm/Android/data" to listOf(
                    dirEntry("$rootNorm/Android/data/com.shizuku.orphan"),
                    dirEntry("$rootNorm/Android/data/com.work.installed")
                ),
                "$rootNorm/Android/data/com.shizuku.orphan" to listOf(
                    fileEntry("$rootNorm/Android/data/com.shizuku.orphan/cache.bin", 256L)
                )
            )
        )

        val fakeRoot = FakeRootShellBridge(
            responses = mapOf(
                "ls -1A -- '/data/data' 2>/dev/null" to RootShellResult(0, listOf("com.root.orphan", "com.work.installed"), ""),
                "ls -1A -- '/data/user_de/0' 2>/dev/null" to RootShellResult(0, emptyList(), ""),
                "find /data/app -maxdepth 2 -mindepth 1 -type d 2>/dev/null" to RootShellResult(0, emptyList(), ""),
                "ls -1A -- '/data/dalvik-cache/arm64' 2>/dev/null" to RootShellResult(
                    0, listOf("data@app@~~abc==@com.root.orphan-xyz==@base.apk@classes.dex"), ""
                ),
                "ls -1A -- '/data/dalvik-cache/arm' 2>/dev/null" to RootShellResult(0, emptyList(), ""),
                "ls -1A -- '/data/dalvik-cache/x86_64' 2>/dev/null" to RootShellResult(0, emptyList(), ""),
                "du -sk --" to RootShellResult(0, listOf("4\t/path"), ""),
                "find" to RootShellResult(0, listOf("2"), "")
            )
        )

        val protectedCtx = MaidProtectedContext(
            thumbnailsRootPath = thumbRoot.absolutePath,
            apkBackupFolderPath = apkBackupRoot.absolutePath,
            exclusions = listOf(
                MaidExclusionEntry(kind = MaidExclusionKind.PACKAGE_NAME, value = "com.keep.excluded")
            )
        )

        val scanner = CorpseFinderScanner(packageProvider = pkgProvider)
        val findings = scanner.scan(
            protectedContext = protectedCtx,
            storageRoots = listOf(root to false),
            includeShizuku = true,
            includeRoot = true,
            shizukuGatewayOverride = fakeShizuku,
            rootShellOverride = fakeRoot
        )

        val paths = findings.map { it.path }.toSet()
        assertTrue(MaidSafetyGuard.normalize(orphanedKnown.absolutePath) in paths)
        assertTrue(MaidSafetyGuard.normalize(orphanedPkg.absolutePath) in paths)
        assertTrue(MaidSafetyGuard.normalize("${root.absolutePath}/Android/data/com.shizuku.orphan") in paths)
        assertTrue("/data/data/com.root.orphan" in paths)
        assertTrue(findings.any { it.locationBadge == CorpseLocationBadge.DALVIK_CACHE && it.attributedPackage == "com.root.orphan" })

        assertFalse(paths.any { it.contains("com.work.installed") })
        assertFalse(paths.any { it.contains("Telegram") })
        assertFalse(MaidSafetyGuard.normalize(excludedPkgDir.absolutePath) in paths)
        assertFalse(paths.any { it.contains("com.removed.thumb") })
        assertFalse(paths.any { it.contains("com.removed.backup") })
        assertFalse(paths.any { it.contains("com.removed.in_vault") })
    }

    @Test
    fun `cleaning deleted files immediately prunes mirrored thumbs and hashes stores`() = runBlocking {
        val thumbRoot = tempFolder.newFolder("thumb_root")
        val targetDir = tempFolder.newFolder("downloads")
        val tempJunk = File(targetDir, "stale.tmp").apply { writeBytes(ByteArray(128)) }

        val thumbStore = MirroredThumbDbStore(configuredRootProvider = { thumbRoot.absolutePath })
        val spec = MirroredThumbFolderSpec(
            mountId = MountRegistry.PRIMARY_LOCAL_MOUNT_ID,
            providerType = ExplorerProviderType.LOCAL_DIRECT,
            folderPath = MaidSafetyGuard.normalize(targetDir.absolutePath)
        )
        thumbStore.upsertEntries(
            spec,
            listOf(
                PackWriteItem(
                    fileName = "stale.tmp",
                    sourceSizeBytes = 128L,
                    sourceModifiedMs = tempJunk.lastModified(),
                    width = 16,
                    height = 16,
                    format = ThumbPackFormatCode.WEBP,
                    encodedBytes = byteArrayOf(1, 2, 3, 4)
                )
            )
        )
        thumbStore.hashListStore.upsertEntry(
            spec,
            HashListEntry(
                fileName = "stale.tmp",
                sampleSha256 = "a".repeat(64),
                fullSha256 = "b".repeat(64),
                sizeBytes = 128L,
                modifiedMs = tempJunk.lastModified()
            )
        )
        assertTrue(thumbStore.hasFreshLocalEntrySync(spec, "stale.tmp", 128L, tempJunk.lastModified()))
        assertNotNull(thumbStore.hashListStore.lookupFreshEntry(spec, "stale.tmp", 128L, tempJunk.lastModified()))

        val engine = SystemFilterCleanerEngine()
        val protectedCtx = MaidProtectedContext(thumbnailsRootPath = thumbRoot.absolutePath)
        val findings = engine.scan(
            roots = listOf(targetDir),
            enabledBuiltInRules = setOf(BuiltInCleanerRuleId.TEMPORARY_FILES),
            customRules = emptyList(),
            protectedContext = protectedCtx
        )
        assertEquals(1, findings.size)
        val summary = engine.cleanSelected(findings, protectedCtx, thumbStore)
        assertEquals(1, summary.deletedCount)
        assertFalse(tempJunk.exists())
        assertEquals(1, summary.prunedThumbEntries)
        assertEquals(1, summary.prunedHashEntries)
        assertFalse(thumbStore.hasFreshLocalEntrySync(spec, "stale.tmp", 128L, 0L))
        assertNull(thumbStore.hashListStore.lookupFreshEntry(spec, "stale.tmp", 128L, 0L))
    }

    // ---- (b) SystemFilterCleanerEngine ----

    @Test
    fun `system filter prunes nested empty dirs bottom-up, skips nomedia, compares apk versions, and runs custom rules`() = runBlocking {
        val root = tempFolder.newFolder("storage_root")
        val nowMs = 1_750_000_000_000L

        // Nested empty dir chain a/b/c
        val chainA = File(root, "a")
        val chainB = File(chainA, "b")
        val chainC = File(chainB, "c").apply { mkdirs() }

        // .nomedia protected empty dir -> MUST NOT be flagged
        val nomediaDir = File(root, "secret_nomedia").apply {
            mkdirs()
            File(this, ".nomedia").writeText("")
        }
        // Skeleton dir Android/data -> MUST NOT be flagged
        File(root, "Android/data").mkdirs()

        // Temp, active .1337part, log, desktop junk, LOST.DIR
        File(root, "scratch.tmp").writeBytes(ByteArray(32))
        File(root, "active_dl.1337part").writeBytes(ByteArray(32))
        File(root, "app.log").writeBytes(ByteArray(32))
        File(root, ".DS_Store").writeBytes(ByteArray(16))
        File(root, "LOST.DIR/10042").apply { parentFile?.mkdirs(); writeBytes(ByteArray(64)) }

        // APKs with installed version comparison
        val apkSame = File(root, "same.apk").apply { writeBytes(ByteArray(100)) }
        val apkOlder = File(root, "older.apk").apply { writeBytes(ByteArray(100)) }
        val apkNewer = File(root, "newer.apk").apply { writeBytes(ByteArray(100)) }
        val apkNew = File(root, "uninstalled.apk").apply { writeBytes(ByteArray(100)) }

        // Custom regex + age + size rule target
        val customOld = File(root, "logs/dump_2024.dat").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(2048))
            setLastModified(nowMs - 10L * SystemFilterCleanerEngine.MS_PER_DAY)
        }
        val customTooNew = File(root, "logs/dump_2027.dat").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(2048))
            setLastModified(nowMs - 1L * SystemFilterCleanerEngine.MS_PER_DAY)
        }
        val customTooSmall = File(root, "logs/dump_small.dat").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(128))
            setLastModified(nowMs - 10L * SystemFilterCleanerEngine.MS_PER_DAY)
        }

        val fakeInspector = object : ApkArchiveVersionInspector {
            override fun inspect(apkFile: File): ApkArchiveVersionInfo? = when (apkFile.name) {
                "same.apk" -> ApkArchiveVersionInfo("org.example.app", 20L, "2.0")
                "older.apk" -> ApkArchiveVersionInfo("org.example.app", 15L, "1.5")
                "newer.apk" -> ApkArchiveVersionInfo("org.example.app", 25L, "2.5")
                "uninstalled.apk" -> ApkArchiveVersionInfo("org.example.fresh", 1L, "1.0")
                else -> null
            }
        }

        val customRule = CustomCleanerRule(
            id = "old_dumps",
            name = "Old Dumps",
            enabled = true,
            targetRoots = listOf(File(root, "logs").absolutePath),
            namePattern = "^dump_.*\\.dat$",
            useRegex = true,
            extensions = listOf("dat"),
            minAgeDays = 7,
            minSizeBytes = 1024L,
            maxSizeBytes = 4096L
        )

        val engine = SystemFilterCleanerEngine()
        val protectedCtx = MaidProtectedContext(
            thumbnailsRootPath = File(tempFolder.root, "thumbs").absolutePath,
            apkBackupFolderPath = File(tempFolder.root, "apk_bk").absolutePath
        )

        val findings = engine.scan(
            roots = listOf(root),
            enabledBuiltInRules = BuiltInCleanerRuleId.defaultEnabledIds,
            customRules = listOf(customRule),
            protectedContext = protectedCtx,
            installedPackageVersions = mapOf("org.example.app" to 20L),
            apkInspectorOverride = fakeInspector,
            nowMs = nowMs
        )

        val byName = findings.associateBy { it.displayName }
        // Empty dir chain a, b, c all flagged; nomedia and Android/data skipped
        assertNotNull(byName["c"])
        assertNotNull(byName["b"])
        assertNotNull(byName["a"])
        assertNull(byName["secret_nomedia"])
        assertFalse(findings.any { it.isDirectory && it.path.endsWith("/Android/data") })

        // Active .1337part MUST be preserved
        assertNull(byName["active_dl.1337part"])
        assertNotNull(byName["scratch.tmp"])
        assertNotNull(byName["app.log"])
        assertNotNull(byName[".DS_Store"])
        assertNotNull(byName["10042"])

        // APK version flags and default checkboxes
        assertEquals(ApkInstallerAgeFlag.ALREADY_INSTALLED_SAME, byName["same.apk"]?.apkAgeFlag)
        assertTrue(byName["same.apk"]!!.isSelected)
        assertEquals(ApkInstallerAgeFlag.OLDER_THAN_INSTALLED, byName["older.apk"]?.apkAgeFlag)
        assertTrue(byName["older.apk"]!!.isSelected)
        assertEquals(ApkInstallerAgeFlag.NEWER_THAN_INSTALLED, byName["newer.apk"]?.apkAgeFlag)
        assertFalse(byName["newer.apk"]!!.isSelected)
        assertEquals(ApkInstallerAgeFlag.NOT_INSTALLED, byName["uninstalled.apk"]?.apkAgeFlag)
        assertFalse(byName["uninstalled.apk"]!!.isSelected)

        // Custom rule matches only dump_2024.dat
        assertNotNull(byName["dump_2024.dat"])
        assertEquals("old_dumps", byName["dump_2024.dat"]?.customRuleId)
        assertNull(byName["dump_2027.dat"])
        assertNull(byName["dump_small.dat"])
        assertTrue(customOld.exists() && customTooNew.exists() && customTooSmall.exists() && nomediaDir.exists())

        // Clean empty chain only -> deletes c -> b -> a cleanly
        val emptyChainFindings = findings.filter {
            it.builtInRuleId == BuiltInCleanerRuleId.EMPTY_DIRECTORIES &&
                MaidSafetyGuard.isSameOrInside(chainA.absolutePath, it.path)
        }
        val cleanRes = engine.cleanSelected(emptyChainFindings, protectedCtx)
        assertEquals(3, cleanRes.deletedCount)
        assertFalse(chainC.exists())
        assertFalse(chainB.exists())
        assertFalse(chainA.exists())
        assertTrue(apkSame.exists() && apkOlder.exists() && apkNewer.exists() && apkNew.exists())
    }

    // ---- (c) SqliteVacuumOptimizer & Biggest/Recent Scanner ----

    @Test
    fun `sqlite header parser and vacuum optimizer compute freelist bytes and reduce fragmented temp db`() = runBlocking {
        val dbDir = tempFolder.newFolder("dbs")
        val dbFile = File(dbDir, "fragmented.db")

        // Create a real fragmented SQLite3 DB using Python's built-in sqlite3 module
        val pyScript = """
            import sqlite3, sys
            con = sqlite3.connect(sys.argv[1])
            con.execute('PRAGMA page_size = 4096;')
            con.execute('CREATE TABLE blobs(id INTEGER PRIMARY KEY, payload TEXT);')
            con.executemany('INSERT INTO blobs(payload) VALUES (?)', [('x'*2048,) for _ in range(120)])
            con.commit()
            con.execute('DELETE FROM blobs WHERE id > 5;')
            con.commit()
            con.close()
        """.trimIndent()
        val createProc = ProcessBuilder("python", "-c", pyScript, dbFile.absolutePath)
            .redirectErrorStream(true).start()
        val createExit = createProc.waitFor()
        assertEquals(0, createExit)

        val headerStats = SqliteHeaderParser.parseHeaderStats(dbFile)
        assertNotNull(headerStats)
        assertEquals(4096, headerStats!!.pageSizeBytes)
        assertTrue("Expected fragmented freelist > 0", headerStats.freelistCount > 0L)
        assertEquals(headerStats.freelistCount * headerStats.pageSizeBytes.toLong(), headerStats.reclaimableBytes)

        val beforeBytes = dbFile.length()
        val pythonVacuumDriver = object : SqliteVacuumDriver {
            override fun inspectStats(dbFile: File): SqlitePragmaStats? = SqliteHeaderParser.parseHeaderStats(dbFile)
            override fun executeWalSafeVacuum(dbFile: File): Boolean {
                val p = ProcessBuilder(
                    "python", "-c",
                    "import sqlite3, sys; c=sqlite3.connect(sys.argv[1]); c.execute('VACUUM;'); c.close()",
                    dbFile.absolutePath
                ).start()
                return p.waitFor() == 0
            }
        }

        val optimizer = SqliteVacuumOptimizer(driver = pythonVacuumDriver)
        val protectedCtx = MaidProtectedContext(thumbnailsRootPath = File(tempFolder.root, "t").absolutePath)
        val scanned = optimizer.scanDatabases(
            localFolders = listOf(dbDir),
            protectedContext = protectedCtx,
            includeRootAppDatabases = false
        )
        assertEquals(1, scanned.size)
        assertTrue(scanned.first().reclaimableBytes > 0L)

        // Add a locked DB via non-empty -wal sidecar -> must be skipped
        val lockedDb = File(dbDir, "locked.db").apply { dbFile.copyTo(this, overwrite = true) }
        File("${lockedDb.absolutePath}-wal").writeBytes(ByteArray(64))
        val scannedWithLock = optimizer.scanDatabases(listOf(dbDir), protectedCtx)
        val lockedFinding = scannedWithLock.first { it.displayName == "locked.db" }
        assertTrue(lockedFinding.isLockedOrActive)
        assertFalse(lockedFinding.isSelected)

        val outcomes = optimizer.vacuumSelected(listOf(scanned.first(), lockedFinding), protectedCtx)
        val vacOutcome = outcomes.first { it.path == MaidSafetyGuard.normalize(dbFile.absolutePath) }
        assertTrue(vacOutcome.succeeded)
        assertTrue("Expected VACUUM to shrink file ($beforeBytes -> ${vacOutcome.afterBytes})", vacOutcome.afterBytes < beforeBytes)
        assertEquals(0L, SqliteHeaderParser.parseHeaderStats(dbFile)!!.freelistCount)
        assertTrue(outcomes.first { it.path == MaidSafetyGuard.normalize(lockedDb.absolutePath) }.skippedLocked)
    }

    @Test
    fun `biggest and recent files scanner buckets 24h and 7d correctly`() = runBlocking {
        val root = tempFolder.newFolder("big_recent")
        val nowMs = 1_750_000_000_000L
        File(root, "huge.bin").apply { writeBytes(ByteArray(8192)); setLastModified(nowMs - 30L * 86_400_000L) }
        File(root, "today.txt").apply { writeBytes(ByteArray(64)); setLastModified(nowMs - 2L * 3_600_000L) }
        File(root, "week.txt").apply { writeBytes(ByteArray(128)); setLastModified(nowMs - 3L * 86_400_000L) }

        val snap = BiggestAndRecentFilesScanner.scan(
            roots = listOf(root),
            protectedContext = MaidProtectedContext(thumbnailsRootPath = File(tempFolder.root, "tx").absolutePath),
            nowMs = nowMs
        )
        assertEquals("huge.bin", snap.biggestFiles.first().displayName)
        assertEquals(listOf("today.txt"), snap.recent24hFiles.map { it.displayName })
        assertEquals(setOf("today.txt", "week.txt"), snap.recent7dFiles.map { it.displayName }.toSet())
    }

    // ---- (d) Swiper State Machine, Forecast Math & .1337backup v2 Round-Trip ----

    @Test
    fun `swiper state machine handles keep, stage-delete, skip, undo, unstage, and byte accounting`() {
        val items = listOf(
            swiperItem("1", 100L),
            swiperItem("2", 250L),
            swiperItem("3", 400L)
        )
        var s = StorageSwiperStateMachine.reset(items)
        assertEquals("1", s.currentItem?.id)
        assertFalse(s.canUndo)

        s = StorageSwiperStateMachine.keepCurrent(s)
        assertEquals(setOf("1"), s.keptIds)
        assertEquals("2", s.currentItem?.id)

        s = StorageSwiperStateMachine.stageDeleteCurrent(s)
        assertEquals(setOf("2"), s.stagedDeleteIds)
        assertEquals(250L, s.stagedDeleteBytes)

        s = StorageSwiperStateMachine.skipCurrent(s)
        assertTrue(s.isComplete)
        assertEquals(setOf("3"), s.skippedIds)

        // Undo skip -> back on item 3
        s = StorageSwiperStateMachine.undoLast(s)
        assertFalse(s.isComplete)
        assertEquals("3", s.currentItem?.id)
        assertTrue(s.skippedIds.isEmpty())

        // Stage item 3 too -> 650 bytes staged, then unstage item 2 -> 400 bytes staged
        s = StorageSwiperStateMachine.stageDeleteCurrent(s)
        assertEquals(650L, s.stagedDeleteBytes)
        s = StorageSwiperStateMachine.unstageItem(s, "2")
        assertEquals(400L, s.stagedDeleteBytes)
        assertTrue("2" in s.keptIds)
    }

    @Test
    fun `storage forecast linear regression detects downward trend vs stable and insufficient samples`() {
        val total = 100_000_000_000L
        val single = listOf(StorageFreeSnapshotEntity(volumeKey = "internal", dayEpoch = 100, totalBytes = total, freeBytes = 10_000_000L, recordedAtMs = 0L))
        val singleRes = StorageForecastEngine.computeForecast(single, 10_000_000L, total)
        assertFalse(singleRes.isTrendingDown)
        assertNull(singleRes.daysUntilFull)

        // Steady drop of 2 MB / day -> 10 MB left => ~5 days
        val downward = (0L..4L).map { d ->
            StorageFreeSnapshotEntity(
                volumeKey = "internal",
                dayEpoch = 100L + d,
                totalBytes = total,
                freeBytes = 18_000_000L - d * 2_000_000L,
                recordedAtMs = 0L
            )
        }
        val downRes = StorageForecastEngine.computeForecast(downward, 10_000_000L, total)
        assertTrue(downRes.isTrendingDown)
        assertEquals(5, downRes.daysUntilFull)

        // Growing free space -> not trending down
        val growing = (0L..3L).map { d ->
            StorageFreeSnapshotEntity(
                volumeKey = "internal",
                dayEpoch = 100L + d,
                totalBytes = total,
                freeBytes = 10_000_000L + d * 1_000_000L,
                recordedAtMs = 0L
            )
        }
        val growRes = StorageForecastEngine.computeForecast(growing, 13_000_000L, total)
        assertFalse(growRes.isTrendingDown)
        assertNull(growRes.daysUntilFull)
    }

    @Test
    fun `system maid config round-trips through backup v2 json codec with merge and replace semantics`() = runBlocking {
        val orig = SystemMaidConfig(
            exclusions = listOf(
                MaidExclusionEntry(id = "e1", kind = MaidExclusionKind.PATH_PREFIX, value = "/storage/emulated/0/Keep", addedAtMs = 10L),
                MaidExclusionEntry(id = "e2", kind = MaidExclusionKind.PACKAGE_NAME, value = "org.example.keep", addedAtMs = 11L)
            ),
            enabledBuiltInRules = setOf(BuiltInCleanerRuleId.TEMPORARY_FILES, BuiltInCleanerRuleId.EMPTY_DIRECTORIES),
            customRules = listOf(
                CustomCleanerRule(
                    id = "r1",
                    name = "Temp Logs",
                    enabled = true,
                    targetRoots = listOf("/storage/emulated/0/Download"),
                    namePattern = "*.debug",
                    useRegex = false,
                    extensions = listOf("debug"),
                    minAgeDays = 3,
                    minSizeBytes = 1024L,
                    maxSizeBytes = 1_048_576L
                )
            ),
            customSqliteFolders = listOf("/storage/emulated/0/Documents"),
            includeRootSqliteDatabases = true,
            schedule = MaidScheduleConfig(
                frequency = MaidScheduleFrequency.EVERY_3_DAYS,
                mode = MaidScheduleMode.SCAN_NOTIFY_ONLY,
                requiresCharging = true,
                requiresDeviceIdle = false,
                enabledModules = setOf(MaidModuleId.CORPSE_FINDER, MaidModuleId.SYSTEM_CLEANER),
                autoCleanSafeRules = setOf(BuiltInCleanerRuleId.TEMPORARY_FILES),
                lastRunAtMs = 999L,
                lastRunSummary = "Found 4 items"
            )
        )
        val payload = SuiteBackupArchivePayload(
            exportedAtEpochMs = 12345L,
            appSettings = AppSettings(),
            systemMaidJson = SystemMaidConfigCodec.encode(orig)
        )
        val encoded = SuiteBackupJsonCodec.encodePayload(payload)
        val decodedPayload = SuiteBackupJsonCodec.decodePayload(encoded)
        assertNotNull(decodedPayload)
        val decoded = SystemMaidConfigCodec.decode(decodedPayload!!.systemMaidJson)
        assertEquals(orig, decoded)

        val repo = SystemMaidConfigRepository(File(tempFolder.root, "maid_cfg.json"))
        repo.addExclusion(MaidExclusionKind.PACKAGE_NAME, "org.existing.app")
        repo.importBackupJson(decodedPayload.systemMaidJson, merge = true)
        val merged = repo.awaitLoadedConfig()
        assertTrue(merged.exclusions.any { it.value == "org.existing.app" })
        assertTrue(merged.exclusions.any { it.value == "org.example.keep" })

        repo.importBackupJson(decodedPayload.systemMaidJson, merge = false)
        val replaced = repo.awaitLoadedConfig()
        assertFalse(replaced.exclusions.any { it.value == "org.existing.app" })
        assertEquals(2, replaced.exclusions.size)
    }

    private fun swiperItem(id: String, size: Long) = SwiperItem(
        id = id,
        mountId = "local_primary",
        path = "/tmp/$id.jpg",
        name = "$id.jpg",
        sizeBytes = size,
        lastModifiedMs = 1000L,
        extension = "jpg",
        mimeType = "image/jpeg",
        isImage = true,
        isVideo = false,
        isAudio = false,
        isRemote = false
    )

    private fun dirEntry(path: String) = ShizukuRemoteEntry(
        path = path, name = path.substringAfterLast('/'), kind = ExplorerNodeKind.DIRECTORY,
        sizeBytes = 0L, lastModifiedMs = 0L, hasNomedia = false, isReadable = true, isWritable = true,
        childCountHint = null, modeOctal = null, permissionsLabel = null, ownerGroupLabel = null, symlinkTarget = null
    )

    private fun fileEntry(path: String, size: Long) = ShizukuRemoteEntry(
        path = path, name = path.substringAfterLast('/'), kind = ExplorerNodeKind.FILE,
        sizeBytes = size, lastModifiedMs = 0L, hasNomedia = false, isReadable = true, isWritable = true,
        childCountHint = null, modeOctal = null, permissionsLabel = null, ownerGroupLabel = null, symlinkTarget = null
    )

    private class FakeShizukuGateway(
        private val entriesByDir: Map<String, List<ShizukuRemoteEntry>>
    ) : ShizukuGateway {
        override suspend fun listDirectory(path: String, includeHidden: Boolean): List<ShizukuRemoteEntry> =
            entriesByDir[path].orEmpty()
        override suspend fun stat(path: String): ShizukuRemoteEntry? = null
        override suspend fun inspectPosix(path: String): ShizukuRemotePosix? = null
        override suspend fun openReadFd(path: String): ParcelFileDescriptor = error("unused")
        override suspend fun openWriteFd(path: String, append: Boolean): ParcelFileDescriptor = error("unused")
        override suspend fun createDirectory(parentPath: String, name: String): ShizukuRemoteEntry = error("unused")
        override suspend fun rename(path: String, newName: String): ShizukuRemoteEntry = error("unused")
        override suspend fun delete(path: String, recursive: Boolean): Boolean = true
        override suspend fun chmod(path: String, octalMode: Int, recursive: Boolean): Boolean = false
        override suspend fun getStatFs(path: String): Pair<Long, Long>? = null
        override suspend fun readProcMounts(): List<ProcMountEntry> = emptyList()
    }

    private class FakeRootShellBridge(
        private val responses: Map<String, RootShellResult>
    ) : RootShellBridge {
        override suspend fun isRootAvailable(): Boolean = true
        override suspend fun execute(command: String): RootShellResult {
            responses[command]?.let { return it }
            responses.entries.firstOrNull { command.startsWith(it.key) }?.let { return it.value }
            return RootShellResult(0, emptyList(), "")
        }
        override suspend fun openReadStream(path: String): InputStream = error("unused")
        override suspend fun openWriteStream(path: String, append: Boolean): OutputStream = error("unused")
        override suspend fun readBytesAt(path: String, offset: Long, length: Int): ByteArray = ByteArray(0)
        override fun close() {}
    }
}
