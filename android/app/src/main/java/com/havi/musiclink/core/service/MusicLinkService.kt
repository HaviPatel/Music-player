package com.havi.musiclink.core.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.havi.musiclink.R
import com.havi.musiclink.core.MusicLinkRepository
import com.havi.musiclink.core.model.ConnectionState
import com.havi.musiclink.core.model.NowPlaying
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Foreground service (type connectedDevice) that keeps the process alive while the ESP32 link
 * is wanted. The BLE logic lives in [MusicLinkRepository]; this only mirrors its state into the
 * ongoing notification and stops itself once the link is no longer wanted.
 */
class MusicLinkService : Service() {

    private data class Content(val title: String, val text: String)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observer: Job? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
        MusicLinkRepository.from(this)?.serviceRunning = true
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val repository = MusicLinkRepository.from(this)
        // After startForegroundService() we must call startForeground() promptly, even if we are
        // about to stop again, or Android crashes the app.
        val content = repository?.let { contentFor(it.connection.value, it.nowPlaying.value) }
            ?: Content(getString(R.string.app_name), getString(R.string.core_notification_nothing_playing))
        if (repository == null || !enterForeground(build(content))) {
            stopSelf()
            return START_NOT_STICKY
        }
        when {
            // Restarted by the system after our process was killed (START_STICKY).
            intent == null -> repository.autoStart("service restarted", startService = false)
            intent.action == ACTION_DISCONNECT -> repository.disconnect()
        }
        if (observer == null) {
            observer = scope.launch {
                combine(repository.linkActive, repository.connection, repository.nowPlaying) { active, state, playing ->
                    if (active) contentFor(state, playing) else null
                }.distinctUntilChanged().collect { latest ->
                    if (latest == null) {
                        ServiceCompat.stopForeground(this@MusicLinkService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        update(build(latest))
                    }
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        MusicLinkRepository.from(this)?.serviceRunning = false
        super.onDestroy()
    }

    private fun enterForeground(notification: Notification): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        true
    } catch (e: IllegalStateException) {
        // ForegroundServiceStartNotAllowedException (API 31+) extends IllegalStateException.
        MusicLinkRepository.from(this)?.logWarning(TAG, "Foreground service not allowed now: ${e.message}")
        false
    } catch (e: SecurityException) {
        // API 34+: connectedDevice FGS requires BLUETOOTH_CONNECT to be granted.
        MusicLinkRepository.from(this)?.logWarning(TAG, "Foreground service refused: ${e.message}")
        false
    }

    @SuppressLint("MissingPermission") // checked just above the notify() call
    private fun update(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val permission = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            if (permission != PackageManager.PERMISSION_GRANTED) return
        }
        NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification)
    }

    private fun contentFor(state: ConnectionState, playing: NowPlaying?): Content {
        val title = when (state) {
            is ConnectionState.Connected -> getString(R.string.core_notification_connected, state.device.displayName)
            is ConnectionState.Connecting -> if (state.attempt > 1) {
                getString(R.string.core_notification_reconnecting, state.device.displayName)
            } else {
                getString(R.string.core_notification_connecting, state.device.displayName)
            }
            is ConnectionState.Disconnected ->
                getString(R.string.core_notification_disconnected, state.device.displayName)
            ConnectionState.BluetoothOff -> getString(R.string.core_notification_bluetooth_off)
            ConnectionState.Idle -> getString(R.string.app_name)
        }
        val text = when {
            playing == null -> getString(R.string.core_notification_nothing_playing)
            playing.artist.isEmpty() -> playing.title
            else -> getString(R.string.core_notification_track, playing.title, playing.artist)
        }
        return Content(title, text)
    }

    private fun build(content: Content): Notification {
        val openApp = Intent()
            .setClassName(this, MAIN_ACTIVITY)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            openApp,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val disconnectIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, MusicLinkService::class.java).setAction(ACTION_DISCONNECT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_musiclink)
            .setContentTitle(content.title)
            .setContentText(content.text)
            .setContentIntent(openAppIntent)
            .addAction(0, getString(R.string.core_notification_action_disconnect), disconnectIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        private const val TAG = "Service"
        private const val CHANNEL_ID = "music_link_connection"
        private const val NOTIFICATION_ID = 1001
        private const val MAIN_ACTIVITY = "com.havi.musiclink.ui.MainActivity"
        private const val ACTION_START = "com.havi.musiclink.action.START_LINK"
        private const val ACTION_DISCONNECT = "com.havi.musiclink.action.DISCONNECT"

        /**
         * Starts (or pokes) the service. Returns false when Android refuses, e.g. a background
         * start on API 31+ without an exemption; the link then only lives as long as the process.
         */
        internal fun start(context: Context): Boolean = try {
            ContextCompat.startForegroundService(
                context,
                Intent(context, MusicLinkService::class.java).setAction(ACTION_START),
            )
            true
        } catch (e: IllegalStateException) {
            false
        } catch (e: SecurityException) {
            false
        }

        private fun ensureChannel(context: Context) {
            val channel = NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(context.getString(R.string.core_channel_connection_name))
                .setDescription(context.getString(R.string.core_channel_connection_description))
                .setShowBadge(false)
                .build()
            NotificationManagerCompat.from(context).createNotificationChannel(channel)
        }
    }
}
