package com.havi.musiclink.core.model

import android.graphics.Bitmap
import android.os.SystemClock

// ---------------------------------------------------------------------------------------------
// Phone-side media state
// ---------------------------------------------------------------------------------------------

enum class PlaybackStatus { STOPPED, PLAYING, PAUSED, BUFFERING }

/** Transport actions the phone's current player supports right now. */
data class MediaActions(
    val play: Boolean,
    val pause: Boolean,
    val next: Boolean,
    val previous: Boolean,
    val seek: Boolean,
) {
    companion object {
        val NONE = MediaActions(play = false, pause = false, next = false, previous = false, seek = false)
        val ALL = MediaActions(play = true, pause = true, next = true, previous = true, seek = true)
    }
}

/** What is playing on the phone (read from the player's MediaSession). */
data class NowPlaying(
    /** Package of the player, e.g. "com.apple.android.music". */
    val packageName: String,
    /** Human label of the player, e.g. "Apple Music". */
    val appLabel: String,
    val title: String,
    val artist: String,
    val album: String,
    /** 0 when unknown. */
    val durationMs: Long,
    /** Full-resolution artwork as provided by the player (not the downscaled ESP32 copy). */
    val artwork: Bitmap?,
    val status: PlaybackStatus,
    /** Position sampled at [positionUpdatedAt]. */
    val positionMs: Long,
    /** [SystemClock.elapsedRealtime] when [positionMs] was sampled. */
    val positionUpdatedAt: Long,
    /** 1.0 = normal speed. */
    val playbackSpeed: Float,
    val actions: MediaActions,
) {
    val isPlaying: Boolean get() = status == PlaybackStatus.PLAYING

    /** Extrapolated position, clamped to the duration when known. */
    fun livePositionMs(nowElapsed: Long = SystemClock.elapsedRealtime()): Long {
        val pos = if (isPlaying) {
            positionMs + ((nowElapsed - positionUpdatedAt) * playbackSpeed).toLong()
        } else {
            positionMs
        }
        return if (durationMs > 0) pos.coerceIn(0, durationMs) else pos.coerceAtLeast(0)
    }
}

/** Commands the UI (or the ESP32) can issue to the phone's player. */
enum class MediaCommand { PLAY, PAUSE, TOGGLE, NEXT, PREVIOUS }

// ---------------------------------------------------------------------------------------------
// Bluetooth / ESP32 link
// ---------------------------------------------------------------------------------------------

/** A device the user picked (persisted). */
data class BleDevice(val address: String, val name: String?) {
    val displayName: String get() = name?.takeIf { it.isNotBlank() } ?: address
}

data class ScannedDevice(
    val address: String,
    val name: String?,
    val rssi: Int,
    /** Advertises the MusicLink service UUID. */
    val isMusicLink: Boolean,
    /** [SystemClock.elapsedRealtime] of the latest advertisement seen. */
    val lastSeenAt: Long,
) {
    val device: BleDevice get() = BleDevice(address, name)
}

data class ScanState(
    val isScanning: Boolean = false,
    /** Sorted: MusicLink devices first, then by signal strength. */
    val devices: List<ScannedDevice> = emptyList(),
    val error: String? = null,
)

sealed interface ConnectionState {
    /** No device chosen yet. */
    data object Idle : ConnectionState

    /** Bluetooth adapter is off (or unavailable). */
    data object BluetoothOff : ConnectionState

    /** A device is remembered but we're not connected and not trying (user disconnected, or gave up). */
    data class Disconnected(val device: BleDevice, val reason: String? = null) : ConnectionState

    /** Connecting or waiting to reconnect. [attempt] starts at 1. */
    data class Connecting(val device: BleDevice, val attempt: Int = 1) : ConnectionState

    /** Link is up, INFO read, notifications enabled. */
    data class Connected(val device: BleDevice, val info: DeviceInfo, val mtu: Int) : ConnectionState
}

