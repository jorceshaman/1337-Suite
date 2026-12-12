package com.danielsapps.suite1337.core.remote.navidrome

import com.danielsapps.suite1337.core.backup.SuiteBackupArchivePayload
import com.danielsapps.suite1337.core.backup.SuiteBackupJsonCodec
import com.danielsapps.suite1337.core.music.library.MusicVisibilityScope
import com.danielsapps.suite1337.core.music.lyrics.LyricsSource
import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.EndpointProber
import com.danielsapps.suite1337.core.remote.network.TierProbeOutcome
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.ui.SubsonicApiException
import com.danielsapps.suite1337.data.local.InMemoryServiceUsageDao
import com.danielsapps.suite1337.data.local.MusicLibraryDao
import com.danielsapps.suite1337.data.local.MusicTrackEntity
import com.danielsapps.suite1337.data.local.MusicTrackLedgerSnapshot
import com.danielsapps.suite1337.data.local.NavidromeAlbumSyncStateEntity
import com.danielsapps.suite1337.data.local.NavidromeDao
import com.danielsapps.suite1337.data.local.NavidromePendingActionEntity
import com.danielsapps.suite1337.data.local.NavidromePinnedTrackEntity
import com.danielsapps.suite1337.data.local.NavidromePlaylistEntity
import com.danielsapps.suite1337.data.local.NavidromeRadioStationEntity
import com.danielsapps.suite1337.data.local.SmartPlaylistEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.InputStream
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicLong

class NavidromeIntegrationTest {

    private data class RecordedCall(
        val method: String,
        val url: String,
        val headers: Map<String, String>,
        val formBody: String?
    )

    private class FakeTransport(
        private val responder: (RecordedCall) -> NavidromeHttpResponse
    ) : NavidromeHttpTransport {
        val calls = ArrayList<RecordedCall>()

        override suspend fun execute(
            method: String,
            url: String,
            headers: Map<String, String>,
            formBody: String?,
            pinnedHostFingerprint: String,
            connectTimeoutMs: Int,
            readTimeoutMs: Int
        ): NavidromeHttpResponse {
            val call = RecordedCall(method, url, headers, formBody)
            calls += call
            return responder(call)
        }

        override suspend fun <T> streamGet(
            url: String,
            headers: Map<String, String>,
            offsetBytes: Long,
            pinnedHostFingerprint: String,
            connectTimeoutMs: Int,
            readTimeoutMs: Int,
            consumer: suspend (Int, String?, Long, InputStream) -> T
        ): T {
            val call = RecordedCall("GET", url, headers, null)
            calls += call
            val resp = responder(call)
            val stream = resp.bodyText.byteInputStream(Charsets.UTF_8)
            return consumer(resp.statusCode, resp.contentType, resp.bodyText.length.toLong(), stream)
        }
    }

    private class InMemoryNavidromeDao : NavidromeDao {
        private val idGen = AtomicLong(1L)
        val actions = ArrayList<NavidromePendingActionEntity>()
        private val pendingFlow = MutableStateFlow(0)
        val playlists = LinkedHashMap<String, NavidromePlaylistEntity>()
        val radios = LinkedHashMap<String, NavidromeRadioStationEntity>()
        val pinned = LinkedHashMap<String, NavidromePinnedTrackEntity>()
        val albumStates = LinkedHashMap<String, NavidromeAlbumSyncStateEntity>()

        override fun observePendingCount(serverId: String): Flow<Int> = pendingFlow
        override suspend fun countPendingActions(serverId: String): Int = actions.count { it.serverId == serverId }
        override suspend fun getPendingActionsOrdered(serverId: String): List<NavidromePendingActionEntity> =
            actions.filter { it.serverId == serverId }.sortedWith(compareBy({ it.createdAtMs }, { it.id }))
        override suspend fun getPendingMetadataMutations(serverId: String): List<NavidromePendingActionEntity> =
            getPendingActionsOrdered(serverId).filter { it.actionType != NavidromePendingActionEntity.ACTION_SCROBBLE }
        override suspend fun insertPendingAction(entity: NavidromePendingActionEntity): Long {
            val assigned = idGen.getAndIncrement()
            actions += entity.copy(id = assigned)
            pendingFlow.value = actions.size
            return assigned
        }
        override suspend fun deletePendingActionById(id: Long) {
            actions.removeAll { it.id == id }
            pendingFlow.value = actions.size
        }
        override suspend fun deleteCoalescedPendingActions(
            serverId: String,
            targetType: String,
            targetId: String,
            actionTypes: List<String>
        ) {
            actions.removeAll {
                it.serverId == serverId && it.targetType == targetType &&
                    it.targetId == targetId && it.actionType in actionTypes
            }
            pendingFlow.value = actions.size
        }
        override suspend fun clearPendingForServer(serverId: String) {
            actions.removeAll { it.serverId == serverId }
            pendingFlow.value = actions.size
        }

