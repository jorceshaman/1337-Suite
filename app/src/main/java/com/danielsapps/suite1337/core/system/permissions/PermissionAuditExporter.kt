package com.danielsapps.suite1337.core.system.permissions

import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.data.local.PermissionWatcherEventEntity
import java.io.File
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class PermissionAuditScope(
    val slug: String,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    APPS("apps", R.string.perm_pilot_export_scope_apps),
    PERMISSIONS("permissions", R.string.perm_pilot_export_scope_perms),
    WATCHER("watcher", R.string.perm_pilot_export_scope_watcher)
}

enum class PermissionAuditFormat(
    val extension: String,
    val mimeType: String,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    MARKDOWN("md", "text/markdown", R.string.perm_pilot_export_format_md),
    CSV("csv", "text/csv", R.string.perm_pilot_export_format_csv),
    JSON("json", "application/json", R.string.perm_pilot_export_format_json)
}

/**
 * Pure-JVM `.md`, strict RFC 4180 `.csv`, and `.json` formatter for Permission Pilot audits,
 * paired with `ExportDestinationManager` & `FileProvider` share staging.
 */
object PermissionAuditFormatter {

    fun formatApps(
        apps: List<AppPermissionRecord>,
        format: PermissionAuditFormat,
        exportedAtMs: Long = System.currentTimeMillis()
    ): String = when (format) {
        PermissionAuditFormat.MARKDOWN -> formatAppsMarkdown(apps, exportedAtMs)
        PermissionAuditFormat.CSV -> formatAppsCsv(apps)
        PermissionAuditFormat.JSON -> formatAppsJson(apps, exportedAtMs)
    }

    fun formatPermissions(
        groups: List<PermissionCatalogGroup>,
        format: PermissionAuditFormat,
        exportedAtMs: Long = System.currentTimeMillis()
    ): String = when (format) {
        PermissionAuditFormat.MARKDOWN -> formatPermissionsMarkdown(groups, exportedAtMs)
        PermissionAuditFormat.CSV -> formatPermissionsCsv(groups)
        PermissionAuditFormat.JSON -> formatPermissionsJson(groups, exportedAtMs)
    }

    fun formatWatcher(
        events: List<PermissionWatcherEventEntity>,
        format: PermissionAuditFormat,
        exportedAtMs: Long = System.currentTimeMillis()
    ): String = when (format) {
        PermissionAuditFormat.MARKDOWN -> formatWatcherMarkdown(events, exportedAtMs)
        PermissionAuditFormat.CSV -> formatWatcherCsv(events)
        PermissionAuditFormat.JSON -> formatWatcherJson(events, exportedAtMs)
    }

    private fun formatAppsMarkdown(apps: List<AppPermissionRecord>, exportedAtMs: Long): String = buildString {
        appendLine("# Permission Pilot — Apps Audit")
        appendLine()
        appendLine("- Exported (UTC): `${formatIsoUtc(exportedAtMs)}`")
        appendLine("- Total Apps: **${apps.size}**")
        appendLine()
        appendLine("| App | Package | Profile | Source | System | Target SDK | Sensitive Granted | Special Granted | Internet | LAN | SharedUID |")
        appendLine("| --- | --- | --- | --- | --- | ---: | ---: | ---: | --- | --- | --- |")
        for (a in apps) {
            append("| ")
            append(escapeMdCell(a.appLabel)).append(" | `")
            append(escapeMdCell(a.packageName)).append("` | ")
            append(a.profileKind.name).append(" | ")
            append(a.installSource.name).append(" | ")
            append(if (a.isSystemApp) "Yes" else "No").append(" | ")
            append(a.targetSdkVersion).append(" | ")
            append(a.grantedSensitiveCount).append(" | ")
            append(a.grantedSpecialAccessCount).append(" | ")
            append(if (a.hasInternetPermission) "Yes" else "No").append(" | ")
            append(if (a.hasLocalNetworkPermission) "Yes" else "No").append(" | ")
            append(escapeMdCell(a.sharedUserId.orEmpty().ifBlank { "-" })).appendLine(" |")
        }
    }

