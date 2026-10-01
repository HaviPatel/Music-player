package com.havi.musiclink.ui.system

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.havi.musiclink.core.MusicLinkFacade
import com.havi.musiclink.ui.LocalMusicLink

const val AppleMusicPackage = "com.apple.android.music"

private const val MediaListenerServiceClass = "com.havi.musiclink.core.service.MediaListenerService"

/** Runtime permissions needed to scan for and talk to the ESP32. */
val BluetoothRuntimePermissions: Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

/** Android 8–11 only report BLE scan results while Location is switched on. */
val LocationServicesRequiredForScan: Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S

/** Whether turning Bluetooth on from the app needs BLUETOOTH_CONNECT first (API 31+). */
val EnableBluetoothNeedsConnectPermission: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/** POST_NOTIFICATIONS is a runtime permission on API 33+. */
val NotificationPermissionIsRuntime: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

/**
 * Everything that leaves the app for a system screen or permission dialog. Each action calls
 * [MusicLinkFacade.refreshPermissions] once the user comes back.
 *
 * Permissions the user denied for good ("Don't ask again") are routed to the app's system
 * settings page instead, since the dialog would no longer appear.
 */
@Stable
class SystemActions internal constructor(
    private val context: Context,
    private val activity: Activity?,
    private val musicLink: MusicLinkFacade,
    private val bluetoothPermissionLauncher: ManagedActivityResultLauncher<Array<String>, Map<String, Boolean>>,
    private val notificationPermissionLauncher: ManagedActivityResultLauncher<String, Boolean>,
    private val systemScreenLauncher: ManagedActivityResultLauncher<Intent, ActivityResult>,
    private val bluetoothDeniedForGood: State<Boolean>,
    private val notificationsDeniedForGood: State<Boolean>,
) {
    /** Notification access for the media listener (the detail page on API 30+). */
    fun openNotificationAccessSettings() {
        val component = ComponentName(context, MediaListenerServiceClass).flattenToString()
        val detail = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component)
        } else {
            null
        }
        launchFirstAvailable(detail, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }

    fun requestBluetoothPermissions() {
        if (bluetoothDeniedForGood.value) openAppDetails() else bluetoothPermissionLauncher.launch(BluetoothRuntimePermissions)
    }

    /** Shows the system "Turn on Bluetooth?" dialog. Needs BLUETOOTH_CONNECT on API 31+. */
    fun requestEnableBluetooth() {
        val connectGranted = !EnableBluetoothNeedsConnectPermission ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
        if (!connectGranted) {
            requestBluetoothPermissions()
            return
        }
        try {
            systemScreenLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        } catch (e: ActivityNotFoundException) {
            launchFirstAvailable(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        } catch (e: SecurityException) {
            launchFirstAvailable(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        }
    }

    fun requestPostNotifications() {
        when {
            !NotificationPermissionIsRuntime -> openAppNotificationSettings()
            notificationsDeniedForGood.value -> openAppNotificationSettings()
            else -> notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    /** Asks to be exempt from battery optimisation, or opens the list if already exempt. */
    fun requestIgnoreBatteryOptimizations(alreadyIgnored: Boolean) {
        val request = if (alreadyIgnored) {
            null
        } else {
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${context.packageName}".toUri())
        }
        launchFirstAvailable(request, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }

    fun openLocationSettings() {
        launchFirstAvailable(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
    }

    fun openAppDetails() {
        launchFirstAvailable(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()),
        )
    }

    /** Launches Apple Music. Returns false if it isn't installed. */
    fun openAppleMusic(): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(AppleMusicPackage) ?: return false
        return try {
            (activity ?: context).startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (e: ActivityNotFoundException) {
            false
        }
    }

    private fun openAppNotificationSettings() {
        launchFirstAvailable(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()),
        )
    }

    private fun launchFirstAvailable(vararg intents: Intent?) {
        for (intent in intents) {
            if (intent == null) continue
            try {
                systemScreenLauncher.launch(intent)
                return
            } catch (e: ActivityNotFoundException) {
                // Try the next, more generic screen.
            } catch (e: SecurityException) {
                // Some OEM builds guard detail screens; fall back.
            }
        }
        musicLink.refreshPermissions()
    }
}

@Composable
fun rememberSystemActions(): SystemActions {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val musicLink = LocalMusicLink.current
    // Permissions the user refused for good ("Don't ask again") during this session.
    val deniedBluetooth = rememberSaveable { mutableStateOf(false) }
    val deniedNotifications = rememberSaveable { mutableStateOf(false) }

    val bluetoothLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        musicLink.refreshPermissions()
        val refused = results.filterValues { granted -> !granted }.keys
        deniedBluetooth.value = activity != null && refused.isNotEmpty() &&
            refused.none { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
    }
    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        musicLink.refreshPermissions()
        deniedNotifications.value = !granted && activity != null && NotificationPermissionIsRuntime &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.POST_NOTIFICATIONS)
    }
    val systemScreenLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        musicLink.refreshPermissions()
    }

    return remember(context, activity, musicLink, bluetoothLauncher, notificationLauncher, systemScreenLauncher) {
        SystemActions(
            context = context,
            activity = activity,
            musicLink = musicLink,
            bluetoothPermissionLauncher = bluetoothLauncher,
            notificationPermissionLauncher = notificationLauncher,
            systemScreenLauncher = systemScreenLauncher,
            bluetoothDeniedForGood = deniedBluetooth,
            notificationsDeniedForGood = deniedNotifications,
        )
    }
}

/**
 * Whether Location services are on (re-checked whenever the screen resumes). Always true where
 * BLE scanning doesn't depend on it (API 31+).
 */
@Composable
fun rememberLocationServicesEnabled(): Boolean {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(isLocationEnabled(context)) }
    LifecycleResumeEffect(context) {
        enabled = isLocationEnabled(context)
        onPauseOrDispose { }
    }
    return enabled
}

private fun isLocationEnabled(context: Context): Boolean {
    if (!LocationServicesRequiredForScan) return true
    val manager = context.getSystemService(LocationManager::class.java) ?: return true
    return LocationManagerCompat.isLocationEnabled(manager)
}
