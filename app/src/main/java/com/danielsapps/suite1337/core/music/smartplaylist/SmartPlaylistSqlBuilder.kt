package com.danielsapps.suite1337.core.music.smartplaylist

import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery
import com.danielsapps.suite1337.core.music.library.MusicVisibilityScope
import com.danielsapps.suite1337.data.local.MusicTrackEntity
import java.util.Locale

data class BuiltSmartPlaylistQuery(
    val sql: String,
    val bindArgs: List<Any>,
    val requiresPostFilter: Boolean,
    val maxItems: Int?,
    val maxDurationMs: Long?,
    val visibilityScope: MusicVisibilityScope
) {
    fun toRoomQuery(): SupportSQLiteQuery = SimpleSQLiteQuery(sql, bindArgs.toTypedArray())
}

/**
 * Parameterized SQL builder for live Smart Playlists with strict `< 900` SQLite bind-parameter
 * safety and non-destructive [MusicVisibilityScope] enforcement.
 *
 * When a user's folder whitelist or hidden artist/album sets would push bind arguments past
 * [MAX_SAFE_BIND_PARAMS] (`850`), those excess predicates safely defer to [applyPostFiltersAndCaps]
 * and the SQL `LIMIT` is omitted so caps apply accurately after post-filtering.
 */
object SmartPlaylistSqlBuilder {

    const val MAX_SAFE_BIND_PARAMS = 850
    private const val MS_PER_DAY = 86_400_000L

    fun build(
        spec: SmartPlaylistSpec,
        scope: MusicVisibilityScope,
        nowMs: Long = System.currentTimeMillis()
    ): BuiltSmartPlaylistQuery {
        val args = ArrayList<Any>()
        val scopeClauses = ArrayList<String>()
        var requiresPostFilter = false

        // 1. Hidden .nomedia isolation
        if (!scope.includeHiddenNomedia) {
            scopeClauses += "isHiddenNomedia = 0"
        }

        // 2. Source isolation (always excludes disabled / unconfigured remote servers)
        val allowedSources = scope.effectiveAllowedSources()
        if (allowedSources.isEmpty()) {
            scopeClauses += "1 = 0"
        } else if (allowedSources.size + 1 <= remainingBudget(args)) {
            val allowNavidromePrefix = allowedSources.any { it.equals("navidrome", ignoreCase = true) }
            val placeholders = allowedSources.joinToString(",") { "?" }
            if (allowNavidromePrefix) {
                scopeClauses += "(LOWER(sourceType) IN ($placeholders) OR LOWER(sourceType) LIKE ?)"
                allowedSources.forEach { args += it.lowercase(Locale.US) }
                args += "navidrome:%"
            } else {
                scopeClauses += "LOWER(sourceType) IN ($placeholders)"
                allowedSources.forEach { args += it.lowercase(Locale.US) }
            }
        } else {
            requiresPostFilter = true
        }

        // 3. Folder bucket whitelist (only pushed into SQL when it fits strictly below 850 bind params)
        if (scope.allowedFolderBuckets.isNotEmpty()) {
            if (scope.allowedFolderBuckets.size + 16 <= remainingBudget(args)) {
                val placeholders = scope.allowedFolderBuckets.joinToString(",") { "?" }
                scopeClauses += "folderBucketId IN ($placeholders)"
                scope.allowedFolderBuckets.forEach { args += it }
            } else {
                requiresPostFilter = true
            }
        }

        // 4. Hidden artists (non-destructive)
        if (scope.hiddenArtists.isNotEmpty()) {
            val needed = scope.hiddenArtists.size * 2
            if (needed + 16 <= remainingBudget(args)) {
                val placeholders = scope.hiddenArtists.joinToString(",") { "?" }
                scopeClauses += "LOWER(artist) NOT IN ($placeholders)"
                scope.hiddenArtists.forEach { args += it.trim().lowercase(Locale.ROOT) }
                scopeClauses += "LOWER(albumArtist) NOT IN ($placeholders)"
                scope.hiddenArtists.forEach { args += it.trim().lowercase(Locale.ROOT) }
            } else {
                requiresPostFilter = true
            }
        }

        // 5. Hidden albums (composite artist + album keys)
        if (scope.hiddenAlbums.isNotEmpty()) {
            val parsedPairs = scope.hiddenAlbums.mapNotNull { key ->
                val (artist, album) = MusicVisibilityScope.parseAlbumKey(key)
                if (album.isBlank()) null else artist.trim().lowercase(Locale.ROOT) to album.trim().lowercase(Locale.ROOT)
            }
            if (parsedPairs.isNotEmpty()) {
                val needed = parsedPairs.size * 3
                if (needed + 16 <= remainingBudget(args)) {
                    for ((artistLower, albumLower) in parsedPairs) {
                        if (artistLower.isEmpty()) {
                            scopeClauses += "LOWER(album) != ?"
                            args += albumLower
                        } else {
                            scopeClauses += "NOT ((LOWER(albumArtist) = ? OR LOWER(artist) = ?) AND LOWER(album) = ?)"
                            args += artistLower
                            args += artistLower
                            args += albumLower
                        }
                    }
                } else {
                    requiresPostFilter = true
                }
            }
        }

        // 6. Special compound predicate for built-in Forgotten Gems
        val ruleClauses = ArrayList<String>()
        if (spec.id == BuiltInSmartPlaylists.ID_FORGOTTEN_GEMS) {
            val cutoffMs = nowMs - (30L * MS_PER_DAY)
            scopeClauses += "(userRating >= ? OR isFavorite = 1 OR playCount >= ?)"
            args += 4
            args += 3
            scopeClauses += "(lastPlayedAtMs > 0 AND lastPlayedAtMs <= ?)"
            args += cutoffMs
        } else {
            for (rule in spec.rules) {
                val compiled = compileRule(rule, nowMs, args, remainingBudget(args))
                if (compiled != null) {
                    ruleClauses += compiled
                } else if (rule.field != SmartRuleField.FOLDER_BUCKET && rule.textValue.isNotBlank()) {
                    // Safety fallback when user rule alone would exceed budget
                    requiresPostFilter = true
                }
            }
        }

        val combinedClauses = ArrayList<String>(scopeClauses)
        if (ruleClauses.isNotEmpty()) {
            val joiner = if (spec.matchMode == SmartPlaylistMatchMode.ANY) " OR " else " AND "
            combinedClauses += "(" + ruleClauses.joinToString(joiner) + ")"
        }

        val maxItems = spec.maxItems?.takeIf { it > 0 }
        val maxDurationMs = spec.maxDurationMinutes?.takeIf { it > 0 }?.let { it * 60_000L }

        val sql = buildString {
            append("SELECT * FROM music_tracks")
            if (combinedClauses.isNotEmpty()) {
                append(" WHERE ")
                append(combinedClauses.joinToString(" AND "))
            }
            append(" ORDER BY ")
            append(spec.sortOrder.sqlOrderBy)
            if (maxItems != null && !requiresPostFilter && maxDurationMs == null && remainingBudget(args) >= 1) {
                append(" LIMIT ?")
                args += maxItems
            }
        }

        return BuiltSmartPlaylistQuery(
            sql = sql,
            bindArgs = args,
            requiresPostFilter = requiresPostFilter || maxDurationMs != null,
            maxItems = maxItems,
            maxDurationMs = maxDurationMs,
            visibilityScope = scope
        )
    }