    private fun formatAppsCsv(apps: List<AppPermissionRecord>): String = buildString {
        appendCsvRow(
            "app_label", "package_name", "version_name", "version_code", "profile",
            "install_source", "installer", "is_system", "min_sdk", "target_sdk",
            "granted_sensitive_count", "granted_special_count", "has_internet",
            "has_local_network", "uses_cleartext", "battery_unrestricted",
            "shared_user_id", "granted_permissions", "granted_special_access"
        )
        for (a in apps) {
            val grantedPerms = a.requestedPermissions.filter { it.isGranted }.joinToString(";") { it.name }
            val grantedSpecial = a.specialAccesses
                .filter { it.state == SpecialAccessGrantState.GRANTED }
                .joinToString(";") { it.kind.name }
            appendCsvRow(
                a.appLabel, a.packageName, a.versionName, a.versionCode.toString(),
                a.profileKind.name, a.installSource.name, a.installerPackageName.orEmpty(),
                a.isSystemApp.toString(), a.minSdkVersion.toString(), a.targetSdkVersion.toString(),
                a.grantedSensitiveCount.toString(), a.grantedSpecialAccessCount.toString(),
                a.hasInternetPermission.toString(), a.hasLocalNetworkPermission.toString(),
                a.usesCleartextTraffic.toString(), a.isBatteryUnrestricted.toString(),
                a.sharedUserId.orEmpty(), grantedPerms, grantedSpecial
            )
        }
    }

    private fun formatAppsJson(apps: List<AppPermissionRecord>, exportedAtMs: Long): String = buildString {
        append("{\n")
        append("  \"scope\": \"apps\",\n")
        append("  \"exportedAtUtc\": ").append(jsonString(formatIsoUtc(exportedAtMs))).append(",\n")
        append("  \"count\": ").append(apps.size).append(",\n")
        append("  \"apps\": [\n")
        apps.forEachIndexed { idx, a ->
            val grantedPerms = a.requestedPermissions.filter { it.isGranted }.map { it.name }
            val grantedSpecial = a.specialAccesses.filter { it.state == SpecialAccessGrantState.GRANTED }.map { it.kind.name }
            append("    {\n")
            append("      \"appLabel\": ").append(jsonString(a.appLabel)).append(",\n")
            append("      \"packageName\": ").append(jsonString(a.packageName)).append(",\n")
            append("      \"versionName\": ").append(jsonString(a.versionName)).append(",\n")
            append("      \"versionCode\": ").append(a.versionCode).append(",\n")
            append("      \"profile\": ").append(jsonString(a.profileKind.name)).append(",\n")
            append("      \"installSource\": ").append(jsonString(a.installSource.name)).append(",\n")
            append("      \"isSystemApp\": ").append(a.isSystemApp).append(",\n")
            append("      \"targetSdk\": ").append(a.targetSdkVersion).append(",\n")
            append("      \"hasInternet\": ").append(a.hasInternetPermission).append(",\n")
            append("      \"hasLocalNetwork\": ").append(a.hasLocalNetworkPermission).append(",\n")
            append("      \"usesCleartextTraffic\": ").append(a.usesCleartextTraffic).append(",\n")
            append("      \"batteryUnrestricted\": ").append(a.isBatteryUnrestricted).append(",\n")
            append("      \"sharedUserId\": ").append(if (a.sharedUserId != null) jsonString(a.sharedUserId) else "null").append(",\n")
            append("      \"grantedPermissions\": ").append(jsonStringArray(grantedPerms)).append(",\n")
            append("      \"grantedSpecialAccess\": ").append(jsonStringArray(grantedSpecial)).append("\n")
            append("    }").append(if (idx < apps.lastIndex) "," else "").append("\n")
        }
        append("  ]\n")
        append("}\n")
    }

