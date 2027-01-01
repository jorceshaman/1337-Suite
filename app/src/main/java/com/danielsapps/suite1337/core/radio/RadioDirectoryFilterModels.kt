package com.danielsapps.suite1337.core.radio

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.data.local.RadioStationEntity
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.random.Random

/**
 * Unified sort modes spanning both the remote `/json/stations/search` API (`CATALOG_OPTIONS`)
 * and local-first saved/Subsonic/imported station collections (`LOCAL_OPTIONS`).
 */
enum class RadioSortOption(
    @param:StringRes @get:StringRes val labelRes: Int,
    val apiOrder: String?,
    val apiReverse: Boolean,
    val isLocalOnly: Boolean = false
) {
    POPULARITY_CLICKS(R.string.radio_sort_popularity, apiOrder = "clickcount", apiReverse = true),
    COMMUNITY_VOTES(R.string.radio_sort_community_votes, apiOrder = "votes", apiReverse = true),
    TRENDING_NOW(R.string.radio_sort_trending, apiOrder = "clicktrend", apiReverse = true),
    HIGHEST_BITRATE(R.string.radio_sort_bitrate, apiOrder = "bitrate", apiReverse = true),
    RECENTLY_UPDATED(R.string.radio_sort_recently_updated, apiOrder = "changetimestamp", apiReverse = true),
    NAME_ASC(R.string.radio_sort_name_asc, apiOrder = "name", apiReverse = false),
    RANDOM_DISCOVER(R.string.radio_sort_random, apiOrder = "random", apiReverse = false),
    MY_STAR_RATING(R.string.radio_sort_my_rating, apiOrder = null, apiReverse = true, isLocalOnly = true),
    MY_PLAY_COUNT(R.string.radio_sort_my_plays, apiOrder = null, apiReverse = true, isLocalOnly = true);

    companion object {
        val CATALOG_OPTIONS: List<RadioSortOption> = entries.filter { !it.isLocalOnly }
        val LOCAL_OPTIONS: List<RadioSortOption> = entries

        fun fromApiOrder(rawOrder: String?): RadioSortOption =
            CATALOG_OPTIONS.firstOrNull { it.apiOrder.equals(rawOrder?.trim(), ignoreCase = true) }
                ?: POPULARITY_CLICKS
    }
}

data class RadioFacetOption(
    val name: String,
    val code: String = "",
    val stationCount: Int = 0
)

/**
 * Multi-facet station search filter mapped directly to RadioBrowser `/json/stations/search`
 * and shared identically by offline local-station filtering in [RadioLocalStationEvaluator].
 */
