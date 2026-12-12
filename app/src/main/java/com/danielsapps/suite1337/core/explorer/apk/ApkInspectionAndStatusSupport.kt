package com.danielsapps.suite1337.core.explorer.apk

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.viewers.ApkCertificateFormatter
import com.danielsapps.suite1337.core.explorer.viewers.ApkCertificateInfo
import com.danielsapps.suite1337.core.explorer.viewers.ApkPermissionEntry
import com.danielsapps.suite1337.core.storage.BoundedStreams
import com.danielsapps.suite1337.core.ui.UiText
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.zip.ZipFile
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

data class ApkInspectionSummary(
    val fileName: String,
    val fileSizeBytes: Long,
    val containerKind: ApkContainerKind,
    val packageName: String,
    val appLabel: String,
    val versionName: String,
    val versionCode: Long,
    val installedVersionName: String?,
    val installedVersionCode: Long?,
    val classification: ApkInstallClassification,
    val minSdkVersion: Int?,
    val targetSdkVersion: Int?,
    val nativeAudit: ApkNativeLibAudit,
    val splitPlan: SplitApkSelectionPlan?,
    val certificates: List<ApkCertificateInfo>,
    val installedCertSha256s: Set<String>,
    val permissions: List<ApkPermissionEntry>,
    val iconBitmap: Bitmap? = null
) {
    val isAbiCompatible: Boolean
        get() = nativeAudit.isAbiCompatible && splitPlan?.hasIncompatibleAbiOnly != true
}

data class PendingApkInstallRequest(
    val localFile: File,
    val summary: ApkInspectionSummary,
    val node: ExplorerNode?,
    val restartAfterUpdate: Boolean = true
)

sealed interface ApkSheetSessionState {
    data class Staging(
        val node: ExplorerNode?,
        val fileName: String,
        val bytesCopied: Long,
        val totalBytes: Long,
        val percent: Int,
        val speedBytesPerSec: Long,
        val autoInstallWhenReady: Boolean
    ) : ApkSheetSessionState

    data class Ready(
        val node: ExplorerNode?,
        val localFile: File,
        val summary: ApkInspectionSummary,
        val wasReusedFromCache: Boolean,
        val installPhase: ApkInstallPhase = ApkInstallPhase.IDLE,
        /** `0..100` while [installPhase] is [ApkInstallPhase.WRITING_SESSION]. */
        val stagingPercent: Int = 0,
        /** Default-ON "Restart app after update" switch (only meaningful for self-updates). */
        val restartAfterUpdate: Boolean = true,
        val installError: UiText? = null
    ) : ApkSheetSessionState {
        val isInstallingSession: Boolean get() = installPhase != ApkInstallPhase.IDLE
    }

    data class Error(
        val node: ExplorerNode?,
        val fileName: String,
        val error: UiText
    ) : ApkSheetSessionState
}

sealed interface ApkInstallEvent {
    data class Success(val packageName: String?) : ApkInstallEvent

    /** `STATUS_PENDING_USER_ACTION`: the Android installer confirmation dialog is being shown. */
    data object PendingUserAction : ApkInstallEvent
    data class Failure(val message: UiText) : ApkInstallEvent
}

object ApkInstallStatusBus {
    private val _events = MutableSharedFlow<ApkInstallEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<ApkInstallEvent> = _events.asSharedFlow()

    fun emit(event: ApkInstallEvent) {
        _events.tryEmit(event)
    }
}

/**
 * Local ZIP/APK/split-bundle manifest, certificate, permission, and 16 KB ELF alignment inspector.
 */
internal object ApkLocalPackageInspector {

    fun inspectLocalPackageFile(
        context: Context,
        stagingDir: File,
        localFile: File,
        displayName: String
    ): ApkInspectionSummary {
        if (!localFile.isFile || localFile.length() < 4L) {
            throw IOException("Package file is missing or corrupted.")
        }
        val header = localFile.inputStream().use { BoundedStreams.readPrefix(it, 4) }
        if (!ApkSplitBundlePlanner.hasValidZipLocalHeader(header)) {
            throw IOException("Invalid APK/ZIP header (expected PK\\x03\\x04).")
        }
        val containerKind = ApkSplitBundlePlanner.detectContainerKind(displayName)
        val supportedAbis = Build.SUPPORTED_ABIS.toList()
        if (!containerKind.isSplitBundle) {
            return inspectSingleApkFile(context, localFile, displayName, containerKind, supportedAbis, null)
        }
        ZipFile(localFile).use { zip ->
            val names = mutableListOf<String>()
            val en = zip.entries()
            while (en.hasMoreElements()) names += en.nextElement().name
            val manifestJson = zip.getEntry("manifest.json")?.let { entry ->
                zip.getInputStream(entry).use { String(BoundedStreams.readPrefix(it, 128 * 1024), StandardCharsets.UTF_8) }
            }
            val plan = ApkSplitBundlePlanner.planSplitApkSelection(names, supportedAbis, manifestJson, displayName)
            val baseName = plan.baseEntryName ?: throw IOException("Split bundle has no base APK entry.")
            val probeDir = File(stagingDir, ".probe_${UUID.randomUUID()}").apply { mkdirs() }
            try {
                val baseProbe = File(probeDir, "base.apk")
                zip.getEntry(baseName)?.let { e ->
                    zip.getInputStream(e).use { inp -> FileOutputStream(baseProbe).use { out -> inp.copyTo(out, 64 * 1024) } }
                } ?: throw IOException("Missing base APK inside bundle: $baseName")
                val audits = mutableListOf(ApkSplitBundlePlanner.scanApkNativeLibsAndAlignment(baseProbe, supportedAbis))
                plan.selectedApkEntries.filter { it != baseName }.forEachIndexed { idx, splitEntry ->
                    val splitProbe = File(probeDir, "split_$idx.apk")
                    runCatching {
                        zip.getEntry(splitEntry)?.let { e ->
                            zip.getInputStream(e).use { inp -> FileOutputStream(splitProbe).use { out -> inp.copyTo(out, 64 * 1024) } }
                        }
                        audits += ApkSplitBundlePlanner.scanApkNativeLibsAndAlignment(splitProbe, supportedAbis)
                    }
                    runCatching { splitProbe.delete() }
                }
                val baseSummary = inspectSingleApkFile(context, baseProbe, displayName, containerKind, supportedAbis, plan)
                return baseSummary.copy(
                    fileSizeBytes = localFile.length(),
                    nativeAudit = ApkSplitBundlePlanner.mergeNativeAudits(audits, supportedAbis)
                )
            } finally {
                runCatching { probeDir.deleteRecursively() }
            }
        }
    }

