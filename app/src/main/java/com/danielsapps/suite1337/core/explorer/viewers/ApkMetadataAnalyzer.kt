package com.danielsapps.suite1337.core.explorer.viewers

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.zip.ZipFile

data class ApkPermissionEntry(
    val name: String,
    val protectionLabel: String,
    val isDangerous: Boolean,
    @param:StringRes @get:StringRes val protectionLabelRes: Int = resolveProtectionLabelRes(protectionLabel)
)

@StringRes
private fun resolveProtectionLabelRes(label: String): Int = when {
    label.contains("Dangerous", ignoreCase = true) -> R.string.apk_perm_dangerous
    label.contains("Privileged", ignoreCase = true) -> R.string.apk_perm_privileged
    label.contains("Signature", ignoreCase = true) -> R.string.apk_perm_signature
    else -> R.string.apk_perm_normal
}

data class ApkCertificateInfo(
    val subject: String,
    val issuer: String,
    val serialHex: String,
    val validFromMs: Long,
    val validUntilMs: Long,
    val sha256: String,
    val sha1: String,
    val md5: String
)

data class ApkZipScanSummary(
    val nativeAbis: List<String>,
    val dexCount: Int,
    val entryCount: Int,
    val signatureFiles: List<String>
)

data class ApkMetadataReport(
    val fileName: String,
    val filePath: String,
    val fileSizeBytes: Long,
    val packageName: String,
    val appLabel: String,
    val versionName: String,
    val longVersionCode: Long,
    val minSdkVersion: Int?,
    val targetSdkVersion: Int?,
    val compileSdkVersion: Int?,
    val permissions: List<ApkPermissionEntry>,
    val nativeAbis: List<String>,
    val dexCount: Int,
    val entryCount: Int,
    val certificates: List<ApkCertificateInfo>,
    val iconBitmap: Bitmap? = null
)

/**
 * Pure-Kotlin / Java certificate fingerprint and APK ZIP central-directory inspector
 * testable directly on the JVM alongside Android's `PackageManager.getPackageArchiveInfo`.
 */
object ApkCertificateFormatter {

    fun formatColonHex(bytes: ByteArray): String =
        bytes.joinToString(":") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }

    fun digestColonHex(algorithm: String, inputBytes: ByteArray): String {
        val digest = MessageDigest.getInstance(algorithm).digest(inputBytes)
        return formatColonHex(digest)
    }

    fun parseCertificates(encodedBytes: ByteArray): List<ApkCertificateInfo> {
        val factory = CertificateFactory.getInstance("X.509")
        val certs = runCatching {
            factory.generateCertificates(ByteArrayInputStream(encodedBytes)).toList()
        }.getOrElse {
            listOfNotNull(runCatching { factory.generateCertificate(ByteArrayInputStream(encodedBytes)) }.getOrNull())
        }
        return certs.mapNotNull { cert ->
            val x509 = cert as? X509Certificate ?: return@mapNotNull null
            val raw = x509.encoded
            ApkCertificateInfo(
                subject = x509.subjectX500Principal?.name ?: "Unknown",
                issuer = x509.issuerX500Principal?.name ?: "Unknown",
                serialHex = x509.serialNumber?.toString(16)?.uppercase(Locale.US) ?: "",
                validFromMs = x509.notBefore?.time ?: 0L,
                validUntilMs = x509.notAfter?.time ?: 0L,
                sha256 = digestColonHex("SHA-256", raw),
                sha1 = digestColonHex("SHA-1", raw),
                md5 = digestColonHex("MD5", raw)
            )
        }
    }

    fun scanApkZipStructure(apkFile: File): ApkZipScanSummary {
        val abis = LinkedHashSet<String>()
        var dexCount = 0
        var entriesCount = 0
        val sigFiles = mutableListOf<String>()

        ZipFile(apkFile).use { zip ->
            val en = zip.entries()
            while (en.hasMoreElements()) {
                val entry = en.nextElement()
                entriesCount++
                val name = entry.name
                if (name.startsWith("lib/") && !entry.isDirectory) {
                    val parts = name.split('/')
                    if (parts.size >= 3 && parts[1].isNotBlank()) {
                        abis += parts[1]
                    }
                }
                if (name.startsWith("classes") && name.endsWith(".dex") && '/' !in name) {
                    dexCount++
                }
                if (name.startsWith("META-INF/") &&
                    (name.endsWith(".RSA", ignoreCase = true) ||
                        name.endsWith(".DSA", ignoreCase = true) ||
                        name.endsWith(".EC", ignoreCase = true))
                ) {
                    sigFiles += name
                }
            }
        }
        return ApkZipScanSummary(
            nativeAbis = abis.sorted(),
            dexCount = dexCount,
            entryCount = entriesCount,
            signatureFiles = sigFiles.sorted()
        )
    }
}

