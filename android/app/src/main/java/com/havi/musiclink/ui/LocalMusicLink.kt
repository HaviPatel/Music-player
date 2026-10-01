package com.havi.musiclink.ui

import androidx.compose.runtime.staticCompositionLocalOf
import com.havi.musiclink.core.MusicLinkFacade

/**
 * The [MusicLinkFacade] the UI talks to. Provided by `MainActivity` (the app's repository) and
 * by previews (`FakeMusicLink`).
 */
val LocalMusicLink = staticCompositionLocalOf<MusicLinkFacade> {
    error("No MusicLinkFacade provided. Wrap the UI in MusicLinkRoot or a preview host.")
}
