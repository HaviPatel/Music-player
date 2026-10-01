package com.havi.musiclink

import android.app.Application
import com.havi.musiclink.core.MusicLinkFacade
import com.havi.musiclink.core.MusicLinkRepository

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
    }

    companion object {
        lateinit var instance: MusicLinkApp
            private set

        val musicLink: MusicLinkFacade get() = instance.musicLink
    }
}
