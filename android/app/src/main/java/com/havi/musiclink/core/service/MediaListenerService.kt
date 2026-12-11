package com.havi.musiclink.core.service

import android.app.Notification
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.havi.musiclink.core.MusicLinkRepository
import com.havi.musiclink.core.media.Bitmaps
import com.havi.musiclink.core.media.PlayerNotificationTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Enabling "Notification access" for this listener is what lets Music Link read other apps'
 * media sessions (Apple Music). It also watches the player's media notification, whose large
 * icon is the last-resort artwork source.
 */
class MediaListenerService : NotificationListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val repository: MusicLinkRepository? get() = MusicLinkRepository.from(this)

    override fun onListenerConnected() {
        super.onListenerConnected()
        val repo = repository ?: return
        repo.onNotificationListenerConnected()
        val active = try {
            activeNotifications
        } catch (e: SecurityException) {
            null
        }
        active?.forEach { track(repo.playerNotifications, it) }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        repository?.onNotificationListenerDisconnected()
        // The system sometimes unbinds listeners (e.g. after our process was killed); ask to be
        // bound again. It is a no-op if the user revoked access.
        try {
            NotificationListenerService.requestRebind(ComponentName(this, MediaListenerService::class.java))
        } catch (e: RuntimeException) {
            // Not allowed in this state; the system rebinds on its own when access is granted.
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val repo = repository ?: return
        if (sbn != null) track(repo.playerNotifications, sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        repository?.playerNotifications?.removed(sbn.packageName, sbn.key)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun track(tracker: PlayerNotificationTracker, sbn: StatusBarNotification) {
        val notification: Notification = sbn.notification ?: return
        val extras = notification.extras
        // Only the player's media-style notification: its large icon is the track's artwork
        // (other notifications of the same app, e.g. promotions, would show the wrong picture).
        if (extras?.containsKey(Notification.EXTRA_MEDIA_SESSION) != true) return
        val icon: Icon = notification.getLargeIcon() ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val packageName = sbn.packageName
        val key = sbn.key
        val postTime = sbn.postTime
        scope.launch {
            // Icon.loadDrawable may do I/O (URI / other package's resources).
            val bitmap = withContext(Dispatchers.IO) { loadIcon(icon) } ?: return@launch
            tracker.posted(PlayerNotificationTracker.Entry(packageName, key, postTime, title, bitmap))
        }
    }

    private fun loadIcon(icon: Icon): Bitmap? = try {
        icon.loadDrawable(this)?.let(Bitmaps::fromDrawable)
    } catch (e: RuntimeException) {
        null
    }
}