data class RadioSearchFilter(
    val query: String = "",
    val countryCode: String = "",
    val countryName: String = "",
    val stateRegion: String = "",
    val language: String = "",
    val tag: String = "",
    val tagList: List<String> = emptyList(),
    val codec: String = "",
    val bitrateMinKbps: Int = 0,
    val httpsOnly: Boolean = false,
    val order: String = "clickcount",
    val reverse: Boolean = true,
    val hideBroken: Boolean = true,
    val sortOption: RadioSortOption? = null
) {
    /** Normalized lowercase distinct genre tags, capped at [MAX_TAG_LIST_COUNT]. */
    val normalizedTags: List<String>
        get() {
            val source = if (tagList.isNotEmpty()) tagList else listOf(tag)
            return source.asSequence()
                .map { it.trim().lowercase(Locale.US) }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(MAX_TAG_LIST_COUNT)
                .toList()
        }

    val effectiveSortOption: RadioSortOption
        get() = sortOption ?: RadioSortOption.fromApiOrder(order)

    val effectiveOrder: String
        get() = sortOption?.apiOrder ?: order.trim().ifBlank { "clickcount" }

    val effectiveReverse: Boolean
        get() = sortOption?.apiReverse ?: reverse

    val hasAnyFacetFilter: Boolean
        get() = countryCode.isNotBlank() ||
            stateRegion.isNotBlank() ||
            language.isNotBlank() ||
            normalizedTags.isNotEmpty() ||
            codec.isNotBlank() ||
            bitrateMinKbps > 0 ||
            httpsOnly

    val activeFilterCount: Int
        get() {
            var count = 0
            if (countryCode.isNotBlank()) count++
            if (stateRegion.isNotBlank()) count++
            if (language.isNotBlank()) count++
            count += normalizedTags.size
            if (codec.isNotBlank()) count++
            if (bitrateMinKbps > 0) count++
            if (httpsOnly) count++
            return count
        }

    fun clearFacetsOnly(): RadioSearchFilter = copy(
        countryCode = "",
        countryName = "",
        stateRegion = "",
        language = "",
        tag = "",
        tagList = emptyList(),
        codec = "",
        bitrateMinKbps = 0,
        httpsOnly = false,
        hideBroken = true
    )

    fun toQueryParams(offset: Int = 0, limit: Int = DEFAULT_PAGE_SIZE): List<Pair<String, String>> = buildList {
        val cleanQuery = query.trim()
        if (cleanQuery.isNotEmpty()) add("name" to cleanQuery)
        val cc = countryCode.trim().uppercase(Locale.US)
        if (cc.isNotEmpty()) add("countrycode" to cc)
        val st = stateRegion.trim()
        if (st.isNotEmpty()) add("state" to st)
        val cleanTagList = tagList.asSequence()
            .map { it.trim().lowercase(Locale.US) }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_TAG_LIST_COUNT)
            .toList()
        if (cleanTagList.isNotEmpty()) {
            add("tagList" to cleanTagList.joinToString(","))
        } else {
            val singleTag = tag.trim().lowercase(Locale.US)
            if (singleTag.isNotEmpty()) add("tag" to singleTag)
        }
        val lang = language.trim()
        if (lang.isNotEmpty()) add("language" to lang)
        val cd = codec.trim()
        if (cd.isNotEmpty()) add("codec" to cd)
        if (bitrateMinKbps > 0) add("bitrateMin" to bitrateMinKbps.toString())
        if (httpsOnly) add("is_https" to "true")
        add("hidebroken" to hideBroken.toString())
        add("order" to effectiveOrder)
        add("reverse" to effectiveReverse.toString())
        add("offset" to offset.coerceAtLeast(0).toString())
        add("limit" to limit.coerceIn(1, MAX_PAGE_SIZE).toString())
    }

    companion object {
        const val DEFAULT_PAGE_SIZE = 60
        const val MAX_PAGE_SIZE = 200
        const val MAX_TAG_LIST_COUNT = 3
        val SUPPORTED_CODECS: List<String> = listOf("MP3", "AAC", "AAC+", "OGG", "OPUS", "FLAC")
        val BITRATE_MIN_OPTIONS: List<Int> = listOf(0, 64, 128, 192, 320)
    }
}

data class RadioVoteResponse(
    val ok: Boolean,
    val message: String = ""
)

sealed interface RadioUpvoteResult {
    data class Success(val stationUuid: String, val votedAtMs: Long) : RadioUpvoteResult
    data class Cooldown(val remainingMs: Long) : RadioUpvoteResult
    data class Failed(val message: String) : RadioUpvoteResult
}

object RadioUpvoteCooldownPolicy {
    const val COOLDOWN_MS: Long = 10L * 60L * 1000L

    fun remainingCooldownMs(lastVotedAtMs: Long, nowMs: Long): Long {
        if (lastVotedAtMs <= 0L) return 0L
        val elapsed = nowMs - lastVotedAtMs
        if (elapsed < 0L) return 0L
        return (COOLDOWN_MS - elapsed).coerceAtLeast(0L)
    }

    fun canVote(lastVotedAtMs: Long, nowMs: Long): Boolean =
        remainingCooldownMs(lastVotedAtMs, nowMs) == 0L
}

object RadioFacetCatalogSupport {
    const val CACHE_TTL_MS: Long = 24L * 60L * 60L * 1000L

    /**
     * Pins the user's locale country (ISO 3166-1 alpha-2) at index 0 for 1-tap "My Country"
     * browsing while keeping all remaining countries in their original descending-count order.
     */
    fun pinMyCountry(
        countries: List<RadioFacetOption>,
        localeCountryCode: String = Locale.getDefault().country
    ): List<RadioFacetOption> {
        val target = localeCountryCode.trim().uppercase(Locale.US)
        if (target.length != 2 || countries.isEmpty()) return countries
        val idx = countries.indexOfFirst { it.code.trim().uppercase(Locale.US) == target }
        if (idx <= 0) return countries
        return buildList(countries.size) {
            add(countries[idx])
            countries.forEachIndexed { i, option -> if (i != idx) add(option) }
        }
    }

    fun isFresh(updatedAtMs: Long, nowMs: Long): Boolean =
        updatedAtMs > 0L && (nowMs - updatedAtMs) in 0L until CACHE_TTL_MS
}

data class RadioFacetBucket(
    val updatedAtMs: Long = 0L,
    val items: List<RadioFacetOption> = emptyList()
)

