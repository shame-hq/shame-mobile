package com.shame.tracker.util

import android.content.Context
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import com.shame.tracker.data.db.entity.GpsPoint
import com.shame.tracker.service.EsriSatTileSource
import org.osmdroid.config.Configuration as OsmConfiguration
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * Apple Maps-inspired map styling, tile sources, custom markers, and pace color helpers.
 */
object AppleMapHelper {

    enum class MapStyle {
        STANDARD,
        SATELLITE
    }

    /**
     * ArcGIS World Street Map — clean pastel roads, soft cream land, muted green parks,
     * crisp blue water, and zero API key required.
     */
    class AppleLightTileSource : OnlineTileSourceBase(
        "ArcGISWorldStreetMap",
        0,
        19,
        256,
        ".jpg",
        arrayOf(
            "https://server.arcgisonline.com/ArcGIS/rest/services/World_Street_Map/MapServer/tile/"
        )
    ) {
        override fun getTileURLString(pMapTileIndex: Long): String {
            val zoom = MapTileIndex.getZoom(pMapTileIndex)
            val x = MapTileIndex.getX(pMapTileIndex)
            val y = MapTileIndex.getY(pMapTileIndex)
            return "${baseUrl}$zoom/$y/$x"
        }
    }

    /**
     * ArcGIS Dark Gray Canvas — sleek dark canvas for Night Mode, zero API key required.
     */
    class AppleDarkTileSource : OnlineTileSourceBase(
        "ArcGISDarkGrayBase",
        0,
        16,
        256,
        ".jpg",
        arrayOf(
            "https://server.arcgisonline.com/ArcGIS/rest/services/Canvas/World_Dark_Gray_Base/MapServer/tile/"
        )
    ) {
        override fun getTileURLString(pMapTileIndex: Long): String {
            val zoom = MapTileIndex.getZoom(pMapTileIndex)
            val x = MapTileIndex.getX(pMapTileIndex)
            val y = MapTileIndex.getY(pMapTileIndex)
            return "${baseUrl}$zoom/$y/$x"
        }
    }

    fun isNightMode(context: Context): Boolean {
        val uiMode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return uiMode == Configuration.UI_MODE_NIGHT_YES
    }