    /**
     * Applies any deferred [MusicVisibilityScope] checks (when bind-parameter budget was reached),
     * [BuiltSmartPlaylistQuery.maxItems], and [BuiltSmartPlaylistQuery.maxDurationMs].
     */
    fun applyPostFiltersAndCaps(
        rows: List<MusicTrackEntity>,
        built: BuiltSmartPlaylistQuery
    ): List<MusicTrackEntity> {
        if (rows.isEmpty()) return emptyList()
        val maxItems = built.maxItems
        val maxDurationMs = built.maxDurationMs
        if (!built.requiresPostFilter && (maxItems == null || rows.size <= maxItems)) {
            return rows
        }
        val out = ArrayList<MusicTrackEntity>(minOf(rows.size, maxItems ?: rows.size))
        var runningDurationMs = 0L
        for (track in rows) {
            if (built.requiresPostFilter && !built.visibilityScope.matches(track)) continue
            if (maxItems != null && out.size >= maxItems) break
            if (maxDurationMs != null) {
                val nextDur = runningDurationMs + track.durationMs.coerceAtLeast(0L)
                if (out.isNotEmpty() && nextDur > maxDurationMs) break
                runningDurationMs = nextDur
            }
            out += track
        }
        return out
    }

    private fun compileRule(
        rule: SmartPlaylistRule,
        nowMs: Long,
        args: MutableList<Any>,
        budget: Int
    ): String? {
        if (budget < 4) return null
        return when (rule.field) {
            SmartRuleField.ARTIST -> compileTextClause("(artist", rule, args, alsoColumn = "albumArtist")
            SmartRuleField.ALBUM -> compileTextClause("album", rule, args)
            SmartRuleField.GENRE -> compileTextClause("genre", rule, args)
            SmartRuleField.FOLDER_BUCKET -> compileTextClause("(folderBucketName", rule, args, alsoColumn = "folderBucketId")
            SmartRuleField.YEAR -> compileNumericClause("year", rule.operator, rule.numberA, rule.numberB, args)
            SmartRuleField.RATING -> compileNumericClause("userRating", rule.operator, rule.numberA.coerceIn(0, 5), rule.numberB.coerceIn(0, 5), args)
            SmartRuleField.PLAY_COUNT -> compileNumericClause("playCount", rule.operator, rule.numberA.coerceAtLeast(0), rule.numberB.coerceAtLeast(0), args)
            SmartRuleField.SKIP_COUNT -> compileNumericClause("skipCount", rule.operator, rule.numberA.coerceAtLeast(0), rule.numberB.coerceAtLeast(0), args)
            SmartRuleField.BITRATE_KBPS -> compileNumericClause("bitrateKbps", rule.operator, rule.numberA.coerceAtLeast(0), rule.numberB.coerceAtLeast(0), args)
            SmartRuleField.DURATION_SEC -> compileNumericClause("durationMs", rule.operator, rule.numberA.coerceAtLeast(0) * 1000L, rule.numberB.coerceAtLeast(0) * 1000L, args)
            SmartRuleField.FAVORITE -> when (rule.operator) {
                SmartRuleOperator.IS_FALSE -> "isFavorite = 0"
                else -> "isFavorite = 1"
            }
            SmartRuleField.LAST_PLAYED_DAYS -> {
                val days = rule.numberA.coerceAtLeast(0L)
                val cutoff = nowMs - (days * MS_PER_DAY)
                when (rule.operator) {
                    SmartRuleOperator.IS_NEVER -> "lastPlayedAtMs = 0"
                    SmartRuleOperator.NOT_WITHIN_LAST_DAYS -> {
                        args += cutoff
                        "(lastPlayedAtMs > 0 AND lastPlayedAtMs <= ?)"
                    }
                    else -> {
                        args += cutoff
                        "(lastPlayedAtMs > 0 AND lastPlayedAtMs >= ?)"
                    }
                }
            }
            SmartRuleField.FORMAT -> when (rule.operator) {
                SmartRuleOperator.IS_LOSSLESS -> {
                    val formats = MusicVisibilityScope.LOSSLESS_FORMATS
                    if (formats.size > budget) return null
                    val placeholders = formats.joinToString(",") { "?" }
                    formats.forEach { args += it }
                    "UPPER(format) IN ($placeholders)"
                }
                else -> compileTextClause("UPPER(format)", rule.copy(textValue = rule.textValue.uppercase(Locale.US)), args, lowerAlreadyApplied = true)
            }
            SmartRuleField.SOURCE_TYPE -> when (rule.operator) {
                SmartRuleOperator.IS_LOCAL -> {
                    args += MusicTrackEntity.SOURCE_LOCAL
                    "sourceType = ?"
                }
                SmartRuleOperator.IS_REMOTE -> {
                    args += MusicTrackEntity.SOURCE_LOCAL
                    "sourceType != ?"
                }
                else -> compileTextClause("sourceType", rule, args)
            }
        }
    }

