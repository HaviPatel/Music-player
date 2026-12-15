package com.havi.musiclink.core.service

import android.os.Handler
import android.os.Looper
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import com.havi.musiclink.core.MusicLinkRepository
import com.havi.musiclink.core.watch.WatchPaths

/**
 * Receives the Pixel Watch app's button presses (play, skip, seek, volume, display mode...) and
 * hands them to the repository's watch bridge. Google Play services starts this even while Music
 * Link is closed, so the watch keeps working with the phone in a pocket.
 */
class WatchListenerService : WearableListenerService() {
    private val main = Handler(Looper.getMainLooper())

    override fun onMessageReceived(event: MessageEvent) {
        if (!event.path.startsWith(WatchPaths.COMMAND_PREFIX)) return
        val path = event.path
        val data = event.data ?: ByteArray(0)
        main.post { MusicLinkRepository.from(this)?.onWatchMessage(path, data) }
    }
}
