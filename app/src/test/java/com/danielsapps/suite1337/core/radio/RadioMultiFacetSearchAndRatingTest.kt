package com.danielsapps.suite1337.core.radio

import com.danielsapps.suite1337.core.backup.SuiteBackupRadioCodec
import com.danielsapps.suite1337.data.local.InMemoryInternetRadioDao
import com.danielsapps.suite1337.data.local.RadioStationEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

class RadioMultiFacetSearchAndRatingTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun multiFacetSearch_buildsCombinedParamsAcrossAllApiSortOptions() = runBlocking {
        val capturedUrls = mutableListOf<String>()
        val client = RadioBrowserClient(
            appVersionName = "1.1.0",
            dnsMirrorResolver = { emptyList() },
            fallbackMirrors = listOf("de1.api.radio-browser.info"),
            httpExecutor = { _, url, _, _ ->
                capturedUrls += url
                RadioHttpResponse(200, "[]")
            }
        )

        val filter = RadioSearchFilter(
            query = "kestrel jazz",
            countryCode = "us",
            stateRegion = "Oregon",
            tagList = listOf("Jazz", "AMBIENT", "lofi", "extra-ignored"),
            language = "english",
            codec = "AAC+",
            bitrateMinKbps = 192,
            httpsOnly = true,
            hideBroken = true,
            sortOption = RadioSortOption.TRENDING_NOW
        )
        client.searchStations(filter, offset = 60, limit = 60)

        val decoded = URLDecoder.decode(capturedUrls.single(), StandardCharsets.UTF_8.name())
        assertTrue(decoded.contains("/json/stations/search?"))
        assertTrue(decoded.contains("name=kestrel jazz"))
        assertTrue(decoded.contains("countrycode=US"))
        assertTrue(decoded.contains("state=Oregon"))
        assertTrue(decoded.contains("tagList=jazz,ambient,lofi"))
        assertFalse("tagList must cap at 3 tags", decoded.contains("extra-ignored"))
        assertFalse("tag must not be emitted when tagList is set", decoded.contains("&tag="))
        assertTrue(decoded.contains("language=english"))
        assertTrue(decoded.contains("codec=AAC+"))
        assertTrue(decoded.contains("bitrateMin=192"))
        assertTrue(decoded.contains("is_https=true"))
        assertTrue(decoded.contains("hidebroken=true"))
        assertTrue(decoded.contains("order=clicktrend"))
        assertTrue(decoded.contains("reverse=true"))
        assertTrue(decoded.contains("offset=60"))
        assertTrue(decoded.contains("limit=60"))

        // Single tag falls back to `tag=` when tagList is empty
        val singleTagParams = RadioSearchFilter(tag = "Synthwave").toQueryParams(0, 60).toMap()
        assertEquals("synthwave", singleTagParams["tag"])
        assertFalse("tagList" in singleTagParams)