    private fun formatPermissionsMarkdown(groups: List<PermissionCatalogGroup>, exportedAtMs: Long): String = buildString {
        appendLine("# Permission Pilot — Permissions Catalog")
        appendLine()
        appendLine("- Exported (UTC): `${formatIsoUtc(exportedAtMs)}`")
        appendLine()
        for (group in groups) {
            appendLine("## ${group.category.name}")
            appendLine()
            appendLine("| Permission | Dangerous | Custom | Granted (User/Sys) | Denied (User/Sys) |")
            appendLine("| --- | --- | --- | ---: | ---: |")
            for (e in group.entries) {
                append("| `").append(escapeMdCell(e.permissionName)).append("` | ")
                append(if (e.isDangerous) "Yes" else "No").append(" | ")
                append(if (e.isCustom) "Yes" else "No").append(" | ")
                append("${e.grantedUserCount}/${e.grantedSystemCount} | ")
                appendLine("${e.deniedUserCount}/${e.deniedSystemCount} |")
            }
            appendLine()
        }
    }

    private fun formatPermissionsCsv(groups: List<PermissionCatalogGroup>): String = buildString {
        appendCsvRow(
            "category", "permission", "is_dangerous", "is_custom",
            "granted_user", "granted_system", "denied_user", "denied_system",
            "granted_packages", "denied_packages"
        )
        for (group in groups) {
            for (e in group.entries) {
                appendCsvRow(
                    group.category.name, e.permissionName,
                    e.isDangerous.toString(), e.isCustom.toString(),
                    e.grantedUserCount.toString(), e.grantedSystemCount.toString(),
                    e.deniedUserCount.toString(), e.deniedSystemCount.toString(),
                    e.grantedApps.joinToString(";") { it.packageName },
                    e.deniedApps.joinToString(";") { it.packageName }
                )
            }
        }
    }

    private fun formatPermissionsJson(groups: List<PermissionCatalogGroup>, exportedAtMs: Long): String = buildString {
        val allEntries = groups.flatMap { g -> g.entries.map { g.category to it } }
        append("{\n")
        append("  \"scope\": \"permissions\",\n")
        append("  \"exportedAtUtc\": ").append(jsonString(formatIsoUtc(exportedAtMs))).append(",\n")
        append("  \"count\": ").append(allEntries.size).append(",\n")
        append("  \"permissions\": [\n")
        allEntries.forEachIndexed { idx, (cat, e) ->
            append("    {\n")
            append("      \"category\": ").append(jsonString(cat.name)).append(",\n")
            append("      \"permission\": ").append(jsonString(e.permissionName)).append(",\n")
            append("      \"isDangerous\": ").append(e.isDangerous).append(",\n")
            append("      \"isCustom\": ").append(e.isCustom).append(",\n")
            append("      \"grantedUser\": ").append(e.grantedUserCount).append(",\n")
            append("      \"grantedSystem\": ").append(e.grantedSystemCount).append(",\n")
            append("      \"deniedUser\": ").append(e.deniedUserCount).append(",\n")
            append("      \"deniedSystem\": ").append(e.deniedSystemCount).append(",\n")
            append("      \"grantedPackages\": ").append(jsonStringArray(e.grantedApps.map { it.packageName })).append(",\n")
            append("      \"deniedPackages\": ").append(jsonStringArray(e.deniedApps.map { it.packageName })).append("\n")
            append("    }").append(if (idx < allEntries.lastIndex) "," else "").append("\n")
        }
        append("  ]\n")
        append("}\n")
    }

