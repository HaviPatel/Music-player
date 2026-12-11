package com.havi.musiclink.core.link

import com.havi.musiclink.core.model.DisplayMode
import com.havi.musiclink.core.protocol.TrackLyrics

/**
 * Lyrics and Album (Now Playing) switch by themselves: a song without lyrics shows the cover, and
 * the next song that has lyrics shows them again. The user's own pick decides whether this is on:
 * picking Lyrics turns it on, picking Album or Eyes turns it off until they pick Lyrics again.
 */
internal object AutoMode {

    /**
     * The mode to switch to, or null to leave the display as it is.
     *
     * @param auto the user's last pick was Lyrics ([com.havi.musiclink.core.model.AppSettings.autoMode]).
     * @param mode what the display shows now.
     * @param trackId the song playing now (null: none).
     * @param lyrics the lookup's answer, used only once it is for [trackId] (empty lines: none found).
     * @param pickedLyricsFor the song the user picked Lyrics on themselves: it stays on Lyrics even
     *   without any (they asked for it on this song).
     * @param albumWasAuto Album is showing because of this switching (not a pick from before it
     *   existed): only then does a song with lyrics bring Lyrics back.
     */
    fun decide(
        auto: Boolean,
        mode: DisplayMode,
        trackId: Long?,
        lyrics: TrackLyrics?,
        sendLyrics: Boolean,
        pickedLyricsFor: Long? = null,
        albumWasAuto: Boolean = true,
    ): DisplayMode? {
        if (!auto || !sendLyrics || trackId == null || lyrics == null || lyrics.trackId != trackId) return null
        return when {
            mode == DisplayMode.LYRICS && !lyrics.found && trackId != pickedLyricsFor -> DisplayMode.NOW_PLAYING
            mode == DisplayMode.NOW_PLAYING && lyrics.found && albumWasAuto -> DisplayMode.LYRICS
            else -> null
        }
    }

    /** Whether a pick of [mode] by the user leaves the automatic switching on. */
    fun keepsAutoOn(mode: DisplayMode): Boolean = mode == DisplayMode.LYRICS
}
