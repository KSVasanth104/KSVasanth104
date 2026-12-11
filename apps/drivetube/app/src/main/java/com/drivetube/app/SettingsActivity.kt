package com.drivetube.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat

class SettingsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(android.R.id.content, SettingsFragment())
                .commit()
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    class SettingsFragment : PreferenceFragmentCompat() {

        private val btPermission =
            registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                refreshDevices()
                if (granted) findPreference<MultiSelectListPreference>(Prefs.KEY_DEVICES)?.let { onDisplayPreferenceDialog(it) }
            }

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            setPreferencesFromResource(R.xml.preferences, rootKey)
            val pkg = requireContext().packageName

            findPreference<MultiSelectListPreference>(Prefs.KEY_DEVICES)?.apply {
                setOnPreferenceClickListener {
                    if (!hasBtPermission()) {
                        btPermission.launch(Manifest.permission.BLUETOOTH_CONNECT)
                        true // handled: don't open the (empty) list yet
                    } else {
                        false
                    }
                }
                setOnPreferenceChangeListener { _, _ ->
                    view?.post { refreshDevices() }
                    true
                }
            }

            findPreference<Preference>("perm_overlay")?.setOnPreferenceClickListener {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$pkg")))
                true
            }

            findPreference<Preference>("perm_battery")?.setOnPreferenceClickListener {
                openBatterySettings(pkg)
                true
            }

            findPreference<Preference>("test_car")?.setOnPreferenceClickListener {
                CarAutoplay.onCarConnected(requireContext(), force = true)
                true
            }

            listOf(Prefs.KEY_AUTO_UPDATE, Prefs.KEY_UPDATE_WIFI).forEach { key ->
                findPreference<Preference>(key)?.setOnPreferenceChangeListener { _, _ ->
                    view?.post { context?.let { LibraryUpdater.schedule(it) } }
                    true
                }
            }

            findPreference<Preference>("storage")?.setOnPreferenceClickListener {
                startActivity(
                    Intent(requireContext(), CollectionActivity::class.java)
                        .putExtra(CollectionActivity.EXTRA_ID, MusicStore.DOWNLOADS)
                )
                true
            }

            findPreference<Preference>("update_filters")?.setOnPreferenceClickListener { pref ->
                pref.summary = "Downloading…"
                AdBlocker.downloadFullList(requireContext().applicationContext) { ok, count ->
                    activity?.runOnUiThread {
                        pref.summary = if (ok) "Blocking ${"%,d".format(count)} ad and tracker hosts"
                        else "Download failed. Blocking ${"%,d".format(count)} hosts."
                    }
                }
                true
            }
        }

        override fun onResume() {
            super.onResume()
            refreshStatus()
            refreshDevices()
        }

        @SuppressLint("BatteryLife")
        private fun openBatterySettings(pkg: String) {
            try {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$pkg")))
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }

        private fun refreshStatus() {
            val ctx = requireContext()
            findPreference<Preference>("perm_overlay")?.summary =
                if (Settings.canDrawOverlays(ctx)) "✓ Allowed"
                else "Needed so the app can open by itself when the car connects. Turn on \"Display over other apps\"."
            val pm = ctx.getSystemService(PowerManager::class.java)
            findPreference<Preference>("perm_battery")?.summary =
                if (pm.isIgnoringBatteryOptimizations(ctx.packageName)) "✓ Unrestricted"
                else "Stops Android from pausing playback when the screen is off. Tap and choose Allow."
            findPreference<Preference>("storage")?.summary =
                "${MusicStore.downloadCount()} songs · " +
                    android.text.format.Formatter.formatShortFileSize(ctx, MusicStore.downloadedBytes()) + " · tap to manage"
            findPreference<androidx.preference.SwitchPreferenceCompat>(Prefs.KEY_OFFLINE)?.isChecked = Prefs.offlineMode
            findPreference<Preference>("update_filters")?.summary =
                "Blocking ${"%,d".format(AdBlocker.count)} ad and tracker hosts. Tap to download ~80,000 more."
        }

        private fun hasBtPermission(): Boolean =
            Build.VERSION.SDK_INT < 31 ||
                ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED

        @SuppressLint("MissingPermission")
        private fun refreshDevices() {
            val pref = findPreference<MultiSelectListPreference>(Prefs.KEY_DEVICES) ?: return
            if (!hasBtPermission()) {
                pref.entries = emptyArray()
                pref.entryValues = emptyArray()
                pref.summary = "Auto-detects car stereos. Tap to allow Bluetooth access and pick your car."
                return
            }
            val devices = try {
                requireContext().getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices
                    ?.toList()?.sortedBy { it.name ?: it.address } ?: emptyList()
            } catch (_: SecurityException) {
                emptyList()
            }
            pref.entries = devices.map { (it.name ?: it.address) as CharSequence }.toTypedArray()
            pref.entryValues = devices.map { it.address as CharSequence }.toTypedArray()
            val chosen = Prefs.carDevices
            val names = devices.filter { it.address in chosen }.map { it.name ?: it.address }
            pref.summary = when {
                devices.isEmpty() -> "No paired Bluetooth devices. Pair your car in Android settings first."
                names.isEmpty() -> "Auto-detect car stereos (tap to pick your car instead)"
                else -> "Plays when connected to: " + names.joinToString()
            }
        }
    }
}
