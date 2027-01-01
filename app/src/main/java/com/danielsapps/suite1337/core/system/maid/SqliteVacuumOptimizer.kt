package com.danielsapps.suite1337.core.system.maid

import android.app.ActivityManager
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.privileged.PosixShellEscape
import com.danielsapps.suite1337.core.explorer.privileged.RootPrivilegeManager
import com.danielsapps.suite1337.core.explorer.privileged.RootShellBridge
import com.danielsapps.suite1337.core.explorer.privileged.RootStatus
import com.danielsapps.suite1337.data.local.AppDatabase
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.PriorityQueue
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

data class SqlitePragmaStats(
    val pageSizeBytes: Int,
    val pageCount: Long,
    val freelistCount: Long,
    val journalMode: String = "delete"
) {
    val reclaimableBytes: Long
        get() = (freelistCount.coerceAtLeast(0L) * pageSizeBytes.coerceAtLeast(0).toLong()).coerceAtLeast(0L)
}

interface SqliteVacuumDriver {
    fun inspectStats(dbFile: File): SqlitePragmaStats?
    fun executeWalSafeVacuum(dbFile: File): Boolean
    fun verifyIntegrity(dbFile: File): Boolean = true
}

/** Pure-Kotlin SQLite3 binary header reader (`"SQLite format 3\u0000"`). */
object SqliteHeaderParser {
    private val MAGIC = "SQLite format 3\u0000".toByteArray(StandardCharsets.US_ASCII)

    fun isSqlite3File(file: File): Boolean = runCatching {
        if (!file.isFile || file.length() < 100L) return false
        val header = ByteArray(16)
        RandomAccessFile(file, "r").use { raf ->
            if (raf.read(header) != 16) return false
        }
        header.contentEquals(MAGIC)
    }.getOrDefault(false)

    fun parseHeaderStats(file: File): SqlitePragmaStats? = runCatching {
        if (!file.isFile || file.length() < 100L) return null
        val header = ByteArray(100)
        RandomAccessFile(file, "r").use { raf ->
            if (raf.read(header) != 100) return null
        }
        for (i in MAGIC.indices) {
            if (header[i] != MAGIC[i]) return null
        }
        val rawPageSize = readUint16Be(header, 16)
        val pageSize = if (rawPageSize == 1) 65_536 else rawPageSize
        val pageCount = readUint32Be(header, 28)
        val freelistCount = readUint32Be(header, 36)
        val writeVersion = header[18].toInt() and 0xFF
        val journalMode = if (writeVersion == 2) "wal" else "delete"
        if (pageSize <= 0) return null
        SqlitePragmaStats(
            pageSizeBytes = pageSize,
            pageCount = pageCount,
            freelistCount = freelistCount,
            journalMode = journalMode
        )
    }.getOrDefault(null)

    private fun readUint16Be(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)

    private fun readUint32Be(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xFFL) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 8) or
            (bytes[offset + 3].toLong() and 0xFFL)
}

