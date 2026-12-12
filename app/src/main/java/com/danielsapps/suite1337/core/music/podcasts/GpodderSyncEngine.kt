package com.danielsapps.suite1337.core.music.podcasts

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.network.RemoteTlsPinning
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.policy.TransferDirection
import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import com.danielsapps.suite1337.data.local.PodcastDao
import com.danielsapps.suite1337.data.local.PodcastPendingSyncActionEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.Base64
import javax.net.ssl.HttpsURLConnection

data class GpodderSubscriptionDelta(
    val add: List<String>,
    val remove: List<String>,
    val timestamp: Long
)

data class GpodderEpisodeAction(
    val podcast: String,
    val episode: String,
    val action: String,
    val startedSec: Int = 0,
    val positionSec: Int = 0,
    val totalSec: Int = 0,
    val timestampIso: String = "",
    val timestampEpochMs: Long = 0L
)

data class GpodderEpisodeDelta(
    val actions: List<GpodderEpisodeAction>,
    val timestamp: Long
)

/**
 * Pure-Kotlin codec for both **gPodder REST v2** (`/api/2/subscriptions/...`, `/api/2/episodes/...`)
 * and **Nextcloud gPodder Sync** (`/index.php/apps/gpoddersync/...`).
 */
object GpodderJsonCodec {

    fun parseSubscriptionDelta(json: String): GpodderSubscriptionDelta {
        val root = ImmichJson.parseObjectOrNull(json)
            ?: return GpodderSubscriptionDelta(emptyList(), emptyList(), 0L)
        return GpodderSubscriptionDelta(
            add = root.array("add")?.strings()?.filter { it.isNotBlank() }.orEmpty(),
            remove = root.array("remove")?.strings()?.filter { it.isNotBlank() }.orEmpty(),
            timestamp = root.long("timestamp") ?: 0L
        )
    }

    fun buildSubscriptionDeltaJson(add: List<String>, remove: List<String>): String =
        ImmichJson.stringify(
            ImmichJson.obj(
                "add" to add.distinct(),
                "remove" to remove.distinct()
            )
        )

    fun parseEpisodeDelta(json: String): GpodderEpisodeDelta {
        val root = ImmichJson.parseObjectOrNull(json)
            ?: return GpodderEpisodeDelta(emptyList(), 0L)
        val actions = root.array("actions")?.objects()?.mapNotNull { obj ->
            val podcast = obj.nonBlankString("podcast") ?: return@mapNotNull null
            val episode = obj.nonBlankString("episode") ?: return@mapNotNull null
            val action = obj.nonBlankString("action")?.lowercase() ?: return@mapNotNull null
            val tsIso = obj.nonBlankString("timestamp").orEmpty()
            val tsMs = if (tsIso.isNotBlank()) ImmichJson.parseIsoTimestampMs(tsIso) else 0L
            GpodderEpisodeAction(
                podcast = podcast,
                episode = episode,
                action = action,
                startedSec = obj.int("started") ?: 0,
                positionSec = obj.int("position") ?: 0,
                totalSec = obj.int("total") ?: 0,
                timestampIso = tsIso,
                timestampEpochMs = tsMs
            )
        }.orEmpty()
        return GpodderEpisodeDelta(
            actions = actions,
            timestamp = root.long("timestamp") ?: 0L
        )
    }

    fun buildEpisodeActionsJson(actions: List<PodcastPendingSyncActionEntity>): String =
        ImmichJson.stringify(
            ImmichJson.arr(
                actions.map { a ->
                    val iso = if (a.timestampEpochSec > 0L) {
                        Instant.ofEpochSecond(a.timestampEpochSec).toString()
                    } else {
                        Instant.ofEpochMilli(a.createdAtMs).toString()
                    }
                    ImmichJson.obj(
                        "podcast" to a.feedUrl,
                        "episode" to a.episodeUrl,
                        "action" to a.actionKind.lowercase(),
                        "timestamp" to iso,
                        "started" to a.startedSec.coerceAtLeast(0),
                        "position" to a.positionSec.coerceAtLeast(0),
                        "total" to a.totalSec.coerceAtLeast(0)
                    )
                }
            )
        )

    fun buildSubscriptionsUrl(baseUrl: String, config: RemoteServiceConfig, sinceSec: Long = 0L): String {
        val clean = baseUrl.trimEnd('/')
        return if (isNextcloudProvider(config)) {
            val root = clean.substringBefore("/index.php/").substringBefore("/remote.php/").substringBefore("/ocs/")
            "$root/index.php/apps/gpoddersync/subscriptions?since=$sinceSec"
        } else {
            val user = config.username.trim()
            val device = config.gpodderDeviceId.trim().ifBlank { "suite1337-android" }
            "$clean/api/2/subscriptions/$user/$device.json?since=$sinceSec"
        }
    }

