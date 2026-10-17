package com.havi.musiclink.core

import com.havi.musiclink.core.model.AppSettings
import com.havi.musiclink.core.model.BleDevice
import com.havi.musiclink.core.model.ConnectionState
import com.havi.musiclink.core.model.DisplaySettings
import com.havi.musiclink.core.model.LinkStats
import com.havi.musiclink.core.model.LogEntry
import com.havi.musiclink.core.model.LyricsStatus
import com.havi.musiclink.core.model.MediaCommand
import com.havi.musiclink.core.model.NowPlaying
import com.havi.musiclink.core.model.PermissionStatus
import com.havi.musiclink.core.model.ScanState
import kotlinx.coroutines.flow.StateFlow

/**
 * The one API the UI layer talks to. Implemented by [MusicLinkRepository]; obtain it via
 * `MusicLinkApp.musicLink`. All methods are safe to call from the main thread and return
 * immediately; results surface through the StateFlows.
 */
interface MusicLinkFacade {
    /** What the phone is playing (filtered by [AppSettings.sourceFilter]); null if nothing. */
    val nowPlaying: StateFlow<NowPlaying?>
    val connection: StateFlow<ConnectionState>
    val scan: StateFlow<ScanState>
    val settings: StateFlow<AppSettings>
    val stats: StateFlow<LinkStats>
    /** Most recent first, capped (~500 entries). */
    val logs: StateFlow<List<LogEntry>>
    val permissions: StateFlow<PermissionStatus>

    /**
     * The connected ESP32's screen settings as last reported (DISPLAY_STATE), or null when not
     * connected or the firmware doesn't support them. Edits go through [updateDisplay].
     */
    val display: StateFlow<DisplaySettings?>

    /** Lyrics lookup for the current track. */
    val lyrics: StateFlow<LyricsStatus>

    /** Re-check permissions/adapter state (call from Activity.onResume and after permission results). */
    fun refreshPermissions()

    fun startScan()
    fun stopScan()

    /** Remember [device], start the foreground service and connect. Stops any scan. */
    fun connect(device: BleDevice)

    /** User-initiated disconnect: stays disconnected (no auto-reconnect) until [connect]. */
    fun disconnect()

    /** Disconnect and forget the saved device. */
    fun forgetDevice()

    /** Control the phone's player (same path the ESP32's COMMAND frames use). */
    fun sendMediaCommand(command: MediaCommand)
    fun seekTo(positionMs: Long)

    /** Re-send track, playback state and artwork to the ESP32. */
    fun resync()

    fun updateSettings(transform: (AppSettings) -> AppSettings)

    fun clearLogs()

    /**
     * Change the ESP32's screen settings. Applied optimistically to [display] and sent as
     * SET_DISPLAY (rapid calls, e.g. a dragged slider, are coalesced). The device saves them.
     */
    fun updateDisplay(transform: (DisplaySettings) -> DisplaySettings)
}