        override fun observePinnedTracks(serverId: String): Flow<List<NavidromePinnedTrackEntity>> =
            flowOf(pinned.values.toList())
        override suspend fun getPinnedTrack(serverId: String, songId: String): NavidromePinnedTrackEntity? =
            pinned["$serverId:$songId"]
        override suspend fun getAllPinnedTracks(serverId: String): List<NavidromePinnedTrackEntity> =
            pinned.values.filter { it.serverId == serverId }
        override suspend fun sumPinnedBytes(serverId: String): Long =
            pinned.values.filter { it.serverId == serverId }.sumOf { it.sizeBytes }
        override suspend fun countPinnedTracks(serverId: String): Int =
            pinned.values.count { it.serverId == serverId }
        override suspend fun upsertPinnedTrack(entity: NavidromePinnedTrackEntity) {
            pinned["${entity.serverId}:${entity.songId}"] = entity
        }
        override suspend fun touchPinnedTrack(serverId: String, songId: String, nowMs: Long) {
            pinned["$serverId:$songId"]?.let { pinned["$serverId:$songId"] = it.copy(lastAccessedAtMs = nowMs) }
        }
        override suspend fun deletePinnedTrack(serverId: String, songId: String) {
            pinned.remove("$serverId:$songId")
        }
        override suspend fun clearPinnedForServer(serverId: String) {
            pinned.keys.removeAll { it.startsWith("$serverId:") }
        }

        override suspend fun getAlbumSyncStates(serverId: String): List<NavidromeAlbumSyncStateEntity> =
            albumStates.values.filter { it.serverId == serverId }
        override suspend fun upsertAlbumSyncStatesInternal(rows: List<NavidromeAlbumSyncStateEntity>) {
            rows.forEach { albumStates["${it.serverId}:${it.albumId}"] = it }
        }
        override suspend fun deleteAlbumSyncStatesInternal(serverId: String, albumIds: List<String>) {
            albumIds.forEach { albumStates.remove("$serverId:$it") }
        }
        override suspend fun clearAlbumSyncStates(serverId: String) {
            albumStates.keys.removeAll { it.startsWith("$serverId:") }
        }

        override fun observePlaylists(serverId: String): Flow<List<NavidromePlaylistEntity>> =
            flowOf(playlists.values.toList())
        override suspend fun getPlaylists(serverId: String): List<NavidromePlaylistEntity> =
            playlists.values.filter { it.serverId == serverId }
        override suspend fun getPlaylist(serverId: String, remotePlaylistId: String): NavidromePlaylistEntity? =
            playlists["$serverId:$remotePlaylistId"]
        override suspend fun upsertPlaylist(entity: NavidromePlaylistEntity) {
            playlists["${entity.serverId}:${entity.remotePlaylistId}"] = entity
        }
        override suspend fun upsertPlaylistsInternal(rows: List<NavidromePlaylistEntity>) {
            rows.forEach { upsertPlaylist(it) }
        }
        override suspend fun setPlaylistReadOnly(serverId: String, remotePlaylistId: String, readOnly: Boolean) {
            playlists["$serverId:$remotePlaylistId"]?.let {
                playlists["$serverId:$remotePlaylistId"] = it.copy(isReadOnlySmartPlaylist = readOnly)
            }
        }
        override suspend fun deletePlaylist(serverId: String, remotePlaylistId: String) {
            playlists.remove("$serverId:$remotePlaylistId")
        }
        override suspend fun clearPlaylistsForServer(serverId: String) {
            playlists.keys.removeAll { it.startsWith("$serverId:") }
        }

