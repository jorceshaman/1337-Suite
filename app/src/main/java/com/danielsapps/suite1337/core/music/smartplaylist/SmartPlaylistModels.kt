package com.danielsapps.suite1337.core.music.smartplaylist

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import java.util.UUID

enum class SmartPlaylistMatchMode(@param:StringRes @get:StringRes val labelRes: Int) {
    ALL(R.string.sp_editor_match_all),
    ANY(R.string.sp_editor_match_any)
}

enum class SmartRuleField(@param:StringRes @get:StringRes val labelRes: Int) {
    ARTIST(R.string.sp_field_artist),
    ALBUM(R.string.sp_field_album),
    GENRE(R.string.sp_field_genre),
    YEAR(R.string.sp_field_year),
    RATING(R.string.sp_field_rating),
    FAVORITE(R.string.sp_field_favorite),
    PLAY_COUNT(R.string.sp_field_play_count),
    SKIP_COUNT(R.string.sp_field_skip_count),
    LAST_PLAYED_DAYS(R.string.sp_field_last_played),
    FORMAT(R.string.sp_field_format),
    BITRATE_KBPS(R.string.sp_field_bitrate),
    DURATION_SEC(R.string.sp_field_duration),
    FOLDER_BUCKET(R.string.sp_field_folder),
    SOURCE_TYPE(R.string.sp_field_source)
}

enum class SmartRuleOperator(@param:StringRes @get:StringRes val labelRes: Int) {
    CONTAINS(R.string.sp_op_contains),
    NOT_CONTAINS(R.string.sp_op_not_contains),
    EQUALS(R.string.sp_op_equals),
    NOT_EQUALS(R.string.sp_op_not_equals),
    STARTS_WITH(R.string.sp_op_starts_with),
    GREATER_OR_EQUAL(R.string.sp_op_gte),
    LESS_OR_EQUAL(R.string.sp_op_lte),
    BETWEEN(R.string.sp_op_between),
    IS_TRUE(R.string.sp_op_is_true),
    IS_FALSE(R.string.sp_op_is_false),
    WITHIN_LAST_DAYS(R.string.sp_op_within_days),
    NOT_WITHIN_LAST_DAYS(R.string.sp_op_not_within_days),
    IS_NEVER(R.string.sp_op_is_never),
    IS_LOSSLESS(R.string.sp_op_is_lossless),
    IS_LOCAL(R.string.sp_op_is_local),
    IS_REMOTE(R.string.sp_op_is_remote);

    companion object {
        fun applicableOperatorsFor(field: SmartRuleField): List<SmartRuleOperator> = when (field) {
            SmartRuleField.ARTIST,
            SmartRuleField.ALBUM,
            SmartRuleField.GENRE,
            SmartRuleField.FOLDER_BUCKET -> listOf(CONTAINS, NOT_CONTAINS, EQUALS, NOT_EQUALS, STARTS_WITH)
            SmartRuleField.YEAR,
            SmartRuleField.RATING,
            SmartRuleField.PLAY_COUNT,
            SmartRuleField.SKIP_COUNT,
            SmartRuleField.BITRATE_KBPS,
            SmartRuleField.DURATION_SEC -> listOf(EQUALS, GREATER_OR_EQUAL, LESS_OR_EQUAL, BETWEEN)
            SmartRuleField.FAVORITE -> listOf(IS_TRUE, IS_FALSE)
            SmartRuleField.LAST_PLAYED_DAYS -> listOf(WITHIN_LAST_DAYS, NOT_WITHIN_LAST_DAYS, IS_NEVER)
            SmartRuleField.FORMAT -> listOf(IS_LOSSLESS, EQUALS, NOT_EQUALS, CONTAINS)
            SmartRuleField.SOURCE_TYPE -> listOf(IS_LOCAL, IS_REMOTE, EQUALS, NOT_EQUALS)
        }
    }
}

