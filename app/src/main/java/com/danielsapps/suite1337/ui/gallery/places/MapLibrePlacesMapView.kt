package com.danielsapps.suite1337.ui.gallery.places

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddLocationAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.danielsapps.suite1337.core.gallery.LocationCluster
import com.danielsapps.suite1337.core.gallery.places.GeoTrackOverlay
import com.danielsapps.suite1337.core.gallery.places.PmtilesAndMapStyleBuilder
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import java.io.File

private const val SRC_PHOTO_PINS = "suite_photo_pins"
private const val SRC_TRACK_LINE = "suite_track_line"
private const val LAYER_TRACK_LINE = "suite_track_layer"
private const val LAYER_CLUSTER_ICON = "suite_cluster_icon_layer"
private const val LAYER_SINGLE_PIN = "suite_single_pin_layer"

private const val IMG_SINGLE_PIN = "suite_pin_single"
private const val IMG_CLUSTER_SM = "suite_cluster_sm"
private const val IMG_CLUSTER_MD = "suite_cluster_md"
private const val IMG_CLUSTER_LG = "suite_cluster_lg"

/**
 * Play-Services-free, 100% offline **MapLibre Native Android** vector map view for `PlacesScreen`.
 *
 * - Lifecycle-bound `MapView` deterministically destroyed in `DisposableEffect.onDispose`.
 * - Smooth pinch-zoom photo pin clustering rendered with local Canvas badge bitmaps (zero remote
 *   glyphs/sprites/tiles).
 * - Renders optional `.pmtiles` regional archives and `.gpx`/`.kml` track polyline overlays.
 * - Exposes live map center coordinates for precision pin placement and screen-to-LatLng projection
 *   for interactive **Drag-to-Map Photo Geotagging**.
 */
