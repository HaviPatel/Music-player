package com.havi.musiclink.core.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.havi.musiclink.core.CoreLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Bluetooth adapter access, its on/off state, and the runtime permissions BLE needs. */
internal class BluetoothEnvironment(private val context: Context, private val log: CoreLog) {

    private val manager: BluetoothManager? = context.getSystemService(BluetoothManager::class.java)

    val adapter: BluetoothAdapter? get() = manager?.adapter

    val isSupported: Boolean
        get() = adapter != null && context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)

    private val _adapterOn = MutableStateFlow(isEnabledNow())

    /** True while the adapter is ON (TURNING_OFF already counts as off: links are going down). */
    val adapterOn: StateFlow<Boolean> = _adapterOn.asStateFlow()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_ON -> {
                    log.i(TAG, "Bluetooth turned on")
                    _adapterOn.value = true
                }
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                    if (_adapterOn.value) log.i(TAG, "Bluetooth turned off")
                    _adapterOn.value = false
                }
            }
        }
    }

    private var registered = false

    fun register() {
        if (registered) return
        // ACTION_STATE_CHANGED is a protected broadcast sent by the Bluetooth process (not the
        // system UID), so the receiver must be exported to receive it.
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED,
        )
        registered = true
        _adapterOn.value = isEnabledNow()
    }

    @SuppressLint("MissingPermission") // isEnabled needs no runtime permission; guarded anyway
    fun isEnabledNow(): Boolean = try {
        adapter?.isEnabled == true
    } catch (e: SecurityException) {
        false
    }

    /** BLUETOOTH_CONNECT on API 31+; the legacy BLUETOOTH permission is install-time below. */
    fun hasConnectPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || granted(Manifest.permission.BLUETOOTH_CONNECT)

    /** BLUETOOTH_SCAN on API 31+, fine location on API 26–30. */
    fun hasScanPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            granted(Manifest.permission.BLUETOOTH_SCAN)
        } else {
            granted(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    /** Android ≤ 11 returns no scan results while system location is off. */
    fun isLocationRequiredButOff(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return false
        val locationManager = context.getSystemService(LocationManager::class.java) ?: return false
        return !LocationManagerCompat.isLocationEnabled(locationManager)
    }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private companion object {
        const val TAG = "Bluetooth"
    }
}
