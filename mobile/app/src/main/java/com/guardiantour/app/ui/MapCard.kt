package com.guardiantour.app.ui

import android.content.Context
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.guardiantour.app.geo.Zone
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.CopyrightOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import java.io.File

private fun configureOsm(ctx: Context) {
    val c = Configuration.getInstance()
    if (c.userAgentValue == ctx.packageName) return
    // OpenStreetMap's tile policy asks for an identifying User-Agent; tiles are cached in app-private storage.
    c.userAgentValue = ctx.packageName
    c.osmdroidBasePath = File(ctx.cacheDir, "osmdroid")
    c.osmdroidTileCache = File(ctx.cacheDir, "osmdroid/tiles")
    c.tileFileSystemCacheMaxBytes = 50L * 1024 * 1024
}

/**
 * Live position and the cached high-risk zones on an OpenStreetMap map.
 * Zones come from the phone's offline cache, so they show even without internet
 * (the map tiles themselves need internet the first time an area is viewed).
 */
@Composable
fun LiveMap(lat: Double?, lon: Double?, zones: List<Zone>, inZone: Boolean, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val g = LocalGt.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val map = remember {
        configureOsm(ctx)
        MapView(ctx).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            zoomController.setVisibility(org.osmdroid.views.CustomZoomButtonsController.Visibility.SHOW_AND_FADEOUT)
            controller.setZoom(14.0)
            controller.setCenter(GeoPoint(20.59, 78.96)) // India until the first fix
            tag = "centred:false"
        }
    }
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_RESUME -> map.onResume()
                Lifecycle.Event.ON_PAUSE -> map.onPause()
                else -> Unit
            }
        }
        lifecycle.addObserver(obs)
        map.onResume()
        onDispose { lifecycle.removeObserver(obs); map.onPause(); map.onDetach() }
    }
    val zoneFill = g.danger.copy(alpha = 0.18f).toArgb()
    val zoneStroke = g.danger.toArgb()
    AndroidView(
        factory = { map },
        modifier = modifier.fillMaxWidth().height(210.dp).clip(RoundedCornerShape(20.dp)),
        update = { m ->
            m.overlays.clear()
            m.overlays.add(CopyrightOverlay(ctx)) // "© OpenStreetMap contributors" (required by the OSM licence)
            for (z in zones) {
                val ring = z.polygon.coordinates.firstOrNull() ?: continue
                m.overlays.add(Polygon(m).apply {
                    points = ring.map { GeoPoint(it[1], it[0]) }
                    fillPaint.color = zoneFill
                    outlinePaint.color = zoneStroke
                    outlinePaint.strokeWidth = 4f
                    title = "${z.name} (high-risk zone, risk floor ${z.minRisk})"
                })
            }
            if (lat != null && lon != null) {
                val p = GeoPoint(lat, lon)
                m.overlays.add(Marker(m).apply {
                    position = p
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                    title = if (inZone) "You — inside a high-risk zone" else "You"
                })
                if (m.tag == "centred:false") { m.controller.setCenter(p); m.tag = "centred:true" }
            }
            m.invalidate()
        },
    )
}
