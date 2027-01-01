package com.danielsapps.suite1337.core.gallery

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.os.Build
import com.danielsapps.suite1337.data.local.MediaMetadataCacheDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class GeotaggedMediaPoint(
    val item: GalleryMediaItem,
    val latitude: Double,
    val longitude: Double,
    val cachedPlaceLabel: String? = null
)

data class LocationCluster(
    val id: String,
    val latitude: Double,
    val longitude: Double,
    val displayLabel: String,
    val coordinateLabel: String,
    val items: List<GalleryMediaItem>,
    val coverItem: GalleryMediaItem
) {
    val itemCount: Int get() = items.size
}

/**
 * Offline-first GPS Places clustering engine.
 *
 * - Extracts & caches GPS coordinates from photo EXIF and video ISO-6709 tags on [Dispatchers.IO].
 * - Clusters geotagged items using Haversine proximity.
 * - Resolves human-readable city/region labels via Android's [Geocoder] when available,
 *   and falls back cleanly to formatted coordinates (e.g. `37.77°N, 122.42°W`) when offline.
 */
class OfflinePlacesClusterer(
    private val context: Context,
    private val searchEngine: OfflineMediaSearchEngine,
    private val metadataCacheDao: MediaMetadataCacheDao,
    private val geoNamesGeocoder: com.danielsapps.suite1337.core.gallery.places.OfflineGeoNamesReverseGeocoder =
        com.danielsapps.suite1337.core.gallery.places.OfflineGeoNamesReverseGeocoder(context)
) {

    suspend fun buildLocationClusters(
        allItems: List<GalleryMediaItem>,
        radiusKm: Double = DEFAULT_CLUSTER_RADIUS_KM,
        sortOption: GallerySortOption = GallerySortOption.DATE_TAKEN_DESC
    ): List<LocationCluster> = withContext(Dispatchers.IO) {
        // Ensure EXIF/video GPS coordinates are cached in Room on Dispatchers.IO
        searchEngine.indexMissingMetadata(allItems, maxItemsPerPass = 500)

        val cachedByUri = metadataCacheDao.getGeotaggedTuples().associateBy { it.uri }
        val points = allItems.mapNotNull { item ->
            val cached = cachedByUri[item.uri.toString()] ?: return@mapNotNull null
            val lat = cached.latitude
            val lon = cached.longitude
            if (!isValidCoordinate(lat, lon)) return@mapNotNull null
            GeotaggedMediaPoint(
                item = item,
                latitude = lat,
                longitude = lon,
                cachedPlaceLabel = cached.placeLabel
            )
        }

        val rawClusters = clusterPoints(points, radiusKm, sortOption)

        // Resolve city/region label per cluster via Geocoder (clean coordinate fallback when offline)
        rawClusters.map { cluster ->
            val alreadyNamed = cluster.displayLabel != cluster.coordinateLabel
            if (alreadyNamed) {
                cluster
            } else {
                val resolved = resolveCityOrRegionOfflineSafe(cluster.latitude, cluster.longitude)
                if (!resolved.isNullOrBlank()) {
                    // Chunked batch update in Room instead of per-item transactions
                    val urisToUpdate = cluster.items.mapNotNull { item ->
                        val uriStr = item.uri.toString()
                        val existing = cachedByUri[uriStr]
                        if (existing != null && existing.placeLabel.isNullOrBlank()) uriStr else null
                    }
                    if (urisToUpdate.isNotEmpty()) {
                        runCatching {
                            metadataCacheDao.updatePlaceLabelChunked(urisToUpdate, resolved)
                        }
                    }
                    cluster.copy(displayLabel = resolved)
                } else {
                    cluster
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun resolveCityOrRegionOfflineSafe(lat: Double, lon: Double): String? {
        // Primary: 100% offline, Play-Services-free GeoNames cities15000 spatial lookup
        val offlineCity = runCatching { geoNamesGeocoder.resolveLabel(lat, lon) }.getOrNull()
        if (!offlineCity.isNullOrBlank()) return offlineCity

        if (!Geocoder.isPresent()) return null
        val geocoder = Geocoder(context, Locale.getDefault())
        return try {
            val addresses: List<Address> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                suspendCancellableCoroutine { cont ->
                    geocoder.getFromLocation(lat, lon, 1, object : Geocoder.GeocodeListener {
                        override fun onGeocode(results: MutableList<Address>) {
                            if (cont.isActive) cont.resume(results)
                        }

                        override fun onError(errorMessage: String?) {
                            if (cont.isActive) cont.resume(emptyList())
                        }
                    })
                }
            } else {
                geocoder.getFromLocation(lat, lon, 1).orEmpty()
            }
            val addr = addresses.firstOrNull() ?: return null
            formatAddressLabel(addr)
        } catch (_: Throwable) {
            // Expected when offline or Geocoder backend is unavailable -> fallback to coordinates
            null
        }
    }

    companion object {
        const val DEFAULT_CLUSTER_RADIUS_KM = 25.0
        private const val EARTH_RADIUS_KM = 6371.0

        fun isValidCoordinate(lat: Double, lon: Double): Boolean {
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return false
            return !(abs(lat) < 0.0001 && abs(lon) < 0.0001)
        }

        fun formatCoordinates(lat: Double, lon: Double): String {
            val ns = if (lat >= 0.0) "N" else "S"
            val ew = if (lon >= 0.0) "E" else "W"
            return String.format(Locale.US, "%.2f°%s, %.2f°%s", abs(lat), ns, abs(lon), ew)
        }

        fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val radLat1 = Math.toRadians(lat1)
            val radLat2 = Math.toRadians(lat2)
            val a = sin(dLat / 2) * sin(dLat / 2) +
                cos(radLat1) * cos(radLat2) * sin(dLon / 2) * sin(dLon / 2)
            val c = 2 * atan2(sqrt(a), sqrt((1.0 - a).coerceAtLeast(0.0)))
            return EARTH_RADIUS_KM * c
        }

        /**
         * Pure, deterministic, unit-testable Haversine clusterer for geotagged media.
         */
        fun clusterPoints(
            points: List<GeotaggedMediaPoint>,
            radiusKm: Double = DEFAULT_CLUSTER_RADIUS_KM,
            sortOption: GallerySortOption = GallerySortOption.DATE_TAKEN_DESC
        ): List<LocationCluster> {
            if (points.isEmpty()) return emptyList()

            class MutableCluster(
                var sumLat: Double,
                var sumLon: Double,
                val members: MutableList<GeotaggedMediaPoint>
            ) {
                val centerLat: Double get() = sumLat / members.size
                val centerLon: Double get() = sumLon / members.size
            }

            val itemComparator = GallerySortComparators.mediaComparator(sortOption)
            val sorted = points.sortedWith { a, b -> itemComparator.compare(a.item, b.item) }
            val clusters = mutableListOf<MutableCluster>()

            for (point in sorted) {
                if (!isValidCoordinate(point.latitude, point.longitude)) continue
                val nearest = clusters.minByOrNull { cluster ->
                    haversineKm(cluster.centerLat, cluster.centerLon, point.latitude, point.longitude)
                }
                if (nearest != null &&
                    haversineKm(nearest.centerLat, nearest.centerLon, point.latitude, point.longitude) <= radiusKm
                ) {
                    nearest.members += point
                    nearest.sumLat += point.latitude
                    nearest.sumLon += point.longitude
                } else {
                    clusters += MutableCluster(
                        sumLat = point.latitude,
                        sumLon = point.longitude,
                        members = mutableListOf(point)
                    )
                }
            }

            return clusters.mapIndexed { idx, cluster ->
                val lat = cluster.centerLat
                val lon = cluster.centerLon
                val coordLabel = formatCoordinates(lat, lon)
                val cachedName = cluster.members.firstNotNullOfOrNull {
                    it.cachedPlaceLabel?.takeIf { lbl -> lbl.isNotBlank() }
                }
                val items = GallerySortComparators.sortMediaItems(cluster.members.map { it.item }, sortOption)
                LocationCluster(
                    id = "place_${idx}_${String.format(Locale.US, "%.2f_%.2f", lat, lon)}",
                    latitude = lat,
                    longitude = lon,
                    displayLabel = cachedName ?: coordLabel,
                    coordinateLabel = coordLabel,
                    items = items,
                    coverItem = items.first()
                )
            }.sortedWith(
                compareByDescending<LocationCluster> { it.itemCount }
                    .thenBy(GallerySortComparators::compareNaturalCaseInsensitive) { it.displayLabel }
                    .thenBy { it.id }
            )
        }

        internal fun formatAddressLabel(addr: Address): String? {
            val city = addr.locality?.takeIf { it.isNotBlank() }
                ?: addr.subAdminArea?.takeIf { it.isNotBlank() }
            val region = addr.adminArea?.takeIf { it.isNotBlank() }
                ?: addr.countryName?.takeIf { it.isNotBlank() }
            return listOfNotNull(city, region)
                .distinct()
                .joinToString(", ")
                .takeIf { it.isNotBlank() }
        }
    }
}