    fun buildSubscriptionChangeUrl(baseUrl: String, config: RemoteServiceConfig): String {
        val clean = baseUrl.trimEnd('/')
        return if (isNextcloudProvider(config)) {
            val root = clean.substringBefore("/index.php/").substringBefore("/remote.php/").substringBefore("/ocs/")
            "$root/index.php/apps/gpoddersync/subscription_change/create"
        } else {
            val user = config.username.trim()
            val device = config.gpodderDeviceId.trim().ifBlank { "suite1337-android" }
            "$clean/api/2/subscriptions/$user/$device.json"
        }
    }

    fun buildEpisodeActionsUrl(baseUrl: String, config: RemoteServiceConfig, sinceSec: Long = 0L): String {
        val clean = baseUrl.trimEnd('/')
        return if (isNextcloudProvider(config)) {
            val root = clean.substringBefore("/index.php/").substringBefore("/remote.php/").substringBefore("/ocs/")
            "$root/index.php/apps/gpoddersync/episode_action?since=$sinceSec"
        } else {
            val user = config.username.trim()
            "$clean/api/2/episodes/$user.json?since=$sinceSec"
        }
    }

    fun buildEpisodeActionCreateUrl(baseUrl: String, config: RemoteServiceConfig): String {
        val clean = baseUrl.trimEnd('/')
        return if (isNextcloudProvider(config)) {
            val root = clean.substringBefore("/index.php/").substringBefore("/remote.php/").substringBefore("/ocs/")
            "$root/index.php/apps/gpoddersync/episode_action/create"
        } else {
            val user = config.username.trim()
            "$clean/api/2/episodes/$user.json"
        }
    }

    fun isNextcloudProvider(config: RemoteServiceConfig): Boolean =
        config.podcastSyncProvider.equals(PROVIDER_NEXTCLOUD, ignoreCase = true)

    const val PROVIDER_GPODDER_V2 = "GPODDER_V2"
    const val PROVIDER_NEXTCLOUD = "NEXTCLOUD_GPODDERSYNC"
}

/**
 * Optional 2-way podcast subscription & episode-action sync engine supporting **gPodder REST v2**
 * and **Nextcloud gPodder Sync** (`/index.php/apps/gpoddersync/...`).
 */