@Composable
fun MapLibrePlacesMapView(
    clusters: List<LocationCluster>,
    trackOverlay: GeoTrackOverlay?,
    activePmtilesFile: File?,
    isDarkTheme: Boolean,
    showGeotagCrosshair: Boolean,
    onClusterClick: (String) -> Unit,
    onCenterChanged: (latitude: Double, longitude: Double) -> Unit,
    onMapReadyProjection: ((screenX: Float, screenY: Float) -> Pair<Double, Double>?) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    remember(context) {
        runCatching { MapLibre.getInstance(context.applicationContext) }
        true
    }

    var mapInstance by remember { mutableStateOf<MapLibreMap?>(null) }
    var worldFile by remember { mutableStateOf<File?>(null) }
    var mapSize by remember { mutableStateOf(IntSize.Zero) }
    var hasFittedBounds by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        worldFile = runCatching { PmtilesAndMapStyleBuilder.ensureWorldGeoJsonExtracted(context) }.getOrNull()
    }

    val mapView = remember(context) {
        MapView(context).apply {
            onCreate(null)
        }
    }

    DisposableEffect(mapView, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> runCatching { mapView.onStart() }
                Lifecycle.Event.ON_RESUME -> runCatching { mapView.onResume() }
                Lifecycle.Event.ON_PAUSE -> runCatching { mapView.onPause() }
                Lifecycle.Event.ON_STOP -> runCatching { mapView.onStop() }
                Lifecycle.Event.ON_DESTROY -> runCatching { mapView.onDestroy() }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            runCatching { mapView.onPause() }
            runCatching { mapView.onStop() }
            runCatching { mapView.onDestroy() }
            mapInstance = null
        }
    }

    // Load offline style JSON whenever world GeoJSON, PMTiles archive, or theme changes
    LaunchedEffect(mapInstance, worldFile, activePmtilesFile, isDarkTheme) {
        val map = mapInstance ?: return@LaunchedEffect
        val geo = worldFile ?: return@LaunchedEffect
        val styleJson = PmtilesAndMapStyleBuilder.buildOfflineStyleJson(
            worldGeoJsonFile = geo,
            pmtilesFile = activePmtilesFile,
            isDarkMode = isDarkTheme
        )
        map.setStyle(Style.Builder().fromJson(styleJson)) { style ->
            installBadgeBitmaps(style)
            updatePhotoPinSource(style, clusters)
            updateTrackOverlaySource(style, trackOverlay)
            if (!hasFittedBounds) {
                fitCameraToContent(map, clusters, trackOverlay)
                hasFittedBounds = true
            }
        }
    }

    // Refresh pin clusters & track polyline when data changes
    LaunchedEffect(mapInstance, clusters, trackOverlay) {
        val map = mapInstance ?: return@LaunchedEffect
        val style = map.style ?: return@LaunchedEffect
        updatePhotoPinSource(style, clusters)
        updateTrackOverlaySource(style, trackOverlay)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { mapSize = it }
    ) {
        AndroidView(
            factory = {
                mapView.apply {
                    getMapAsync { map ->
                        map.uiSettings.isAttributionEnabled = false
                        map.uiSettings.isLogoEnabled = false
                        map.addOnCameraIdleListener {
                            val target = map.cameraPosition.target ?: return@addOnCameraIdleListener
                            onCenterChanged(target.latitude, target.longitude)
                        }
                        map.addOnMapClickListener { latLng ->
                            val pt = map.projection.toScreenLocation(latLng)
                            val pinFeatures = map.queryRenderedFeatures(pt, LAYER_SINGLE_PIN)
                            val cid = pinFeatures.firstOrNull()?.getStringProperty("clusterId")
                            if (!cid.isNullOrBlank()) {
                                onClusterClick(cid)
                                return@addOnMapClickListener true
                            }
                            val clusterFeatures = map.queryRenderedFeatures(pt, LAYER_CLUSTER_ICON)
                            val firstCluster = clusterFeatures.firstOrNull()
                            if (firstCluster != null) {
                                val nextZoom = (map.cameraPosition.zoom + 2.0).coerceAtMost(18.0)
                                map.animateCamera(CameraUpdateFactory.newLatLngZoom(latLng, nextZoom))
                                return@addOnMapClickListener true
                            }
                            false
                        }
                        onMapReadyProjection { sx, sy ->
                            val latLng = runCatching {
                                map.projection.fromScreenLocation(PointF(sx, sy))
                            }.getOrNull() ?: return@onMapReadyProjection null
                            latLng.latitude to latLng.longitude
                        }
                        mapInstance = map
                    }
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        if (showGeotagCrosshair) {
            Icon(
                imageVector = Icons.Default.AddLocationAlt,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(bottom = 24.dp)
                    .size(40.dp)
            )
        }
    }
}

private fun installBadgeBitmaps(style: Style) {
    style.addImage(IMG_SINGLE_PIN, drawBadgeBitmap(Color.parseColor("#2563EB"), Color.WHITE, "●", 44))
    style.addImage(IMG_CLUSTER_SM, drawBadgeBitmap(Color.parseColor("#0EA5E9"), Color.WHITE, "2+", 52))
    style.addImage(IMG_CLUSTER_MD, drawBadgeBitmap(Color.parseColor("#F59E0B"), Color.BLACK, "10+", 60))
    style.addImage(IMG_CLUSTER_LG, drawBadgeBitmap(Color.parseColor("#EF4444"), Color.WHITE, "50+", 68))
}

private fun drawBadgeBitmap(fillColor: Int, textColor: Int, label: String, sizePx: Int): Bitmap {
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val cx = sizePx / 2f
    val cy = sizePx / 2f
    val r = (sizePx / 2f) - 3f
    val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    canvas.drawCircle(cx, cy, r + 2f, borderPaint)
    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = fillColor
        style = Paint.Style.FILL
    }
    canvas.drawCircle(cx, cy, r - 1f, fillPaint)
    val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = textColor
        textAlign = Paint.Align.CENTER
        textSize = sizePx * 0.34f
        isFakeBoldText = true
    }
    val textY = cy - (textPaint.descent() + textPaint.ascent()) / 2f
    canvas.drawText(label, cx, textY, textPaint)
    return bmp
}

