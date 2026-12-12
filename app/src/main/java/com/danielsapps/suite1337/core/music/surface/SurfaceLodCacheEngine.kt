package com.danielsapps.suite1337.core.music.surface

import com.danielsapps.suite1337.ui.music.surface.SurfaceLodTier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap

data class SurfaceTileRequest(
    val albumKey: String,
    val artworkUri: String?,
    val isLocal: Boolean
)

/**
 * Pure-Kotlin two-tier byte-bounded LRU LOD cache engine (`64x64` fast pan/zoom -> `256x256` settled).
 *
 * - Keeps all LRU eviction, frustum culling, `Semaphore` decode concurrency, atomic `inFlight`
 *   registration/removal, cancelled-decode cache-repopulation protection, local-vs-remote routing,
 *   and `TRIM_MEMORY_UI_HIDDEN` (20) / `TRIM_MEMORY_BACKGROUND` (40) handling testable on the JVM.
 */
class SurfaceLodCacheEngine<T : Any>(
    private val maxLowBytes: Long,
    private val maxHighBytes: Long,
    private val sizeOf: (T) -> Long,
    private val isValid: (T) -> Boolean = { true },
    private val maxConcurrentDecodes: Int = 4,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val onChanged: () -> Unit = {},
    private val decodeTile: suspend (request: SurfaceTileRequest, tier: SurfaceLodTier) -> T?
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val decodeSemaphore = Semaphore(maxConcurrentDecodes.coerceAtLeast(1))
    private val inFlight = ConcurrentHashMap<String, Job>()

    private val lowCache = ByteBoundedLru<T>(maxLowBytes, sizeOf)
    private val highCache = ByteBoundedLru<T>(maxHighBytes, sizeOf)

    fun getBest(albumKey: String, preferHigh: Boolean): T? {
        if (preferHigh) {
            highCache.get(albumKey)?.let { if (isValid(it)) return it }
        }
        lowCache.get(albumKey)?.let { if (isValid(it)) return it }
        return if (!preferHigh) {
            highCache.get(albumKey)?.takeIf(isValid)
        } else {
            null
        }
    }

    fun requestVisibleTiles(
        requests: List<SurfaceTileRequest>,
        tier: SurfaceLodTier
    ) {
        val visibleKeys = HashSet<String>(requests.size * 2)
        for (req in requests) {
            visibleKeys += req.albumKey
            if (req.artworkUri.isNullOrBlank()) continue
            val alreadyLoaded = when (tier) {
                SurfaceLodTier.LOW_64 -> lowCache.peek(req.albumKey)?.let(isValid) == true
                SurfaceLodTier.HIGH_256 -> highCache.peek(req.albumKey)?.let(isValid) == true
            }
            if (alreadyLoaded) continue
            val jobKey = "${req.albumKey}:${tier.px}"

            // LAZY: register atomically via putIfAbsent before starting so a fast completion's
            // two-arg remove(jobKey, job) cannot race registration or evict a newer replacement job.
            val job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    decodeSemaphore.withPermit {
                        currentCoroutineContext().ensureActive()
                        val decoded = decodeTile(req, tier)
                        // Cancelled (scrolled off-screen / trimmed) during decode: never repopulate cache.
                        currentCoroutineContext().ensureActive()
                        if (decoded != null && isValid(decoded)) {
                            when (tier) {
                                SurfaceLodTier.LOW_64 -> lowCache.put(req.albumKey, decoded)
                                SurfaceLodTier.HIGH_256 -> highCache.put(req.albumKey, decoded)
                            }
                            onChanged()
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Best-effort cover art decode; leave tile absent on failure.
                } finally {
                    val self = currentCoroutineContext()[Job]
                    if (self != null) {
                        inFlight.remove(jobKey, self)
                    } else {
                        inFlight.remove(jobKey)
                    }
                }
            }
            val existing = inFlight.putIfAbsent(jobKey, job)
            if (existing == null) {
                job.start()
            } else {
                job.cancel()
            }
        }

        // Cancel decode jobs for tiles that scrolled off screen.
        val iterator = inFlight.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val albumKey = entry.key.substringBeforeLast(':')
            if (albumKey !in visibleKeys) {
                val job = entry.value
                if (inFlight.remove(entry.key, job)) {
                    job.cancel()
                }
            }
        }
    }

    fun evictOffScreen(visibleAlbumKeys: Set<String>) {
        var changed = false
        for (key in highCache.keysSnapshot()) {
            if (key !in visibleAlbumKeys) {
                if (highCache.remove(key) != null) {
                    changed = true
                }
            }
        }
        if (changed) onChanged()
    }

    fun onTrimMemory(level: Int) {
        if (level >= TRIM_MEMORY_BACKGROUND_LEVEL) {
            clear()
        } else if (level >= TRIM_MEMORY_UI_HIDDEN_LEVEL) {
            cancelAllInFlight()
            highCache.evictAll()
            onChanged()
        }
    }

    fun clear() {
        cancelAllInFlight()
        lowCache.evictAll()
        highCache.evictAll()
        onChanged()
    }

    fun dispose() {
        clear()
        scope.cancel()
    }

    fun lowSizeBytes(): Long = lowCache.totalBytes()
    fun highSizeBytes(): Long = highCache.totalBytes()
    fun lowKeys(): Set<String> = lowCache.keysSnapshot()
    fun highKeys(): Set<String> = highCache.keysSnapshot()
    fun inFlightCount(): Int = inFlight.size

    private fun cancelAllInFlight() {
        val snapshot = inFlight.entries.toList()
        for ((key, job) in snapshot) {
            if (inFlight.remove(key, job)) {
                job.cancel()
            }
        }
    }

    private class ByteBoundedLru<V : Any>(
        private val maxBytes: Long,
        private val sizeOf: (V) -> Long
    ) {
        private val map = LinkedHashMap<String, V>(16, 0.75f, true)
        private var currentBytes = 0L

        @Synchronized
        fun get(key: String): V? = map[key]

        /** Non-access-ordered existence check so cache lookups inside requestVisibleTiles never scramble LRU order. */
        @Synchronized
        fun peek(key: String): V? {
            if (!map.containsKey(key)) return null
            // Read via entries? No, LinkedHashMap(accessOrder=true).get() mutates order; scan or keep insertion-free lookup.
            for (entry in map.entries) {
                if (entry.key == key) return entry.value
            }
            return null
        }

        @Synchronized
        fun put(key: String, value: V) {
            val itemSize = sizeOf(value).coerceAtLeast(1L)
            map.remove(key)?.let { prev ->
                currentBytes = (currentBytes - sizeOf(prev).coerceAtLeast(1L)).coerceAtLeast(0L)
            }
            if (itemSize > maxBytes) {
                return
            }
            map[key] = value
            currentBytes += itemSize
            val iterator = map.entries.iterator()
            while (currentBytes > maxBytes && iterator.hasNext()) {
                val eldest = iterator.next()
                currentBytes = (currentBytes - sizeOf(eldest.value).coerceAtLeast(1L)).coerceAtLeast(0L)
                iterator.remove()
            }
        }

        @Synchronized
        fun remove(key: String): V? {
            val removed = map.remove(key) ?: return null
            currentBytes = (currentBytes - sizeOf(removed).coerceAtLeast(1L)).coerceAtLeast(0L)
            return removed
        }

        @Synchronized
        fun evictAll() {
            map.clear()
            currentBytes = 0L
        }

        @Synchronized
        fun keysSnapshot(): Set<String> = LinkedHashSet(map.keys)

        @Synchronized
        fun totalBytes(): Long = currentBytes
    }

    companion object {
        const val TRIM_MEMORY_UI_HIDDEN_LEVEL = 20
        const val TRIM_MEMORY_BACKGROUND_LEVEL = 40
    }
}
