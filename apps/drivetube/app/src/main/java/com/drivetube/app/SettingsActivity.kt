package com.drivetube.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat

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

        private val driveConsent =
            registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
                val (ok, error) = DriveSync.handleResult(requireContext(), r.data)
                driveConnected(ok, error)
            }

        private fun driveConnected(ok: Boolean, error: String?) {
            val ctx = context ?: return
            Prefs.driveSync = ok
            findPreference<SwitchPreferenceCompat>(Prefs.KEY_DRIVE_SYNC)?.isChecked = ok
            if (ok) {
                DriveSync.sync(ctx)
                Toast.makeText(ctx, "Google Drive connected. Syncing your songs…", Toast.LENGTH_LONG).show()
            } else if (error != null) {
                AlertDialog.Builder(ctx)
                    .setTitle("Google Drive")
                    .setMessage(error)
                    .setPositiveButton("OK", null)
                    .show()
            }
            refreshStatus()
        }

        private fun showDriveSetup() {
            val ctx = requireContext()
            val sha1 = DriveSync.signingSha1(ctx)
            val text = """
                Google needs to know about this app once before it can save to your Drive (about 5 minutes, free):

                1. Open console.cloud.google.com and create a project (any name).
                2. APIs & Services › Library: enable "Google Drive API".
                3. OAuth consent screen: choose External, fill in the app name and your email, and add your own Gmail address as a test user.
                4. Credentials › Create credentials › OAuth client ID › Android:
                   Package name: ${ctx.packageName}
                   SHA-1: $sha1
                5. Come back here and turn on "Save downloads to Google Drive".

                Songs go into a folder called "${DriveSync.FOLDER_NAME}". The app can only see files it created there.
            """.trimIndent()
            AlertDialog.Builder(ctx)
                .setTitle("Google Drive setup")
                .setMessage(text)
                .setPositiveButton("Copy SHA-1") { _, _ ->
                    ctx.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("SHA-1", sha1))
                    Toast.makeText(ctx, "SHA-1 copied", Toast.LENGTH_SHORT).show()
                }
                .setNeutralButton("Open Google Cloud") { _, _ ->
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://console.cloud.google.com/apis/credentials")))
                }
                .setNegativeButton("Close", null)
                .show()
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

            findPreference<Preference>(Prefs.KEY_LANGUAGE)?.setOnPreferenceChangeListener { _, value ->
                val lang = value as String
                view?.post {
                    val ctx = context ?: return@post
                    if (MusicStore.applyLanguage(lang)) {
                        LibraryUpdater.fillEmpty(ctx)
                        Toast.makeText(ctx, "Loading $lang songs into your collections…", Toast.LENGTH_LONG).show()
                    }
                }
                true
            }

            findPreference<SwitchPreferenceCompat>(Prefs.KEY_DRIVE_SYNC)?.setOnPreferenceChangeListener { _, value ->
                if (value == true) {
                    DriveSync.connect(requireActivity(), driveConsent) { ok, error -> driveConnected(ok, error) }
                    false // switched on only once Google says yes
                } else {
                    true
                }
            }

            findPreference<Preference>("drive_upload_all")?.setOnPreferenceClickListener {
                val ctx = requireContext()
                if (!Prefs.driveSync) {
                    Toast.makeText(ctx, "Turn on \"Save downloads to Google Drive\" first", Toast.LENGTH_SHORT).show()
                } else {
                    DriveSync.sync(ctx)
                    Toast.makeText(ctx, "Syncing with Google Drive…", Toast.LENGTH_SHORT).show()
                }
                true
            }

            findPreference<Preference>("drive_setup")?.apply {
                summary = "Needed once. Package ${pkg}, SHA-1 ${DriveSync.signingSha1(requireContext())}"
                setOnPreferenceClickListener {
                    showDriveSetup()
                    true
                }
            }

            findPreference<Preference>("yt_usage_access")?.setOnPreferenceClickListener {
                val ctx = requireContext()
                val withApp = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
                runCatching { startActivity(withApp) }.recoverCatching { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
                    .onFailure { android.widget.Toast.makeText(ctx, "Open Settings › Apps › Special app access › Usage access › Drive Tube", android.widget.Toast.LENGTH_LONG).show() }
                true
            }
            findPreference<Preference>("yt_handoff_access")?.setOnPreferenceClickListener {
                showHandoffAccess()
                true
            }
            findPreference<Preference>("voice_log")?.setOnPreferenceClickListener {
                val ctx = requireContext()
                AlertDialog.Builder(ctx)
                    .setTitle("Voice log (newest first)")
                    .setMessage(VoiceLog.text())
                    .setPositiveButton("Close", null)
                    .setNeutralButton("Copy") { _, _ ->
                        ctx.getSystemService(ClipboardManager::class.java)
                            ?.setPrimaryClip(ClipData.newPlainText("DriveTube voice log", VoiceLog.text()))
                        Toast.makeText(ctx, "Copied: paste it in the chat", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("Clear") { _, _ -> VoiceLog.clear() }
                    .show()
                true
            }
            findPreference<Preference>("talk_open")?.setOnPreferenceClickListener {
                TalkActivity.open(requireContext())
                true
            }
            findPreference<Preference>("gemini_key")?.setOnPreferenceClickListener {
                TalkActivity.askKey(requireActivity()) { refreshStatus() }
                true
            }

            findPreference<Preference>("night_prep")?.setOnPreferenceChangeListener { _, _ ->
                view?.post { context?.let { NightPrep.schedule(it) } }
                true
            }

            findPreference<Preference>("night_run")?.setOnPreferenceClickListener {
                NightPrep.runNow(requireContext())
                Toast.makeText(requireContext(), "Getting your music ready (on Wi-Fi)…", Toast.LENGTH_SHORT).show()
                true
            }

            findPreference<Preference>("app_update")?.setOnPreferenceClickListener { pref ->
                val ctx = requireContext().applicationContext
                pref.summary = "Checking…"
                Thread {
                    val latest = AppUpdate.latestBuild()
                    if (latest != null) Prefs.lastUpdateCheck = System.currentTimeMillis()
                    activity?.runOnUiThread {
                        val act = activity ?: return@runOnUiThread
                        when {
                            latest == null -> pref.summary = "Couldn't check (no internet?). Tap to try again."
                            latest > AppUpdate.installedBuild(ctx) -> {
                                pref.summary = "Update available (build $latest)"
                                AlertDialog.Builder(act)
                                    .setTitle("Update available")
                                    .setMessage("Download the new DriveTube, open it and tap Install. Your music, downloads and settings stay.")
                                    .setPositiveButton("Download") { _, _ -> AppUpdate.download(act) }
                                    .setNegativeButton("Later", null)
                                    .show()
                            }
                            else -> pref.summary = "You have the newest version (${AppUpdate.installedName(ctx)})"
                        }
                    }
                }.start()
                true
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

            findPreference<Preference>("android_auto_help")?.setOnPreferenceClickListener {
                showAndroidAutoHelp()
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
        /**
         * Android Auto lists only apps installed from the Play Store unless "Unknown sources" is on in
         * its hidden developer settings. DriveTube is installed from GitHub, so this is needed once.
         */
        private fun showHandoffAccess() {
            val ctx = requireContext()
            if (YouTubeHandoff.allowed(ctx)) {
                Toast.makeText(ctx, "Already allowed", Toast.LENGTH_SHORT).show()
                return
            }
            AlertDialog.Builder(ctx)
                .setTitle("See when YouTube plays")
                .setMessage("Android only lets an app see what another app is playing through \"Notification access\". " +
                    "Drive Tube uses it only to see whether YouTube is playing; it doesn't read or keep notifications.\n\n" +
                    "1. Tap Open, then turn on Drive Tube.\n\n" +
                    "If the switch is greyed out (\"Restricted setting\"): go to Settings › Apps › Drive Tube, tap ⋮ at the top " +
                    "right, choose \"Allow restricted settings\", then come back and try again.\n\n" +
                    "Also set Battery to Unrestricted (in Car autoplay) so Drive Tube may start playing with the screen off.")
                .setPositiveButton("Open") { _, _ ->
                    val component = android.content.ComponentName(ctx, YouTubeHandoff::class.java).flattenToString()
                    val detail = Intent("android.settings.NOTIFICATION_LISTENER_DETAIL_SETTINGS")
                        .putExtra("android.provider.extra.NOTIFICATION_LISTENER_COMPONENT_NAME", component)
                    if (Build.VERSION.SDK_INT < 30 || runCatching { startActivity(detail) }.isFailure) {
                        runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        private fun showAndroidAutoHelp() {
            val ctx = requireContext()
            val gearhead = "com.google.android.projection.gearhead"
            val installed = runCatching { ctx.packageManager.getPackageInfo(gearhead, 0) }.isSuccess
            val steps = "Android Auto shows only Play Store apps until you allow others. DriveTube comes from GitHub, so do this once:\n\n" +
                "1. Open Android Auto's settings: phone Settings › search \"Android Auto\" (or Connected devices › Connection preferences › Android Auto).\n" +
                "2. Scroll to the bottom and tap Version about 10 times, then OK to allow development settings.\n" +
                "3. Tap ⋮ (top right) › Developer settings.\n" +
                "4. Scroll down and tick Unknown sources.\n" +
                "5. Unplug the phone from the car and plug it in again (or restart the phone).\n\n" +
                "DriveTube then appears with the music apps, and in Customise launcher. " +
                "If it still doesn't, open DriveTube once on the phone, then reconnect."
            AlertDialog.Builder(ctx)
                .setTitle("Show DriveTube in Android Auto")
                .setMessage(if (installed) steps else "Android Auto isn't installed on this phone. Install it from the Play Store, then:\n\n$steps")
                .setPositiveButton("Open Android Auto settings") { _, _ ->
                    val open = ctx.packageManager.getLaunchIntentForPackage(gearhead)
                        ?: Intent("android.intent.action.APPLICATION_PREFERENCES").setPackage(gearhead)
                    val ok = runCatching { startActivity(open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
                    if (!ok) {
                        runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) }
                        Toast.makeText(ctx, "Search Settings for \"Android Auto\"", Toast.LENGTH_LONG).show()
                    }
                }
                .setNegativeButton("Close", null)
                .show()
        }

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
            findPreference<Preference>("night_run")?.summary = Prefs.nightSummary
                ?: "Hasn't run yet. It runs by itself at night; tap to run it now on Wi-Fi."
            findPreference<Preference>("app_update")?.summary =
                "Version ${AppUpdate.installedName(ctx)}. Checks automatically twice a day; tap to check now."
            findPreference<Preference>("drive_upload_all")?.summary =
                "${MusicStore.driveCount()} songs in Google Drive · ${MusicStore.downloadCount()} on this phone"
            findPreference<Preference>("yt_usage_access")?.summary =
                if (WatchingYouTube.usageAllowed(ctx)) "✓ Allowed"
                else "Android's \"Usage access\" for Drive Tube: tells it YouTube was on screen. Tap, then turn on Drive Tube"
            findPreference<Preference>("yt_handoff_access")?.summary =
                if (YouTubeHandoff.allowed(ctx)) "✓ Allowed"
                else "Needed once: Android's \"Notification access\" for Drive Tube. Tap for the steps"
            findPreference<Preference>("gemini_key")?.summary =
                if (Prefs.geminiKey.isEmpty()) "Not set. Tap to add a free key from Google AI Studio (takes a minute)."
                else "✓ Saved (…${Prefs.geminiKey.takeLast(4)}). Tap to change it."
            findPreference<Preference>("talk_open")?.summary =
                "The phone listens, Gemini answers through the car speakers. In the car, tap Talk with Gemini " +
                    "on the DriveTube screen, or say \"Hey Google, play Gemini podcast on DriveTube\"." +
                    if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                        " Open it once here first to allow the microphone." else ""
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
