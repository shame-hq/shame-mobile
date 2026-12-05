package com.shame.tracker.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.Log
import com.shame.tracker.util.AppleMapHelper
import com.shame.tracker.util.SatelliteZone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.osmdroid.tileprovider.modules.SqlTileWriter
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.MapTileIndex
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

/**
 * Background service that downloads offline map tiles (Apple-style Street Map,
 * Dark Mode Map, and ESRI Satellite) into OSMDroid's SQLite tile cache so the
 * app works 100% offline.
 */
class SatelliteTileDownloadService : Service() {

    companion object {
        private const val TAG = "OfflineMapDownload"
        const val ACTION_START_DOWNLOAD = "ACTION_START_SAT_DOWNLOAD"
        const val EXTRA_CENTER_LAT = "extra_center_lat"
        const val EXTRA_CENTER_LON = "extra_center_lon"
        const val PREF_KEY_DOWNLOADED = "offline_tiles_downloaded_v2"
        const val PREF_KEY_TILE_COUNT = "offline_tiles_count_v2"

        private val _progress = MutableStateFlow<DownloadProgress?>(null)
        val progress: StateFlow<DownloadProgress?> = _progress.asStateFlow()

        data class DownloadProgress(
            val downloaded: Int,
            val total: Int,
            val done: Boolean = false,
            val failed: Boolean = false
        )

        fun isDownloaded(context: Context): Boolean {
            val prefs = context.getSharedPreferences("satellite_prefs", MODE_PRIVATE)
            return prefs.getBoolean(PREF_KEY_DOWNLOADED, false)
        }

        fun cachedTileCount(context: Context): Int {
            val prefs = context.getSharedPreferences("satellite_prefs", MODE_PRIVATE)
            return prefs.getInt(PREF_KEY_TILE_COUNT, 0)
        }

        fun markDownloaded(context: Context, count: Int) {
            context.getSharedPreferences("satellite_prefs", MODE_PRIVATE)
                .edit()
                .putBoolean(PREF_KEY_DOWNLOADED, true)
                .putInt(PREF_KEY_TILE_COUNT, count)
                .apply()
        }
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var activeJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_START_DOWNLOAD) {
            if (activeJob?.isActive == true) return START_NOT_STICKY
            val hasLat = intent.hasExtra(EXTRA_CENTER_LAT)
            val hasLon = intent.hasExtra(EXTRA_CENTER_LON)
            val centerLat = if (hasLat) intent.getDoubleExtra(EXTRA_CENTER_LAT, SatelliteZone.HOME_LAT) else SatelliteZone.HOME_LAT
            val centerLon = if (hasLon) intent.getDoubleExtra(EXTRA_CENTER_LON, SatelliteZone.HOME_LON) else SatelliteZone.HOME_LON
            activeJob = scope.launch { downloadTiles(centerLat, centerLon) }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun downloadTiles(centerLat: Double, centerLon: Double) {
        val tileWriter = SqlTileWriter()
        val lightSource = AppleMapHelper.AppleLightTileSource()
        val darkSource = AppleMapHelper.AppleDarkTileSource()
        val satSource = EsriSatTileSource()

        val bounds: BoundingBox = if (SatelliteZone.contains(centerLat, centerLon)) {
            // Cover 5km around current location inside the Kathmandu corridor
            AppleMapHelper.boundsAround(centerLat, centerLon, 4500.0)
        } else {
            AppleMapHelper.boundsAround(centerLat, centerLon, 4000.0)
        }

        val tasks = mutableListOf<Pair<OnlineTileSourceBase, Triple<Int, Int, Int>>>()
        collectTiles(lightSource, bounds, 13..16, tasks)
        collectTiles(darkSource, bounds, 13..15, tasks)
        collectTiles(satSource, bounds, 14..16, tasks)

        Log.i(TAG, "Starting offline map download: ${tasks.size} total tiles around ($centerLat, $centerLon)")
        _progress.value = DownloadProgress(0, tasks.size)

        var processed = 0
        var downloaded = 0
        var failed = 0

        for ((source, coords) in tasks) {
            val (z, x, y) = coords
            val tileIndex = MapTileIndex.getTileIndex(z, x, y)

            // Skip tiles already present in OSMDroid's SQLite cache
            if (runCatching { tileWriter.exists(source, tileIndex) }.getOrDefault(false)) {
                processed++
                downloaded++
                if (processed % 15 == 0 || processed == tasks.size) {
                    _progress.value = DownloadProgress(processed, tasks.size)
                }
                continue
            }

            try {
                val url = source.getTileURLString(tileIndex)
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8_000
                    readTimeout = 8_000
                    setRequestProperty("User-Agent", packageName)
                }
                if (conn.responseCode == 200) {
                    val bytes = conn.inputStream.readBytes()
                    conn.disconnect()
                    tileWriter.saveFile(source, tileIndex, bytes.inputStream(), null)
                    downloaded++
                } else {
                    conn.disconnect()
                    failed++
                }
            } catch (e: Exception) {
                Log.w(TAG, "Tile ${source.name()} z=$z x=$x y=$y failed: ${e.message}")
                failed++
            }
            processed++
            if (processed % 5 == 0 || processed == tasks.size) {
                _progress.value = DownloadProgress(processed, tasks.size)
            }
        }

        val allOk = tasks.isNotEmpty() && failed < tasks.size * 0.15
        if (allOk) markDownloaded(this, downloaded)
        _progress.value = DownloadProgress(downloaded, tasks.size, done = true, failed = !allOk)
        Log.i(TAG, "Offline download complete: $downloaded cached, $failed failed")
        stopSelf()
    }

    private fun collectTiles(
        source: OnlineTileSourceBase,
        bounds: BoundingBox,
        zoomRange: IntRange,
        out: MutableList<Pair<OnlineTileSourceBase, Triple<Int, Int, Int>>>
    ) {
        for (z in zoomRange) {
            val n = 1 shl z
            val xMin = lonToTileX(bounds.lonWest, z).coerceIn(0, n - 1)
            val xMax = lonToTileX(bounds.lonEast, z).coerceIn(0, n - 1)
            val yMin = latToTileY(bounds.latNorth, z).coerceIn(0, n - 1)
            val yMax = latToTileY(bounds.latSouth, z).coerceIn(0, n - 1)
            for (x in xMin..xMax) {
                for (y in yMin..yMax) {
                    out += source to Triple(z, x, y)
                }
            }
        }
    }

    private fun lonToTileX(lon: Double, z: Int): Int {
        return floor((lon + 180.0) / 360.0 * (1 shl z)).toInt()
    }

    private fun latToTileY(lat: Double, z: Int): Int {
        val radLat = Math.toRadians(lat)
        return floor((1.0 - ln(tan(radLat) + 1.0 / cos(radLat)) / Math.PI) / 2.0 * (1 shl z)).toInt()
    }
}