        override fun observeRadioStations(serverId: String): Flow<List<NavidromeRadioStationEntity>> =
            flowOf(radios.values.toList())
        override suspend fun getRadioStations(serverId: String): List<NavidromeRadioStationEntity> =
            radios.values.filter { it.serverId == serverId }
        override suspend fun upsertRadioStationsInternal(rows: List<NavidromeRadioStationEntity>) {
            rows.forEach { radios["${it.serverId}:${it.stationId}"] = it }
        }
        override suspend fun clearRadioStationsForServer(serverId: String) {
            radios.keys.removeAll { it.startsWith("$serverId:") }
        }
    }

    private fun stubMusicLibraryDao(
        favUpdates: MutableMap<String, Boolean> = LinkedHashMap(),
        ratingUpdates: MutableMap<String, Int> = LinkedHashMap()
    ): MusicLibraryDao {
        return Proxy.newProxyInstance(
            MusicLibraryDao::class.java.classLoader,
            arrayOf(MusicLibraryDao::class.java)
        ) { _, method, args ->
            when (method.name) {
                "setFavorite" -> {
                    favUpdates[args[0] as String] = args[1] as Boolean
                    Unit
                }
                "setUserRating" -> {
                    ratingUpdates[args[0] as String] = args[1] as Int
                    Unit
                }
                "observeAllTracks" -> flowOf(emptyList<MusicTrackEntity>())
                "getAllTracksBySource", "getAllTrackUrisBySource", "getTracksByUrisInternal", "getTracksNeedingHeaderProbe" ->
                    emptyList<Any>()
                "getLedgerSnapshotsByUrisInternal" -> emptyList<MusicTrackLedgerSnapshot>()
                "countAllTracks", "countTracksBySource", "countDistinctArtistsBySource", "countDistinctAlbumsBySource" -> 0
                "observeCustomSmartPlaylists" -> flowOf(emptyList<SmartPlaylistEntity>())
                "getCustomSmartPlaylists" -> emptyList<SmartPlaylistEntity>()
                else -> null
            }
        } as MusicLibraryDao
    }

