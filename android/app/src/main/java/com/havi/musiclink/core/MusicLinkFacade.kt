package com.havi.musiclink.core

import com.havi.musiclink.core.model.AiLyricsState
import com.havi.musiclink.core.model.AppSettings
import com.havi.musiclink.core.model.AppUpdateState
import com.havi.musiclink.core.model.BleDevice
import com.havi.musiclink.core.model.ConnectionState
import com.havi.musiclink.core.model.DisplayMode
import com.havi.musiclink.core.model.DisplaySettings
import com.havi.musiclink.core.model.DeviceShows
import com.havi.musiclink.core.model.DisplayMemory
import com.havi.musiclink.core.model.DisplayProgram
import com.havi.musiclink.core.model.InstallState
import com.havi.musiclink.core.model.LibraryState
import com.havi.musiclink.core.model.LinkStats
import com.havi.musiclink.core.model.LiveCoverState
import com.havi.musiclink.core.model.LogEntry
import com.havi.musiclink.core.model.LyricsStatus
import com.havi.musiclink.core.model.MediaCommand
import com.havi.musiclink.core.model.NowPlaying
import com.havi.musiclink.core.model.PermissionStatus
import com.havi.musiclink.core.model.PictureState
import com.havi.musiclink.core.model.ScanState
import com.havi.musiclink.core.web.WebPlayerStatus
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
    /** Link numbers; while anything watches this, the signal strength is read every 5 s. */
    val stats: StateFlow<LinkStats>

    /** The cover transfer in progress (0..1), or null: [LinkStats.artTransferProgress] without the RSSI reads. */
    val artProgress: StateFlow<Float?>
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

    /**
     * The current song's lyrics timing nudge in ms (positive = later, saved per song), or null
     * while it has no synced lyrics to nudge.
     */
    val lyricsNudge: StateFlow<Int?>

    /** Moves the current song's lyrics [deltaMs] later (negative: earlier); remembered for that song. */
    fun nudgeLyrics(deltaMs: Int)

    /** The current song's lyrics back to their own timing. */
    fun resetLyricsNudge()

    /** The Library: programs published on GitHub that can be installed on the display. */
    val library: StateFlow<LibraryState>

    /** The install in progress (or the last one's outcome until [dismissInstall]). */
    val install: StateFlow<InstallState>

    /** What each display (by address) last reported running, and the versions it ran. */
    val displayPrograms: StateFlow<Map<String, DisplayProgram>>

    /** The shows on the connected display and its screensaver (PROTOCOL.md §11); null if it keeps none. */
    val deviceShows: StateFlow<DeviceShows?>

    /** The connected display's free memory (PROTOCOL.md §16); null until it reports it. */
    val displayMemory: StateFlow<DisplayMemory?>

    /** Updates of this app from GitHub (Settings ▸ App Update). */
    val appUpdate: StateFlow<AppUpdateState>

    /** AI lyrics (Settings ▸ AI Lyrics): the saved key, masked, and how the last song went. */
    val aiLyrics: StateFlow<AiLyricsState>

    /** 3D covers on the phone's Now Playing screen: the current cover's depth map once worked out, and the tempo. */
    val liveCover: StateFlow<LiveCoverState>

    /** The Now Playing artwork is on screen with the app in front: depth maps are only worked out then. */
    fun setLiveCoverVisible(visible: Boolean)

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

    /**
     * The user picked a screen (in the app or the widget), even the one already showing: Lyrics
     * turns the automatic Lyrics / Album switching on, Album or Eyes turns it off.
     */
    fun selectDisplayMode(mode: DisplayMode)

    /** Downloads the Library list again. */
    fun refreshLibrary()

    /**
     * Installs Library item [itemId] on the connected display (PROTOCOL.md §10). [overWifi] skips
     * Bluetooth and goes straight to the display's update-mode Wi-Fi (a display already waiting in
     * update mode, after an earlier install from this phone). [build] picks one of the item's
     * earlier versions (Roll Back, docs/LIBRARY-ROLLBACK.md); null = its current one.
     */
    fun installFromLibrary(itemId: String, overWifi: Boolean = false, build: String? = null)

    fun cancelInstall()

    /** Clears a finished or failed install. */
    fun dismissInstall()

    /** True if this phone can reach [device]'s update-mode Wi-Fi (it installed something on it before). */
    fun knowsUpdateHotspot(device: BleDevice): Boolean

    /**
     * A display that may be waiting on its update Wi-Fi ("Didn't start") which this phone can still
     * install on without Bluetooth, even after it was forgotten; null if none. An install with
     * overWifi = true goes to it when no display is connected.
     */
    fun rescueDisplay(): BleDevice?

    /**
     * Switches the connected display off (screen dark, Bluetooth off; its BOOT button wakes it).
     * Only for displays with [com.havi.musiclink.core.model.DeviceInfo.supportsPowerOff]; does
     * nothing when none is connected.
     */
    fun turnOffDisplay()

    /** Removes show [showId] from the display. */
    fun deleteShow(showId: String)

    /** Makes [showId] the display's screensaver ("" = none); [delaySec] 0 keeps its delay. */
    fun setScreensaver(showId: String, delaySec: Int = 0)

    /** v1.9 picture mode: adding photos and GIFs, and song art (docs/PICTURE-MODE.md). */
    val pictures: StateFlow<PictureState>

    /** Settings ▸ This Phone ▸ Web Player (docs/WEB-PLAYER.md): whether it runs, its addresses and pairing code. */
    val webPlayer: StateFlow<WebPlayerStatus>

    /** A link that opens the Web Player in this phone's browser, already paired; null while it's off. */
    fun webPlayerPhoneLink(): String?

    /** A new pairing code (browsers already paired keep working). */
    fun webPlayerNewCode()

    /** Every paired browser has to enter the code again. */
    fun webPlayerForgetBrowsers()

    /** Makes a photo or GIF ([uri] from the system picker) fit the screen and sends it to the display. */
    fun addPicture(uri: android.net.Uri)

    /** Shows picture [id] in Picture mode (turns song art off). */
    fun choosePicture(id: String)

    /** Song art: the phone draws a pixel scene for each part of the song while Picture mode shows. */
    fun setSongArt(on: Boolean)

    /** Looks for a newer build of this app on GitHub. */
    fun checkAppUpdate()

    /** Downloads the newer build and asks Android to install it over this one. */
    fun installAppUpdate()

    /** Saves the AI key ([key] null: removes it); false (and nothing saved) if it's not an OpenRouter / NVIDIA key. */
    fun setAiKey(key: String?): Boolean

    /** Sends a one-line request with the saved key; the result shows in [aiLyrics]. */
    fun testAiLyrics()
}