data class SmartPlaylistRule(
    val id: String = UUID.randomUUID().toString(),
    val field: SmartRuleField,
    val operator: SmartRuleOperator,
    val textValue: String = "",
    val numberA: Long = 0L,
    val numberB: Long = 0L
)

enum class SmartPlaylistSortOrder(
    @param:StringRes @get:StringRes val labelRes: Int,
    val sqlOrderBy: String
) {
    PLAY_COUNT_DESC(
        R.string.sp_sort_play_count_desc,
        "playCount DESC, lastPlayedAtMs DESC, title COLLATE NOCASE ASC"
    ),
    LAST_PLAYED_DESC(
        R.string.sp_sort_last_played_desc,
        "lastPlayedAtMs DESC, playCount DESC, title COLLATE NOCASE ASC"
    ),
    DATE_ADDED_DESC(
        R.string.sp_sort_date_added_desc,
        "dateAddedMs DESC, title COLLATE NOCASE ASC"
    ),
    RATING_DESC(
        R.string.sp_sort_rating_desc,
        "userRating DESC, isFavorite DESC, playCount DESC, title COLLATE NOCASE ASC"
    ),
    FORGOTTEN_GEMS(
        R.string.sp_sort_forgotten_gems,
        "userRating DESC, isFavorite DESC, lastPlayedAtMs ASC, playCount DESC"
    ),
    ARTIST_ALBUM_TRACK_ASC(
        R.string.sp_sort_artist_album_track,
        "artist COLLATE NOCASE ASC, album COLLATE NOCASE ASC, discNumber ASC, trackNumber ASC, title COLLATE NOCASE ASC"
    ),
    TITLE_ASC(
        R.string.sp_sort_title_asc,
        "title COLLATE NOCASE ASC, artist COLLATE NOCASE ASC"
    ),
    YEAR_DESC(
        R.string.sp_sort_year_desc,
        "year DESC, artist COLLATE NOCASE ASC, album COLLATE NOCASE ASC, discNumber ASC, trackNumber ASC"
    ),
    YEAR_ASC(
        R.string.sp_sort_year_asc,
        "CASE WHEN year > 0 THEN year ELSE 9999 END ASC, artist COLLATE NOCASE ASC, album COLLATE NOCASE ASC"
    ),
    BITRATE_DESC(
        R.string.sp_sort_bitrate_desc,
        "bitrateKbps DESC, sampleRateHz DESC, title COLLATE NOCASE ASC"
    ),
    DURATION_DESC(
        R.string.sp_sort_duration_desc,
        "durationMs DESC, title COLLATE NOCASE ASC"
    ),
    SKIP_COUNT_ASC(
        R.string.sp_sort_skip_count_asc,
        "skipCount ASC, playCount DESC, title COLLATE NOCASE ASC"
    )
}

data class SmartPlaylistSpec(
    val id: String,
    val name: String = "",
    @param:StringRes @get:StringRes val builtInTitleRes: Int? = null,
    @param:StringRes @get:StringRes val builtInDescRes: Int? = null,
    val isBuiltIn: Boolean = false,
    val matchMode: SmartPlaylistMatchMode = SmartPlaylistMatchMode.ALL,
    val rules: List<SmartPlaylistRule> = emptyList(),
    val sortOrder: SmartPlaylistSortOrder = SmartPlaylistSortOrder.PLAY_COUNT_DESC,
    val maxItems: Int? = null,
    val maxDurationMinutes: Int? = null
)

object BuiltInSmartPlaylists {
    const val ID_MOST_PLAYED = "builtin:most_played"
    const val ID_RECENTLY_PLAYED = "builtin:recently_played"
    const val ID_RECENTLY_ADDED = "builtin:recently_added"
    const val ID_TOP_RATED = "builtin:top_rated"
    const val ID_FAVORITES = "builtin:favorites"
    const val ID_NEVER_PLAYED = "builtin:never_played"
    const val ID_FORGOTTEN_GEMS = "builtin:forgotten_gems"
    const val ID_LOSSLESS_AUDIO = "builtin:lossless_audio"

