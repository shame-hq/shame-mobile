package com.shame.tracker.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.shame.tracker.R
import com.shame.tracker.service.SatelliteTileDownloadService
import com.shame.tracker.util.AppleMapHelper
import com.shame.tracker.util.SatelliteZone
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : AppCompatActivity() {

    private val requestPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
            maybePreCacheOfflineMap()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        requestPermissionsIfNecessary()
        maybePreCacheOfflineMap()
    }

    @SuppressLint("MissingPermission")
    private fun maybePreCacheOfflineMap() {
        if (SatelliteTileDownloadService.isDownloaded(this)) return
        if (!AppleMapHelper.isOnline(this)) return

        var lat = SatelliteZone.HOME_LAT
        var lon = SatelliteZone.HOME_LON
        try {
            val lm = getSystemService(LOCATION_SERVICE) as LocationManager
            val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            val loc: Location? = providers
                .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
                .maxByOrNull { it.accuracy }
            if (loc != null) {
                lat = loc.latitude
                lon = loc.longitude
            }
        } catch (_: Exception) {
            // Fall back to default zone
        }

        runCatching {
            val intent = Intent(this, SatelliteTileDownloadService::class.java).apply {
                action = SatelliteTileDownloadService.ACTION_START_DOWNLOAD
                putExtra(SatelliteTileDownloadService.EXTRA_CENTER_LAT, lat)
                putExtra(SatelliteTileDownloadService.EXTRA_CENTER_LON, lon)
            }
            startService(intent)
        }
    }

    private fun requestPermissionsIfNecessary() {
        val permissions = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            permissions.add(Manifest.permission.ACTIVITY_RECOGNITION)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        val missing = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missing.isNotEmpty()) {
            requestPermissionLauncher.launch(missing.toTypedArray())
        }
    }
}