private fun updatePhotoPinSource(style: Style, clusters: List<LocationCluster>) {
    val features = clusters.map { cluster ->
        Feature.fromGeometry(Point.fromLngLat(cluster.longitude, cluster.latitude)).apply {
            addStringProperty("clusterId", cluster.id)
            addStringProperty("label", cluster.displayLabel)
            addNumberProperty("count", cluster.itemCount)
        }
    }
    val fc = FeatureCollection.fromFeatures(features)
    val existing = style.getSourceAs<GeoJsonSource>(SRC_PHOTO_PINS)
    if (existing != null) {
        existing.setGeoJson(fc)
        return
    }
    val options = GeoJsonOptions()
        .withCluster(true)
        .withClusterMaxZoom(13)
        .withClusterRadius(48)
    style.addSource(GeoJsonSource(SRC_PHOTO_PINS, fc, options))

    val clusterLayer = SymbolLayer(LAYER_CLUSTER_ICON, SRC_PHOTO_PINS).withFilter(
        Expression.has("point_count")
    ).withProperties(
        PropertyFactory.iconImage(
            Expression.step(
                Expression.get("point_count"),
                Expression.literal(IMG_CLUSTER_SM),
                Expression.stop(10, Expression.literal(IMG_CLUSTER_MD)),
                Expression.stop(50, Expression.literal(IMG_CLUSTER_LG))
            )
        ),
        PropertyFactory.iconAllowOverlap(true),
        PropertyFactory.iconIgnorePlacement(true)
    )
    style.addLayer(clusterLayer)

    val singleLayer = SymbolLayer(LAYER_SINGLE_PIN, SRC_PHOTO_PINS).withFilter(
        Expression.not(Expression.has("point_count"))
    ).withProperties(
        PropertyFactory.iconImage(IMG_SINGLE_PIN),
        PropertyFactory.iconAllowOverlap(true),
        PropertyFactory.iconIgnorePlacement(true)
    )
    style.addLayer(singleLayer)
}

private fun updateTrackOverlaySource(style: Style, track: GeoTrackOverlay?) {
    val fc = if (track != null && track.points.size >= 2) {
        val pts = track.points.map { Point.fromLngLat(it.longitude, it.latitude) }
        FeatureCollection.fromFeature(Feature.fromGeometry(LineString.fromLngLats(pts)))
    } else {
        FeatureCollection.fromFeatures(emptyArray())
    }
    val existing = style.getSourceAs<GeoJsonSource>(SRC_TRACK_LINE)
    if (existing != null) {
        existing.setGeoJson(fc)
        return
    }
    style.addSource(GeoJsonSource(SRC_TRACK_LINE, fc))
    val layer = LineLayer(LAYER_TRACK_LINE, SRC_TRACK_LINE).withProperties(
        PropertyFactory.lineColor("#F97316"),
        PropertyFactory.lineWidth(3.5f),
        PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
        PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
    )
    if (style.getLayer(LAYER_CLUSTER_ICON) != null) {
        style.addLayerBelow(layer, LAYER_CLUSTER_ICON)
    } else {
        style.addLayer(layer)
    }
}

private fun fitCameraToContent(
    map: MapLibreMap,
    clusters: List<LocationCluster>,
    track: GeoTrackOverlay?
) {
    val coords = ArrayList<LatLng>()
    clusters.forEach { coords += LatLng(it.latitude, it.longitude) }
    track?.points?.forEach { coords += LatLng(it.latitude, it.longitude) }
    if (coords.isEmpty()) {
        map.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(20.0, 0.0), 1.5))
        return
    }
    if (coords.size == 1) {
        map.moveCamera(CameraUpdateFactory.newLatLngZoom(coords.first(), 9.0))
        return
    }
    val bounds = LatLngBounds.Builder().includes(coords).build()
    runCatching { map.moveCamera(CameraUpdateFactory.newLatLngBounds(bounds, 96)) }
}
