package com.shame.tracker.ui.settings

import android.annotation.SuppressLint
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.shame.tracker.R
import com.shame.tracker.ShameTrackerApp
import com.shame.tracker.service.SatelliteTileDownloadService
import com.shame.tracker.util.AppleMapHelper
import com.shame.tracker.util.SatelliteZone
import kotlinx.coroutines.launch

class SettingsFragment : PreferenceFragmentCompat() {

    private var downloadMapPref: Preference? = null

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.preferences, rootKey)

        findPreference<ListPreference>("dark_mode")?.setOnPreferenceChangeListener { _, newValue ->
            ShameTrackerApp.applyDarkMode(newValue as String)
            true
        }

        downloadMapPref = findPreference("download_map")
        refreshDownloadSummary()

        downloadMapPref?.setOnPreferenceClickListener {
            if (!AppleMapHelper.isOnline(requireContext())) {
                Toast.makeText(
                    requireContext(),
                    "Connect to the internet once to cache offline maps",
                    Toast.LENGTH_SHORT
                ).show()
                return@setOnPreferenceClickListener true
            }
            startOfflineMapDownload()
            true
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        listView.apply {
            setPadding(24, 24, 24, 36)
            clipToPadding = false
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                SatelliteTileDownloadService.progress.collect { state ->
                    if (state == null) {
                        refreshDownloadSummary()
                    } else if (!state.done) {
                        val pct = if (state.total > 0) (state.downloaded * 100 / state.total) else 0
                        downloadMapPref?.summary = "Downloading offline tiles… $pct% (${state.downloaded}/${state.total})"
                        downloadMapPref?.isEnabled = false
                    } else if (state.failed) {
                        downloadMapPref?.summary = "Download incomplete (${state.downloaded}/${state.total} cached) — tap to retry"
                        downloadMapPref?.isEnabled = true
                    } else {
                        downloadMapPref?.summary = "Offline map ready (${state.downloaded} tiles cached) — tap to refresh"
                        downloadMapPref?.isEnabled = true
                    }
                }
            }
        }
    }

    private fun refreshDownloadSummary() {
        val ctx = context ?: return
        if (SatelliteTileDownloadService.isDownloaded(ctx)) {
            val count = SatelliteTileDownloadService.cachedTileCount(ctx)
            downloadMapPref?.summary = "Offline map ready ($count tiles cached) — tap to refresh"
        } else {
            downloadMapPref?.summary = getString(R.string.pref_download_map_summary)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startOfflineMapDownload() {
        val ctx = requireContext()
        var lat = SatelliteZone.HOME_LAT
        var lon = SatelliteZone.HOME_LON
        try {
            val lm = ctx.getSystemService(AppCompatActivity.LOCATION_SERVICE) as LocationManager
            val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            val loc: Location? = providers
                .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
                .maxByOrNull { it.accuracy }
            if (loc != null) {
                lat = loc.latitude
                lon = loc.longitude
            }
        } catch (_: Exception) {
            // Fall back to SatelliteZone default
        }

        val intent = Intent(ctx, SatelliteTileDownloadService::class.java).apply {
            action = SatelliteTileDownloadService.ACTION_START_DOWNLOAD
            putExtra(SatelliteTileDownloadService.EXTRA_CENTER_LAT, lat)
            putExtra(SatelliteTileDownloadService.EXTRA_CENTER_LON, lon)
        }
        ctx.startService(intent)
        Toast.makeText(ctx, "Downloading offline map & satellite tiles…", Toast.LENGTH_SHORT).show()
    }
}