    val all: List<SmartPlaylistSpec> = listOf(
        SmartPlaylistSpec(
            id = ID_MOST_PLAYED,
            builtInTitleRes = R.string.sp_builtin_most_played_title,
            builtInDescRes = R.string.sp_builtin_most_played_desc,
            isBuiltIn = true,
            matchMode = SmartPlaylistMatchMode.ALL,
            rules = listOf(
                SmartPlaylistRule(
                    id = "r_mp_1",
                    field = SmartRuleField.PLAY_COUNT,
                    operator = SmartRuleOperator.GREATER_OR_EQUAL,
                    numberA = 1L
                )
            ),
            sortOrder = SmartPlaylistSortOrder.PLAY_COUNT_DESC,
            maxItems = 100
        ),
        SmartPlaylistSpec(
            id = ID_RECENTLY_PLAYED,
            builtInTitleRes = R.string.sp_builtin_recently_played_title,
            builtInDescRes = R.string.sp_builtin_recently_played_desc,
            isBuiltIn = true,
            matchMode = SmartPlaylistMatchMode.ALL,
            rules = listOf(
                SmartPlaylistRule(
                    id = "r_rp_1",
                    field = SmartRuleField.LAST_PLAYED_DAYS,
                    operator = SmartRuleOperator.WITHIN_LAST_DAYS,
                    numberA = 90L
                )
            ),
            sortOrder = SmartPlaylistSortOrder.LAST_PLAYED_DESC,
            maxItems = 100
        ),
        SmartPlaylistSpec(
            id = ID_RECENTLY_ADDED,
            builtInTitleRes = R.string.sp_builtin_recently_added_title,
            builtInDescRes = R.string.sp_builtin_recently_added_desc,
            isBuiltIn = true,
            matchMode = SmartPlaylistMatchMode.ALL,
            rules = emptyList(),
            sortOrder = SmartPlaylistSortOrder.DATE_ADDED_DESC,
            maxItems = 100
        ),
        SmartPlaylistSpec(
            id = ID_TOP_RATED,
            builtInTitleRes = R.string.sp_builtin_top_rated_title,
            builtInDescRes = R.string.sp_builtin_top_rated_desc,
            isBuiltIn = true,
            matchMode = SmartPlaylistMatchMode.ALL,
            rules = listOf(
                SmartPlaylistRule(
                    id = "r_tr_1",
                    field = SmartRuleField.RATING,
                    operator = SmartRuleOperator.BETWEEN,
                    numberA = 4L,
                    numberB = 5L
                )
            ),
            sortOrder = SmartPlaylistSortOrder.RATING_DESC
        ),
        SmartPlaylistSpec(
            id = ID_FAVORITES,
            builtInTitleRes = R.string.sp_builtin_favorites_title,
            builtInDescRes = R.string.sp_builtin_favorites_desc,
            isBuiltIn = true,
            matchMode = SmartPlaylistMatchMode.ALL,
            rules = listOf(
                SmartPlaylistRule(
                    id = "r_fav_1",
                    field = SmartRuleField.FAVORITE,
                    operator = SmartRuleOperator.IS_TRUE
                )
            ),
            sortOrder = SmartPlaylistSortOrder.LAST_PLAYED_DESC
        ),
        SmartPlaylistSpec(
            id = ID_NEVER_PLAYED,
            builtInTitleRes = R.string.sp_builtin_never_played_title,
            builtInDescRes = R.string.sp_builtin_never_played_desc,
            isBuiltIn = true,
            matchMode = SmartPlaylistMatchMode.ALL,
            rules = listOf(
                SmartPlaylistRule(
                    id = "r_np_1",
                    field = SmartRuleField.PLAY_COUNT,
                    operator = SmartRuleOperator.EQUALS,
                    numberA = 0L
                )
            ),
            sortOrder = SmartPlaylistSortOrder.DATE_ADDED_DESC
        ),
        SmartPlaylistSpec(
            id = ID_FORGOTTEN_GEMS,
            builtInTitleRes = R.string.sp_builtin_forgotten_gems_title,
            builtInDescRes = R.string.sp_builtin_forgotten_gems_desc,
            isBuiltIn = true,
            matchMode = SmartPlaylistMatchMode.ALL,
            rules = listOf(
                SmartPlaylistRule(
                    id = "r_fg_1",
                    field = SmartRuleField.LAST_PLAYED_DAYS,
                    operator = SmartRuleOperator.NOT_WITHIN_LAST_DAYS,
                    numberA = 30L
                )
            ),
            sortOrder = SmartPlaylistSortOrder.FORGOTTEN_GEMS
        ),
        SmartPlaylistSpec(
            id = ID_LOSSLESS_AUDIO,
            builtInTitleRes = R.string.sp_builtin_lossless_title,
            builtInDescRes = R.string.sp_builtin_lossless_desc,
            isBuiltIn = true,
            matchMode = SmartPlaylistMatchMode.ALL,
            rules = listOf(
                SmartPlaylistRule(
                    id = "r_ll_1",
                    field = SmartRuleField.FORMAT,
                    operator = SmartRuleOperator.IS_LOSSLESS
                )
            ),
            sortOrder = SmartPlaylistSortOrder.ARTIST_ALBUM_TRACK_ASC
        )
    )
}