class AndroidSqliteVacuumDriver : SqliteVacuumDriver {
    override fun inspectStats(dbFile: File): SqlitePragmaStats? {
        if (!SqliteHeaderParser.isSqlite3File(dbFile)) return null
        val fromPragma = runCatching {
            SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            ).use { db ->
                val pageSize = queryLongPragma(db, "PRAGMA page_size;")?.toInt() ?: 0
                val pageCount = queryLongPragma(db, "PRAGMA page_count;") ?: 0L
                val freelist = queryLongPragma(db, "PRAGMA freelist_count;") ?: 0L
                val mode = queryStringPragma(db, "PRAGMA journal_mode;") ?: "delete"
                if (pageSize <= 0) null
                else SqlitePragmaStats(pageSize, pageCount, freelist, mode.lowercase(Locale.US))
            }
        }.getOrNull()
        return fromPragma ?: SqliteHeaderParser.parseHeaderStats(dbFile)
    }

    override fun executeWalSafeVacuum(dbFile: File): Boolean = runCatching {
        if (!dbFile.isFile || !dbFile.canWrite()) return false
        SQLiteDatabase.openDatabase(
            dbFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS
        ).use { db ->
            runCatching { db.execSQL("PRAGMA busy_timeout = 3000;") }
            val mode = queryStringPragma(db, "PRAGMA journal_mode;")?.lowercase(Locale.US).orEmpty()
            if (mode == "wal") {
                runCatching { db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE);", null).use { it.moveToFirst() } }
            }
            db.execSQL("VACUUM;")
            if (mode == "wal") {
                runCatching { db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE);", null).use { it.moveToFirst() } }
            }
        }
        true
    }.getOrDefault(false)

    override fun verifyIntegrity(dbFile: File): Boolean = runCatching {
        SQLiteDatabase.openDatabase(
            dbFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
        ).use { db ->
            db.rawQuery("PRAGMA integrity_check;", null).use { c ->
                c.moveToFirst() && c.getString(0).equals("ok", ignoreCase = true)
            }
        }
    }.getOrDefault(false)

    private fun queryLongPragma(db: SQLiteDatabase, sql: String): Long? = runCatching {
        db.rawQuery(sql, null).use { c ->
            if (c.moveToFirst()) c.getLong(0) else null
        }
    }.getOrNull()

    private fun queryStringPragma(db: SQLiteDatabase, sql: String): String? = runCatching {
        db.rawQuery(sql, null).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()
}

/**
 * SD Maid 1 classic **Databases (`SQLite VACUUM`)** optimizer with WAL-safe compaction,
 * active-lock / running-process guards, and atomic Root staging restoring `uid:gid`, `mode`,
 * and SELinux context.
 */
