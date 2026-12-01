package com.example.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.view.Gravity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.LatLngBounds
import com.google.android.gms.maps.model.MarkerOptions
import com.google.android.gms.maps.model.PolylineOptions
import okhttp3.OkHttpClient
import org.maplibre.android.MapLibre
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.Style
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

data class GeoPoint(val lat: Double, val lng: Double)

enum class MarkerKind(val title: String, val color: Int) {
    PICKUP("Pickup", Color.rgb(16, 185, 129)),
    DROPOFF("Destination", Color.rgb(239, 68, 68)),
    PILOT("Pilot", Color.rgb(18, 103, 232)),
}

/** What to draw, independent of any map SDK. */
data class MapScene(
    val markers: Map<MarkerKind, GeoPoint>,
    val route: List<GeoPoint>,
    val fallbackCenter: GeoPoint = GeoPoint(30.3255, 78.0436),
) {
    /** The camera refits when the trip changes, not every time the pilot moves. */
    internal val cameraKey get() = markers - MarkerKind.PILOT to route
    internal val extent get() = (markers.values + route).distinct()
}

/** A replaceable map renderer. Implement it to add another map SDK. */
interface MapRenderer {
    val name: String

    @Composable
    fun Map(scene: MapScene, onLongPress: ((GeoPoint) -> Unit)?, modifier: Modifier)
}

/** Null means no real map is configured, so screens show the schematic. */
val LocalMapRenderer = staticCompositionLocalOf<MapRenderer?> { null }

object MapRenderers {
    /** Free OpenStreetMap vector tiles without a key. Used by default in debug builds only. */
    const val DEMO_STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"

    /**
     * [provider] is "google", "maplibre", or blank to choose automatically: Google if it has a
     * key, then MapLibre if it has a style. Incomplete settings return null.
     */
    fun select(provider: String, googleKey: String, styleUrl: String, allowDemoStyle: Boolean): MapRenderer? {
        val style = styleUrl.ifBlank { if (allowDemoStyle) DEMO_STYLE_URL else "" }
        val google = if (googleKey.isNotBlank()) GoogleMapRenderer else null
        val mapLibre = if (style.startsWith("https://")) MapLibreRenderer(style) else null
        return when (provider.trim().lowercase()) {
            "google" -> google
            "maplibre" -> mapLibre
            "" -> google ?: mapLibre
            else -> null
        }
    }
}

private fun markerBitmap(context: Context, color: Int): Bitmap {
    val size = (22 * context.resources.displayMetrics.density).toInt()
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val c = size / 2f
    paint.color = Color.WHITE
    canvas.drawCircle(c, c, c, paint)
    paint.color = color
    canvas.drawCircle(c, c, c * 0.75f, paint)
    return bitmap
}

/** Forwards the Compose host's lifecycle to a map view, and destroys the view exactly once. */
@Composable
private fun MapLifecycle(onEvent: (Lifecycle.Event) -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        var started = false
        var resumed = false
        var destroyed = false
        val observer = LifecycleEventObserver { _, event ->
            if (destroyed) return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_START -> started = true
                Lifecycle.Event.ON_RESUME -> resumed = true
                Lifecycle.Event.ON_PAUSE -> resumed = false
                Lifecycle.Event.ON_STOP -> started = false
                Lifecycle.Event.ON_DESTROY -> destroyed = true
                else -> return@LifecycleEventObserver // ON_CREATE is handled when the view is made
            }
            onEvent(event)
        }
        lifecycle.addObserver(observer) // also replays the events needed to catch up
        onDispose {
            lifecycle.removeObserver(observer)
            if (!destroyed) {
                if (resumed) onEvent(Lifecycle.Event.ON_PAUSE)
                if (started) onEvent(Lifecycle.Event.ON_STOP)
                onEvent(Lifecycle.Event.ON_DESTROY)
            }
        }
    }
}

class MapLibreRenderer(private val styleUrl: String) : MapRenderer {
    override val name = "maplibre"

