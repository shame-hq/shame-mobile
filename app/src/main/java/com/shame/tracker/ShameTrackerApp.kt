package com.shame.tracker

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import androidx.preference.PreferenceManager
import com.shame.tracker.util.SyncScheduler
import dagger.hilt.android.HiltAndroidApp
import org.osmdroid.config.Configuration

@HiltAndroidApp
class ShameTrackerApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        applyDarkMode(prefs.getString("dark_mode", "system") ?: "system")

        // Initialize OSMDroid configuration properly for offline-first tile caching
        Configuration.getInstance().apply {
            load(this@ShameTrackerApp, prefs)
            userAgentValue = packageName
            // Keep cached map tiles valid for 1 year so offline mode never drops tiles
            expirationOverrideDuration = 1000L * 60 * 60 * 24 * 365
            tileFileSystemCacheMaxBytes = 500L * 1024 * 1024
            tileFileSystemCacheTrimBytes = 400L * 1024 * 1024
        }

        // Schedule background sync every 6 hours when network is connected
        SyncScheduler.schedulePeriodic(this)
    }

    companion object {
        fun applyDarkMode(value: String) {
            val mode = when (value) {
                "light"  -> AppCompatDelegate.MODE_NIGHT_NO
                "dark"   -> AppCompatDelegate.MODE_NIGHT_YES
                else     -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
            AppCompatDelegate.setDefaultNightMode(mode)
        }
    }
}