    private fun formatWatcherMarkdown(events: List<PermissionWatcherEventEntity>, exportedAtMs: Long): String = buildString {
        appendLine("# Permission Pilot — Package Watcher Timeline")
        appendLine()
        appendLine("- Exported (UTC): `${formatIsoUtc(exportedAtMs)}`")
        appendLine("- Events: **${events.size}**")
        appendLine()
        appendLine("| Time (UTC) | Event | App | Package | Version | Added | Removed | Granted | Revoked |")
        appendLine("| --- | --- | --- | --- | --- | ---: | ---: | ---: | ---: |")
        for (ev in events) {
            val ver = when {
                ev.oldVersionName != null && ev.newVersionName != null && ev.oldVersionName != ev.newVersionName ->
                    "${ev.oldVersionName} -> ${ev.newVersionName}"
                else -> ev.newVersionName ?: ev.oldVersionName ?: "-"
            }
            val added = PermissionSnapshotDiffEngine.decodeSet(ev.addedPermsCsv).size
            val removed = PermissionSnapshotDiffEngine.decodeSet(ev.removedPermsCsv).size
            val granted = PermissionSnapshotDiffEngine.decodeSet(ev.grantedPermsCsv).size
            val revoked = PermissionSnapshotDiffEngine.decodeSet(ev.revokedPermsCsv).size
            append("| `").append(formatIsoUtc(ev.occurredAtMs)).append("` | ")
            append(ev.eventType).append(" | ")
            append(escapeMdCell(ev.appLabel)).append(" | `")
            append(escapeMdCell(ev.packageName)).append("` | ")
            append(escapeMdCell(ver)).append(" | ")
            append("+$added | -$removed | +$granted | -$revoked |\n")
        }
    }

    private fun formatWatcherCsv(events: List<PermissionWatcherEventEntity>): String = buildString {
        appendCsvRow(
            "occurred_at_utc", "event_type", "app_label", "package_name",
            "old_version", "new_version", "added_dangerous_count",
            "added_permissions", "removed_permissions", "granted_permissions", "revoked_permissions"
        )
        for (ev in events) {
            appendCsvRow(
                formatIsoUtc(ev.occurredAtMs), ev.eventType, ev.appLabel, ev.packageName,
                ev.oldVersionName.orEmpty(), ev.newVersionName.orEmpty(), ev.addedDangerousCount.toString(),
                ev.addedPermsCsv.replace('\n', ';'), ev.removedPermsCsv.replace('\n', ';'),
                ev.grantedPermsCsv.replace('\n', ';'), ev.revokedPermsCsv.replace('\n', ';')
            )
        }
    }

    private fun formatWatcherJson(events: List<PermissionWatcherEventEntity>, exportedAtMs: Long): String = buildString {
        append("{\n")
        append("  \"scope\": \"watcher\",\n")
        append("  \"exportedAtUtc\": ").append(jsonString(formatIsoUtc(exportedAtMs))).append(",\n")
        append("  \"count\": ").append(events.size).append(",\n")
        append("  \"events\": [\n")
        events.forEachIndexed { idx, ev ->
            append("    {\n")
            append("      \"occurredAtUtc\": ").append(jsonString(formatIsoUtc(ev.occurredAtMs))).append(",\n")
            append("      \"eventType\": ").append(jsonString(ev.eventType)).append(",\n")
            append("      \"appLabel\": ").append(jsonString(ev.appLabel)).append(",\n")
            append("      \"packageName\": ").append(jsonString(ev.packageName)).append(",\n")
            append("      \"oldVersionName\": ").append(ev.oldVersionName?.let(::jsonString) ?: "null").append(",\n")
            append("      \"newVersionName\": ").append(ev.newVersionName?.let(::jsonString) ?: "null").append(",\n")
            append("      \"addedDangerousCount\": ").append(ev.addedDangerousCount).append(",\n")
            append("      \"addedPermissions\": ").append(jsonStringArray(PermissionSnapshotDiffEngine.decodeSet(ev.addedPermsCsv).toList())).append(",\n")
            append("      \"removedPermissions\": ").append(jsonStringArray(PermissionSnapshotDiffEngine.decodeSet(ev.removedPermsCsv).toList())).append(",\n")
            append("      \"grantedPermissions\": ").append(jsonStringArray(PermissionSnapshotDiffEngine.decodeSet(ev.grantedPermsCsv).toList())).append(",\n")
            append("      \"revokedPermissions\": ").append(jsonStringArray(PermissionSnapshotDiffEngine.decodeSet(ev.revokedPermsCsv).toList())).append("\n")
            append("    }").append(if (idx < events.lastIndex) "," else "").append("\n")
        }
        append("  ]\n")
        append("}\n")
    }