/** Live link diagnostics (shown in Settings ▸ Diagnostics). */
data class LinkStats(
    val mtu: Int = 23,
    /** "1M", "2M" or "Coded". */
    val phy: String = "1M",
    val rssi: Int? = null,
    /** [SystemClock.elapsedRealtime] when the current connection was established. */
    val connectedSince: Long? = null,
    val bytesSent: Long = 0,
    val packetsSent: Long = 0,
    val commandsReceived: Long = 0,
    /** Size of the last artwork image sent, in bytes. */
    val lastArtBytes: Int = 0,
    /** Wall time the last artwork transfer took, in ms. */
    val lastArtMillis: Long = 0,
    /** Last ART_STATUS from the device, e.g. "OK" or "CRC_MISMATCH". */
    val lastArtStatus: String? = null,
    /** Exactly what the ESP32 received (decoded from the bytes we sent). */
    val lastArtPreview: Bitmap? = null,
    /** 0f..1f while an artwork transfer is in flight, otherwise null. */
    val artTransferProgress: Float? = null,
)

data class LogEntry(
    /** System.currentTimeMillis(). */
    val timestamp: Long,
    val level: Level,
    val tag: String,
    val message: String,
    /** Monotonically increasing per process; stable key for lists. */
    val id: Long = 0,
) {
    enum class Level { DEBUG, INFO, WARN, ERROR }
}

// ---------------------------------------------------------------------------------------------
// Permissions & settings
// ---------------------------------------------------------------------------------------------

data class PermissionStatus(
    /** "Notification access" granted to MediaListenerService (needed to read Apple Music). */
    val notificationAccess: Boolean = false,
    /** BLUETOOTH_SCAN + BLUETOOTH_CONNECT (API 31+) or FINE_LOCATION (API ≤ 30). */
    val bluetoothPermissions: Boolean = false,
    /** POST_NOTIFICATIONS (API 33+); always true below. */
    val postNotifications: Boolean = false,
    val bluetoothSupported: Boolean = true,
    val bluetoothEnabled: Boolean = false,
    val batteryOptimizationIgnored: Boolean = false,
    val appleMusicInstalled: Boolean = false,
) {
    /** Everything needed for the core feature to work. */
    val allRequired: Boolean
        get() = notificationAccess && bluetoothPermissions && bluetoothEnabled
}

enum class SourceFilter { APPLE_MUSIC, ANY_PLAYER }

/** Lyrics lookup state for the current track (shown in the app). */
enum class LyricsStatus {
    UNKNOWN,
    LOADING,
    SYNCED,
    UNSYNCED,
    NONE,
    OFF,

    /** Found in Hindi/Urdu script and romanized for the ESP32's Latin fonts. */
    CONVERTED,
}

data class AppSettings(
    val onboardingComplete: Boolean = false,
    val savedDevice: BleDevice? = null,
    val autoReconnect: Boolean = true,
    val sourceFilter: SourceFilter = SourceFilter.APPLE_MUSIC,
    val sendArtwork: Boolean = true,
    /**
     * Parts of the cover move on displays that can (§18): Nemotron's vision model picks them with the
     * user's AI key, the phone guesses without one. The cover itself is never redrawn.
     */
    val movingCovers: Boolean = true,
    /**
     * The phone's own Now Playing cover drifts in 3D (Android 13+): a depth model on the phone works
     * out what's near and far once per cover (core/art/LiveCoverService). Phone only.
     */
    val liveCovers: Boolean = true,
    val startOnBoot: Boolean = true,
    /** Debug: list every BLE device in the scanner, not only MusicLink ones. */
    val showAllDevices: Boolean = false,
    val haptics: Boolean = true,
    /** Look up lyrics online (LRCLIB) and send them to devices that support lyrics. */
    val sendLyrics: Boolean = true,
    /** Let Nemotron (with the user's own OpenRouter / NVIDIA key) improve feelings and romanization. */
    val aiLyrics: Boolean = false,
    /** OpenRouter's free copy of the model (a daily limit) rather than the paid one (faster, ~$0.0003 a song). */
    val aiFree: Boolean = true,
    /**
     * Lyrics and Album switch by themselves (no lyrics: the cover; lyrics again: Lyrics). On while the
     * user's last pick of a screen was Lyrics; picking Album or Eyes turns it off ([com.havi.musiclink.core.link.AutoMode]).
     */
    val autoMode: Boolean = true,
    /**
     * Album is showing because that switching put it there (a song without lyrics), so the next song
     * with lyrics brings Lyrics back. Saved, so this still holds after the app restarts.
     */
    val autoAlbum: Boolean = false,
)