class SqliteVacuumOptimizer(
    private val context: Context? = null,
    private val driver: SqliteVacuumDriver = AndroidSqliteVacuumDriver(),
    private val rootProvider: () -> RootPrivilegeManager? = { null },
    private val isRootInitialized: () -> Boolean = { false }
) {
    suspend fun scanDatabases(
        localFolders: List<File>,
        protectedContext: MaidProtectedContext,
        includeRootAppDatabases: Boolean = false,
        rootShellOverride: RootShellBridge? = null,
        runningPackagesOverride: Set<String>? = null,
        driverOverride: SqliteVacuumDriver = driver,
        onProgress: (String) -> Unit = {}
    ): List<SqliteDatabaseFinding> = withContext(Dispatchers.IO) {
        val findings = LinkedHashMap<String, SqliteDatabaseFinding>()
        val ownPackage = context?.packageName?.lowercase(Locale.US)
        val runningPackages = runningPackagesOverride ?: queryRunningPackages()

        for (folder in localFolders) {
            if (!folder.isDirectory || !folder.canRead()) continue
            val folderNorm = MaidSafetyGuard.normalize(folder.absolutePath)
            onProgress(folderNorm)
            val stack = ArrayDeque<File>()
            stack.addLast(folder)
            var visited = 0
            while (stack.isNotEmpty() && visited < 25_000) {
                currentCoroutineContext().ensureActive()
                val cur = stack.removeLast()
                val curNorm = MaidSafetyGuard.normalize(cur.absolutePath)
                if (MaidSafetyGuard.isProtectedPath(curNorm, protectedContext) ||
                    MaidSafetyGuard.isDirectoryCryptomatorVault(cur)
                ) continue
                val children = runCatching { cur.listFiles() }.getOrNull() ?: continue
                for (child in children) {
                    visited++
                    if (child.isDirectory) {
                        stack.addLast(child)
                    } else if (isSqliteCandidateFileName(child.name)) {
                        val fileNorm = MaidSafetyGuard.normalize(child.absolutePath)
                        if (MaidSafetyGuard.isProtectedPath(fileNorm, protectedContext)) continue
                        if (child.name.equals(AppDatabase.DB_NAME, ignoreCase = true)) continue
                        val stats = driverOverride.inspectStats(child) ?: continue
                        val isLocked = isFileLockedBySidecar(child)
                        findings[fileNorm] = SqliteDatabaseFinding(
                            id = "db:$fileNorm",
                            path = fileNorm,
                            displayName = child.name,
                            ownerPackage = null,
                            sizeBytes = child.length().coerceAtLeast(0L),
                            pageSizeBytes = stats.pageSizeBytes,
                            pageCount = stats.pageCount,
                            freelistCount = stats.freelistCount,
                            reclaimableBytes = stats.reclaimableBytes,
                            journalMode = stats.journalMode,
                            privilegeTier = MaidPrivilegeTier.UNPRIVILEGED,
                            isLockedOrActive = isLocked,
                            isSelected = !isLocked && stats.reclaimableBytes > 0L
                        )
                    }
                }
            }
        }

        val rootShell = rootShellOverride ?: if (includeRootAppDatabases && isRootInitialized()) {
            rootProvider()?.takeIf { it.status.value == RootStatus.GRANTED }?.daemon
        } else null
        if (rootShell != null) {
            scanRootDatabases(rootShell, ownPackage, runningPackages, protectedContext, findings, onProgress)
        }

        findings.values.sortedByDescending { it.reclaimableBytes }
    }

    suspend fun vacuumSelected(
        targets: List<SqliteDatabaseFinding>,
        protectedContext: MaidProtectedContext,
        tempStagingDir: File? = context?.cacheDir?.let { File(it, "sqlite_vacuum_tmp") },
        driverOverride: SqliteVacuumDriver = driver,
        rootShellOverride: RootShellBridge? = null
    ): List<SqliteVacuumOutcome> = withContext(Dispatchers.IO) {
        val outcomes = ArrayList<SqliteVacuumOutcome>(targets.size)
        val rootShell = rootShellOverride ?: if (isRootInitialized()) {
            rootProvider()?.takeIf { it.status.value == RootStatus.GRANTED }?.daemon
        } else null

        for (target in targets) {
            currentCoroutineContext().ensureActive()
            if (target.isLockedOrActive) {
                outcomes += SqliteVacuumOutcome(
                    path = target.path,
                    beforeBytes = target.sizeBytes,
                    afterBytes = target.sizeBytes,
                    succeeded = false,
                    skippedLocked = true
                )
                continue
            }
            if (MaidSafetyGuard.isProtectedPath(target.path, protectedContext, target.ownerPackage)) {
                outcomes += SqliteVacuumOutcome(
                    path = target.path,
                    beforeBytes = target.sizeBytes,
                    afterBytes = target.sizeBytes,
                    succeeded = false,
                    errorDetail = "Protected path"
                )
                continue
            }
            outcomes += if (target.privilegeTier == MaidPrivilegeTier.ROOT) {
                if (rootShell == null || tempStagingDir == null) {
                    SqliteVacuumOutcome(target.path, target.sizeBytes, target.sizeBytes, false, errorDetail = "Root unavailable")
                } else {
                    vacuumRootDatabaseSafely(target, rootShell, tempStagingDir, driverOverride)
                }
            } else {
                val f = File(target.path)
                val before = f.length().coerceAtLeast(0L)
                if (isFileLockedBySidecar(f)) {
                    SqliteVacuumOutcome(target.path, before, before, false, skippedLocked = true)
                } else {
                    val ok = driverOverride.executeWalSafeVacuum(f)
                    val after = if (ok) f.length().coerceAtLeast(0L) else before
                    SqliteVacuumOutcome(
                        path = target.path,
                        beforeBytes = before,
                        afterBytes = after,
                        succeeded = ok,
                        errorDetail = if (ok) null else "VACUUM failed"
                    )
                }
            }
        }
        outcomes
    }

    private suspend fun scanRootDatabases(
        shell: RootShellBridge,
        ownPackage: String?,
        runningPackages: Set<String>,
        protectedContext: MaidProtectedContext,
        findings: MutableMap<String, SqliteDatabaseFinding>,
        onProgress: (String) -> Unit
    ) {
        onProgress("/data/data/*/databases")
        val cmd = "find /data/data -maxdepth 3 -path '*/databases/*' -type f \\( -name '*.db' -o -name '*.sqlite' -o -name '*.sqlite3' \\) 2>/dev/null"
        val res = runCatching { shell.execute(cmd) }.getOrNull() ?: return
        if (!res.isSuccess) return
        for (rawLine in res.stdoutLines) {
            currentCoroutineContext().ensureActive()
            val path = rawLine.trim()
            if (!path.startsWith("/data/data/")) continue
            val pkg = path.removePrefix("/data/data/").substringBefore('/').lowercase(Locale.US)
            if (pkg.isBlank() || pkg == ownPackage) continue
            if (MaidSafetyGuard.isProtectedPath(path, protectedContext, pkg)) continue
            val qPath = PosixShellEscape.quote(path)
            val sizeRes = runCatching { shell.execute("stat -c '%s' -- $qPath 2>/dev/null") }.getOrNull()
            val sizeBytes = sizeRes?.stdoutLines?.firstOrNull()?.trim()?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            if (sizeBytes < 100L) continue
            // Read SQLite3 100-byte header directly without locking the DB
            val headerHex = runCatching {
                shell.execute("od -An -tx1 -N 100 -- $qPath 2>/dev/null").stdoutText
            }.getOrNull().orEmpty()
            val stats = parseHexHeader(headerHex) ?: continue
            val isRunning = pkg in runningPackages || runCatching {
                shell.execute("pidof ${PosixShellEscape.quote(pkg)} >/dev/null 2>&1").isSuccess
            }.getOrDefault(false)
            val fileName = path.substringAfterLast('/')
            findings[path] = SqliteDatabaseFinding(
                id = "db:$path",
                path = path,
                displayName = fileName,
                ownerPackage = pkg,
                sizeBytes = sizeBytes,
                pageSizeBytes = stats.pageSizeBytes,
                pageCount = stats.pageCount,
                freelistCount = stats.freelistCount,
                reclaimableBytes = stats.reclaimableBytes,
                journalMode = stats.journalMode,
                privilegeTier = MaidPrivilegeTier.ROOT,
                isLockedOrActive = isRunning,
                isSelected = !isRunning && stats.reclaimableBytes > 0L
            )
        }
    }

    private suspend fun vacuumRootDatabaseSafely(
        target: SqliteDatabaseFinding,
        shell: RootShellBridge,
        stagingDir: File,
        driver: SqliteVacuumDriver
    ): SqliteVacuumOutcome {
        if (!stagingDir.exists()) stagingDir.mkdirs()
        val token = UUID.randomUUID().toString().take(8)
        val stageFile = File(stagingDir, "vac_$token.db")
        val qSrc = PosixShellEscape.quote(target.path)
        val qStage = PosixShellEscape.quote(stageFile.absolutePath)
        val qWal = PosixShellEscape.quote("${target.path}-wal")
        val qShm = PosixShellEscape.quote("${target.path}-shm")
        try {
            val metaRes = shell.execute("stat -c '%u:%g|%a|%C' -- $qSrc 2>/dev/null")
            val metaParts = metaRes.stdoutLines.firstOrNull()?.trim()?.split('|').orEmpty()
            val ownerGroup = metaParts.getOrNull(0).orEmpty()
            val modeOctal = metaParts.getOrNull(1).orEmpty()
            val seContext = metaParts.getOrNull(2).orEmpty()

            if (!shell.execute("cp -p -- $qSrc $qStage && chmod 600 -- $qStage").isSuccess) {
                return SqliteVacuumOutcome(target.path, target.sizeBytes, target.sizeBytes, false, errorDetail = "Staging copy failed")
            }
            if (!driver.executeWalSafeVacuum(stageFile) || !driver.verifyIntegrity(stageFile)) {
                return SqliteVacuumOutcome(target.path, target.sizeBytes, target.sizeBytes, false, errorDetail = "Vacuum or integrity check failed")
            }
            val afterSize = stageFile.length().coerceAtLeast(0L)
            if (afterSize >= target.sizeBytes) {
                return SqliteVacuumOutcome(target.path, target.sizeBytes, target.sizeBytes, true)
            }
            val restoreCmd = buildString {
                append("cp -- $qStage $qSrc.tmp_vac")
                if (ownerGroup.contains(':')) append(" && chown ${PosixShellEscape.quote(ownerGroup)} -- $qSrc.tmp_vac")
                if (modeOctal.matches(Regex("[0-7]{3,4}"))) append(" && chmod $modeOctal -- $qSrc.tmp_vac")
                if (seContext.isNotBlank() && seContext != "?") append(" && chcon ${PosixShellEscape.quote(seContext)} -- $qSrc.tmp_vac")
                append(" && mv -f -- $qSrc.tmp_vac $qSrc && rm -f -- $qWal $qShm")
            }
            val ok = shell.execute(restoreCmd).isSuccess
            return SqliteVacuumOutcome(
                path = target.path,
                beforeBytes = target.sizeBytes,
                afterBytes = if (ok) afterSize else target.sizeBytes,
                succeeded = ok,
                errorDetail = if (ok) null else "Atomic restore failed"
            )
        } finally {
            runCatching { stageFile.delete() }
            runCatching { File("${stageFile.absolutePath}-wal").delete() }
            runCatching { File("${stageFile.absolutePath}-shm").delete() }
            runCatching { File("${stageFile.absolutePath}-journal").delete() }
        }
    }

    private fun queryRunningPackages(): Set<String> {
        val ctx = context ?: return emptySet()
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return emptySet()
        return runCatching {
            am.runningAppProcesses.orEmpty()
                .flatMap { it.pkgList.orEmpty().toList() }
                .mapTo(HashSet()) { it.lowercase(Locale.US) }
        }.getOrDefault(emptySet())
    }

    private fun isFileLockedBySidecar(file: File): Boolean {
        val wal = File("${file.absolutePath}-wal")
        val journal = File("${file.absolutePath}-journal")
        return (wal.exists() && wal.length() > 0L) || (journal.exists() && journal.length() > 0L)
    }

    private fun parseHexHeader(hexOutput: String): SqlitePragmaStats? {
        val tokens = hexOutput.trim().split(Regex("\\s+")).filter { it.length == 2 }
        if (tokens.size < 40) return null
        val bytes = ByteArray(tokens.size) { idx -> tokens[idx].toInt(16).toByte() }
        val magic = "SQLite format 3\u0000".toByteArray(StandardCharsets.US_ASCII)
        if (!bytes.copyOfRange(0, 16).contentEquals(magic)) return null
        val rawPage = ((bytes[16].toInt() and 0xFF) shl 8) or (bytes[17].toInt() and 0xFF)
        val pageSize = if (rawPage == 1) 65_536 else rawPage
        if (pageSize <= 0) return null
        val pageCount = ((bytes[28].toLong() and 0xFFL) shl 24) or
            ((bytes[29].toLong() and 0xFFL) shl 16) or
            ((bytes[30].toLong() and 0xFFL) shl 8) or
            (bytes[31].toLong() and 0xFFL)
        val freelist = ((bytes[36].toLong() and 0xFFL) shl 24) or
            ((bytes[37].toLong() and 0xFFL) shl 16) or
            ((bytes[38].toLong() and 0xFFL) shl 8) or
            (bytes[39].toLong() and 0xFFL)
        val journalMode = if ((bytes[18].toInt() and 0xFF) == 2) "wal" else "delete"
        return SqlitePragmaStats(pageSize, pageCount, freelist, journalMode)
    }

    companion object {
        private val SQLITE_EXTENSIONS = setOf("db", "sqlite", "sqlite3")

        fun isSqliteCandidateFileName(fileName: String): Boolean {
            val lower = fileName.lowercase(Locale.US)
            if (lower.endsWith("-wal") || lower.endsWith("-shm") || lower.endsWith("-journal")) return false
            if (lower == "thumbs.1337db" || lower.endsWith(".1337db")) return false
            val ext = lower.substringAfterLast('.', "")
            return ext in SQLITE_EXTENSIONS
        }
    }
}

