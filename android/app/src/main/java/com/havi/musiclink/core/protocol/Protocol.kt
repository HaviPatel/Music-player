package com.havi.musiclink.core.protocol

import java.util.UUID

// Pure Kotlin (no android.* imports): the wire contract from docs/PROTOCOL.md, unit-tested on the JVM.

/** MusicLink BLE protocol v1 constants (docs/PROTOCOL.md). */
object Protocol {
    const val VERSION = 1

    val SERVICE_UUID: UUID = UUID.fromString("4acc0001-f1c8-4eda-951e-d8cd2b603beb")

    /** Phone → ESP32 (Write / Write Without Response). */
    val RX_UUID: UUID = UUID.fromString("4acc0002-f1c8-4eda-951e-d8cd2b603beb")

    /** ESP32 → phone (Notify). */
    val TX_UUID: UUID = UUID.fromString("4acc0003-f1c8-4eda-951e-d8cd2b603beb")

    /** Device info (Read), see §4. */
    val INFO_UUID: UUID = UUID.fromString("4acc0004-f1c8-4eda-951e-d8cd2b603beb")

    /** Client Characteristic Configuration Descriptor. */
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    const val MIN_MTU = 23
    const val REQUESTED_MTU = 517

    /** ATT header of a write/notification: the largest packet is `MTU − 3`. */
    const val ATT_HEADER_BYTES = 3

    /**
     * Max ATT attribute value length (Core spec Vol 3 Part F §3.2.9). NimBLE silently drops longer
     * write-without-response values and Android 13+ throws for them, so packets never exceed it.
     */
    const val MAX_ATTRIBUTE_BYTES = 512

    const val MAX_FRAME_BYTES = 2048
    const val MAX_STRING_BYTES = 255

    // v1.2 §10: installs from the phone
    const val MIN_UPDATE_SECRET = 8
    const val MAX_UPDATE_SECRET = 63
    const val MAX_BUILD_ID_BYTES = 63
    const val MAX_SSID_BYTES = 32

    // v1.3 §11: shows
    const val MAX_SHOW_ID_BYTES = 31
    const val MAX_SHOW_BUILD_BYTES = 63

    /** File bytes the phone may send past the device's last PROGRESS. */
    const val SHOW_WINDOW = 4096

    /** No READY / PROGRESS / DONE for this long: the transfer has stopped. */
    const val SHOW_STATUS_TIMEOUT_MS = 10_000L

    const val PLAYBACK_HEARTBEAT_MS = 5_000L
    const val MTU_REQUEST_TIMEOUT_MS = 2_000L

    /** Largest packet (header byte + fragment) that fits in one ATT write at [mtu]: `min(MTU − 3, 512)`. */
    fun maxPacketSize(mtu: Int): Int =
        (mtu.coerceAtLeast(MIN_MTU) - ATT_HEADER_BYTES).coerceAtMost(MAX_ATTRIBUTE_BYTES)
}

/** Frame type byte (first byte of every frame). */
object FrameType {
    // Phone → ESP32
    const val HELLO = 0x01
    const val TRACK = 0x10
    const val PLAYBACK = 0x11
    const val TEMPO = 0x12 // v1.4 §12
    const val COVER_COLORS = 0x13 // v1.5 §13
    const val COVER_MOTION = 0x15 // v1.10 §18 (0x14 is song energy)
    const val ART_BEGIN = 0x20
    const val ART_CHUNK = 0x21
    const val ART_END = 0x22
    const val ART_CLEAR = 0x23
    const val SESSION_CLEAR = 0x30

    // v1.1 (§9)
    const val SET_DISPLAY = 0x40
    const val POWER_OFF = 0x41 // v1.6 §14
    const val LYRICS_BEGIN = 0x50
    const val LYRICS_LINES = 0x51
    const val LYRICS_NONE = 0x52
    const val LYRICS_MOODS = 0x53 // v1.5 §13
    const val LINE_ART_BEGIN = 0x54 // v1.6 §14
    const val LINE_ART_DATA = 0x55 // v1.6 §14

    // v1.2 (§10)
    const val UPDATE_MODE = 0x60

    // v1.3 (§11)
    const val SHOW_BEGIN = 0x70
    const val SHOW_CHUNK = 0x71
    const val SHOW_END = 0x72
    const val SHOW_DELETE = 0x73
    const val SET_SCREENSAVER = 0x74

    // v1.9 (§17)
    const val SET_PICTURE = 0x75

    // ESP32 → phone
    const val COMMAND = 0x80
    const val ART_STATUS = 0x81
    const val SYNC_REQUEST = 0x82
    const val DISPLAY_STATE = 0x83
    const val UPDATE_STATUS = 0x84
    const val SHOW_STATUS = 0x85
    const val SHOWS = 0x86

    // v1.8 (§16)
    const val MEMORY = 0x87
}

/** PLAYBACK.state values. */
object PlayState {
    const val STOPPED = 0
    const val PLAYING = 1
    const val PAUSED = 2
    const val BUFFERING = 3
}

/** PLAYBACK.actions bits. */
object ActionBits {
    const val PLAY = 1 shl 0
    const val PAUSE = 1 shl 1
    const val NEXT = 1 shl 2
    const val PREVIOUS = 1 shl 3
    const val SEEK = 1 shl 4

    fun of(play: Boolean, pause: Boolean, next: Boolean, previous: Boolean, seek: Boolean): Int =
        (if (play) PLAY else 0) or
            (if (pause) PAUSE else 0) or
            (if (next) NEXT else 0) or
            (if (previous) PREVIOUS else 0) or
            (if (seek) SEEK else 0)
}

/** COMMAND.command values. */
enum class DeviceCommand(val wire: Int) {
    PLAY(1),
    PAUSE(2),
    TOGGLE(3),
    NEXT(4),
    PREVIOUS(5),
    SEEK_TO(6);

    companion object {
        fun fromWire(value: Int): DeviceCommand? = entries.firstOrNull { it.wire == value }
    }
}

/** UPDATE_STATUS.status values (§10.2). */
enum class UpdateStatusCode(val wire: Int) {
    /** Restarting into the updater: join the hotspot `ssid` with the secret. */
    READY(0),

    /** No updater installed (or it was overwritten). */
    NO_UPDATER(1),

    /** An updater from before installs from the phone. */
    UPDATER_TOO_OLD(2),

    /** The secret isn't 8–63 characters of A–Z a–z 0–9. */
    BAD_SECRET(3);

    companion object {
        fun fromWire(value: Int): UpdateStatusCode? = entries.firstOrNull { it.wire == value }
    }
}

/** ART_STATUS.status values. */
enum class ArtStatusCode(val wire: Int) {
    OK(0),
    CRC_MISMATCH(1),
    TOO_LARGE(2),
    NO_MEMORY(3),
    UNSUPPORTED_FORMAT(4),
    ABORTED(5);

    companion object {
        fun fromWire(value: Int): ArtStatusCode? = entries.firstOrNull { it.wire == value }

        /** Human-readable name, also for codes from a newer firmware. */
        fun label(value: Int): String = fromWire(value)?.name ?: "UNKNOWN($value)"
    }
}