        // Verify all 7 API RadioSortOptions emit exact order + reverse
        val expected = listOf(
            RadioSortOption.POPULARITY_CLICKS to ("clickcount" to "true"),
            RadioSortOption.COMMUNITY_VOTES to ("votes" to "true"),
            RadioSortOption.TRENDING_NOW to ("clicktrend" to "true"),
            RadioSortOption.HIGHEST_BITRATE to ("bitrate" to "true"),
            RadioSortOption.RECENTLY_UPDATED to ("changetimestamp" to "true"),
            RadioSortOption.NAME_ASC to ("name" to "false"),
            RadioSortOption.RANDOM_DISCOVER to ("random" to "false")
        )
        expected.forEach { (sortOpt, orderAndRev) ->
            val p = RadioSearchFilter(sortOption = sortOpt).toQueryParams(0, 60).toMap()
            assertEquals("order mismatch for $sortOpt", orderAndRev.first, p["order"])
            assertEquals("reverse mismatch for $sortOpt", orderAndRev.second, p["reverse"])
        }
    }

    @Test
    fun facetDiskCache_persists24hCatalogs_pinsMyCountry_andExpiresAfterTtl() = runBlocking {
        val cacheFile = File(tempFolder.root, "radio_facets_cache.json")
        var nowMs = 1_750_000_000_000L
        var countriesCalls = 0
        var statesCalls = 0
        var tagsCalls = 0
        var langCalls = 0
        var codecCalls = 0
        var tagPrefixCalls = 0

        val client = RadioBrowserClient(
            appVersionName = "1.1.0",
            dnsMirrorResolver = { emptyList() },
            fallbackMirrors = listOf("nl1.api.radio-browser.info"),
            facetCacheFile = cacheFile,
            clockMs = { nowMs },
            defaultCountryCodeProvider = { "CA" },
            httpExecutor = { _, url, _, _ ->
                when {
                    url.contains("/json/countries") -> {
                        countriesCalls++
                        RadioHttpResponse(
                            200,
                            """[
                                {"name":"Germany","iso_3166_1":"DE","stationcount":5000},
                                {"name":"United States","iso_3166_1":"US","stationcount":4500},
                                {"name":"Canada","iso_3166_1":"CA","stationcount":1800}
                            ]"""
                        )
                    }
                    url.contains("/json/states/Canada/") -> {
                        statesCalls++
                        RadioHttpResponse(
                            200,
                            """[{"name":"Ontario","stationcount":700},{"name":"British Columbia","stationcount":450}]"""
                        )
                    }
                    url.contains("/json/tags/amb") -> {
                        tagPrefixCalls++
                        RadioHttpResponse(200, """[{"name":"ambient","stationcount":900}]""")
                    }
                    url.contains("/json/tags?") -> {
                        tagsCalls++
                        RadioHttpResponse(200, """[{"name":"rock","stationcount":8000},{"name":"jazz","stationcount":3500}]""")
                    }
                    url.contains("/json/languages") -> {
                        langCalls++
                        RadioHttpResponse(200, """[{"name":"english","stationcount":15000}]""")
                    }
                    url.contains("/json/codecs") -> {
                        codecCalls++
                        RadioHttpResponse(200, """[{"name":"MP3","stationcount":30000},{"name":"AAC+","stationcount":6000}]""")
                    }
                    else -> RadioHttpResponse(404, "{}")
                }
            }
        )

        val countries = client.fetchCountries()
        assertEquals("My Country (CA) must be pinned at index 0", "CA", countries.first().code)
        assertEquals("DE", countries[1].code)
        assertEquals(2, client.fetchStatesForCountry("Canada").size)
        assertEquals(2, client.fetchTopTags(limit = 250).size)
        assertEquals(1, client.fetchLanguages().size)
        assertEquals(2, client.fetchCodecs().size)
        assertEquals("ambient", client.searchTagsByPrefix("amb").single().name)
        assertEquals(1, countriesCalls)
        assertEquals(1, statesCalls)
        assertEquals(1, tagsCalls)
        assertEquals(1, langCalls)
        assertEquals(1, codecCalls)
        assertEquals(1, tagPrefixCalls)
        assertTrue(cacheFile.exists())

        // Fresh cold client must hydrate from 24h disk cache without hitting network
        var secondClientHttpCalls = 0
        val warmClient = RadioBrowserClient(
            appVersionName = "1.1.0",
            dnsMirrorResolver = { emptyList() },
            fallbackMirrors = listOf("nl1.api.radio-browser.info"),
            facetCacheFile = cacheFile,
            clockMs = { nowMs + 60_000L },
            defaultCountryCodeProvider = { "CA" },
            httpExecutor = { _, _, _, _ ->
                secondClientHttpCalls++
                RadioHttpResponse(200, "[]")
            }
        )
        assertEquals("CA", warmClient.fetchCountries().first().code)
        assertEquals(2, warmClient.fetchStatesForCountry("Canada").size)
        assertEquals(2, warmClient.fetchTopTags(limit = 250).size)
        assertEquals(1, warmClient.fetchLanguages().size)
        assertEquals(2, warmClient.fetchCodecs().size)
        assertEquals(0, secondClientHttpCalls)

        // Advance past 24h TTL -> must refresh from API
        nowMs += RadioFacetCatalogSupport.CACHE_TTL_MS + 1_000L
        client.fetchCountries()
        assertEquals(2, countriesCalls)
    }

    @Test
    fun upvoteCooldown_blocksDuplicateVoteWithin10Minutes_andAllowsAfterExpiry() = runBlocking {
        var nowMs = 1_750_000_000_000L
        var voteHttpCalls = 0
        val dao = InMemoryInternetRadioDao()
        val station = RadioStationEntity(
            stationId = "rb:uuid-1",
            stationUuid = "uuid-1",
            name = "Kestrel FM",
            streamUrl = "https://192.168.47.182/stream.mp3",
            votes = 10
        )
        dao.upsertStation(station)

        val client = RadioBrowserClient(
            appVersionName = "1.1.0",
            dnsMirrorResolver = { emptyList() },
            fallbackMirrors = listOf("at1.api.radio-browser.info"),
            httpExecutor = { _, url, _, _ ->
                if (url.contains("/json/vote/uuid-1")) {
                    voteHttpCalls++
                    RadioHttpResponse(200, """{"ok":true,"message":"voted"}""")
                } else RadioHttpResponse(200, "[]")
            }
        )
        val repo = InternetRadioRepository(radioDao = dao, radioBrowserClient = client, clockMs = { nowMs })

        val first = repo.upvoteStation("uuid-1", station)
        assertTrue(first is RadioUpvoteResult.Success)
        assertEquals(1, voteHttpCalls)
        assertEquals(11, dao.getStationById("rb:uuid-1")!!.votes)

        // 3 minutes later -> cooldown active, zero HTTP call
        nowMs += 3L * 60L * 1000L
        val blocked = repo.upvoteStation("uuid-1", station)
        assertTrue(blocked is RadioUpvoteResult.Cooldown)
        assertEquals(1, voteHttpCalls)
        assertTrue((blocked as RadioUpvoteResult.Cooldown).remainingMs in (6L * 60_000L)..(7L * 60_000L))

        // After full 10-minute cooldown -> succeeds again
        nowMs += 7L * 60L * 1000L + 1L
        val second = repo.upvoteStation("uuid-1", station)
        assertTrue(second is RadioUpvoteResult.Success)
        assertEquals(2, voteHttpCalls)
        assertEquals(12, dao.getStationById("rb:uuid-1")!!.votes)
    }

    @Test
    fun offlineEvaluator_filtersAndSortsByRatingPlayCountPopularityAndVotes() {
        val s1 = RadioStationEntity(
            stationId = "s1", name = "Bravo Jazz", streamUrl = "https://192.168.47.182/1.aac",
            country = "United States", countryCode = "US", stateRegion = "Oregon",
            language = "english", tagsCsv = "jazz,ambient", codec = "AAC", bitrateKbps = 192,
            votes = 50, clickCount = 200, clickTrend = 10, userRating = 5, localPlayCount = 4
        )
        val s2 = RadioStationEntity(
            stationId = "s2", name = "Alpha Jazz", streamUrl = "http://192.168.47.182/2.mp3",
            country = "United States", countryCode = "US", stateRegion = "California",
            language = "english", tagsCsv = "jazz,lofi", codec = "MP3", bitrateKbps = 128,
            votes = 120, clickCount = 100, clickTrend = 30, userRating = 3, localPlayCount = 15
        )
        val s3 = RadioStationEntity(
            stationId = "s3", name = "Echo FLAC", streamUrl = "https://192.168.47.182/3.flac",
            country = "Germany", countryCode = "DE", stateRegion = "Berlin",
            language = "german", tagsCsv = "electronic", codec = "FLAC", bitrateKbps = 960,
            votes = 80, clickCount = 500, clickTrend = 5, userRating = 4, localPlayCount = 2
        )
        val all = listOf(s1, s2, s3)

        val multiFiltered = RadioLocalStationEvaluator.filterAndSort(
            stations = all,
            filter = RadioSearchFilter(
                countryCode = "US",
                tagList = listOf("jazz"),
                bitrateMinKbps = 192,
                httpsOnly = true
            ),
            sortOption = RadioSortOption.POPULARITY_CLICKS
        )
        assertEquals(listOf("s1"), multiFiltered.map { it.stationId })

        assertEquals(
            listOf("s1", "s3", "s2"),
            RadioLocalStationEvaluator.filterAndSort(all, RadioSearchFilter(), RadioSortOption.MY_STAR_RATING).map { it.stationId }
        )
        assertEquals(
            listOf("s2", "s1", "s3"),
            RadioLocalStationEvaluator.filterAndSort(all, RadioSearchFilter(), RadioSortOption.MY_PLAY_COUNT).map { it.stationId }
        )
        assertEquals(
            listOf("s3", "s1", "s2"),
            RadioLocalStationEvaluator.filterAndSort(all, RadioSearchFilter(), RadioSortOption.POPULARITY_CLICKS).map { it.stationId }
        )
        assertEquals(
            listOf("s2", "s3", "s1"),
            RadioLocalStationEvaluator.filterAndSort(all, RadioSearchFilter(), RadioSortOption.COMMUNITY_VOTES).map { it.stationId }
        )
        assertEquals(
            listOf("s3", "s1", "s2"),
            RadioLocalStationEvaluator.filterAndSort(all, RadioSearchFilter(), RadioSortOption.HIGHEST_BITRATE).map { it.stationId }
        )
        assertEquals(
            listOf("s2", "s1", "s3"),
            RadioLocalStationEvaluator.filterAndSort(all, RadioSearchFilter(), RadioSortOption.NAME_ASC).map { it.stationId }
        )
    }

    @Test
    fun backupRadioCodec_roundTripsNewRatingPlayCountVoteAndTrendFields() {
        val stations = listOf(
            RadioStationEntity(
                stationId = "rb:xyz",
                stationUuid = "xyz",
                name = "Kestrel Night",
                streamUrl = "https://192.168.47.182/night.opus",
                country = "United States",
                countryCode = "US",
                stateRegion = "Washington",
                language = "english",
                tagsCsv = "ambient,chillout",
                codec = "OPUS",
                bitrateKbps = 192,
                votes = 44,
                clickCount = 1234,
                clickTrend = 17,
                userRating = 5,
                localPlayCount = 9,
                lastVotedAtMs = 1_750_000_000_555L,
                lastPlayedAtMs = 1_750_000_001_000L
            )
        )
        val roundTripped = SuiteBackupRadioCodec.decodeStations(SuiteBackupRadioCodec.encodeStations(stations))
        assertEquals(stations, roundTripped)
    }
}