    internal fun escapeCsvField(raw: String): String {
        val needsQuotes = raw.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        if (!needsQuotes) return raw
        return "\"" + raw.replace("\"", "\"\"") + "\""
    }

    private fun StringBuilder.appendCsvRow(vararg cols: String) {
        cols.forEachIndexed { idx, col ->
            if (idx > 0) append(',')
            append(escapeCsvField(col))
        }
        append("\r\n")
    }

    private fun escapeMdCell(raw: String): String =
        raw.replace("|", "\\|").replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ')

    internal fun jsonString(raw: String): String = buildString(raw.length + 2) {
        append('"')
        for (ch in raw) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) append(String.format(Locale.US, "\\u%04x", ch.code)) else append(ch)
            }
        }
        append('"')
    }

    private fun jsonStringArray(items: List<String>): String =
        items.joinToString(prefix = "[", postfix = "]", separator = ", ") { jsonString(it) }

    private fun formatIsoUtc(epochMs: Long): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date(epochMs))
    }
}

class PermissionAuditExporter(
    context: Context,
    private val exportDestinationManager: ExportDestinationManager
) {
    private val appContext = context.applicationContext

    suspend fun exportToDestination(
        scope: PermissionAuditScope,
        format: PermissionAuditFormat,
        content: String,
        explicitTargetUri: Uri? = null
    ): Pair<Uri, String> = withContext(Dispatchers.IO) {
        val fileName = buildFileName(scope, format)
        val tmpDir = File(appContext.cacheDir, STAGING_DIR_NAME).apply { if (!exists()) mkdirs() }
        pruneOldStaging(tmpDir)
        val tmpFile = File(tmpDir, fileName)
        tmpFile.writeText(content, StandardCharsets.UTF_8)
        val uri = exportDestinationManager.exportFile(
            sourceFile = tmpFile,
            extension = format.extension,
            mimeType = format.mimeType,
            filenameContext = ExportFilenameContext(
                originalName = fileName.substringBeforeLast('.'),
                tool = "permission_pilot"
            ),
            explicitTargetUri = explicitTargetUri,
            explicitRelativePath = "${Environment.DIRECTORY_DOWNLOADS}/${ExportDestinationManager.DEFAULT_APP_EXPORT_FOLDER}",
            useDirectDisplayName = fileName,
            notifyCompletionHooks = false
        )
        runCatching { tmpFile.delete() }
        uri to fileName
    }

    suspend fun stageForShare(
        scope: PermissionAuditScope,
        format: PermissionAuditFormat,
        content: String
    ): File = withContext(Dispatchers.IO) {
        val dir = File(appContext.cacheDir, STAGING_DIR_NAME).apply { if (!exists()) mkdirs() }
        pruneOldStaging(dir)
        val file = File(dir, buildFileName(scope, format))
        file.writeText(content, StandardCharsets.UTF_8)
        file
    }

    private fun buildFileName(scope: PermissionAuditScope, format: PermissionAuditFormat): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        return "permission_pilot_${scope.slug}_$stamp.${format.extension}"
    }

    private fun pruneOldStaging(dir: File, maxAgeMs: Long = 6L * 60L * 60L * 1000L) {
        val now = System.currentTimeMillis()
        dir.listFiles()?.forEach { f ->
            if (f.isFile && (now - f.lastModified()) > maxAgeMs) runCatching { f.delete() }
        }
    }

    companion object {
        private const val STAGING_DIR_NAME = "permission_audit_exports"
    }
}