    @Composable
    override fun Map(scene: MapScene, onLongPress: ((GeoPoint) -> Unit)?, modifier: Modifier) {
        val context = LocalContext.current
        val longPress by rememberUpdatedState(onLongPress)
        val state = remember { MapLibreState() }
        val view = remember {
            initialize(context)
            val options = MapLibreMapOptions.createFromAttributes(context)
                // Compose draws over SurfaceView content incorrectly, so use a TextureView.
                .textureMode(true)
                // The credit button goes at the top, because cards cover the bottom of the map.
                .attributionGravity(Gravity.TOP or Gravity.START)
                .logoEnabled(false)
            org.maplibre.android.maps.MapView(context, options).apply {
                onCreate(null as Bundle?)
                getMapAsync { map ->
                    map.setStyle(styleUrl) { style ->
                        state.onStyleLoaded(style)
                        state.map = map
                        state.draw(this)
                    }
                    map.addOnMapLongClickListener { p -> longPress?.invoke(GeoPoint(p.latitude, p.longitude)); longPress != null }
                }
            }
        }
        MapLifecycle { event ->
            when (event) {
                Lifecycle.Event.ON_START -> view.onStart()
                Lifecycle.Event.ON_RESUME -> view.onResume()
                Lifecycle.Event.ON_PAUSE -> view.onPause()
                Lifecycle.Event.ON_STOP -> view.onStop()
                else -> { state.map = null; view.onDestroy() }
            }
        }
        AndroidView(factory = { view }, modifier = modifier, update = { state.scene = scene; state.draw(it) })
    }

    private class MapLibreState {
        var map: MapLibreMap? = null
        var scene: MapScene? = null
        private var drawn: MapScene? = null
        // Created after the style loads: MapLibre crashes if sources exist before it is initialized.
        private lateinit var routeSource: GeoJsonSource
        private lateinit var markerSource: GeoJsonSource

        /**
         * Draws the trip with line and circle layers. Icon markers need MapLibre's symbol renderer,
         * which can draw nothing on some GPUs; missing pickup points would be unsafe.
         */
        fun onStyleLoaded(style: Style) {
            routeSource = GeoJsonSource("trip-route")
            markerSource = GeoJsonSource("trip-markers")
            style.addSource(routeSource)
            style.addSource(markerSource)
            style.addLayer(
                LineLayer("trip-route", routeSource.id).withProperties(
                    PropertyFactory.lineColor(MarkerKind.PILOT.color), PropertyFactory.lineWidth(5f),
                )
            )
            style.addLayer(
                CircleLayer("trip-markers", markerSource.id).withProperties(
                    PropertyFactory.circleColor(Expression.toColor(Expression.get("color"))),
                    PropertyFactory.circleRadius(9f),
                    PropertyFactory.circleStrokeColor(Color.WHITE),
                    PropertyFactory.circleStrokeWidth(3f),
                )
            )
        }

        fun draw(view: android.view.View) {
            val map = map ?: return
            val scene = scene ?: return
            if (scene == drawn) return
            val route = if (scene.route.size > 1) {
                listOf(Feature.fromGeometry(LineString.fromLngLats(scene.route.map { Point.fromLngLat(it.lng, it.lat) })))
            } else {
                emptyList()
            }
            routeSource.setGeoJson(FeatureCollection.fromFeatures(route))
            markerSource.setGeoJson(
                FeatureCollection.fromFeatures(
                    scene.markers.map { (kind, p) ->
                        Feature.fromGeometry(Point.fromLngLat(p.lng, p.lat)).apply {
                            addStringProperty("color", "#%06X".format(kind.color and 0xFFFFFF))
                        }
                    }
                )
            )
            if (drawn?.cameraKey != scene.cameraKey) view.post { if (this.map === map) fit(map, scene, view) }
            drawn = scene
        }

