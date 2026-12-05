package com.shame.tracker.ui.detail

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.Paint
import android.location.Location
import android.location.LocationManager
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.mikephil.charting.charts.LineChart
import com.github.mikephil.charting.components.LimitLine
import com.github.mikephil.charting.components.XAxis
import com.github.mikephil.charting.data.Entry
import com.github.mikephil.charting.data.LineData
import com.github.mikephil.charting.data.LineDataSet
import com.github.mikephil.charting.formatter.ValueFormatter
import com.shame.tracker.R
import com.shame.tracker.data.db.entity.GpsPoint
import com.shame.tracker.data.db.entity.Lap
import com.shame.tracker.data.db.entity.Session
import com.shame.tracker.ui.session.LapSplitAdapter
import com.shame.tracker.util.AppleMapHelper
import com.shame.tracker.util.AppleMapHelper.MapStyle
import com.shame.tracker.util.AppleMapHelper.PaceSample
import com.shame.tracker.util.LapColors
import com.shame.tracker.util.SatelliteZone
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.osmdroid.config.Configuration
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@AndroidEntryPoint
class SessionDetailFragment : Fragment(R.layout.fragment_session_detail) {

    private enum class RouteColorMode { PACE, LAPS }

    private val viewModel: SessionDetailViewModel by viewModels()
    private lateinit var mapView: MapView
    private lateinit var lapAdapter: LapSplitAdapter

    // UI references
    private lateinit var btnRouteMode: TextView
    private lateinit var btnMapStyle: TextView
    private lateinit var cardPaceLegend: View
    private lateinit var tvPaceSlower: TextView
    private lateinit var tvPaceFaster: TextView
    private lateinit var layoutPlaybackHud: View
    private lateinit var tvHudPace: TextView
    private lateinit var tvHudDist: TextView
    private lateinit var tvHudLap: TextView
    private lateinit var btnReplayPlay: ImageButton
    private lateinit var seekReplay: SeekBar
    private lateinit var tvReplayTime: TextView
    private lateinit var btnReplaySpeed: TextView
    private lateinit var lineChartPace: LineChart

    // State
    private var currentMapStyle = MapStyle.STANDARD
    private var currentColorMode = RouteColorMode.PACE
    private var cachedSession: Session? = null
    private var cachedLaps: List<Lap> = emptyList()
    private var cachedPoints: List<GpsPoint> = emptyList()
    private var paceSamples: List<PaceSample> = emptyList()
    private var minPaceSec = 240.0
    private var maxPaceSec = 480.0
    private var hasZoomedToRoute = false

    // Playback state
    private var isPlaying = false
    private var playbackJob: Job? = null
    private var playbackElapsedMs = 0L
    private var totalRunDurationMs = 0L
    private val speedOptions = intArrayOf(1, 2, 5, 10)
    private var speedIndex = 1 // Default 2x
    private var isUserSeeking = false
    private var runnerMarker: Marker? = null
    private var replayTrailOverlay: Polyline? = null

    @SuppressLint("MissingPermission")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        Configuration.getInstance().load(
            requireContext(),
            PreferenceManager.getDefaultSharedPreferences(requireContext())
        )

        mapView = view.findViewById(R.id.mapView)
        AppleMapHelper.configureMapView(mapView, requireContext(), currentMapStyle)
        mapView.minZoomLevel = 11.0
        mapView.maxZoomLevel = 19.0
        centerOnFallbackLocation()

        // Bind views
        btnRouteMode = view.findViewById(R.id.btnRouteMode)
        btnMapStyle = view.findViewById(R.id.btnMapStyle)
        cardPaceLegend = view.findViewById(R.id.cardPaceLegend)
        tvPaceSlower = view.findViewById(R.id.tvPaceSlower)
        tvPaceFaster = view.findViewById(R.id.tvPaceFaster)
        layoutPlaybackHud = view.findViewById(R.id.layoutPlaybackHud)
        tvHudPace = view.findViewById(R.id.tvHudPace)
        tvHudDist = view.findViewById(R.id.tvHudDist)
        tvHudLap = view.findViewById(R.id.tvHudLap)
        btnReplayPlay = view.findViewById(R.id.btnReplayPlay)
        seekReplay = view.findViewById(R.id.seekReplay)
        tvReplayTime = view.findViewById(R.id.tvReplayTime)
        btnReplaySpeed = view.findViewById(R.id.btnReplaySpeed)
        lineChartPace = view.findViewById(R.id.lineChartPace)

