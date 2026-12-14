package app.radspur.ui

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.radspur.net.Place
import app.radspur.net.PlannedRoute
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline

/**
 * Karte der Schnellplanung: Route, Start (grün), Ziel (rot) und Abbiegungen (orange).
 * Tippen auf die Karte meldet die Position über [onTap].
 */
@Composable
fun RouteMap(start: Place?, dest: Place?, route: PlannedRoute?, modifier: Modifier = Modifier, onTap: (Double, Double) -> Unit) {
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val tap by rememberUpdatedState(onTap)
    val density = ctx.resources.displayMetrics.density
    fun dot(color: Int, sizeDp: Int, strokeDp: Float) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL; setColor(color)
        setStroke((strokeDp * density).toInt(), Color.WHITE)
        setSize((sizeDp * density).toInt(), (sizeDp * density).toInt())
    }
    val line = remember { Polyline().apply { outlinePaint.color = Color.rgb(31, 111, 235); outlinePaint.strokeWidth = 11f } }
    var shown by remember { mutableStateOf<Any?>(null) } // zuletzt eingepasste Route
    val map = remember {
        MapView(ctx).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            controller.setZoom(7.0)
            controller.setCenter(GeoPoint(47.5, 13.5))
            overlays.add(MapEventsOverlay(object : MapEventsReceiver {
                override fun singleTapConfirmedHelper(p: GeoPoint): Boolean { tap(p.latitude, p.longitude); return true }
                override fun longPressHelper(p: GeoPoint) = false
            }))
            overlays.add(line)
        }
    }
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_RESUME -> map.onResume()
                Lifecycle.Event.ON_PAUSE -> map.onPause()
                else -> {}
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs); map.onDetach() }
    }
    AndroidView(modifier = modifier, factory = { map }, update = { m ->
        m.overlays.removeAll { it is Marker }
        val pts = route?.track?.map { GeoPoint(it.first, it.second) }.orEmpty()
        line.setPoints(pts)
        route?.cues?.forEach { t ->
            val (lat, lon) = route.track[t.index]
            m.overlays.add(Marker(m).apply {
                position = GeoPoint(lat, lon); icon = dot(Color.rgb(210, 153, 34), 12, 1.5f)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER); title = t.text
            })
        }
        listOfNotNull(start?.let { it to Color.rgb(46, 125, 50) }, dest?.let { it to Color.rgb(198, 40, 40) }).forEach { (pl, c) ->
            m.overlays.add(Marker(m).apply {
                position = GeoPoint(pl.lat, pl.lon); icon = dot(c, 20, 3f)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER); title = RoutePlanner.short(pl.name)
            })
        }
        // Ausschnitt nur anpassen, wenn sich Route oder Punkte ändern – nicht bei jedem Neuzeichnen
        val key = Triple(route, start, dest)
        if (shown != key) {
            shown = key
            when {
                pts.size > 1 -> m.post { m.zoomToBoundingBox(BoundingBox.fromGeoPoints(pts).increaseByScale(1.2f), true) }
                start != null && dest == null -> { m.controller.setZoom(14.0); m.controller.animateTo(GeoPoint(start.lat, start.lon)) }
                dest != null && start == null -> { m.controller.setZoom(14.0); m.controller.animateTo(GeoPoint(dest.lat, dest.lon)) }
            }
        }
        m.invalidate()
    })
}
