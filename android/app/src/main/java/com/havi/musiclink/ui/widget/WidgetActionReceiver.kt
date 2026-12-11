package com.havi.musiclink.ui.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.havi.musiclink.MusicLinkApp
import com.havi.musiclink.core.model.MediaCommand

/**
 * Receives the widgets' previous / play-pause / next and display mode taps (explicit, immutable PendingIntents;
 * not exported) and passes them to the phone's player through the facade.
 */
class WidgetActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        // The Display Mode widget's Lyrics / Eyes / Album.
        if (ModeWidgetController.onAction(intent.action, MusicLinkApp.musicLink)) return
        val command = when (intent.action) {
            ACTION_TOGGLE -> MediaCommand.TOGGLE
            ACTION_NEXT -> MediaCommand.NEXT
            ACTION_PREVIOUS -> MediaCommand.PREVIOUS
            else -> return
        }
        MusicLinkApp.musicLink.sendMediaCommand(command)
        WidgetController.onCommandSent(command)
    }

    companion object {
        const val ACTION_TOGGLE = "com.havi.musiclink.widget.TOGGLE"
        const val ACTION_NEXT = "com.havi.musiclink.widget.NEXT"
        const val ACTION_PREVIOUS = "com.havi.musiclink.widget.PREVIOUS"
    }
}