        lapAdapter = LapSplitAdapter()
        val rv = view.findViewById<RecyclerView>(R.id.rvDetailLaps)
        rv.layoutManager = LinearLayoutManager(requireContext())
        rv.adapter = lapAdapter

        setupMapToggles()
        setupReplayControls()

        val tvTitle = view.findViewById<TextView>(R.id.tvDetailTitle)
        val tvStats = view.findViewById<TextView>(R.id.tvDetailStats)
        val tvDistance = view.findViewById<TextView>(R.id.tvDetailDistance)
        val tvDuration = view.findViewById<TextView>(R.id.tvDetailDuration)
        val tvAvgPace = view.findViewById<TextView>(R.id.tvDetailAvgPace)
        val tvBestPace = view.findViewById<TextView>(R.id.tvDetailBestPace)
        val tvAvgSpeed = view.findViewById<TextView>(R.id.tvDetailAvgSpeed)
        val tvCalories = view.findViewById<TextView>(R.id.tvDetailCalories)
        val tvSteps = view.findViewById<TextView>(R.id.tvDetailSteps)
        val tvCadence = view.findViewById<TextView>(R.id.tvDetailCadence)
        val tvLaps = view.findViewById<TextView>(R.id.tvDetailLaps)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.session.collect { session ->
                        cachedSession = session
                        if (session != null) {
                            val sdf = SimpleDateFormat("MMM dd, yyyy · HH:mm", Locale.getDefault())
                            tvTitle.text = sdf.format(Date(session.startTimeMs))
                            updateRunLevelStats(
                                session, cachedLaps, paceSamples,
                                tvStats, tvDistance, tvDuration, tvAvgPace,
                                tvBestPace, tvAvgSpeed, tvCalories, tvSteps, tvCadence, tvLaps
                            )
                        }
                    }
                }
                launch {
                    viewModel.laps.collect { laps ->
                        cachedLaps = laps
                        lapAdapter.submitList(laps)
                        cachedSession?.let { s ->
                            updateRunLevelStats(
                                s, laps, paceSamples,
                                tvStats, tvDistance, tvDuration, tvAvgPace,
                                tvBestPace, tvAvgSpeed, tvCalories, tvSteps, tvCadence, tvLaps
                            )
                        }
                        if (cachedPoints.isNotEmpty()) {
                            drawSessionRoute(cachedPoints, laps)
                        }
                    }
                }
                launch {
                    viewModel.points.collect { pts ->
                        cachedPoints = pts
                        if (pts.isNotEmpty()) {
                            preparePaceSamples(pts)
                            drawSessionRoute(pts, cachedLaps)
                            renderPaceChart()
                            cachedSession?.let { s ->
                                updateRunLevelStats(
                                    s, cachedLaps, paceSamples,
                                    tvStats, tvDistance, tvDuration, tvAvgPace,
                                    tvBestPace, tvAvgSpeed, tvCalories, tvSteps, tvCadence, tvLaps
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun centerOnFallbackLocation() {
        try {
            val lm = requireContext().getSystemService(AppCompatActivity.LOCATION_SERVICE) as LocationManager
            val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            val loc: Location? = providers
                .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
                .maxByOrNull { it.accuracy }
            mapView.controller.setZoom(16.0)
            if (loc != null) {
                mapView.controller.setCenter(GeoPoint(loc.latitude, loc.longitude))
            } else {
                mapView.controller.setCenter(GeoPoint(SatelliteZone.HOME_LAT, SatelliteZone.HOME_LON))
            }
        } catch (_: Exception) {
            mapView.controller.setZoom(16.0)
            mapView.controller.setCenter(GeoPoint(SatelliteZone.HOME_LAT, SatelliteZone.HOME_LON))
        }
    }

    private fun setupMapToggles() {
        btnRouteMode.setOnClickListener {
            currentColorMode = if (currentColorMode == RouteColorMode.PACE) {
                RouteColorMode.LAPS
            } else {
                RouteColorMode.PACE
            }
            btnRouteMode.text = if (currentColorMode == RouteColorMode.PACE) "Color: Pace" else "Color: Laps"
            cardPaceLegend.visibility = if (currentColorMode == RouteColorMode.PACE) View.VISIBLE else View.GONE
            if (cachedPoints.isNotEmpty()) {
                drawSessionRoute(cachedPoints, cachedLaps)
            }
        }

        btnMapStyle.setOnClickListener {
            currentMapStyle = if (currentMapStyle == MapStyle.STANDARD) {
                MapStyle.SATELLITE
            } else {
                MapStyle.STANDARD
            }
            btnMapStyle.text = if (currentMapStyle == MapStyle.STANDARD) "Map" else "Sat"
            AppleMapHelper.applyStyle(mapView, requireContext(), currentMapStyle)
            if (cachedPoints.isNotEmpty()) {
                drawSessionRoute(cachedPoints, cachedLaps)
            }
        }
    }

    private fun setupReplayControls() {
        btnReplaySpeed.text = "${speedOptions[speedIndex]}x"

        btnReplaySpeed.setOnClickListener {
            speedIndex = (speedIndex + 1) % speedOptions.size
            btnReplaySpeed.text = "${speedOptions[speedIndex]}x"
        }

        btnReplayPlay.setOnClickListener {
            if (paceSamples.size < 2 || totalRunDurationMs <= 0L) return@setOnClickListener
            if (isPlaying) {
                pausePlayback()
            } else {
                if (playbackElapsedMs >= totalRunDurationMs) {
                    playbackElapsedMs = 0L
                }
                startPlayback()
            }
        }

        seekReplay.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser && totalRunDurationMs > 0L && paceSamples.size >= 2) {
                    playbackElapsedMs = (totalRunDurationMs * (progress / 1000.0)).toLong()
                    updateReplayFrame(playbackElapsedMs, updateSeekBar = false)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isUserSeeking = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isUserSeeking = false
            }
        })
    }

    private fun startPlayback() {
        isPlaying = true
        btnReplayPlay.setImageResource(R.drawable.ic_pause)
        layoutPlaybackHud.visibility = View.VISIBLE

        playbackJob?.cancel()
        playbackJob = viewLifecycleOwner.lifecycleScope.launch {
            val frameMs = 33L
            while (isActive && isPlaying) {
                if (!isUserSeeking) {
                    val speed = speedOptions[speedIndex]
                    playbackElapsedMs = (playbackElapsedMs + frameMs * speed)
                        .coerceAtMost(totalRunDurationMs)
                    updateReplayFrame(playbackElapsedMs, updateSeekBar = true)

                    if (playbackElapsedMs >= totalRunDurationMs) {
                        pausePlayback()
                        break
                    }
                }
                delay(frameMs)
            }
        }
    }

    private fun pausePlayback() {
        isPlaying = false
        playbackJob?.cancel()
        playbackJob = null
        btnReplayPlay.setImageResource(R.drawable.ic_play_arrow)
    }

    private fun updateReplayFrame(elapsedMs: Long, updateSeekBar: Boolean) {
        if (paceSamples.size < 2 || totalRunDurationMs <= 0L) return

        layoutPlaybackHud.visibility = View.VISIBLE
        if (updateSeekBar) {
            val progress = ((elapsedMs.toDouble() / totalRunDurationMs.toDouble()) * 1000.0)
                .roundToInt()
                .coerceIn(0, 1000)
            seekReplay.progress = progress
        }

        tvReplayTime.text = "${AppleMapHelper.formatDuration(elapsedMs)} / ${AppleMapHelper.formatDuration(totalRunDurationMs)}"

        // Binary search for surrounding pace samples
        var idx = paceSamples.binarySearch { it.elapsedMs.compareTo(elapsedMs) }
        if (idx < 0) {
            idx = (-idx - 1).coerceIn(1, paceSamples.lastIndex)
        } else {
            idx = idx.coerceIn(1, paceSamples.lastIndex)
        }

        val prev = paceSamples[idx - 1]
        val next = paceSamples[idx]
        val span = (next.elapsedMs - prev.elapsedMs).coerceAtLeast(1L).toDouble()
        val frac = ((elapsedMs - prev.elapsedMs) / span).coerceIn(0.0, 1.0)

        val lat = prev.point.latitude + (next.point.latitude - prev.point.latitude) * frac
        val lon = prev.point.longitude + (next.point.longitude - prev.point.longitude) * frac
        val currentGeo = GeoPoint(lat, lon)

        val currentDistM = prev.cumDistanceMeters + (next.cumDistanceMeters - prev.cumDistanceMeters) * frac
        val currentPace = prev.smoothedPaceSecPerKm + (next.smoothedPaceSecPerKm - prev.smoothedPaceSecPerKm) * frac

        val lapNum = cachedLaps.firstOrNull { it.id == next.point.lapId }?.lapNumber ?: 1
        tvHudPace.text = AppleMapHelper.formatPace(currentPace)
        tvHudPace.setTextColor(AppleMapHelper.colorForPace(currentPace, minPaceSec, maxPaceSec))
        tvHudDist.text = String.format(Locale.getDefault(), "%.2f km", currentDistM / 1000.0)
        tvHudLap.text = "Lap $lapNum"

        // Update traveled trail polyline
        val trailPts = ArrayList<GeoPoint>(idx + 1)
        for (i in 0 until idx) {
            trailPts.add(GeoPoint(paceSamples[i].point.latitude, paceSamples[i].point.longitude))
        }
        trailPts.add(currentGeo)

        if (replayTrailOverlay == null) {
            replayTrailOverlay = Polyline(mapView).apply {
                outlinePaint.color = Color.parseColor("#007AFF")
                outlinePaint.strokeWidth = 10f
                outlinePaint.alpha = 220
                outlinePaint.isAntiAlias = true
                outlinePaint.strokeCap = Paint.Cap.ROUND
                outlinePaint.strokeJoin = Paint.Join.ROUND
                infoWindow = null
            }
            mapView.overlays.add(replayTrailOverlay)
        }
        replayTrailOverlay?.setPoints(trailPts)

        // Update runner puck marker
        if (runnerMarker == null) {
            runnerMarker = Marker(mapView).apply {
                id = "replay_runner"
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                icon = AppleMapHelper.createRunnerPuckDrawable(requireContext())
                infoWindow = null
            }
            mapView.overlays.add(runnerMarker)
        }
        runnerMarker?.position = currentGeo
        // Ensure runner marker stays on top
        mapView.overlays.remove(runnerMarker)
        mapView.overlays.add(runnerMarker)

        mapView.invalidate()
    }

    private fun preparePaceSamples(points: List<GpsPoint>) {
        paceSamples = AppleMapHelper.computePaceSamples(points)
        if (paceSamples.isNotEmpty()) {
            totalRunDurationMs = paceSamples.last().elapsedMs.coerceAtLeast(1L)
            val paces = paceSamples.map { it.smoothedPaceSecPerKm }.sorted()
            // Use 5th and 95th percentile so isolated spikes don't wash out the color gradient
            val p5 = paces[(paces.size * 0.05).toInt().coerceIn(0, paces.lastIndex)]
            val p95 = paces[(paces.size * 0.95).toInt().coerceIn(0, paces.lastIndex)]
            minPaceSec = p5
            maxPaceSec = p95.coerceAtLeast(p5 + 20.0)

            tvPaceFaster.text = "Faster ${AppleMapHelper.formatPaceShort(minPaceSec)}"
            tvPaceSlower.text = "Slower ${AppleMapHelper.formatPaceShort(maxPaceSec)}"
            tvReplayTime.text = "00:00 / ${AppleMapHelper.formatDuration(totalRunDurationMs)}"
        }
    }

    private fun updateRunLevelStats(
        session: Session,
        laps: List<Lap>,
        samples: List<PaceSample>,
        tvStats: TextView,
        tvDistance: TextView,
        tvDuration: TextView,
        tvAvgPace: TextView,
        tvBestPace: TextView,
        tvAvgSpeed: TextView,
        tvCalories: TextView,
        tvSteps: TextView,
        tvCadence: TextView,
        tvLaps: TextView
    ) {
        val distKm = session.totalDistanceMeters / 1000.0
        val durSec = (session.totalDurationMs / 1000.0).coerceAtLeast(1.0)
        val durStr = AppleMapHelper.formatDuration(session.totalDurationMs)
        val distStr = String.format(Locale.getDefault(), "%.2f km", distKm)

        val avgPaceSec = if (distKm > 0.02) durSec / distKm else 0.0
        val avgSpeedKmh = if (durSec > 1.0) distKm / (durSec / 3600.0) else 0.0

        val bestLapPace = laps.map { it.avgPaceSecPerKm }.filter { it > 60.0 }.minOrNull()
        val bestSamplePace = samples.map { it.smoothedPaceSecPerKm }.filter { it > 60.0 }.minOrNull()
        val bestPaceSec = bestLapPace ?: bestSamplePace ?: avgPaceSec

        val lapCalories = laps.sumOf { it.caloriesEst }
        val estCalories = if (lapCalories > 0) lapCalories else (distKm * 65.0).roundToInt()

        val totalSteps = if (session.totalSteps > 0L) session.totalSteps else laps.sumOf { it.steps }
        val avgCadence = if (totalSteps > 0L && durSec > 10.0) {
            (totalSteps / (durSec / 60.0)).roundToInt()
        } else {
            laps.map { it.cadenceSpm }.filter { it > 0.0 }.average().takeIf { !it.isNaN() }?.roundToInt() ?: 0
        }

        tvDistance.text = distStr
        tvDuration.text = durStr
        tvAvgPace.text = AppleMapHelper.formatPace(avgPaceSec)
        tvBestPace.text = AppleMapHelper.formatPace(bestPaceSec)
        tvAvgSpeed.text = String.format(Locale.getDefault(), "%.1f km/h", avgSpeedKmh)
        tvCalories.text = "$estCalories kcal"
        tvSteps.text = String.format(Locale.getDefault(), "%,d", totalSteps)
        tvCadence.text = if (avgCadence > 0) "$avgCadence spm" else "-- spm"
        tvLaps.text = "${session.totalLaps}"

        tvStats.text = "Distance: $distStr | Time: $durStr | Avg Pace: ${AppleMapHelper.formatPace(avgPaceSec)}"
    }

    private fun drawSessionRoute(points: List<GpsPoint>, laps: List<Lap>) {
        // Preserve replay overlays if active
        mapView.overlays.removeAll {
            (it is Polyline && it !== replayTrailOverlay) ||
                (it is Marker && it !== runnerMarker)
        }

        val allGeoPoints = points.map { GeoPoint(it.latitude, it.longitude) }
        if (allGeoPoints.isEmpty()) return

        // 1. White/dark outer casing polyline for Apple Maps clarity
        if (allGeoPoints.size >= 2) {
            val casingColor = if (currentMapStyle == MapStyle.SATELLITE || AppleMapHelper.isNightMode(requireContext())) {
                Color.argb(180, 15, 23, 42)
            } else {
                Color.argb(235, 255, 255, 255)
            }
            val casing = Polyline(mapView).apply {
                setPoints(allGeoPoints)
                outlinePaint.color = casingColor
                outlinePaint.strokeWidth = 15f
                outlinePaint.isAntiAlias = true
                outlinePaint.strokeCap = Paint.Cap.ROUND
                outlinePaint.strokeJoin = Paint.Join.ROUND
                infoWindow = null
            }
            mapView.overlays.add(casing)
        }

        // 2. Colored route polylines (Pace Gradient OR Lap Colors)
        if (currentColorMode == RouteColorMode.PACE && paceSamples.size >= 2) {
            // Group consecutive segments with similar quantized color to keep overlay count fast & smooth
            var segPts = mutableListOf(GeoPoint(paceSamples[0].point.latitude, paceSamples[0].point.longitude))
            var currentColor = AppleMapHelper.colorForPace(paceSamples[0].smoothedPaceSecPerKm, minPaceSec, maxPaceSec)

            for (i in 1 until paceSamples.size) {
                val sample = paceSamples[i]
                val nextGeo = GeoPoint(sample.point.latitude, sample.point.longitude)
                val nextColor = AppleMapHelper.colorForPace(sample.smoothedPaceSecPerKm, minPaceSec, maxPaceSec)
                segPts.add(nextGeo)

                if (i == paceSamples.lastIndex || colorDistance(currentColor, nextColor) > 45 || segPts.size >= 8) {
                    val line = Polyline(mapView).apply {
                        setPoints(segPts.toList())
                        outlinePaint.color = currentColor
                        outlinePaint.strokeWidth = 9f
                        outlinePaint.alpha = 245
                        outlinePaint.isAntiAlias = true
                        outlinePaint.strokeCap = Paint.Cap.ROUND
                        outlinePaint.strokeJoin = Paint.Join.ROUND
                        infoWindow = null
                    }
                    mapView.overlays.add(line)

                    segPts = mutableListOf(nextGeo)
                    currentColor = nextColor
                }
            }
        } else {
            val pointsByLap = points.groupBy { it.lapId }
            val lapMap = laps.associateBy { it.id }
            pointsByLap.forEach { (lapId, lapPts) ->
                val lapNum = lapMap[lapId]?.lapNumber ?: 1
                val color = LapColors.forLapNumber(lapNum)
                val lapGeoPoints = lapPts.map { GeoPoint(it.latitude, it.longitude) }
                if (lapGeoPoints.size >= 2) {
                    val line = Polyline(mapView).apply {
                        setPoints(lapGeoPoints)
                        outlinePaint.color = color
                        outlinePaint.strokeWidth = 9f
                        outlinePaint.alpha = 245
                        outlinePaint.isAntiAlias = true
                        outlinePaint.strokeCap = Paint.Cap.ROUND
                        outlinePaint.strokeJoin = Paint.Join.ROUND
                        infoWindow = null
                    }
                    mapView.overlays.add(line)
                }
            }
        }

        // 3. Clickable 250m segment markers
        addSegmentMarkers(points, laps)

        // 4. Start & Finish markers
        val startMarker = Marker(mapView).apply {
            id = "route_start"
            position = allGeoPoints.first()
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            icon = AppleMapHelper.createCircleMarkerDrawable(
                requireContext(),
                Color.parseColor("#34C759"),
                diameterDp = 14f,
                strokeWidthDp = 3f
            )
            title = "Start"
        }
        mapView.overlays.add(startMarker)

        if (allGeoPoints.size >= 2) {
            val finishMarker = Marker(mapView).apply {
                id = "route_finish"
                position = allGeoPoints.last()
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                icon = AppleMapHelper.createCircleMarkerDrawable(
                    requireContext(),
                    Color.parseColor("#FF3B30"),
                    diameterDp = 14f,
                    strokeWidthDp = 3f
                )
                title = "Finish"
            }
            mapView.overlays.add(finishMarker)
        }

        // Keep replay overlays on top if present
        replayTrailOverlay?.let {
            mapView.overlays.remove(it)
            mapView.overlays.add(it)
        }
        runnerMarker?.let {
            mapView.overlays.remove(it)
            mapView.overlays.add(it)
        }

        if (!hasZoomedToRoute) {
            hasZoomedToRoute = true
            mapView.post {
                if (allGeoPoints.size == 1) {
                    mapView.controller.setZoom(16.0)
                    mapView.controller.setCenter(allGeoPoints[0])
                } else {
                    val box = BoundingBox.fromGeoPoints(allGeoPoints)
                    val minDeg = 0.004
                    val safe = BoundingBox(
                        box.latNorth.coerceAtLeast(box.latSouth + minDeg),
                        box.lonEast.coerceAtLeast(box.lonWest + minDeg),
                        box.latSouth,
                        box.lonWest
                    )
                    mapView.zoomToBoundingBox(safe, true, 80)
                }
                mapView.invalidate()
            }
        } else {
            mapView.invalidate()
        }
    }

    private fun addSegmentMarkers(points: List<GpsPoint>, laps: List<Lap>) {
        val pointsByLap = points.groupBy { it.lapId }
        val lapMap = laps.associateBy { it.id }
        val existingMarkerPositions = mutableListOf<GeoPoint>()

        pointsByLap.forEach { (lapId, lapPts) ->
            val lap = lapMap[lapId]
            val lapNum = lap?.lapNumber ?: 1
            val lapGeoPoints = lapPts.map { GeoPoint(it.latitude, it.longitude) }
            val minSegmentMeters = 250.0
            val minMarkerSeparationMeters = 25.0

            var segStartIndex = 0
            var accumulatedDistance = 0.0
            var segmentNumber = 1

            for (i in 0 until lapPts.size - 1) {
                val a = lapPts[i]
                val b = lapPts[i + 1]
                val locA = Location("").apply { latitude = a.latitude; longitude = a.longitude }
                val locB = Location("").apply { latitude = b.latitude; longitude = b.longitude }
                accumulatedDistance += locA.distanceTo(locB)

                val isLastPoint = (i == lapPts.size - 2)
                if (accumulatedDistance >= minSegmentMeters || (isLastPoint && accumulatedDistance >= 100.0 && segmentNumber == 1)) {
                    val segPts = lapPts.subList(segStartIndex, i + 2)
                    val midIdx = (segStartIndex + i + 1) / 2
                    var finalMidGeo = lapGeoPoints[midIdx]

                    val tooClose = existingMarkerPositions.any { existing ->
                        val loc1 = Location("").apply { latitude = existing.latitude; longitude = existing.longitude }
                        val loc2 = Location("").apply { latitude = finalMidGeo.latitude; longitude = finalMidGeo.longitude }
                        loc1.distanceTo(loc2) < minMarkerSeparationMeters
                    }
                    if (tooClose) {
                        finalMidGeo = GeoPoint(
                            finalMidGeo.latitude + 0.00025 * (if (segmentNumber % 2 == 0) 1 else -1),
                            finalMidGeo.longitude + 0.00025 * (if (lapNum % 2 == 0) 1 else -1)
                        )
                    }
                    existingMarkerPositions.add(finalMidGeo)

                    val segDurationSec = maxOf(1L, segPts.last().timestampMs - segPts.first().timestampMs) / 1000.0
                    val segPaceSec = if (accumulatedDistance > 5.0) segDurationSec / (accumulatedDistance / 1000.0) else 0.0
                    val dotColor = if (currentColorMode == RouteColorMode.PACE && segPaceSec > 0.0) {
                        AppleMapHelper.colorForPace(segPaceSec, minPaceSec, maxPaceSec)
                    } else {
                        LapColors.forLapNumber(lapNum)
                    }

                    val marker = Marker(mapView).apply {
                        id = "seg_${lapId}_$segmentNumber"
                        position = finalMidGeo
                        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                        icon = AppleMapHelper.createCircleMarkerDrawable(
                            requireContext(),
                            dotColor,
                            diameterDp = 10f,
                            strokeWidthDp = 2f
                        )
                        title = "Lap $lapNum · Part $segmentNumber"
                        snippet = "Dist: ${String.format(Locale.getDefault(), "%.2f", accumulatedDistance / 1000.0)} km\n" +
                            "Pace: ${AppleMapHelper.formatPace(segPaceSec)}"
                    }
                    mapView.overlays.add(marker)

                    segStartIndex = i + 1
                    accumulatedDistance = 0.0
                    segmentNumber++
                }
            }
        }
    }

    private fun renderPaceChart() {
        if (paceSamples.size < 2) {
            lineChartPace.setNoDataText("Not enough GPS points for pace chart")
            lineChartPace.invalidate()
            return
        }

        // Downsample to <= 50 points for a clean, smooth chart
        val step = (paceSamples.size / 50).coerceAtLeast(1)
        val sampled = paceSamples.filterIndexed { index, _ -> index % step == 0 || index == paceSamples.lastIndex }

        val entries = sampled.map { s ->
            val distKm = (s.cumDistanceMeters / 1000.0).toFloat()
            val paceMinPerKm = (s.smoothedPaceSecPerKm / 60.0).toFloat()
            Entry(distKm, paceMinPerKm)
        }

        val segmentColors = sampled.map { s ->
            AppleMapHelper.colorForPace(s.smoothedPaceSecPerKm, minPaceSec, maxPaceSec)
        }

        val dataSet = LineDataSet(entries, "Pace").apply {
            mode = LineDataSet.Mode.CUBIC_BEZIER
            cubicIntensity = 0.18f
            lineWidth = 3f
            setDrawCircles(false)
            setDrawValues(false)
            setColors(segmentColors)
            setDrawFilled(true)
            fillColor = ContextCompat.getColor(requireContext(), R.color.system_blue)
            fillAlpha = 28
            highLightColor = ContextCompat.getColor(requireContext(), R.color.system_orange)
        }

        val avgPaceMin = (paceSamples.map { it.smoothedPaceSecPerKm }.average() / 60.0).toFloat()
        val labelColor = ContextCompat.getColor(requireContext(), R.color.label_secondary)
        val gridColor = ContextCompat.getColor(requireContext(), R.color.system_gray5)

        lineChartPace.apply {
            setBackgroundColor(Color.TRANSPARENT)
            description.isEnabled = false
            legend.isEnabled = false
            setTouchEnabled(true)
            isDragEnabled = true
            setScaleEnabled(false)
            setPinchZoom(false)
            setDrawGridBackground(false)

            axisRight.isEnabled = false
            axisLeft.apply {
                removeAllLimitLines()
                addLimitLine(LimitLine(avgPaceMin, "Avg").apply {
                    lineWidth = 1.2f
                    enableDashedLine(10f, 8f, 0f)
                    lineColor = ContextCompat.getColor(requireContext(), R.color.system_blue)
                    textColor = ContextCompat.getColor(requireContext(), R.color.system_blue)
                    textSize = 10f
                })
                setDrawGridLines(true)
                this.gridColor = gridColor
                setDrawAxisLine(false)
                textColor = labelColor
                textSize = 10f
                valueFormatter = object : ValueFormatter() {
                    override fun getFormattedValue(value: Float): String {
                        val totalSec = (value * 60f).roundToInt().coerceAtLeast(0)
                        return "${totalSec / 60}:${String.format("%02d", totalSec % 60)}"
                    }
                }
            }

            xAxis.apply {
                position = XAxis.XAxisPosition.BOTTOM
                setDrawGridLines(false)
                setDrawAxisLine(false)
                textColor = labelColor
                textSize = 10f
                valueFormatter = object : ValueFormatter() {
                    override fun getFormattedValue(value: Float): String {
                        return String.format(Locale.getDefault(), "%.1f km", value)
                    }
                }
            }

            data = LineData(dataSet)
            animateX(450)
            invalidate()
        }
    }

    private fun colorDistance(c1: Int, c2: Int): Int {
        return kotlin.math.abs(Color.red(c1) - Color.red(c2)) +
            kotlin.math.abs(Color.green(c1) - Color.green(c2)) +
            kotlin.math.abs(Color.blue(c1) - Color.blue(c2))
    }

    override fun onResume() {
        super.onResume()
        mapView.setUseDataConnection(AppleMapHelper.isOnline(requireContext()))
        mapView.onResume()
    }

    override fun onPause() {
        super.onPause()
        pausePlayback()
        mapView.onPause()
    }

    override fun onDestroyView() {
        pausePlayback()
        super.onDestroyView()
    }
}
