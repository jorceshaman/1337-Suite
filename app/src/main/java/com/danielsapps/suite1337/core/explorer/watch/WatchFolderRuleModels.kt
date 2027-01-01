package com.danielsapps.suite1337.core.explorer.watch

import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import java.util.Locale
import java.util.UUID

enum class WatchFolderAction {
    CONVERT_FORMAT,
    STRIP_EXIF_GPS,
    COMPRESS_ARCHIVE,
    SORT_TO_SUBFOLDER;

    companion object {
        fun fromStored(raw: String?): WatchFolderAction =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: SORT_TO_SUBFOLDER
    }
}

data class WatchFolderRule(
    val id: String = "wf_${UUID.randomUUID().toString().replace("-", "").take(12)}",
    val name: String,
    val watchedDirPath: String,
    val enabled: Boolean = true,
    val globPattern: String = "*",
    val action: WatchFolderAction = WatchFolderAction.SORT_TO_SUBFOLDER,
    val targetFormat: String = "webp",
    val outputDirPath: String = "",
    val sortTemplate: String = "{category}/{yyyy-mm}",
    val debounceSeconds: Int = 5,
    val deleteSourceAfterSuccess: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
    val lastRunAtMs: Long = 0L
)

object WatchFolderRuleCodec {

    fun encodeRulesJson(rules: List<WatchFolderRule>): String {
        val root = ImmichJson.obj(
            "schema" to 1,
            "rules" to ImmichJson.arr(rules.map { r ->
                ImmichJson.obj(
                    "id" to r.id,
                    "name" to r.name,
                    "watchedDirPath" to r.watchedDirPath,
                    "enabled" to r.enabled,
                    "globPattern" to r.globPattern,
                    "action" to r.action.name,
                    "targetFormat" to r.targetFormat,
                    "outputDirPath" to r.outputDirPath,
                    "sortTemplate" to r.sortTemplate,
                    "debounceSeconds" to r.debounceSeconds,
                    "deleteSourceAfterSuccess" to r.deleteSourceAfterSuccess,
                    "createdAtMs" to r.createdAtMs,
                    "lastRunAtMs" to r.lastRunAtMs
                )
            })
        )
        return ImmichJson.stringify(root)
    }

    fun decodeRulesJson(rawJson: String): List<WatchFolderRule> {
        if (rawJson.isBlank()) return emptyList()
        val arr = ImmichJson.parseObjectOrNull(rawJson)?.array("rules") ?: return emptyList()
        return arr.objects().mapNotNull { o ->
            val dir = o.nonBlankString("watchedDirPath") ?: return@mapNotNull null
            val id = o.nonBlankString("id") ?: "wf_${UUID.randomUUID().toString().replace("-", "").take(12)}"
            WatchFolderRule(
                id = id,
                name = o.nonBlankString("name") ?: dir.substringAfterLast('/'),
                watchedDirPath = dir,
                enabled = o.boolean("enabled") ?: true,
                globPattern = o.nonBlankString("globPattern") ?: "*",
                action = WatchFolderAction.fromStored(o.string("action")),
                targetFormat = o.nonBlankString("targetFormat")?.lowercase(Locale.US) ?: "webp",
                outputDirPath = o.string("outputDirPath").orEmpty(),
                sortTemplate = o.nonBlankString("sortTemplate") ?: "{category}/{yyyy-mm}",
                debounceSeconds = (o.int("debounceSeconds") ?: 5).coerceIn(1, 300),
                deleteSourceAfterSuccess = o.boolean("deleteSourceAfterSuccess") ?: false,
                createdAtMs = o.long("createdAtMs") ?: 0L,
                lastRunAtMs = o.long("lastRunAtMs") ?: 0L
            )
        }
    }

    /**
     * Matches [fileName] against one or more `;` or `,`-separated case-insensitive glob patterns
     * supporting `*` and `?` wildcards (e.g. `*.jpg; *.jpeg, shot_?.png`).
     */
    fun matchesGlob(fileName: String, rawPattern: String): Boolean {
        val cleanName = fileName.trim()
        if (cleanName.isEmpty()) return false
        val tokens = rawPattern.split(';', ',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (tokens.isEmpty() || tokens.any { it == "*" || it == "*.*" }) return true
        val lowerName = cleanName.lowercase(Locale.US)
        return tokens.any { glob ->
            globToRegex(glob.lowercase(Locale.US)).matches(lowerName)
        }
    }

    private fun globToRegex(glob: String): Regex {
        val sb = StringBuilder(glob.length + 8)
        sb.append('^')
        for (ch in glob) {
            when (ch) {
                '*' -> sb.append(".*")
                '?' -> sb.append('.')
                '.', '(', ')', '+', '|', '^', '$', '@', '%', '[', ']', '{', '}', '\\' -> {
                    sb.append('\\').append(ch)
                }
                else -> sb.append(ch)
            }
        }
        sb.append('$')
        return Regex(sb.toString())
    }
}