    private fun compileTextClause(
        columnOrOpenParen: String,
        rule: SmartPlaylistRule,
        args: MutableList<Any>,
        alsoColumn: String? = null,
        lowerAlreadyApplied: Boolean = false
    ): String? {
        val raw = rule.textValue.trim()
        if (raw.isEmpty()) return null
        val escapedLike = raw
            .replace("\\", "\\\\")
            .replace("%", "\\%")
            .replace("_", "\\_")
        val value = if (lowerAlreadyApplied) raw else raw.lowercase(Locale.ROOT)
        val likeValue = if (lowerAlreadyApplied) escapedLike else escapedLike.lowercase(Locale.ROOT)
        val primaryCol = if (lowerAlreadyApplied) {
            columnOrOpenParen.removePrefix("(")
        } else {
            "LOWER(${columnOrOpenParen.removePrefix("(")})"
        }
        val secondaryCol = alsoColumn?.let {
            if (lowerAlreadyApplied) it else "LOWER($it)"
        }

        fun singlePredicate(col: String): Pair<String, String> = when (rule.operator) {
            SmartRuleOperator.CONTAINS -> "$col LIKE ? ESCAPE '\\'" to "%$likeValue%"
            SmartRuleOperator.NOT_CONTAINS -> "$col NOT LIKE ? ESCAPE '\\'" to "%$likeValue%"
            SmartRuleOperator.STARTS_WITH -> "$col LIKE ? ESCAPE '\\'" to "$likeValue%"
            SmartRuleOperator.NOT_EQUALS -> "$col != ?" to value
            else -> "$col = ?" to value
        }

        val (p1, a1) = singlePredicate(primaryCol)
        if (secondaryCol == null) {
            args += a1
            return p1
        }
        val (p2, a2) = singlePredicate(secondaryCol)
        args += a1
        args += a2
        val joiner = if (rule.operator == SmartRuleOperator.NOT_CONTAINS || rule.operator == SmartRuleOperator.NOT_EQUALS) {
            " AND "
        } else {
            " OR "
        }
        return "($p1$joiner$p2)"
    }

    private fun compileNumericClause(
        column: String,
        operator: SmartRuleOperator,
        numA: Long,
        numB: Long,
        args: MutableList<Any>
    ): String = when (operator) {
        SmartRuleOperator.GREATER_OR_EQUAL -> {
            args += numA
            "$column >= ?"
        }
        SmartRuleOperator.LESS_OR_EQUAL -> {
            args += numA
            "$column <= ?"
        }
        SmartRuleOperator.BETWEEN -> {
            val lo = minOf(numA, numB)
            val hi = maxOf(numA, numB)
            args += lo
            args += hi
            "$column BETWEEN ? AND ?"
        }
        else -> {
            args += numA
            "$column = ?"
        }
    }

    private fun remainingBudget(args: List<Any>): Int = (MAX_SAFE_BIND_PARAMS - args.size).coerceAtLeast(0)
}