data class RadioFacetCacheSnapshot(
    val countries: RadioFacetBucket = RadioFacetBucket(),
    val languages: RadioFacetBucket = RadioFacetBucket(),
    val tags: RadioFacetBucket = RadioFacetBucket(),
    val codecs: RadioFacetBucket = RadioFacetBucket(),
    val statesByCountry: Map<String, RadioFacetBucket> = emptyMap()
)

/**
 * Pure-Kotlin 24-hour disk cache for RadioBrowser facet catalogs (`filesDir/radio_facets_cache.json`).
 * Zero Android framework `org.json` dependency so it executes natively in JVM unit tests.
 */
class RadioFacetDiskCache(private val cacheFile: File) {

    @Synchronized
    fun read(): RadioFacetCacheSnapshot {
        if (!cacheFile.isFile) return RadioFacetCacheSnapshot()
        val raw = runCatching { cacheFile.readText(StandardCharsets.UTF_8) }.getOrNull() ?: return RadioFacetCacheSnapshot()
        val root = ImmichJson.parseObjectOrNull(raw) ?: return RadioFacetCacheSnapshot()
        val statesMap = LinkedHashMap<String, RadioFacetBucket>()
        root.obj("statesByCountry")?.fields?.forEach { (countryKey, element) ->
            val obj = element as? ImmichJsonObject ?: return@forEach
            val bucket = decodeBucket(obj)
            if (bucket.items.isNotEmpty() || bucket.updatedAtMs > 0L) {
                statesMap[countryKey] = bucket
            }
        }
        return RadioFacetCacheSnapshot(
            countries = root.obj("countries")?.let(::decodeBucket) ?: RadioFacetBucket(),
            languages = root.obj("languages")?.let(::decodeBucket) ?: RadioFacetBucket(),
            tags = root.obj("tags")?.let(::decodeBucket) ?: RadioFacetBucket(),
            codecs = root.obj("codecs")?.let(::decodeBucket) ?: RadioFacetBucket(),
            statesByCountry = statesMap
        )
    }

    @Synchronized
    fun write(snapshot: RadioFacetCacheSnapshot) {
        runCatching {
            cacheFile.parentFile?.mkdirs()
            val statesObj = ImmichJson.obj(
                *snapshot.statesByCountry.entries.map { (k, b) -> k to encodeBucket(b) }.toTypedArray()
            )
            val root = ImmichJson.obj(
                "version" to CACHE_SCHEMA_VERSION,
                "countries" to encodeBucket(snapshot.countries),
                "languages" to encodeBucket(snapshot.languages),
                "tags" to encodeBucket(snapshot.tags),
                "codecs" to encodeBucket(snapshot.codecs),
                "statesByCountry" to statesObj
            )
            val tmp = File(cacheFile.parentFile, "${cacheFile.name}.tmp")
            tmp.writeText(ImmichJson.stringify(root), StandardCharsets.UTF_8)
            if (!tmp.renameTo(cacheFile)) {
                tmp.copyTo(cacheFile, overwrite = true)
                tmp.delete()
            }
        }
    }

    @Synchronized
    fun update(transform: (RadioFacetCacheSnapshot) -> RadioFacetCacheSnapshot): RadioFacetCacheSnapshot {
        val next = transform(read())
        write(next)
        return next
    }

    private fun encodeBucket(bucket: RadioFacetBucket): ImmichJsonObject = ImmichJson.obj(
        "updatedAtMs" to bucket.updatedAtMs,
        "items" to ImmichJson.arr(
            bucket.items.map { item ->
                ImmichJson.obj(
                    "name" to item.name,
                    "code" to item.code,
                    "count" to item.stationCount
                )
            }
        )
    )

    private fun decodeBucket(obj: ImmichJsonObject): RadioFacetBucket {
        val updated = obj.long("updatedAtMs") ?: 0L
        val items = (obj.array("items") ?: ImmichJsonArray(emptyList())).objects().mapNotNull { row ->
            val name = row.nonBlankString("name") ?: return@mapNotNull null
            RadioFacetOption(
                name = name,
                code = row.string("code").orEmpty(),
                stationCount = (row.int("count") ?: 0).coerceAtLeast(0)
            )
        }
        return RadioFacetBucket(updatedAtMs = updated, items = items)
    }

    companion object {
        const val DEFAULT_FILE_NAME = "radio_facets_cache.json"
        private const val CACHE_SCHEMA_VERSION = 1
    }
}

/**
 * Identical offline filter + sort engine applied across Favorites, Folders, OpenSubsonic, and
 * Imported station collections so search/filter UX stays consistent with online RadioBrowser results.
 */
