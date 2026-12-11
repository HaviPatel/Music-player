package com.havi.musiclink.ui.system

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
 * Android 13+ greys out Notification Access for sideloaded apps until the user picks
 * "Allow restricted settings" in the app's App Info screen. Show that hint wherever access is
 * requested.
 */
val RestrictedSettingsMayApply: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

/** A permission dialog that answers faster than this was never shown (denied for good). */
private const val NoDialogThresholdMillis = 300L

/**
 * Permissions the user refused for good ("Don't ask again"), shared by every screen for the
 * life of the process. Requests for these go to the app's system settings page instead, since
 * the dialog would no longer appear. Cleared as soon as the permission is seen granted.
 */
private object PermissionDenials {
    var bluetooth = false
    var notifications = false
}

/** What we knew right before launching a permission dialog. */
internal class PermissionRequest(val rationaleBefore: Boolean, val startedAt: Long)

/** Requests in flight from one call site (the result callback needs the "before" state). */
internal class PendingRequests {
    var bluetooth: PermissionRequest? = null
    var notifications: PermissionRequest? = null
}

/**
 * Decides whether a refused request means "denied for good":
 * - rationale shown afterwards → Android will ask again (a normal denial);
 * - rationale was shown before but not after → the second refusal: Android stops asking;
 * - neither, and the answer came back instantly → no dialog appeared at all (already blocked);
 * - neither, after a while → the user dismissed the dialog, which isn't a denial.
 */
private fun isDeniedForGood(request: PermissionRequest, rationaleAfter: Boolean): Boolean = when {
    rationaleAfter -> false
    request.rationaleBefore -> true
    else -> SystemClock.uptimeMillis() - request.startedAt < NoDialogThresholdMillis
}

/**
 * Everything that leaves the app for a system screen or permission dialog. Each action calls
 * [MusicLinkFacade.refreshPermissions] once the user comes back.
 */
@Stable
class SystemActions internal constructor(
    private val context: Context,
    private val activity: Activity?,
    private val musicLink: MusicLinkFacade,
    private val bluetoothPermissionLauncher: ManagedActivityResultLauncher<Array<String>, Map<String, Boolean>>,
    private val notificationPermissionLauncher: ManagedActivityResultLauncher<String, Boolean>,
    private val systemScreenLauncher: ManagedActivityResultLauncher<Intent, ActivityResult>,
    private val pending: PendingRequests,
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
        if (PermissionDenials.bluetooth) {
            openAppDetails()
            return
        }
        pending.bluetooth = PermissionRequest(
            rationaleBefore = BluetoothRuntimePermissions.any { shouldShowRationale(it) },
            startedAt = SystemClock.uptimeMillis(),
        )
        bluetoothPermissionLauncher.launch(BluetoothRuntimePermissions)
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
            PermissionDenials.notifications -> openAppNotificationSettings()
            else -> {
                pending.notifications = PermissionRequest(
                    rationaleBefore = shouldShowRationale(Manifest.permission.POST_NOTIFICATIONS),
                    startedAt = SystemClock.uptimeMillis(),
                )
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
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

    /** The app's App Info page (permissions, "Allow restricted settings", …). */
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

    private fun shouldShowRationale(permission: String): Boolean =
        activity != null && ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)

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
    val pending = remember { PendingRequests() }

    // Android resets "don't ask again" when a permission is granted in Settings; so do we.
    val permissions by musicLink.permissions.collectAsStateWithLifecycle()
    LaunchedEffect(permissions.bluetoothPermissions, permissions.postNotifications) {
        if (permissions.bluetoothPermissions) PermissionDenials.bluetooth = false
        if (permissions.postNotifications) PermissionDenials.notifications = false
    }

    val bluetoothLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        musicLink.refreshPermissions()
        val request = pending.bluetooth
        pending.bluetooth = null
        // An empty result means the request was interrupted (e.g. the activity was recreated).
        if (results.isEmpty() || request == null) return@rememberLauncherForActivityResult
        val refused = results.filterValues { granted -> !granted }.keys
        PermissionDenials.bluetooth = activity != null && refused.isNotEmpty() &&
            isDeniedForGood(
                request = request,
                rationaleAfter = refused.any { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) },
            )
    }
    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        musicLink.refreshPermissions()
        val request = pending.notifications
        pending.notifications = null
        if (request == null) return@rememberLauncherForActivityResult
        PermissionDenials.notifications = !granted && activity != null && NotificationPermissionIsRuntime &&
            isDeniedForGood(
                request = request,
                rationaleAfter = ActivityCompat.shouldShowRequestPermissionRationale(
                    activity,
                    Manifest.permission.POST_NOTIFICATIONS,
                ),
            )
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
            pending = pending,
        )
    }
}

/**
 * Whether Location services are on. Re-checked on resume and, where BLE scanning depends on it
 * (API ≤ 30), live via the providers-changed broadcast while this is composed. Always true on
 * API 31+.
 */
@Composable
fun rememberLocationServicesEnabled(): Boolean {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(isLocationEnabled(context)) }
    LifecycleResumeEffect(context) {
        enabled = isLocationEnabled(context)
        onPauseOrDispose { }
    }
    if (LocationServicesRequiredForScan) {
        DisposableEffect(context) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    enabled = isLocationEnabled(context)
                }
            }
            ContextCompat.registerReceiver(
                context,
                receiver,
                IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            onDispose { context.unregisterReceiver(receiver) }
        }
    }
    return enabled
}

private fun isLocationEnabled(context: Context): Boolean {
    if (!LocationServicesRequiredForScan) return true
    val manager = context.getSystemService(LocationManager::class.java) ?: return true
    return LocationManagerCompat.isLocationEnabled(manager)
}