    private suspend fun createTestHarness(
        config: RemoteServiceConfig,
        transport: FakeTransport,
        tier1Reachable: Boolean = true,
        tier2Reachable: Boolean = true
    ): Triple<NavidromeApiClient, NavidromeAuthCircuitBreaker, NavidromeInteractionSyncManager> {
        val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher()).apply {
            saveConfig(config)
        }
        val prober = EndpointProber { _, _, tier, baseUrl, _, _ ->
            val ok = if (tier == 1) tier1Reachable else tier2Reachable
            TierProbeOutcome(tier, baseUrl, reachable = ok, latencyMs = if (ok) 12L else null, message = if (ok) "OK" else "DOWN")
        }
        val resolver = TwoTierEndpointResolver(configRepository = repo, prober = prober)
        val policy = ServiceTransferPolicy()
        val usageDao = InMemoryServiceUsageDao()
        val quotaMonitor = ServiceQuotaMonitor(
            configRepository = repo,
            hiddenFeatureIdsFlow = flowOf(emptySet()),
            endpointResolver = resolver,
            transferPolicy = policy,
            usageDao = usageDao,
            fgsQuotaTracker = ForegroundServiceQuotaTracker(usageDao)
        )
        val breaker = NavidromeAuthCircuitBreaker()
        val client = NavidromeApiClient(
            configRepository = repo,
            endpointResolver = resolver,
            transferPolicy = policy,
            quotaMonitor = quotaMonitor,
            circuitBreaker = breaker,
            transport = transport,
            saltGenerator = { "0011223344556677" }
        )
        val interaction = NavidromeInteractionSyncManager(
            apiClient = client,
            navidromeDao = InMemoryNavidromeDao(),
            musicLibraryDao = stubMusicLibraryDao(),
            endpointResolver = resolver
        )
        return Triple(client, breaker, interaction)
    }

    @Test
    fun `apiKey auth sends apiKey alone without u, t, s, or p and resolves user via tokenInfo`() = runBlocking {
        val cfg = RemoteServiceConfig(
            serviceId = RemoteServiceId.NAVIDROME,
            isEnabled = true,
            tier1LocalUrl = "http://192.168.1.25:4533",
            tier2HostedUrl = "https://music.example.com",
            apiKeyOrToken = "nds_super_secret_token",
            username = "ignored_when_api_key_present",
            password = "ignored_password",
            customHeadersRaw = "X-Proxy-Auth: custom-value\nHost: evil.example.com",
            navidromeMusicFolderId = 7
        )
        val transport = FakeTransport { call ->
            when {
                call.url.contains("/rest/getOpenSubsonicExtensions") -> NavidromeHttpResponse(
                    200,
                    "application/json",
                    emptyMap(),
                    """{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonicExtensions":[{"name":"apiKeyAuthentication","versions":[1]},{"name":"formPost","versions":[1]},{"name":"transcodeOffset","versions":[1]},{"name":"playbackReport","versions":[1]}]}}"""
                )
                call.url.contains("/rest/tokenInfo") -> NavidromeHttpResponse(
                    200,
                    "application/json",
                    emptyMap(),
                    """{"subsonic-response":{"status":"ok","version":"1.16.1","tokenInfo":{"username":"alice"}}}"""
                )
                else -> NavidromeHttpResponse(
                    200,
                    "application/json",
                    emptyMap(),
                    """{"subsonic-response":{"status":"ok","version":"1.16.1","artists":{"index":[{"artist":[{"id":"ar-string-1","name":"Boards of Canada","albumCount":2}]}]}}}"""
                )
            }
        }
        val (client, _, _) = createTestHarness(cfg, transport)
        val check = client.verifyConnectionAndCapabilities()
        assertEquals("alice", check.resolvedUsername)
        assertTrue(check.capabilities.apiKeyAuthentication)
        assertTrue(check.capabilities.formPost)
        assertTrue(check.capabilities.transcodeOffset)
        assertTrue(check.capabilities.playbackReport)

        val tokenCall = transport.calls.first { it.url.contains("/rest/tokenInfo") }
        assertTrue(tokenCall.url.contains("apiKey=nds_super_secret_token"))
        assertTrue(tokenCall.url.contains("v=1.16.1"))
        assertTrue(tokenCall.url.contains("f=json"))
        assertTrue(tokenCall.url.contains("c=1337Suite"))
        // Strict Error 43 exclusion
        assertFalse(tokenCall.url.contains("&u="))
        assertFalse(tokenCall.url.contains("&t="))
        assertFalse(tokenCall.url.contains("&s="))
        assertFalse(tokenCall.url.contains("&p="))
        // Custom headers sanitized (Host blocked)
        assertEquals("custom-value", tokenCall.headers["X-Proxy-Auth"])
        assertNull(tokenCall.headers["Host"])

        val artists = client.getArtists(musicFolderId = cfg.navidromeMusicFolderId)
        assertEquals(1, artists.size)
        assertEquals("ar-string-1", artists[0].id)
        val artistCall = transport.calls.last()
        assertTrue(artistCall.url.contains("musicFolderId=7"))
    }

    @Test
    fun `salted token auth sends u, hex s, and t = md5(password + s) without apiKey or p`() = runBlocking {
        val cfg = RemoteServiceConfig(
            serviceId = RemoteServiceId.NAVIDROME,
            isEnabled = true,
            tier1LocalUrl = "http://192.168.1.25:4533",
            username = "bob",
            password = "secret"
        )
        val transport = FakeTransport {
            NavidromeHttpResponse(200, "application/json", emptyMap(), """{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")
        }
        val (client, _, _) = createTestHarness(cfg, transport)
        client.ping()

        val call = transport.calls.single()
        val expectedToken = NavidromeAuthParams.md5Hex("secret" + "0011223344556677")
        assertTrue(call.url.contains("u=bob"))
        assertTrue(call.url.contains("s=0011223344556677"))
        assertTrue(call.url.contains("t=$expectedToken"))
        assertFalse(call.url.contains("apiKey="))
        assertFalse(call.url.contains("&p="))
        assertTrue(call.url.contains("c=1337Suite"))
        assertTrue(call.url.contains("v=1.16.1"))
    }

    @Test
    fun `HTTP status is checked before Subsonic JSON and Error 40 and 44 trip circuit breaker with zero retries`() = runBlocking {
        // 1. HTTP 502 with HTML proxy error throws NavidromeHttpException (never parses JSON)
        val html502 = FakeTransport {
            NavidromeHttpResponse(502, "text/html", emptyMap(), "<html>Bad Gateway</html>")
        }
        val cfg = RemoteServiceConfig(
            serviceId = RemoteServiceId.NAVIDROME,
            isEnabled = true,
            tier1LocalUrl = "http://192.168.1.25:4533",
            tier2HostedUrl = "https://music.example.com",
            username = "bob",
            password = "wrong"
        )
        val (client502, breaker502, _) = createTestHarness(cfg, html502)
        val httpErr = runCatching { client502.ping() }.exceptionOrNull()
        assertTrue(httpErr is NavidromeHttpException)
        assertEquals(502, (httpErr as NavidromeHttpException).statusCode)
        assertFalse(breaker502.isTripped)
        assertEquals(1, html502.calls.size)

        // 2. Subsonic Error 40 trips breaker, NEVER fails over to Tier 2, and blocks future calls without touching transport
        for (code in listOf(40, 44)) {
            val errTransport = FakeTransport {
                NavidromeHttpResponse(
                    200,
                    "application/json",
                    emptyMap(),
                    """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"Auth rejected"}}}"""
                )
            }
            val (client, breaker, _) = createTestHarness(cfg, errTransport)
            val err1 = runCatching { client.ping() }.exceptionOrNull()
            assertTrue("Expected SubsonicApiException($code)", err1 is SubsonicApiException && err1.errorCode == code)
            assertTrue("Breaker must trip on Error $code", breaker.isTripped)
            assertEquals("Must never retry or fail over to Tier 2", 1, errTransport.calls.size)

            // Subsequent call is blocked locally without hitting network
            val err2 = runCatching { client.getArtists() }.exceptionOrNull()
            assertTrue(err2 is NavidromeAuthPausedException)
            assertEquals(1, errTransport.calls.size)

            // Only explicit manual retry resets circuit breaker
            breaker.resetForManualRetry()
            assertFalse(breaker.isTripped)
        }
    }

    @Test
    fun `offline scrobble, star, and rating queue coalesces metadata and halts cleanly on Error 40`() = runBlocking {
        var online = false
        var failWith40 = false
        val dao = InMemoryNavidromeDao()
        val favs = LinkedHashMap<String, Boolean>()
        val ratings = LinkedHashMap<String, Int>()
        val musicDao = stubMusicLibraryDao(favs, ratings)
        val cfg = RemoteServiceConfig(
            serviceId = RemoteServiceId.NAVIDROME,
            isEnabled = true,
            tier1LocalUrl = "http://192.168.1.25:4533",
            apiKeyOrToken = "nds_key_123"
        )
        val transport = FakeTransport { call ->
            if (!online) throw IOException("Offline")
            if (failWith40) {
                return@FakeTransport NavidromeHttpResponse(
                    200,
                    "application/json",
                    emptyMap(),
                    """{"subsonic-response":{"status":"failed","error":{"code":40,"message":"Bad creds"}}}"""
                )
            }
            when {
                call.url.contains("getOpenSubsonicExtensions") -> NavidromeHttpResponse(
                    200, "application/json", emptyMap(),
                    """{"subsonic-response":{"status":"ok","openSubsonicExtensions":[{"name":"playbackReport","versions":[1]},{"name":"formPost","versions":[1]}]}}"""
                )
                else -> NavidromeHttpResponse(200, "application/json", emptyMap(), """{"subsonic-response":{"status":"ok"}}""")
            }
        }
        val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher()).apply {
            saveConfig(cfg)
        }
        val resolver = TwoTierEndpointResolver(
            repo,
            prober = { _, _, tier, url, _, _ -> TierProbeOutcome(tier, url, true, 5L, 200, "OK") }
        )
        val usageDao = InMemoryServiceUsageDao()
        val policy = ServiceTransferPolicy()
        val quotaMonitor = ServiceQuotaMonitor(repo, flowOf(emptySet()), resolver, policy, usageDao, ForegroundServiceQuotaTracker(usageDao))
        val breaker = NavidromeAuthCircuitBreaker()
        val client = NavidromeApiClient(repo, resolver, policy, quotaMonitor, breaker, transport)
        val syncMgr = NavidromeInteractionSyncManager(client, dao, musicDao, resolver)

        val uri1 = NavidromeUriCodec.buildTrackUri("primary", "song-1")
        syncMgr.onTrackThresholdPlayed(uri1, timestampMs = 1_700_000_000_000L, playedDurationMs = 240_000L)
        syncMgr.onTrackThresholdPlayed(uri1, timestampMs = 1_700_000_500_000L, playedDurationMs = 180_000L)
        syncMgr.setStarred(NavidromePendingActionEntity.TARGET_SONG, "song-1", uri1, starred = true)
        syncMgr.setStarred(NavidromePendingActionEntity.TARGET_SONG, "song-1", uri1, starred = false)
        syncMgr.setRating("song-1", uri1, 3)
        syncMgr.setRating("song-1", uri1, 5)

        // Optimistic local state updated; 2 distinct scrobbles + 1 coalesced unstar + 1 coalesced rating = 4 queued rows.
        assertEquals(false, favs[uri1])
        assertEquals(5, ratings[uri1])
        assertEquals(4, dao.countPendingActions("primary"))

        // Error 40 halts flush immediately without deleting rows.
        online = true
        failWith40 = true
        val haltedCount = syncMgr.flushPendingQueue()
        assertEquals(0, haltedCount)
        assertTrue(breaker.isTripped)
        assertEquals(4, dao.countPendingActions("primary"))

        // Manual retry + healthy network flushes all 4 FIFO (plus playbackReport after capability probe).
        failWith40 = false
        breaker.resetForManualRetry()
        client.getOpenSubsonicExtensions()
        val flushed = syncMgr.flushPendingQueue()
        assertEquals(4, flushed)
        assertEquals(0, dao.countPendingActions("primary"))
        assertTrue(transport.calls.any { (it.url + it.formBody.orEmpty()).contains("submission=true") })
        assertTrue(transport.calls.any { (it.url + it.formBody.orEmpty()).contains("time=1700000000000") })
        assertTrue(transport.calls.any { (it.url + it.formBody.orEmpty()).contains("unstar") })
        assertTrue(transport.calls.any { (it.url + it.formBody.orEmpty()).contains("setRating") })
        assertTrue(transport.calls.any { (it.url + it.formBody.orEmpty()).contains("playbackReport") })
    }

    @Test
    fun `playlists use formPost, Error 50 marks read-only Smart Playlist, lyrics parse synced LRC, and backup round-trips`() = runBlocking {
        val cfg = RemoteServiceConfig(
            serviceId = RemoteServiceId.NAVIDROME,
            isEnabled = true,
            tier1LocalUrl = "http://192.168.1.25:4533",
            apiKeyOrToken = "nds_token_xyz",
            customHeadersRaw = "X-Forwarded-For: 10.0.0.1",
            navidromeMusicFolderId = 3
        )
        val transport = FakeTransport { call ->
            when {
                call.url.contains("getOpenSubsonicExtensions") -> NavidromeHttpResponse(
                    200, "application/json", emptyMap(),
                    """{"subsonic-response":{"status":"ok","openSubsonicExtensions":[{"name":"formPost","versions":[1]},{"name":"songLyrics","versions":[1]},{"name":"transcodeOffset","versions":[1]}]}}"""
                )
                call.url.contains("updatePlaylist") -> NavidromeHttpResponse(
                    200, "application/json", emptyMap(),
                    """{"subsonic-response":{"status":"failed","error":{"code":50,"message":"Smart playlist is read-only"}}}"""
                )
                call.url.contains("getLyricsBySongId") -> NavidromeHttpResponse(
                    200, "application/json", emptyMap(),
                    """{"subsonic-response":{"status":"ok","lyricsList":{"structuredLyrics":[{"synced":true,"offset":0,"line":[{"start":1200,"value":"Hello"},{"start":3500,"value":"World"}]}]}}}"""
                )
                else -> NavidromeHttpResponse(200, "application/json", emptyMap(), """{"subsonic-response":{"status":"ok"}}""")
            }
        }
        val dao = InMemoryNavidromeDao()
        dao.upsertPlaylist(NavidromePlaylistEntity("primary", "pl-smart", "Recently Added", songCount = 20))
        val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher()).apply {
            saveConfig(cfg)
        }
        val resolver = TwoTierEndpointResolver(repo, { _, _, t, u, _, _ -> TierProbeOutcome(t, u, true, 5L, 200, "OK") })
        val usageDao = InMemoryServiceUsageDao()
        val policy = ServiceTransferPolicy()
        val quotaMonitor = ServiceQuotaMonitor(repo, flowOf(emptySet()), resolver, policy, usageDao, ForegroundServiceQuotaTracker(usageDao))
        val client = NavidromeApiClient(repo, resolver, policy, quotaMonitor, NavidromeAuthCircuitBreaker(), transport)
        val syncMgr = NavidromeInteractionSyncManager(client, dao, stubMusicLibraryDao(), resolver)

        client.getOpenSubsonicExtensions()
        val mutation = syncMgr.renamePlaylist("pl-smart", "New Name")
        assertTrue(mutation is NavidromePlaylistMutationResult.ReadOnlySmartPlaylist)
        assertTrue(dao.getPlaylist("primary", "pl-smart")!!.isReadOnlySmartPlaylist)
        val postCall = transport.calls.last { it.url.contains("updatePlaylist") }
        assertEquals("POST", postCall.method)
        assertNotNull(postCall.formBody)

        val lyrics = client.getLyricsBySongId("s-1")
        assertNotNull(lyrics)
        assertEquals(LyricsSource.NAVIDROME, lyrics!!.source)
        assertTrue(lyrics.isSynced)
        assertEquals(2, lyrics.lines.size)

        // Quality selector & transcodeOffset URL params
        assertEquals(
            NavidromeStreamQuality.ORIGINAL,
            NavidromeMedia3StreamFactory.selectStreamQuality(TwoTierConnectionState.ACTIVE_TIER_1_LOCAL, true, "ORIGINAL", "OPUS_192K")
        )
        assertEquals(
            NavidromeStreamQuality.OPUS_192K,
            NavidromeMedia3StreamFactory.selectStreamQuality(TwoTierConnectionState.ACTIVE_TIER_2_HOSTED, false, "ORIGINAL", "OPUS_192K")
        )
        val streamSpec = client.buildStreamHttpSpec("s-1", NavidromeStreamQuality.OPUS_192K, timeOffsetSec = 42L)
        assertTrue(streamSpec.url.contains("format=opus"))
        assertTrue(streamSpec.url.contains("maxBitRate=192"))
        assertTrue(streamSpec.url.contains("timeOffset=42"))

        // Sensitive error sanitizer scrubs nds_ keys and t=/s= query params
        val cleaned = SensitiveErrorSanitizer.sanitizeMessage("GET /rest/ping?u=alice&t=abcdef&s=123456&apiKey=nds_abc123456789")
        assertFalse(cleaned!!.contains("abcdef"))
        assertFalse(cleaned.contains("123456"))
        assertFalse(cleaned.contains("nds_abc123456789"))

        // MusicVisibilityScope matches navidrome:primary when navidrome is configured
        val scope = MusicVisibilityScope(activeConfiguredRemoteServiceIds = setOf("navidrome"))
        val track = MusicTrackEntity(
            trackUri = NavidromeUriCodec.buildTrackUri("primary", "s-1"),
            title = "Track",
            artist = "Artist",
            albumArtist = "Artist",
            album = "Album",
            sourceType = NavidromeUriCodec.sourceTypeFor("primary")
        )
        assertTrue(scope.matches(track))
        assertFalse(MusicVisibilityScope(activeConfiguredRemoteServiceIds = emptySet()).matches(track))

        // .1337backup round-trip
        val payload = SuiteBackupArchivePayload(
            exportedAtEpochMs = 1_700_000_000_000L,
            appSettings = AppSettings(
                navidromeWifiStreamQuality = "ORIGINAL",
                navidromeRemoteStreamQuality = "OPUS_256K",
                streamReadAheadBufferSec = 60,
                navidromeOfflineCacheCapGb = 10
            ),
            serverConfigs = listOf(cfg)
        )
        val decoded = SuiteBackupJsonCodec.decodePayload(SuiteBackupJsonCodec.encodePayload(payload))!!
        assertEquals("OPUS_256K", decoded.appSettings.navidromeRemoteStreamQuality)
        assertEquals(60, decoded.appSettings.streamReadAheadBufferSec)
        assertEquals(10, decoded.appSettings.navidromeOfflineCacheCapGb)
        val decodedCfg = decoded.serverConfigs!!.single()
        assertEquals("X-Forwarded-For: 10.0.0.1", decodedCfg.customHeadersRaw)
        assertEquals(3, decodedCfg.navidromeMusicFolderId)
    }
}
