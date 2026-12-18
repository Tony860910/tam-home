package fr.tony.tammaison.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.view.MotionEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fr.tony.tammaison.routing.ApproachView
import fr.tony.tammaison.routing.JourneyView
import kotlinx.coroutines.delay
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.CopyrightOverlay
import org.osmdroid.views.overlay.Polyline
import java.io.File

/**
 * Sous le départ choisi : « Le tram est à 3 arrêts de Comédie » et une carte avec le tram, son parcours
 * jusqu'à l'arrêt de montée et ta position. Rafraîchie toutes les 10 s.
 */
@Composable
internal fun ApproachCard(vm: MainViewModel, v: JourneyView) {
    if (v.trip < 0 || v.boardStop < 0) return
    var ui by remember(v.trip, v.boardStop) { mutableStateOf<ApproachUi?>(null) }
    LaunchedEffect(v.trip, v.boardStop, v.boardSec) {
        while (true) {
            vm.loadApproach(v.trip, v.boardStop, v.boardSec)?.let { ui = it }
            delay(10_000)
        }
    }
    val a = ui ?: return
    val here by vm.here.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.background(hexColor(a.view.color), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 1.dp),
                contentAlignment = Alignment.Center,
            ) { Text(a.view.line, color = hexColor(a.view.textColor), fontWeight = FontWeight.Bold) }
            Spacer(Modifier.size(8.dp))
            Text(a.sentence, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(8.dp).background(if (a.view.live) Color(0xFF4CAF50) else TamColors.Warning, CircleShape),
            )
            Spacer(Modifier.size(6.dp))
            Text(
                if (a.view.live) "Position GPS du ${if (a.view.isTram) "tram" else "bus"} en direct"
                else "Position estimée d'après les horaires",
                style = MaterialTheme.typography.labelMedium, color = TamColors.OnCardMuted,
            )
        }
        ApproachMap(a.view, here?.let { GeoPoint(it.latitude, it.longitude) })
    }
}

/** Carte OpenStreetMap (osmdroid). */
@SuppressLint("ClickableViewAccessibility")
@Composable
private fun ApproachMap(a: ApproachView, me: GeoPoint?) {
    val context = LocalContext.current
    val map = remember {
        initOsm(context)
        MapView(context).apply {
            val stadia = stadiaTiles()
            if (stadia != null) {
                setTileSource(stadia)
                isTilesScaledToDpi = true
            } else {
                setTileSource(TileSourceFactory.MAPNIK)
                overlayManager.tilesOverlay.setColorFilter(softTiles())
            }
            overlayManager.tilesOverlay.loadingBackgroundColor = android.graphics.Color.rgb(242, 241, 236)
            overlayManager.tilesOverlay.loadingLineColor = android.graphics.Color.rgb(242, 241, 236)
            overlays.add(CopyrightOverlay(context).apply { setTextSize(9) })
            setMultiTouchControls(true)
            zoomController.setVisibility(org.osmdroid.views.CustomZoomButtonsController.Visibility.NEVER)
            minZoomLevel = 11.0
            maxZoomLevel = 19.0
            controller.setZoom(14.0)
            // La page défile verticalement : on garde les gestes pour la carte quand on la touche.
            setOnTouchListener { view, ev ->
                if (ev.action == MotionEvent.ACTION_DOWN || ev.action == MotionEvent.ACTION_MOVE) {
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                }
                false
            }
        }
    }
    val layers = remember { MapLayers(context, map) }
    DisposableEffect(map) {
        map.onResume()
        onDispose { map.onPause(); map.onDetach() }
    }
    AndroidView(
        factory = { map },
        modifier = Modifier.fillMaxWidth().height(240.dp).clip(RoundedCornerShape(16.dp)),
        update = { layers.show(a, me) },
    )
}

/**
 * Fond Stadia Maps « Alidade Smooth » (clair et épuré, données OpenStreetMap), si une clé est fournie
 * au build (voir app/build.gradle.kts). Tuiles @2x pour un rendu net.
 */
private fun stadiaTiles(): XYTileSource? {
    val key = fr.tony.tammaison.BuildConfig.STADIA_API_KEY
    if (key.isBlank()) return null
    return XYTileSource(
        "StadiaAlidadeSmooth", 0, 20, 256, "@2x.png?api_key=$key",
        arrayOf("https://tiles.stadiamaps.com/tiles/alidade_smooth/"),
        "© Stadia Maps © OpenMapTiles © OpenStreetMap",
    )
}

/**
 * Sans clé Stadia : fond OpenStreetMap adouci : couleurs désaturées et éclaircies, pour une carte claire et épurée
 * (proche des cartes des applis de transport) où le tracé de la ligne ressort.
 */
