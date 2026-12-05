package com.sharkhome.launcher.ui.components

import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.sharkhome.launcher.container
import com.sharkhome.launcher.ui.C
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.toArgb
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import kotlin.math.abs

// Stadia Maps Alidade Smooth (light / dark) when a key is set in local.properties, else OpenFreeMap (no key needed).
private val STADIA_KEY = com.sharkhome.launcher.BuildConfig.STADIA_KEY
private val USE_STADIA = STADIA_KEY.isNotBlank()
private val STYLE_LIGHT =
    if (USE_STADIA) "https://tiles.stadiamaps.com/styles/alidade_smooth.json?api_key=$STADIA_KEY"
    else "https://tiles.openfreemap.org/styles/positron"
private val STYLE_DARK =
    if (USE_STADIA) "https://tiles.stadiamaps.com/styles/alidade_smooth_dark.json?api_key=$STADIA_KEY"
    else "https://tiles.openfreemap.org/styles/dark"
private val CREDIT =
    if (USE_STADIA) "© Stadia Maps © OpenMapTiles © OpenStreetMap"
    else "OpenFreeMap © OpenMapTiles · Data from OpenStreetMap"

/**
 * Vector map (MapLibre + OpenFreeMap, no account or key): clean Positron style in the light theme, Dark style at night,
 * following the car's GPS position. Sharp at any size because it's drawn from vector data, not stretched images.
 */
@Composable
fun VectorMap(modifier: Modifier = Modifier, zoom: Double = 14.0) {
    val ctx = LocalContext.current
    val styleUrl = if (C.P.dark) STYLE_DARK else STYLE_LIGHT
    val accent = com.sharkhome.launcher.ui.LocalAccent.current.toArgb()
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    val mapView = remember {
        MapLibre.getInstance(ctx)
        // TextureView: unlike the default SurfaceView it follows the app's canvas scaling and clipping.
        MapView(ctx, MapLibreMapOptions.createFromAttributes(ctx).textureMode(true)).apply { onCreate(null) }
    }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var loadedStyle by remember { mutableStateOf<String?>(null) }

    DisposableEffect(lifecycle, mapView) {
        val observer = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) mapView.onStart()
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) mapView.onResume()
        onDispose {
            lifecycle.removeObserver(observer)
            mapView.onPause()
            mapView.onStop()
            mapView.onDestroy()
        }
    }

    LaunchedEffect(mapView) {
        mapView.getMapAsync { m ->
            m.uiSettings.isCompassEnabled = false
            m.uiSettings.isLogoEnabled = false
            m.uiSettings.isAttributionEnabled = false // shown as text below instead (the card covers the map with a tap target)
            m.cameraPosition = CameraPosition.Builder().zoom(zoom).build()
            map = m
        }
    }

    // Load (or swap, when the theme changes) the style, then put the camera on the car.
    var arrowDeg by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(map, styleUrl) {
        val m = map ?: return@LaunchedEffect
        if (loadedStyle == styleUrl) return@LaunchedEffect
        m.setStyle(Style.Builder().fromUri(styleUrl)) { _ ->
            loadedStyle = styleUrl
            lastFed = null // a new map (or style) always gets the current position straight away
            ctx.container.motion.fix.value?.let { follow(m, it, zoom)?.let { d -> arrowDeg = d } }
        }
    }

    // The camera follows the app's own GPS listener (MotionRepository). MapLibre's location component is not used:
    // its default engine left GPS listeners behind (GitHub #8, 20 Nov 2026), and its arrow animation leaked native
    // memory on every frame on the car (4 Dec 2026: 8 MB/s even parked, 4-6 GB, then a crash; the low memory then
    // killed BYD's CarAdapterService and BYD's own climate bar stopped working). Moving the camera doesn't leak.
    LaunchedEffect(map) {
        val m = map ?: return@LaunchedEffect
        ctx.container.motion.fix.collect { loc -> if (loc != null) follow(m, loc, zoom)?.let { arrowDeg = it } }
    }

    Box(modifier) {
        AndroidView({ mapView }, Modifier.fillMaxSize())
        // Position arrow, always at the centre (the camera is kept on the car), turned to the car's heading.
        if (ctx.container.motion.fix.collectAsState().value != null) {
            androidx.compose.foundation.Image(
                androidx.compose.ui.res.painterResource(com.sharkhome.launcher.R.drawable.map_arrow), "Your position",
                Modifier.align(Alignment.Center).size(24.dp).rotate(arrowDeg),
                colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(androidx.compose.ui.graphics.Color(accent)),
            )
        }
        T(
            CREDIT, 10, color = C.InkMuted,
            modifier = Modifier.align(Alignment.BottomStart)
                .background(C.SurfacePanel.copy(alpha = 0.7f))
                .padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

private var lastMapLog = 0L
private var lastFed: android.location.Location? = null
private var lastFedAt = 0L

/**
 * Moves the camera to [loc] (heading up while driving) and returns the arrow's rotation on screen, or null when the
 * fix is skipped. Parked, the fix barely changes, so it is only passed on when the car moved or turned, or every 30 s:
 * the map then stays still and Home doesn't redraw for nothing.
 */
private fun follow(map: MapLibreMap, loc: android.location.Location, zoom: Double): Float? = runCatching {
    val prev = lastFed
    val now = android.os.SystemClock.elapsedRealtime()
    if (prev != null && now - lastFedAt < 30_000L && prev.distanceTo(loc) < 3f &&
        abs(((loc.bearing - prev.bearing + 540f) % 360f) - 180f) < 5f
    ) return null
    lastFed = loc
    lastFedAt = now
    val moving = loc.hasBearing() && loc.hasSpeed() && loc.speed * 3.6f >= 8f
    val camBearing = if (moving) loc.bearing.toDouble() else map.cameraPosition.bearing
    val pos = CameraPosition.Builder().target(LatLng(loc.latitude, loc.longitude)).bearing(camBearing).zoom(zoom).build()
    if (prev == null) map.moveCamera(CameraUpdateFactory.newCameraPosition(pos))
    else map.easeCamera(CameraUpdateFactory.newCameraPosition(pos), 900)
    if (now - lastMapLog > 10_000L) {
        lastMapLog = now
        // Rounded to about 1 km so the log never holds an exact position.
        Log.e("SharkMap", "fix fed: %.2f,%.2f speed=%.0f km/h bearing=%.0f".format(loc.latitude, loc.longitude, loc.speed * 3.6f, loc.bearing))
    }
    ((if (loc.hasBearing()) loc.bearing.toDouble() else camBearing) - camBearing).toFloat()
}.onFailure { Log.e("SharkMap", "follow failed", it) }.getOrNull()