        private fun fit(map: MapLibreMap, scene: MapScene, view: android.view.View) {
            val points = scene.extent.map { org.maplibre.android.geometry.LatLng(it.lat, it.lng) }
            val padding = minOf(view.width, view.height) / 6
            val update = if (points.size > 1 && padding > 0) {
                org.maplibre.android.camera.CameraUpdateFactory.newLatLngBounds(
                    org.maplibre.android.geometry.LatLngBounds.Builder().includes(points).build(), padding,
                )
            } else {
                val c = points.firstOrNull() ?: org.maplibre.android.geometry.LatLng(scene.fallbackCenter.lat, scene.fallbackCenter.lng)
                org.maplibre.android.camera.CameraUpdateFactory.newLatLngZoom(c, 13.0)
            }
            map.moveCamera(update)
        }
    }

    private companion object {
        private var initialized = false

        fun initialize(context: Context) {
            if (initialized) return
            MapLibre.getInstance(context.applicationContext)
            // The default User-Agent names this app and device; the tile server needs neither.
            HttpRequestUtil.setOkHttpClient(
                OkHttpClient.Builder().addInterceptor { chain ->
                    chain.proceed(chain.request().newBuilder().header("User-Agent", "MapClient/1.0").build())
                }.build()
            )
            initialized = true
        }
    }
}

/** Google Maps. The key comes from each app's manifest (MAPS_API_KEY). */
object GoogleMapRenderer : MapRenderer {
    override val name = "google"

    @Composable
    override fun Map(scene: MapScene, onLongPress: ((GeoPoint) -> Unit)?, modifier: Modifier) {
        val context = LocalContext.current
        val longPress by rememberUpdatedState(onLongPress)
        val state = remember { GoogleState() }
        val view = remember {
            com.google.android.gms.maps.MapView(context).apply {
                onCreate(null)
                getMapAsync { map ->
                    map.uiSettings.isMapToolbarEnabled = false
                    map.setOnMapLongClickListener { p -> longPress?.invoke(GeoPoint(p.latitude, p.longitude)) }
                    state.map = map
                    state.draw(context, this)
                }
            }
        }
        MapLifecycle { event ->
            when (event) {
                Lifecycle.Event.ON_START -> view.onStart()
                Lifecycle.Event.ON_RESUME -> view.onResume()
                Lifecycle.Event.ON_PAUSE -> view.onPause()
                Lifecycle.Event.ON_STOP -> view.onStop()
                else -> { state.map = null; view.onDestroy() }
            }
        }
        AndroidView(factory = { view }, modifier = modifier, update = { state.scene = scene; state.draw(context, it) })
    }

    private class GoogleState {
        var map: GoogleMap? = null
        var scene: MapScene? = null
        private var drawn: MapScene? = null

        fun draw(context: Context, view: android.view.View) {
            val map = map ?: return
            val scene = scene ?: return
            if (scene == drawn) return
            map.clear()
            if (scene.route.size > 1) {
                map.addPolyline(PolylineOptions().addAll(scene.route.map { LatLng(it.lat, it.lng) }).color(MarkerKind.PILOT.color).width(12f))
            }
            scene.markers.forEach { (kind, p) ->
                map.addMarker(
                    MarkerOptions().position(LatLng(p.lat, p.lng)).title(kind.title).anchor(0.5f, 0.5f)
                        .icon(BitmapDescriptorFactory.fromBitmap(markerBitmap(context, kind.color)))
                )
            }
            if (drawn?.cameraKey != scene.cameraKey) view.post { if (this.map === map) fit(map, scene, view) }
            drawn = scene
        }

        private fun fit(map: GoogleMap, scene: MapScene, view: android.view.View) {
            val points = scene.extent.map { LatLng(it.lat, it.lng) }
            val padding = minOf(view.width, view.height) / 6
            val update = if (points.size > 1 && padding > 0) {
                val bounds = LatLngBounds.builder().apply { points.forEach { include(it) } }.build()
                CameraUpdateFactory.newLatLngBounds(bounds, view.width, view.height, padding)
            } else {
                val c = points.firstOrNull() ?: LatLng(scene.fallbackCenter.lat, scene.fallbackCenter.lng)
                CameraUpdateFactory.newLatLngZoom(c, 13f)
            }
            map.moveCamera(update)
        }
    }
}