private fun softTiles(): ColorMatrixColorFilter {
    val m = ColorMatrix().apply { setSaturation(0.45f) }
    // Éclaircit : 85 % de la couleur + un voile blanc, comme un fond « pastel ».
    val light = ColorMatrix(
        floatArrayOf(
            0.85f, 0f, 0f, 0f, 36f,
            0f, 0.85f, 0f, 0f, 36f,
            0f, 0f, 0.85f, 0f, 38f,
            0f, 0f, 0f, 1f, 0f,
        ),
    )
    m.postConcat(light)
    return ColorMatrixColorFilter(m)
}

private var osmReady = false

private fun initOsm(context: Context) {
    if (osmReady) return
    Configuration.getInstance().apply {
        userAgentValue = context.packageName
        osmdroidBasePath = File(context.cacheDir, "osmdroid")
        osmdroidTileCache = File(context.cacheDir, "osmdroid/tiles")
    }
    osmReady = true
}

/** Calques de la carte, mis à jour à chaque rafraîchissement sans recréer la carte. */
private class MapLayers(private val context: Context, private val map: MapView) {
    private val route = Polyline(map)
    private val ahead = Polyline(map)
    private val board = Marker(map)
    private val vehicle = Marker(map)
    private val user = Marker(map)
    private var shownTrip: String? = null
    private var vehicleKey: String? = null

    init {
        map.overlays.addAll(listOf(route, ahead, board, user, vehicle))
        listOf(board, vehicle, user).forEach { it.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER); it.setInfoWindow(null) }
        board.icon = dot(Color.White, TamColors.Navy, 9f)
        user.icon = dot(Color(0xFF2F80ED), Color.White, 7f)
        user.isEnabled = false
    }

    fun show(a: ApproachView, me: GeoPoint?) {
        val color = hexColor(a.color).toArgb()
        val pts = a.path.map { GeoPoint(it.lat, it.lon) }
        route.setPoints(pts)
        route.outlinePaint.apply { this.color = color; alpha = 90; strokeWidth = 10f; strokeCap = Paint.Cap.ROUND }
        val v = GeoPoint(a.vehicle.lat, a.vehicle.lon)
        ahead.setPoints(listOf(v) + pts.subList(a.nextIndex.coerceAtMost(a.boardIndex), a.boardIndex + 1))
        ahead.outlinePaint.apply { this.color = color; strokeWidth = 14f; strokeCap = Paint.Cap.ROUND }
        board.position = pts[a.boardIndex]
        board.title = a.boardName
        val key = "${a.line}|${a.color}|${a.textColor}"
        if (key != vehicleKey) {
            vehicle.icon = badge(a.line, hexColor(a.color), hexColor(a.textColor))
            vehicleKey = key
        }
        vehicle.position = v
        user.isEnabled = me != null
        me?.let { user.position = it }
        // Cadrage au premier affichage d'une course : le véhicule, l'arrêt de montée et toi (si tu es près).
        val trip = "${a.line}|${a.path.first()}|${a.boardIndex}"
        if (trip != shownTrip) {
            shownTrip = trip
            val focus = mutableListOf(v, pts[a.boardIndex])
            if (me != null && me.distanceToAsDouble(pts[a.boardIndex]) < 3000) focus += me
            val box = BoundingBox.fromGeoPointsSafe(focus).increaseByScale(1.4f)
            val apply = {
                if (box.latitudeSpan < 0.004 && box.longitudeSpan < 0.004) {
                    map.controller.setZoom(16.5); map.controller.setCenter(box.centerWithDateLine)
                } else map.zoomToBoundingBox(box, false, 48)
            }
            if (map.width > 0) apply() else map.addOnFirstLayoutListener { _, _, _, _, _ -> apply() }
        }
        map.invalidate()
    }

    private fun px(dp: Float) = dp * context.resources.displayMetrics.density

    private fun dot(fill: Color, stroke: Color, radiusDp: Float): BitmapDrawable {
        val r = px(radiusDp); val s = px(3f)
        val size = ((r + s) * 2).toInt()
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = stroke.toArgb(); c.drawCircle(size / 2f, size / 2f, r + s, p)
        p.color = fill.toArgb(); c.drawCircle(size / 2f, size / 2f, r, p)
        return BitmapDrawable(context.resources, bmp)
    }

    /** Pastille ronde à la couleur de la ligne, avec son numéro (le véhicule). */
    private fun badge(text: String, fill: Color, textColor: Color): BitmapDrawable {
        val r = px(15f); val s = px(3f)
        val size = ((r + s) * 2).toInt()
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = android.graphics.Color.WHITE; c.drawCircle(size / 2f, size / 2f, r + s, p)
        p.color = fill.toArgb(); c.drawCircle(size / 2f, size / 2f, r, p)
        p.color = textColor.toArgb(); p.textAlign = Paint.Align.CENTER
        p.textSize = px(if (text.length > 2) 11f else 15f); p.isFakeBoldText = true
        c.drawText(text, size / 2f, size / 2f - (p.descent() + p.ascent()) / 2, p)
        return BitmapDrawable(context.resources, bmp)
    }
}
