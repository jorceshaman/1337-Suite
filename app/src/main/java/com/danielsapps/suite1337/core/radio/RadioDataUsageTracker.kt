package com.danielsapps.suite1337.core.radio

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.data.local.ServiceUsageDao
import com.danielsapps.suite1337.data.local.ServiceUsageEntryEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * Live `TRANSPORT_WIFI` / `TRANSPORT_ETHERNET` vs. `TRANSPORT_CELLULAR` Internet Radio streaming
 * byte accounting backed by `ServiceUsageDao`. Persists flushed buckets under
 * [SERVICE_ID_RADIO_WIFI] and [SERVICE_ID_RADIO_CELLULAR].
 */
class RadioDataUsageTracker(
    private val usageDao: ServiceUsageDao,
    private val transportProvider: () -> RadioNetworkTransport,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val flushThresholdBytes: Long = DEFAULT_FLUSH_THRESHOLD_BYTES
) {
    private val sessionWifi = AtomicLong(0L)
    private val sessionCellular = AtomicLong(0L)
    private val pendingWifi = AtomicLong(0L)
    private val pendingCellular = AtomicLong(0L)
    private val persisted24hWifi = AtomicLong(0L)
    private val persisted24hCellular = AtomicLong(0L)
    private val persisted30dWifi = AtomicLong(0L)
    private val persisted30dCellular = AtomicLong(0L)

    private val _usageState = MutableStateFlow(RadioDataUsageSnapshot())
    val usageState: StateFlow<RadioDataUsageSnapshot> = _usageState.asStateFlow()

    suspend fun hydrateFromDao(nowMs: Long = clockMs()) {
        val entries30d = runCatching {
            usageDao.getUsageEntriesSince(nowMs - ROLLING_30D_MS)
        }.getOrDefault(emptyList())
        val cutoff24h = nowMs - ServiceQuotaMonitor.ROLLING_24H_MS
        var w24 = 0L; var c24 = 0L; var w30 = 0L; var c30 = 0L
        for (e in entries30d) {
            when (e.serviceId) {
                SERVICE_ID_RADIO_WIFI -> {
                    w30 += e.downloadedBytes
                    if (e.timestampMs >= cutoff24h) w24 += e.downloadedBytes
                }
                SERVICE_ID_RADIO_CELLULAR -> {
                    c30 += e.downloadedBytes
                    if (e.timestampMs >= cutoff24h) c24 += e.downloadedBytes
                }
            }
        }
        persisted24hWifi.set(w24)
        persisted24hCellular.set(c24)
        persisted30dWifi.set(w30)
        persisted30dCellular.set(c30)
        publishSnapshot()
    }

    fun onBytesRead(byteCount: Long, transportOverride: RadioNetworkTransport? = null) {
        if (byteCount <= 0L) return
        val transport = transportOverride ?: runCatching { transportProvider() }
            .getOrDefault(RadioNetworkTransport.WIFI_OR_ETHERNET)
        when (transport) {
            RadioNetworkTransport.CELLULAR -> {
                sessionCellular.addAndGet(byteCount)
                if (pendingCellular.addAndGet(byteCount) >= flushThresholdBytes) {
                    flushPendingAsync()
                }
            }
            RadioNetworkTransport.WIFI_OR_ETHERNET,
            RadioNetworkTransport.OTHER_OR_NONE -> {
                sessionWifi.addAndGet(byteCount)
                if (pendingWifi.addAndGet(byteCount) >= flushThresholdBytes) {
                    flushPendingAsync()
                }
            }
        }
        publishSnapshot(transport)
    }

    fun flushPendingAsync() {
        val w = pendingWifi.getAndSet(0L)
        val c = pendingCellular.getAndSet(0L)
        if (w <= 0L && c <= 0L) return
        scope.launch { persistDeltas(w, c, clockMs()) }
    }

    suspend fun flushPendingNow(nowMs: Long = clockMs()) {
        val w = pendingWifi.getAndSet(0L)
        val c = pendingCellular.getAndSet(0L)
        if (w <= 0L && c <= 0L) {
            publishSnapshot()
            return
        }
        persistDeltas(w, c, nowMs)
    }

    suspend fun resetUsageCounters() {
        sessionWifi.set(0L)
        sessionCellular.set(0L)
        pendingWifi.set(0L)
        pendingCellular.set(0L)
        persisted24hWifi.set(0L)
        persisted24hCellular.set(0L)
        persisted30dWifi.set(0L)
        persisted30dCellular.set(0L)
        usageDao.deleteUsageForService(SERVICE_ID_RADIO_WIFI)
        usageDao.deleteUsageForService(SERVICE_ID_RADIO_CELLULAR)
        publishSnapshot()
    }

    private suspend fun persistDeltas(wifiDelta: Long, cellDelta: Long, nowMs: Long) {
        if (wifiDelta > 0L) {
            usageDao.insertUsageEntry(
                ServiceUsageEntryEntity(
                    serviceId = SERVICE_ID_RADIO_WIFI,
                    downloadedBytes = wifiDelta,
                    operationType = "radio_stream",
                    timestampMs = nowMs
                )
            )
            persisted24hWifi.addAndGet(wifiDelta)
            persisted30dWifi.addAndGet(wifiDelta)
        }
        if (cellDelta > 0L) {
            usageDao.insertUsageEntry(
                ServiceUsageEntryEntity(
                    serviceId = SERVICE_ID_RADIO_CELLULAR,
                    downloadedBytes = cellDelta,
                    operationType = "radio_stream",
                    timestampMs = nowMs
                )
            )
            persisted24hCellular.addAndGet(cellDelta)
            persisted30dCellular.addAndGet(cellDelta)
        }
        publishSnapshot()
    }

    private fun publishSnapshot(active: RadioNetworkTransport? = null) {
        val currentTransport = active ?: runCatching { transportProvider() }
            .getOrDefault(RadioNetworkTransport.WIFI_OR_ETHERNET)
        val pendW = pendingWifi.get()
        val pendC = pendingCellular.get()
        _usageState.update {
            RadioDataUsageSnapshot(
                sessionWifiBytes = sessionWifi.get(),
                sessionCellularBytes = sessionCellular.get(),
                rolling24hWifiBytes = persisted24hWifi.get() + pendW,
                rolling24hCellularBytes = persisted24hCellular.get() + pendC,
                rolling30dWifiBytes = persisted30dWifi.get() + pendW,
                rolling30dCellularBytes = persisted30dCellular.get() + pendC,
                activeTransport = currentTransport
            )
        }
    }

    @OptIn(UnstableApi::class)
    fun asMedia3TransferListener(): TransferListener = object : TransferListener {
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
        override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
            if (isNetwork && bytesTransferred > 0) {
                onBytesRead(bytesTransferred.toLong())
            }
        }
        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
            if (isNetwork) flushPendingAsync()
        }
    }

    companion object {
        const val SERVICE_ID_RADIO_WIFI = "internet_radio_wifi"
        const val SERVICE_ID_RADIO_CELLULAR = "internet_radio_cellular"
        const val DEFAULT_FLUSH_THRESHOLD_BYTES = 256L * 1024L
        private const val ROLLING_30D_MS = 30L * 24L * 60L * 60L * 1000L

        fun androidTransportProvider(context: Context): () -> RadioNetworkTransport {
            val appCtx = context.applicationContext
            return {
                val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                val caps = cm?.activeNetwork?.let { runCatching { cm.getNetworkCapabilities(it) }.getOrNull() }
                when {
                    caps == null -> RadioNetworkTransport.OTHER_OR_NONE
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                        !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                        !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
                        RadioNetworkTransport.CELLULAR
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
                        RadioNetworkTransport.WIFI_OR_ETHERNET
                    else -> RadioNetworkTransport.OTHER_OR_NONE
                }
            }
        }
    }
}