object RadioLocalStationEvaluator {

    fun filterAndSort(
        stations: List<RadioStationEntity>,
        filter: RadioSearchFilter,
        sortOption: RadioSortOption,
        randomSeed: Long = 0L
    ): List<RadioStationEntity> {
        val q = filter.query.trim().lowercase(Locale.US)
        val cc = filter.countryCode.trim().uppercase(Locale.US)
        val cn = filter.countryName.trim().lowercase(Locale.US)
        val st = filter.stateRegion.trim().lowercase(Locale.US)
        val lang = filter.language.trim().lowercase(Locale.US)
        val requiredTags = filter.normalizedTags
        val codec = filter.codec.trim().uppercase(Locale.US)
        val minBitrate = filter.bitrateMinKbps.coerceAtLeast(0)

        val filtered = stations.filter { station ->
            if (q.isNotEmpty()) {
                val haystack = buildString {
                    append(station.name); append(' ')
                    append(station.country); append(' ')
                    append(station.countryCode); append(' ')
                    append(station.stateRegion); append(' ')
                    append(station.tagsCsv); append(' ')
                    append(station.language); append(' ')
                    append(station.codec); append(' ')
                    append(station.folderName); append(' ')
                    append(station.lastIcyTitle)
                }.lowercase(Locale.US)
                if (!haystack.contains(q)) return@filter false
            }
            if (cc.isNotEmpty()) {
                val stationCc = station.countryCode.trim().uppercase(Locale.US)
                val matchesCode = stationCc == cc
                val matchesName = cn.isNotEmpty() && station.country.trim().lowercase(Locale.US) == cn
                if (!matchesCode && !matchesName) return@filter false
            }
            if (st.isNotEmpty() && !station.stateRegion.trim().lowercase(Locale.US).contains(st)) {
                return@filter false
            }
            if (lang.isNotEmpty() && !station.language.trim().lowercase(Locale.US).contains(lang)) {
                return@filter false
            }
            if (requiredTags.isNotEmpty()) {
                val stationTags = station.genreTags.map { it.lowercase(Locale.US) }
                val rawTagsLower = station.tagsCsv.lowercase(Locale.US)
                if (requiredTags.any { req -> stationTags.none { it == req || it.contains(req) } && !rawTagsLower.contains(req) }) {
                    return@filter false
                }
            }
            if (codec.isNotEmpty()) {
                val stationCodec = station.codec.trim().uppercase(Locale.US)
                if (stationCodec != codec) return@filter false
            }
            if (minBitrate > 0 && station.bitrateKbps < minBitrate) {
                return@filter false
            }
            if (filter.httpsOnly && !station.effectiveStreamUrl.startsWith("https://", ignoreCase = true)) {
                return@filter false
            }
            true
        }

        val byName = compareBy<RadioStationEntity> { it.name.lowercase(Locale.US) }.thenBy { it.stationId }
        return when (sortOption) {
            RadioSortOption.POPULARITY_CLICKS ->
                filtered.sortedWith(compareByDescending<RadioStationEntity> { it.clickCount }.then(byName))
            RadioSortOption.COMMUNITY_VOTES ->
                filtered.sortedWith(compareByDescending<RadioStationEntity> { it.votes }.then(byName))
            RadioSortOption.TRENDING_NOW ->
                filtered.sortedWith(compareByDescending<RadioStationEntity> { it.clickTrend }.thenByDescending { it.clickCount }.then(byName))
            RadioSortOption.HIGHEST_BITRATE ->
                filtered.sortedWith(compareByDescending<RadioStationEntity> { it.bitrateKbps }.then(byName))
            RadioSortOption.RECENTLY_UPDATED ->
                filtered.sortedWith(compareByDescending<RadioStationEntity> { maxOf(it.lastPlayedAtMs, it.addedAtMs) }.then(byName))
            RadioSortOption.NAME_ASC ->
                filtered.sortedWith(byName)
            RadioSortOption.RANDOM_DISCOVER ->
                if (randomSeed != 0L) filtered.shuffled(Random(randomSeed)) else filtered.shuffled()
            RadioSortOption.MY_STAR_RATING ->
                filtered.sortedWith(compareByDescending<RadioStationEntity> { it.userRating }.thenByDescending { it.localPlayCount }.then(byName))
            RadioSortOption.MY_PLAY_COUNT ->
                filtered.sortedWith(compareByDescending<RadioStationEntity> { it.localPlayCount }.thenByDescending { it.lastPlayedAtMs }.then(byName))
        }
    }
}