/**
 * 3D covers on the phone (core/art/LiveCoverService): [depth] is [artwork]'s depth map once worked
 * out (a grey [DepthMap.SIZE]² bitmap, lighter = nearer; null until then, so the cover drifts flat),
 * [bpm] the song's tempo for the pulse (0 = unknown). Only the current cover's map is kept.
 */
data class LiveCoverState(
    /** Android 13+ (the shader) and the setting on. */
    val enabled: Boolean = false,
    val artwork: Bitmap? = null,
    val depth: Bitmap? = null,
    val bpm: Double = 0.0,
)

/** AI lyrics (core/lyrics/LyricsAi): which key is saved (masked) and how the last song went. */
data class AiLyricsState(
    /** "sk-or-v1-d…23d0", or null without a key. */
    val maskedKey: String? = null,
    /** "OpenRouter" / "NVIDIA", from the key. */
    val provider: String? = null,
    val status: AiLyricsStatus = AiLyricsStatus.Idle,
)

sealed interface AiLyricsStatus {
    data object Idle : AiLyricsStatus

    data class Working(val title: String) : AiLyricsStatus

    /** [seconds]: how long the answer took; [lines]: distinct lines answered; [romanized]: of them. */
    data class Done(val title: String, val seconds: Double, val lines: Int, val romanized: Int, val test: Boolean = false) :
        AiLyricsStatus

    data class Failed(val reason: AiLyricsFailure, val detail: String?) : AiLyricsStatus
}

enum class AiLyricsFailure { NO_KEY, NOT_A_KEY, BAD_KEY, NO_CREDIT, RATE_LIMITED, UNREACHABLE, BAD_ANSWER }

/**
 * PROTOCOL.md §16: the display's memory, as its last MEMORY frame said (bytes). [largestBlock] is the
 * biggest piece that can be handed out at once, so a gap between it and [freeBytes] means chopped-up memory.
 */
data class DisplayMemory(
    val freeBytes: Long,
    val largestBlock: Long,
    /** The least free memory since the display started. */
    val lowestFree: Long,
    val flags: Int,
) {
    /** The full-screen lyrics have their drawing strip. */
    val lyricsStripReady: Boolean get() = flags and FLAG_LYRICS_STRIP != 0

    /** The display keeps its own copy of the cover. */
    val coverCopyKept: Boolean get() = flags and FLAG_COVER_COPY != 0

    /** Memory ran low and the display let go of pictures to keep the lyrics going. */
    val recovered: Boolean get() = flags and FLAG_RECOVERED != 0

    companion object {
        const val FLAG_LYRICS_STRIP = 1
        const val FLAG_COVER_COPY = 2
        const val FLAG_RECOVERED = 4
    }
}

/** Moving covers (PROTOCOL §18): how the last cover's moving parts were picked, for Settings. */
data class CoverMotionStatus(
    val source: Source = Source.NONE,
    /** Parts that move (0: the cover stays still). */
    val parts: Int = 0,
    /** Which service answered ("Super VL 3.5", "Gemini"), when one did. */
    val service: String? = null,
) {
    enum class Source {
        /** No cover asked about yet. */
        NONE,

        /** An AI service answered just now. */
        AI,

        /** An AI answer saved earlier for this cover. */
        SAVED,

        /** No AI could be asked (no key, busy, or today's allowance used): the phone's own guess. */
        PHONE,
    }
}