object BiggestAndRecentFilesScanner {
    const val MS_24H = 86_400_000L
    const val MS_7D = 7L * 86_400_000L

    suspend fun scan(
        roots: List<File>,
        protectedContext: MaidProtectedContext,
        maxBiggest: Int = 50,
        maxRecent: Int = 50,
        nowMs: Long = System.currentTimeMillis(),
        maxVisitedNodes: Int = 60_000
    ): BiggestRecentSnapshot = withContext(Dispatchers.IO) {
        val biggestHeap = PriorityQueue<BiggestOrRecentFileItem>(compareBy { it.sizeBytes })
        val recent24hHeap = PriorityQueue<BiggestOrRecentFileItem>(compareBy { it.lastModifiedMs })
        val recent7dHeap = PriorityQueue<BiggestOrRecentFileItem>(compareBy { it.lastModifiedMs })
        val cutoff24h = nowMs - MS_24H
        val cutoff7d = nowMs - MS_7D
        var scannedFiles = 0

        for (root in roots) {
            if (!root.isDirectory || !root.canRead()) continue
            val stack = ArrayDeque<File>()
            stack.addLast(root)
            var visited = 0
            while (stack.isNotEmpty() && visited < maxVisitedNodes) {
                currentCoroutineContext().ensureActive()
                val cur = stack.removeLast()
                val curNorm = MaidSafetyGuard.normalize(cur.absolutePath)
                if (MaidSafetyGuard.isProtectedPath(curNorm, protectedContext) ||
                    MaidSafetyGuard.isDirectoryCryptomatorVault(cur)
                ) continue
                val children = runCatching { cur.listFiles() }.getOrNull() ?: continue
                for (child in children) {
                    visited++
                    if (child.isDirectory) {
                        stack.addLast(child)
                    } else if (child.isFile) {
                        val fileNorm = MaidSafetyGuard.normalize(child.absolutePath)
                        if (MaidSafetyGuard.isProtectedPath(fileNorm, protectedContext)) continue
                        scannedFiles++
                        val size = child.length().coerceAtLeast(0L)
                        val mtime = child.lastModified().coerceAtLeast(0L)
                        val (_, ext) = ExplorerPathUtils.splitStemAndExtension(child.name, isDirectory = false)
                        val node = ExplorerNode(
                            mountId = MountRegistry.PRIMARY_LOCAL_MOUNT_ID,
                            providerType = ExplorerProviderType.LOCAL_DIRECT,
                            path = fileNorm,
                            name = child.name,
                            kind = ExplorerNodeKind.FILE,
                            sizeBytes = size,
                            lastModifiedMs = mtime,
                            mimeType = ExplorerPathUtils.guessMimeType(child.name, isDirectory = false),
                            extension = ext,
                            uriString = "file://$fileNorm",
                            isHidden = child.name.startsWith("."),
                            hasNomediaSentinel = false
                        )
                        val item = BiggestOrRecentFileItem(
                            path = fileNorm,
                            displayName = child.name,
                            sizeBytes = size,
                            lastModifiedMs = mtime,
                            extension = ext,
                            mountId = MountRegistry.PRIMARY_LOCAL_MOUNT_ID,
                            rawNode = node
                        )
                        if (size > 0L) {
                            if (biggestHeap.size < maxBiggest) biggestHeap.offer(item)
                            else if (item.sizeBytes > biggestHeap.peek()!!.sizeBytes) {
                                biggestHeap.poll(); biggestHeap.offer(item)
                            }
                        }
                        if (mtime >= cutoff7d) {
                            if (recent7dHeap.size < maxRecent) recent7dHeap.offer(item)
                            else if (item.lastModifiedMs > recent7dHeap.peek()!!.lastModifiedMs) {
                                recent7dHeap.poll(); recent7dHeap.offer(item)
                            }
                            if (mtime >= cutoff24h) {
                                if (recent24hHeap.size < maxRecent) recent24hHeap.offer(item)
                                else if (item.lastModifiedMs > recent24hHeap.peek()!!.lastModifiedMs) {
                                    recent24hHeap.poll(); recent24hHeap.offer(item)
                                }
                            }
                        }
                    }
                }
            }
        }

        BiggestRecentSnapshot(
            biggestFiles = biggestHeap.toList().sortedByDescending { it.sizeBytes },
            recent24hFiles = recent24hHeap.toList().sortedByDescending { it.lastModifiedMs },
            recent7dFiles = recent7dHeap.toList().sortedByDescending { it.lastModifiedMs },
            scannedFiles = scannedFiles
        )
    }
}