object SmartPlaylistJsonCodec {

    fun encode(spec: SmartPlaylistSpec): String {
        val root = ImmichJson.obj(
            "id" to spec.id,
            "name" to spec.name,
            "matchMode" to spec.matchMode.name,
            "sortOrder" to spec.sortOrder.name,
            "maxItems" to spec.maxItems,
            "maxDurationMinutes" to spec.maxDurationMinutes,
            "rules" to ImmichJson.arr(
                spec.rules.map { rule ->
                    ImmichJson.obj(
                        "id" to rule.id,
                        "field" to rule.field.name,
                        "operator" to rule.operator.name,
                        "textValue" to rule.textValue,
                        "numberA" to rule.numberA,
                        "numberB" to rule.numberB
                    )
                }
            )
        )
        return ImmichJson.stringify(root)
    }

    fun decode(rawJson: String, fallbackId: String, fallbackName: String): SmartPlaylistSpec? {
        val root = ImmichJson.parseObjectOrNull(rawJson) ?: return null
        val rules = root.array("rules")?.objects()?.mapNotNull(::decodeRule).orEmpty()
        val matchMode = root.string("matchMode")
            ?.let { runCatching { SmartPlaylistMatchMode.valueOf(it) }.getOrNull() }
            ?: SmartPlaylistMatchMode.ALL
        val sortOrder = root.string("sortOrder")
            ?.let { runCatching { SmartPlaylistSortOrder.valueOf(it) }.getOrNull() }
            ?: SmartPlaylistSortOrder.PLAY_COUNT_DESC
        return SmartPlaylistSpec(
            id = root.nonBlankString("id") ?: fallbackId,
            name = root.nonBlankString("name") ?: fallbackName,
            isBuiltIn = false,
            matchMode = matchMode,
            rules = rules,
            sortOrder = sortOrder,
            maxItems = root.int("maxItems")?.takeIf { it > 0 },
            maxDurationMinutes = root.int("maxDurationMinutes")?.takeIf { it > 0 }
        )
    }

    private fun decodeRule(obj: ImmichJsonObject): SmartPlaylistRule? {
        val field = obj.string("field")
            ?.let { runCatching { SmartRuleField.valueOf(it) }.getOrNull() }
            ?: return null
        val op = obj.string("operator")
            ?.let { runCatching { SmartRuleOperator.valueOf(it) }.getOrNull() }
            ?: return null
        return SmartPlaylistRule(
            id = obj.nonBlankString("id") ?: UUID.randomUUID().toString(),
            field = field,
            operator = op,
            textValue = obj.string("textValue").orEmpty(),
            numberA = obj.long("numberA") ?: 0L,
            numberB = obj.long("numberB") ?: 0L
        )
    }
}