    private fun inspectSingleApkFile(
        context: Context,
        apkFile: File,
        displayName: String,
        containerKind: ApkContainerKind,
        supportedAbis: List<String>,
        splitPlan: SplitApkSelectionPlan?
    ): ApkInspectionSummary {
        val pm = context.packageManager
        val flags = PackageManager.GET_PERMISSIONS or
            PackageManager.GET_SIGNING_CERTIFICATES or
            PackageManager.GET_META_DATA
        val pkgInfo: PackageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
        } ?: throw IOException("Unable to read AndroidManifest.xml inside $displayName.")

        val appInfo = pkgInfo.applicationInfo
        appInfo?.sourceDir = apkFile.absolutePath
        appInfo?.publicSourceDir = apkFile.absolutePath
        val appLabel = runCatching { appInfo?.let { pm.getApplicationLabel(it).toString() } }
            .getOrNull()?.takeIf { it.isNotBlank() } ?: displayName
        val iconBmp = runCatching { appInfo?.let { drawableToBitmap(pm.getApplicationIcon(it)) } }.getOrNull()
        val certs = extractSigningCerts(pkgInfo)
        val perms = pkgInfo.requestedPermissions.orEmpty().map { permName ->
            val meta = runCatching { pm.getPermissionInfo(permName, 0) }.getOrNull()
            val prot = meta?.protection ?: PermissionInfo.PROTECTION_NORMAL
            val (label, resId) = when (prot) {
                PermissionInfo.PROTECTION_DANGEROUS -> "Runtime / Dangerous" to R.string.apk_perm_dangerous
                PermissionInfo.PROTECTION_SIGNATURE -> "Signature" to R.string.apk_perm_signature
                PermissionInfo.PROTECTION_SIGNATURE_OR_SYSTEM -> "Privileged / Signature" to R.string.apk_perm_privileged
                else -> "Normal" to R.string.apk_perm_normal
            }
            ApkPermissionEntry(permName, label, prot == PermissionInfo.PROTECTION_DANGEROUS, resId)
        }
        val pkgName = pkgInfo.packageName.orEmpty().ifBlank { "unknown.package" }
        val installedInfo = queryInstalledPackage(pm, pkgName)
        val installedCerts = installedInfo?.let { extractSigningCerts(it).map { c -> c.sha256 }.toSet() }.orEmpty()
        val archiveVersionCode = pkgInfo.longVersionCode
        val installedVersionCode = installedInfo?.longVersionCode
        val classification = ApkPackageComparison.classifyApkInstallComparison(
            archiveVersionCode = archiveVersionCode,
            archiveCertSha256s = certs.map { it.sha256 }.toSet(),
            installedVersionCode = installedVersionCode,
            installedCertSha256s = installedCerts
        )
        return ApkInspectionSummary(
            fileName = displayName,
            fileSizeBytes = apkFile.length(),
            containerKind = containerKind,
            packageName = pkgName,
            appLabel = appLabel,
            versionName = pkgInfo.versionName.orEmpty().ifBlank { "N/A" },
            versionCode = archiveVersionCode,
            installedVersionName = installedInfo?.versionName,
            installedVersionCode = installedVersionCode,
            classification = classification,
            minSdkVersion = appInfo?.minSdkVersion?.takeIf { it > 0 },
            targetSdkVersion = appInfo?.targetSdkVersion?.takeIf { it > 0 },
            nativeAudit = ApkSplitBundlePlanner.scanApkNativeLibsAndAlignment(apkFile, supportedAbis),
            splitPlan = splitPlan,
            certificates = certs,
            installedCertSha256s = installedCerts,
            permissions = perms,
            iconBitmap = iconBmp
        )
    }

    private fun queryInstalledPackage(pm: PackageManager, packageName: String): PackageInfo? = runCatching {
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, flags)
        }
    }.getOrNull()

    private fun extractSigningCerts(pkgInfo: PackageInfo): List<ApkCertificateInfo> {
        val signingInfo = pkgInfo.signingInfo ?: return emptyList()
        val sigs = signingInfo.apkContentsSigners?.takeIf { it.isNotEmpty() }
            ?: signingInfo.signingCertificateHistory
            ?: return emptyList()
        return sigs.flatMap { ApkCertificateFormatter.parseCertificates(it.toByteArray()) }
    }

    private fun drawableToBitmap(drawable: Drawable): Bitmap? {
        if (drawable is BitmapDrawable && drawable.bitmap != null) return drawable.bitmap
        val w = drawable.intrinsicWidth.coerceIn(48, 192)
        val h = drawable.intrinsicHeight.coerceIn(48, 192)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bmp
    }
}
