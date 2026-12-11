package com.havi.musiclink

import android.app.Application
import com.havi.musiclink.core.MusicLinkFacade
import com.havi.musiclink.core.MusicLinkRepository
import com.havi.musiclink.ui.widget.ModeWidgetController
import com.havi.musiclink.ui.widget.WidgetController

/**
 * Process-wide entry point. Owns the single [MusicLinkFacade] instance shared by the UI,
 * the foreground service, the notification listener and the boot receiver.
 */
class MusicLinkApp : Application() {

    lateinit var musicLink: MusicLinkFacade
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        musicLink = MusicLinkRepository(this)
        // Keeps the home-screen widgets in step with what's playing.
        WidgetController.start(this, musicLink)
        // And the Display Mode widget in step with the display's mode.
        ModeWidgetController.start(this, musicLink)
    }

    companion object {
        lateinit var instance: MusicLinkApp
            private set

        val musicLink: MusicLinkFacade get() = instance.musicLink
    }
}
