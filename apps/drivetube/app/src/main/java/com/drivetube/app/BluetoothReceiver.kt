package com.drivetube.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.IntentCompat

/** Fires when a Bluetooth device connects; starts playback if it's the car. */
class BluetoothReceiver : BroadcastReceiver() {

    override fun onReceive(ctx: Context, intent: Intent) {
        val device = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        when (intent.action) {
            BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                if (state == BluetoothProfile.STATE_CONNECTED && isCar(device, audioConnected = true)) {
                    CarAutoplay.onCarConnected(ctx)
                }
            }
            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                // Only for cars the user picked explicitly; otherwise wait for the audio connection.
                if (isPicked(device)) CarAutoplay.onCarConnected(ctx)
            }
        }
    }

    private fun isPicked(device: BluetoothDevice?): Boolean {
        val picked = Prefs.carDevices
        if (device == null || picked.isEmpty()) return false
        return try {
            device.address in picked
        } catch (_: SecurityException) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun isCar(device: BluetoothDevice?, audioConnected: Boolean): Boolean {
        val picked = Prefs.carDevices
        if (picked.isNotEmpty()) return isPicked(device)
        if (device == null) return audioConnected
        return try {
            val cls = device.bluetoothClass ?: return audioConnected
            cls.majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO && (
                cls.deviceClass == BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO ||
                    cls.deviceClass == BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE
                )
        } catch (_: SecurityException) {
            // No Bluetooth permission yet: treat any audio connection as the car.
            audioConnected
        }
    }
}