    /**
     * Returns true when an active internet connection is available.
     */
    fun isOnline(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /**
     * Builds an axis-aligned bounding box of [radiusMeters] around [lat]/[lon].
     */
    fun boundsAround(lat: Double, lon: Double, radiusMeters: Double = 3500.0): BoundingBox {
        val latPerM = 1.0 / 110_574.0
        val lonPerM = 1.0 / (111_320.0 * cos(Math.toRadians(lat)).coerceAtLeast(0.1))
        val dLat = radiusMeters * latPerM
        val dLon = radiusMeters * lonPerM
        return BoundingBox(lat + dLat, lon + dLon, lat - dLat, lon - dLon)
    }

    /**
     * Configures [mapView] with Apple Maps-like aesthetics, offline-first cache handling,
     * clean gestures, and no clunky zoom buttons.
     */
    fun configureMapView(
        mapView: MapView,
        context: Context,
        style: MapStyle = MapStyle.STANDARD
    ) {
        OsmConfiguration.getInstance().userAgentValue = context.packageName
        applyStyle(mapView, context, style)
        mapView.setUseDataConnection(isOnline(context))
        mapView.setMultiTouchControls(true)
        mapView.zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        mapView.isHorizontalMapRepetitionEnabled = false
        mapView.isVerticalMapRepetitionEnabled = false
        mapView.isTilesScaledToDpi = true
    }

    fun applyStyle(
        mapView: MapView,
        context: Context,
        style: MapStyle
    ) {
        val source = when (style) {
            MapStyle.SATELLITE -> EsriSatTileSource()
            MapStyle.STANDARD -> if (isNightMode(context)) AppleDarkTileSource() else AppleLightTileSource()
        }
        mapView.setUseDataConnection(isOnline(context))
        mapView.setTileSource(source)
        mapView.invalidate()
    }

    /**
     * Creates a crisp circular marker drawable with a white border and subtle shadow,
     * matching Apple Maps route start/end/runner dots.
     */
    fun createCircleMarkerDrawable(
        context: Context,
        fillColor: Int,
        diameterDp: Float = 18f,
        strokeWidthDp: Float = 3f,
        strokeColor: Int = Color.WHITE
    ): Drawable {
        val density = context.resources.displayMetrics.density
        val sizePx = ((diameterDp + strokeWidthDp * 2 + 4f) * density).roundToInt().coerceAtLeast(16)
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val cx = sizePx / 2f
        val cy = sizePx / 2f
        val radius = (diameterDp / 2f) * density

        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(65, 0, 0, 0)
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy + 1.5f * density, radius + strokeWidthDp * density * 0.5f, shadowPaint)

        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = strokeColor
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, radius + strokeWidthDp * density * 0.6f, strokePaint)

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fillColor
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, radius, fillPaint)

        return BitmapDrawable(context.resources, bitmap)
    }

    /**
     * Creates a glowing Apple-blue runner puck for live playback.
     */
    fun createRunnerPuckDrawable(context: Context): Drawable {
        val density = context.resources.displayMetrics.density
        val sizePx = (34f * density).roundToInt()
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val cx = sizePx / 2f
        val cy = sizePx / 2f

        val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(60, 0, 122, 255)
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, 15f * density, haloPaint)

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, 9.5f * density, borderPaint)

        val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#007AFF")
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, 6.8f * density, corePaint)

        return BitmapDrawable(context.resources, bitmap)
    }

    /**
     * Represents a smoothed GPS segment with its computed pace (sec/km) and cumulative telemetry.
     */
    data class PaceSample(
        val index: Int,
        val point: GpsPoint,
        val elapsedMs: Long,
        val cumDistanceMeters: Double,
        val smoothedPaceSecPerKm: Double
    )

    /**
     * Computes smoothed pace samples across [points] using a sliding distance/point window
     * so GPS jitter does not cause noisy color flickering.
     */
    fun computePaceSamples(points: List<GpsPoint>): List<PaceSample> {
        if (points.isEmpty()) return emptyList()

        val startMs = points.first().timestampMs
        val cumDist = DoubleArray(points.size)
        for (i in 1 until points.size) {
            cumDist[i] = cumDist[i - 1] + GeoUtils.distanceMeters(
                points[i - 1].latitude, points[i - 1].longitude,
                points[i].latitude, points[i].longitude
            )
        }

        val samples = ArrayList<PaceSample>(points.size)
        for (i in points.indices) {
            // Look back/forward ~25m or at least 2 points for smooth instantaneous pace
            var back = i
            while (back > 0 && cumDist[i] - cumDist[back] < 25.0 && (i - back) < 4) {
                back--
            }
            var fwd = i
            while (fwd < points.lastIndex && cumDist[fwd] - cumDist[i] < 25.0 && (fwd - i) < 4) {
                fwd++
            }

            val windowDistM = cumDist[fwd] - cumDist[back]
            val windowTimeSec = (points[fwd].timestampMs - points[back].timestampMs) / 1000.0
            val rawPace = if (windowDistM >= 5.0 && windowTimeSec > 0.5) {
                (windowTimeSec / (windowDistM / 1000.0)).coerceIn(120.0, 1200.0)
            } else {
                0.0
            }

            samples.add(
                PaceSample(
                    index = i,
                    point = points[i],
                    elapsedMs = (points[i].timestampMs - startMs).coerceAtLeast(0L),
                    cumDistanceMeters = cumDist[i],
                    smoothedPaceSecPerKm = rawPace
                )
            )
        }

        // Fill any 0.0 gaps with nearest valid pace
        val validPaces = samples.map { it.smoothedPaceSecPerKm }.filter { it > 0.0 }
        val fallback = if (validPaces.isNotEmpty()) validPaces.average() else 360.0
        return samples.map { s ->
            if (s.smoothedPaceSecPerKm > 0.0) s else s.copy(smoothedPaceSecPerKm = fallback)
        }
    }

    /**
     * Maps a pace in sec/km to a vibrant Apple Fitness gradient color:
     * Faster (lower sec/km) -> Emerald Green (#34C759)
     * Moderate (mid sec/km)  -> Amber/Yellow (#FFCC00 -> #FF9F0A)
     * Slower (higher sec/km) -> Coral Red (#FF3B30)
     */
    fun colorForPace(paceSecPerKm: Double, minPaceSec: Double, maxPaceSec: Double): Int {
        val span = (maxPaceSec - minPaceSec).coerceAtLeast(15.0)
        // t = 0.0 (fastest) .. 1.0 (slowest)
        val t = ((paceSecPerKm - minPaceSec) / span).coerceIn(0.0, 1.0).toFloat()

        val green = Color.parseColor("#34C759")
        val yellow = Color.parseColor("#FFCC00")
        val orange = Color.parseColor("#FF9F0A")
        val red = Color.parseColor("#FF3B30")

        return when {
            t < 0.35f -> interpolateColor(green, yellow, t / 0.35f)
            t < 0.70f -> interpolateColor(yellow, orange, (t - 0.35f) / 0.35f)
            else -> interpolateColor(orange, red, (t - 0.70f) / 0.30f)
        }
    }

    private fun interpolateColor(startColor: Int, endColor: Int, fraction: Float): Int {
        val f = fraction.coerceIn(0f, 1f)
        val a = (Color.alpha(startColor) + (Color.alpha(endColor) - Color.alpha(startColor)) * f).roundToInt()
        val r = (Color.red(startColor) + (Color.red(endColor) - Color.red(startColor)) * f).roundToInt()
        val g = (Color.green(startColor) + (Color.green(endColor) - Color.green(startColor)) * f).roundToInt()
        val b = (Color.blue(startColor) + (Color.blue(endColor) - Color.blue(startColor)) * f).roundToInt()
        return Color.argb(a, r, g, b)
    }

    fun formatPace(paceSecPerKm: Double): String {
        if (paceSecPerKm <= 0.0 || paceSecPerKm.isNaN() || paceSecPerKm.isInfinite()) return "--:-- /km"
        val total = paceSecPerKm.roundToInt()
        return "${total / 60}:${String.format("%02d", total % 60)} /km"
    }

    fun formatPaceShort(paceSecPerKm: Double): String {
        if (paceSecPerKm <= 0.0 || paceSecPerKm.isNaN() || paceSecPerKm.isInfinite()) return "--:--"
        val total = paceSecPerKm.roundToInt()
        return "${total / 60}:${String.format("%02d", total % 60)}"
    }

    fun formatDuration(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val hrs = totalSec / 3600
        val mins = (totalSec % 3600) / 60
        val secs = totalSec % 60
        return if (hrs > 0) {
            String.format("%d:%02d:%02d", hrs, mins, secs)
        } else {
            String.format("%02d:%02d", mins, secs)
        }
    }
}