class GpodderSyncEngine(
    private val configRepository: ServerConfigRepository,
    private val endpointResolver: TwoTierEndpointResolver,
    private val transferPolicy: ServiceTransferPolicy,
    private val podcastDao: PodcastDao,
    private val onSubscribeRemoteFeed: suspend (String) -> Boolean,
    private val onUnsubscribeRemoteFeed: suspend (String) -> Unit
) {

    suspend fun syncNow(): GpodderSyncReport = transferPolicy.withTransferPermit(
        serviceId = RemoteServiceId.GPODDER,
        direction = TransferDirection.DOWNLOAD,
        sessionKey = RemoteServiceId.GPODDER.id
    ) {
        withContext(Dispatchers.IO) {
            val config = configRepository.getConfig(RemoteServiceId.GPODDER)
            if (!config.isEnabled || !config.hasSavedCredentials) {
                return@withContext GpodderSyncReport()
            }
            var snap = endpointResolver.getSnapshot(RemoteServiceId.GPODDER)
            if (!snap.state.isReachable || snap.activeBaseUrl.isNullOrBlank()) {
                snap = endpointResolver.resolve(RemoteServiceId.GPODDER, configOverride = config)
            }
            val baseUrl = snap.activeBaseUrl?.takeIf { it.isNotBlank() }
                ?: throw GpodderSyncException("Podcast sync server is unreachable.")

            val pending = podcastDao.getPendingSyncActions()
            val pendingSubAdds = pending
                .filter { it.actionKind == PodcastPendingSyncActionEntity.KIND_SUBSCRIBE }
                .map { it.feedUrl }
                .distinct()
            val pendingSubRemoves = pending
                .filter { it.actionKind == PodcastPendingSyncActionEntity.KIND_UNSUBSCRIBE }
                .map { it.feedUrl }
                .distinct()
            val pendingEpActions = pending.filter {
                it.actionKind != PodcastPendingSyncActionEntity.KIND_SUBSCRIBE &&
                    it.actionKind != PodcastPendingSyncActionEntity.KIND_UNSUBSCRIBE &&
                    it.episodeUrl.isNotBlank()
            }

            // 1. Push pending local subscription changes
            if (pendingSubAdds.isNotEmpty() || pendingSubRemoves.isNotEmpty()) {
                val payload = GpodderJsonCodec.buildSubscriptionDeltaJson(pendingSubAdds, pendingSubRemoves)
                executeHttp(
                    url = GpodderJsonCodec.buildSubscriptionChangeUrl(baseUrl, config),
                    method = "POST",
                    config = config,
                    bodyJson = payload
                )
            }

            // 2. Pull remote subscription changes
            val subBody = executeHttp(
                url = GpodderJsonCodec.buildSubscriptionsUrl(baseUrl, config, sinceSec = 0L),
                method = "GET",
                config = config
            )
            val subDelta = GpodderJsonCodec.parseSubscriptionDelta(subBody)
            val localFeeds = podcastDao.getSubscribedShows().map { it.feedUrl }.toSet()
            var added = 0
            var removed = 0
            subDelta.add.forEach { feedUrl ->
                if (feedUrl !in localFeeds && feedUrl !in pendingSubRemoves) {
                    if (runCatching { onSubscribeRemoteFeed(feedUrl) }.getOrDefault(false)) added++
                }
            }
            subDelta.remove.forEach { feedUrl ->
                if (feedUrl in localFeeds && feedUrl !in pendingSubAdds) {
                    runCatching { onUnsubscribeRemoteFeed(feedUrl) }
                    removed++
                }
            }

            // 3. Push pending episode actions
            if (pendingEpActions.isNotEmpty()) {
                executeHttp(
                    url = GpodderJsonCodec.buildEpisodeActionCreateUrl(baseUrl, config),
                    method = "POST",
                    config = config,
                    bodyJson = GpodderJsonCodec.buildEpisodeActionsJson(pendingEpActions)
                )
            }

            // 4. Pull remote episode actions & apply only newer play positions
            val epBody = executeHttp(
                url = GpodderJsonCodec.buildEpisodeActionsUrl(baseUrl, config, sinceSec = 0L),
                method = "GET",
                config = config
            )
            val epDelta = GpodderJsonCodec.parseEpisodeDelta(epBody)
            var updatedEps = 0
            epDelta.actions.forEach { action ->
                if (action.action != "play") return@forEach
                val ep = podcastDao.getEpisodeByEnclosureUrl(action.episode) ?: return@forEach
                if (action.timestampEpochMs <= ep.lastPlayedAtMs && ep.lastPlayedAtMs > 0L) return@forEach
                val posMs = (action.positionSec.coerceAtLeast(0) * 1000L)
                val isPlayed = action.totalSec > 0 && action.positionSec >= (action.totalSec * 0.92f).toInt()
                podcastDao.updateEpisodeProgress(
                    episodeId = ep.episodeId,
                    positionMs = posMs,
                    isPlayed = isPlayed,
                    lastPlayedAtMs = action.timestampEpochMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                    completedAtMs = if (isPlayed) action.timestampEpochMs.takeIf { it > 0L } ?: System.currentTimeMillis() else ep.completedAtMs
                )
                updatedEps++
            }

            if (pending.isNotEmpty()) {
                podcastDao.deletePendingSyncActionsByIdsChunked(pending.map { it.id })
            }
            GpodderSyncReport(addedSubscriptions = added, removedSubscriptions = removed, updatedEpisodes = updatedEps)
        }
    }

    private fun executeHttp(
        url: String,
        method: String,
        config: RemoteServiceConfig,
        bodyJson: String? = null
    ): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            if (this is HttpsURLConnection) {
                RemoteTlsPinning.applyToHttpsConnection(
                    conn = this,
                    pinnedFingerprint = config.pinnedHostFingerprint,
                    useClassicalTlsFallback = config.useClassicalTlsFallback
                )
            }
            requestMethod = method
            instanceFollowRedirects = false
            connectTimeout = 5_000
            readTimeout = 30_000
            setRequestProperty("Accept", "application/json")
            if (GpodderJsonCodec.isNextcloudProvider(config)) {
                setRequestProperty("OCS-APIRequest", "true")
            }
            val secret = config.password.ifEmpty { config.apiKeyOrToken }
            if (config.username.isNotBlank() && secret.isNotEmpty()) {
                val creds = "${config.username}:$secret".toByteArray(StandardCharsets.UTF_8)
                setRequestProperty("Authorization", "Basic ${Base64.getEncoder().encodeToString(creds)}")
            }
            if (bodyJson != null) {
                setRequestProperty("Content-Type", "application/json")
                doOutput = true
            }
        }
        return try {
            if (bodyJson != null) {
                val bytes = bodyJson.toByteArray(StandardCharsets.UTF_8)
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.outputStream.use { it.write(bytes) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw GpodderSyncException(
                    SensitiveErrorSanitizer.sanitizeMessage("HTTP $code: $body").orEmpty().ifBlank { "HTTP $code" }
                )
            }
            body
        } finally {
            runCatching { conn.disconnect() }
        }
    }
}