class ApkMetadataAnalyzer(
    private val context: Context,
    private val mountRegistry: MountRegistry
) {

    suspend fun inspect(node: ExplorerNode): ApkMetadataReport = withContext(Dispatchers.IO) {
        val fs = mountRegistry.getFileSystem(node.mountId)
            ?: throw IOException("Storage mount unavailable: ${node.mountId}")

        var stagedTemp: File? = null
        val localApkFile: File = if (fs.providerType == ExplorerProviderType.LOCAL_DIRECT) {
            File(ExplorerPathUtils.normalizePath(node.path))
        } else {
            val cacheDir = File(context.cacheDir, "explorer_staging").apply { mkdirs() }
            val temp = File.createTempFile("apk_inspect_", ".apk", cacheDir)
            stagedTemp = temp
            fs.openInputStream(node.path).use { input ->
                FileOutputStream(temp).use { output ->
                    input.copyTo(output, 64 * 1024)
                }
            }
            temp
        }

        try {
            if (!localApkFile.exists()) {
                throw IOException("APK file not found: ${node.path}")
            }
            val zipSummary = runCatching { ApkCertificateFormatter.scanApkZipStructure(localApkFile) }
                .getOrDefault(ApkZipScanSummary(emptyList(), 0, 0, emptyList()))

            val pm = context.packageManager
            val flags = PackageManager.GET_PERMISSIONS or
                PackageManager.GET_SIGNING_CERTIFICATES or
                PackageManager.GET_META_DATA

            val pkgInfo: PackageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(
                    localApkFile.absolutePath,
                    PackageManager.PackageInfoFlags.of(flags.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageArchiveInfo(localApkFile.absolutePath, flags)
            } ?: throw IOException("Unable to parse AndroidManifest.xml inside ${node.name}.")

            val appInfo = pkgInfo.applicationInfo
            appInfo?.sourceDir = localApkFile.absolutePath
            appInfo?.publicSourceDir = localApkFile.absolutePath

            val appLabel = runCatching {
                appInfo?.let { pm.getApplicationLabel(it)?.toString() }
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: node.name

            val iconBitmap = runCatching {
                appInfo?.let { drawableToBitmap(pm.getApplicationIcon(it)) }
            }.getOrNull()

            val requestedPerms = pkgInfo.requestedPermissions.orEmpty().map { permName ->
                val permMeta = runCatching { pm.getPermissionInfo(permName, 0) }.getOrNull()
                val baseProt = permMeta?.protection ?: PermissionInfo.PROTECTION_NORMAL
                buildPermissionEntry(permName, baseProt)
            }

            val certificates = extractSigningCertificates(pkgInfo, localApkFile, zipSummary.signatureFiles)

            val compileSdk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                appInfo?.compileSdkVersion?.takeIf { it > 0 }
            } else {
                null
            }

            ApkMetadataReport(
                fileName = node.name,
                filePath = node.path,
                fileSizeBytes = localApkFile.length().coerceAtLeast(node.sizeBytes),
                packageName = pkgInfo.packageName.orEmpty().ifBlank { "unknown.package" },
                appLabel = appLabel,
                versionName = pkgInfo.versionName.orEmpty().ifBlank { "N/A" },
                longVersionCode = pkgInfo.longVersionCode,
                minSdkVersion = appInfo?.minSdkVersion?.takeIf { it > 0 },
                targetSdkVersion = appInfo?.targetSdkVersion?.takeIf { it > 0 },
                compileSdkVersion = compileSdk,
                permissions = requestedPerms,
                nativeAbis = zipSummary.nativeAbis,
                dexCount = zipSummary.dexCount,
                entryCount = zipSummary.entryCount,
                certificates = certificates,
                iconBitmap = iconBitmap
            )
        } finally {
            stagedTemp?.let { runCatching { it.delete() } }
        }
    }

    suspend fun inspectUri(uri: Uri, fileName: String): ApkMetadataReport = withContext(Dispatchers.IO) {
        var stagedTemp: File? = null
        val localApkFile: File = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            File(uri.path!!)
        } else {
            val cacheDir = File(context.cacheDir, "explorer_staging").apply { mkdirs() }
            val temp = File.createTempFile("apk_uri_", ".apk", cacheDir)
            stagedTemp = temp
            val inStream = context.contentResolver.openInputStream(uri)
                ?: throw IOException("Unable to open APK file: $uri")
            inStream.use { input ->
                FileOutputStream(temp).use { output ->
                    input.copyTo(output, 64 * 1024)
                }
            }
            temp
        }

        try {
            inspectLocalApkFile(localApkFile, fileName, uri.toString())
        } finally {
            stagedTemp?.let { runCatching { it.delete() } }
        }
    }

    private fun inspectLocalApkFile(
        localApkFile: File,
        fileName: String,
        displayPath: String
    ): ApkMetadataReport {
        if (!localApkFile.exists()) {
            throw IOException("APK file not found: $displayPath")
        }
        val zipSummary = runCatching { ApkCertificateFormatter.scanApkZipStructure(localApkFile) }
            .getOrDefault(ApkZipScanSummary(emptyList(), 0, 0, emptyList()))

        val pm = context.packageManager
        val flags = PackageManager.GET_PERMISSIONS or
            PackageManager.GET_SIGNING_CERTIFICATES or
            PackageManager.GET_META_DATA

        val pkgInfo: PackageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(
                localApkFile.absolutePath,
                PackageManager.PackageInfoFlags.of(flags.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(localApkFile.absolutePath, flags)
        } ?: throw IOException("Unable to parse AndroidManifest.xml inside $fileName.")

        val appInfo = pkgInfo.applicationInfo
        appInfo?.sourceDir = localApkFile.absolutePath
        appInfo?.publicSourceDir = localApkFile.absolutePath

        val appLabel = runCatching {
            appInfo?.let { pm.getApplicationLabel(it).toString() }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: fileName

        val iconBitmap = runCatching {
            appInfo?.let { drawableToBitmap(pm.getApplicationIcon(it)) }
        }.getOrNull()

        val requestedPerms = pkgInfo.requestedPermissions.orEmpty().map { permName ->
            val permMeta = runCatching { pm.getPermissionInfo(permName, 0) }.getOrNull()
            val baseProt = permMeta?.protection ?: PermissionInfo.PROTECTION_NORMAL
            buildPermissionEntry(permName, baseProt)
        }

        val certificates = extractSigningCertificates(pkgInfo, localApkFile, zipSummary.signatureFiles)
        val compileSdk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            appInfo?.compileSdkVersion?.takeIf { it > 0 }
        } else {
            null
        }

        return ApkMetadataReport(
            fileName = fileName,
            filePath = displayPath,
            fileSizeBytes = localApkFile.length(),
            packageName = pkgInfo.packageName.orEmpty().ifBlank { "unknown.package" },
            appLabel = appLabel,
            versionName = pkgInfo.versionName.orEmpty().ifBlank { "N/A" },
            longVersionCode = pkgInfo.longVersionCode,
            minSdkVersion = appInfo?.minSdkVersion?.takeIf { it > 0 },
            targetSdkVersion = appInfo?.targetSdkVersion?.takeIf { it > 0 },
            compileSdkVersion = compileSdk,
            permissions = requestedPerms,
            nativeAbis = zipSummary.nativeAbis,
            dexCount = zipSummary.dexCount,
            entryCount = zipSummary.entryCount,
            certificates = certificates,
            iconBitmap = iconBitmap
        )
    }

    private fun buildPermissionEntry(permName: String, baseProt: Int): ApkPermissionEntry {
        val isDangerous = baseProt == PermissionInfo.PROTECTION_DANGEROUS
        val (label, labelRes) = when (baseProt) {
            PermissionInfo.PROTECTION_DANGEROUS -> "Runtime / Dangerous" to R.string.apk_perm_dangerous
            PermissionInfo.PROTECTION_SIGNATURE -> "Signature" to R.string.apk_perm_signature
            PermissionInfo.PROTECTION_SIGNATURE_OR_SYSTEM -> "Privileged / Signature" to R.string.apk_perm_privileged
            else -> "Normal" to R.string.apk_perm_normal
        }
        return ApkPermissionEntry(
            name = permName,
            protectionLabel = label,
            isDangerous = isDangerous,
            protectionLabelRes = labelRes
        )
    }

    private fun extractSigningCertificates(
        pkgInfo: PackageInfo,
        apkFile: File,
        signatureFiles: List<String>
    ): List<ApkCertificateInfo> {
        val signingInfo = pkgInfo.signingInfo
        val signatures = if (signingInfo != null) {
            signingInfo.apkContentsSigners?.takeIf { it.isNotEmpty() }
                ?: signingInfo.signingCertificateHistory
        } else {
            null
        }
        if (!signatures.isNullOrEmpty()) {
            val parsed = signatures.flatMap { sig ->
                ApkCertificateFormatter.parseCertificates(sig.toByteArray())
            }
            if (parsed.isNotEmpty()) return parsed
        }

        // Fallback: read PKCS#7 certificate block from META-INF/*.RSA|DSA|EC inside APK
        if (signatureFiles.isNotEmpty()) {
            runCatching {
                ZipFile(apkFile).use { zip ->
                    val parsed = mutableListOf<ApkCertificateInfo>()
                    for (sigPath in signatureFiles) {
                        val entry = zip.getEntry(sigPath) ?: continue
                        // PKCS#7 signature blocks are a few KiB; refuse crafted oversized entries.
                        if (entry.size !in 0L..MAX_SIGNATURE_BLOCK_BYTES.toLong()) continue
                        val bytes = zip.getInputStream(entry).use {
                            com.danielsapps.suite1337.core.storage.BoundedStreams.readPrefix(it, MAX_SIGNATURE_BLOCK_BYTES)
                        }
                        parsed += ApkCertificateFormatter.parseCertificates(bytes)
                    }
                    if (parsed.isNotEmpty()) return parsed
                }
            }
        }
        return emptyList()
    }

    private fun drawableToBitmap(drawable: Drawable): Bitmap? {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            return drawable.bitmap
        }
        val w = drawable.intrinsicWidth.coerceIn(48, 192)
        val h = drawable.intrinsicHeight.coerceIn(48, 192)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bmp
    }
}

/** PKCS#7 signature blocks are a few KiB; larger META-INF entries are treated as hostile and skipped. */
private const val MAX_SIGNATURE_BLOCK_BYTES: Int = 1024 * 1024
