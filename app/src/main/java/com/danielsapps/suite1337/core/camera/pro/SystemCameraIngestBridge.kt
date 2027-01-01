package com.danielsapps.suite1337.core.camera.pro

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class IngestMediaRow(
    val id: Long,
    val displayName: String,
    val mimeType: String,
    val dateAddedSec: Long,
    val isPending: Int,
    val sizeBytes: Long
)

data class ImportedCameraShot(
    val sourceMediaStoreId: Long,
    val displayName: String,
    val importedUri: Uri,
    val mimeType: String,
    val isDng: Boolean
)

enum class SystemCameraTarget {
    SAMSUNG_CAMERA_200MP,
    SAMSUNG_EXPERT_RAW,
    GENERIC_SYSTEM_CAMERA
}

/**
 * Pure-JVM filtering logic for [SystemCameraIngestBridge]:
 * strictly admits finished (`IS_PENDING == 0`) image/RAW rows created at or after
 * `handoffStartEpochSec`, deduplicated against already-imported MediaStore IDs.
 */
object SystemCameraIngestFilter {
    private val SUPPORTED_EXTENSIONS = setOf("jpg", "jpeg", "heic", "heif", "dng", "raw", "webp", "png")

    fun filterIngestCandidates(
        rows: List<IngestMediaRow>,
        handoffStartEpochSec: Long,
        alreadyImportedIds: Set<Long>
    ): List<IngestMediaRow> = rows.filter { row ->
        row.id !in alreadyImportedIds &&
            row.isPending == 0 &&
            row.dateAddedSec >= handoffStartEpochSec &&
            row.sizeBytes > 0L &&
            isSupportedImageOrRaw(row.displayName, row.mimeType)
    }.sortedBy { it.dateAddedSec }

    fun isSupportedImageOrRaw(displayName: String, mimeType: String): Boolean {
        val ext = displayName.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext in SUPPORTED_EXTENSIONS) return true
        val lowerMime = mimeType.lowercase(Locale.US)
        return lowerMime.startsWith("image/")
    }

    /**
     * Resolves package target priority for `MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA`
     * (never `ACTION_IMAGE_CAPTURE`, which hides OEM 200 MP and Expert RAW modes).
     */
    fun choosePreferredPackage(
        preferred: SystemCameraTarget,
        installedPackages: Set<String>
    ): String? = when (preferred) {
        SystemCameraTarget.SAMSUNG_CAMERA_200MP -> when {
            PKG_SAMSUNG_CAMERA in installedPackages -> PKG_SAMSUNG_CAMERA
            PKG_SAMSUNG_EXPERT_RAW in installedPackages -> PKG_SAMSUNG_EXPERT_RAW
            else -> null
        }
        SystemCameraTarget.SAMSUNG_EXPERT_RAW -> when {
            PKG_SAMSUNG_EXPERT_RAW in installedPackages -> PKG_SAMSUNG_EXPERT_RAW
            PKG_SAMSUNG_CAMERA in installedPackages -> PKG_SAMSUNG_CAMERA
            else -> null
        }
        SystemCameraTarget.GENERIC_SYSTEM_CAMERA -> null
    }

    const val PKG_SAMSUNG_CAMERA = "com.sec.android.app.camera"
    const val PKG_SAMSUNG_EXPERT_RAW = "com.samsung.android.app.galaxyraw"
}

/**
 * Session-scoped `200 MP` / Expert RAW auto-ingest bridge.
 * Launches `Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)` and monitors
 * `MediaStore.Images.Media.EXTERNAL_CONTENT_URI` via a [ContentObserver] that unregisters
 * deterministically on session end and `ON_STOP`.
 */
class SystemCameraIngestBridge(
    private val context: Context,
    private val scope: CoroutineScope,
    private val exportHelper: ProCameraExportHelper,
    private val onShotsImported: (List<ImportedCameraShot>) -> Unit
) {
    private val importedIds = ConcurrentHashMap.newKeySet<Long>()
    private var observer: ContentObserver? = null
    private var handoffStartEpochSec: Long = 0L
    private var activeTarget: ProSaveTarget? = null
    private var autoImportEnabled: Boolean = true
    private var moveOriginal: Boolean = false
    @Volatile
    var isSessionActive: Boolean = false
        private set

    fun buildLaunchIntent(target: SystemCameraTarget): Intent {
        val installed = buildSet {
            val pm = context.packageManager
            listOf(
                SystemCameraIngestFilter.PKG_SAMSUNG_CAMERA,
                SystemCameraIngestFilter.PKG_SAMSUNG_EXPERT_RAW
            ).forEach { pkg ->
                if (runCatching { pm.getPackageInfo(pkg, 0) }.isSuccess) add(pkg)
            }
        }
        val pkg = SystemCameraIngestFilter.choosePreferredPackage(target, installed)
        return Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
            if (pkg != null) setPackage(pkg)
        }
    }

    fun isPackageInstalled(pkg: String): Boolean =
        runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess

    fun startSession(
        target: ProSaveTarget,
        autoImport: Boolean,
        moveImportedOriginal: Boolean
    ) {
        handoffStartEpochSec = (System.currentTimeMillis() / 1_000L) - 1L
        activeTarget = target
        autoImportEnabled = autoImport
        moveOriginal = moveImportedOriginal
        importedIds.clear()
        isSessionActive = true
        registerObserverIfNeeded()
    }

    fun resumeObserverIfActive() {
        if (!isSessionActive) return
        registerObserverIfNeeded()
        sweepNow()
    }

    fun unregisterObserverOnStop() {
        val obs = observer ?: return
        observer = null
        runCatching { context.contentResolver.unregisterContentObserver(obs) }
    }

    fun stopSession() {
        isSessionActive = false
        unregisterObserverOnStop()
        activeTarget = null
    }

    fun sweepNow() {
        val target = activeTarget ?: return
        if (!isSessionActive) return
        val startSec = handoffStartEpochSec
        val shouldImport = autoImportEnabled
        val shouldMove = moveOriginal
        scope.launch(Dispatchers.IO) {
            val candidates = queryCandidates(startSec)
            if (candidates.isEmpty()) return@launch
            val results = ArrayList<ImportedCameraShot>(candidates.size)
            for (row in candidates) {
                if (!importedIds.add(row.id)) continue
                val sourceUri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, row.id)
                val ext = row.displayName.substringAfterLast('.', "jpg").lowercase(Locale.US)
                val isDng = ext == "dng" || row.mimeType.contains("dng", ignoreCase = true)
                val mime = if (isDng) "image/x-adobe-dng" else row.mimeType.ifBlank { "image/jpeg" }
                if (!shouldImport) {
                    results.add(ImportedCameraShot(row.id, row.displayName, sourceUri, mime, isDng))
                    continue
                }
                val scratch = File(context.cacheDir, "ingest_${row.id}.$ext")
                try {
                    val copied = context.contentResolver.openInputStream(sourceUri)?.use { input ->
                        scratch.outputStream().buffered().use { output -> input.copyTo(output) }
                        true
                    } ?: false
                    if (!copied || scratch.length() <= 0L) continue
                    val stem = row.displayName.substringBeforeLast('.').ifBlank { "IMG_${row.id}" }
                    val (exportedUri, exportedName) = exportHelper.saveAtomically(
                        sourceFile = scratch,
                        stem = stem,
                        extension = ext,
                        mimeType = mime,
                        target = target
                    )
                    if (shouldMove) {
                        runCatching { context.contentResolver.delete(sourceUri, null, null) }
                    }
                    results.add(ImportedCameraShot(row.id, exportedName, exportedUri, mime, isDng))
                } catch (_: Throwable) {
                    importedIds.remove(row.id)
                } finally {
                    scratch.delete()
                }
            }
            if (results.isNotEmpty()) {
                onShotsImported(results)
            }
        }
    }

    private fun registerObserverIfNeeded() {
        if (observer != null) return
        val obs = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                sweepNow()
            }
        }
        runCatching {
            context.contentResolver.registerContentObserver(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                true,
                obs
            )
            observer = obs
        }
    }

    private fun queryCandidates(handoffStartSec: Long): List<IngestMediaRow> {
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.IS_PENDING,
            MediaStore.Images.Media.SIZE
        )
        val rows = ArrayList<IngestMediaRow>()
        runCatching {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                "${MediaStore.Images.Media.DATE_ADDED} >= ? AND ${MediaStore.Images.Media.IS_PENDING} = 0",
                arrayOf(handoffStartSec.toString()),
                "${MediaStore.Images.Media.DATE_ADDED} ASC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
                val pendCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.IS_PENDING)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
                while (cursor.moveToNext()) {
                    rows.add(
                        IngestMediaRow(
                            id = cursor.getLong(idCol),
                            displayName = cursor.getString(nameCol).orEmpty(),
                            mimeType = cursor.getString(mimeCol).orEmpty(),
                            dateAddedSec = cursor.getLong(dateCol),
                            isPending = cursor.getInt(pendCol),
                            sizeBytes = cursor.getLong(sizeCol)
                        )
                    )
                }
            }
        }
        return SystemCameraIngestFilter.filterIngestCandidates(rows, handoffStartSec, importedIds)
    }
}
