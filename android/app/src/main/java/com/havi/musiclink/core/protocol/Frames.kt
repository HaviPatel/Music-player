package com.havi.musiclink.core.protocol

import com.havi.musiclink.core.model.ArtFormat
import com.havi.musiclink.core.model.DeviceInfo
import com.havi.musiclink.core.model.DeviceShows
import com.havi.musiclink.core.model.DisplayMemory
import com.havi.musiclink.core.model.DisplaySettings

/** Encoders for every phone → ESP32 frame (§3.1). u32 arguments use their low 32 bits. */
object PhoneFrames {

    fun hello(protocolVersion: Int = Protocol.VERSION, flags: Int = 0): ByteArray =
        FrameBuilder(FrameType.HELLO).u8(protocolVersion).u8(flags).build()

    fun track(
        trackId: Long,
        durationMs: Long,
        title: String,
        artist: String,
        album: String,
        source: String,
    ): ByteArray = FrameBuilder(FrameType.TRACK, capacity = 64)
        .u32(trackId)
        .u32(durationMs.clampU32())
        .str(title)
        .str(artist)
        .str(album)
        .str(source)
        .build()

    /** [rate] is playback speed × 1000 (0 when not playing); [actions] is an [ActionBits] mask. */
    fun playback(state: Int, positionMs: Long, rate: Int, actions: Int): ByteArray =
        FrameBuilder(FrameType.PLAYBACK)
            .u8(state)
            .u32(positionMs.clampU32())
            .u16(rate.coerceIn(0, 0xFFFF))
            .u8(actions)
            .build()

    /** §12: the tempo of [trackId] in beats per minute (0 or less = unknown), sent as BPM × 100. */
    fun tempo(trackId: Long, bpm: Double): ByteArray {
        val x100 = if (bpm.isNaN() || bpm <= 0) 0 else Math.round(bpm * 100).coerceIn(0L, 0xFFFFL).toInt()
        return FrameBuilder(FrameType.TEMPO).u32(trackId).u16(x100).build()
    }

    /** §13: the cover's colours for [trackId] (`hasColors` false: a cover without colour). */
    fun coverColors(trackId: Long, colors: CoverColors): ByteArray {
        val b = FrameBuilder(FrameType.COVER_COLORS).u32(trackId).u8(if (colors.hasColors) 0x01 else 0)
        for (rgb in intArrayOf(colors.main, colors.second)) b.u8(rgb shr 16 and 0xFF).u8(rgb shr 8 and 0xFF).u8(rgb and 0xFF)
        return b.build()
    }

    /**
     * §18: which parts of [trackId]'s cover move and how. [artCrc] is the CRC-32 of the artwork
     * bytes they were found on (0 = any cover of the track), [size] the edge their coordinates are
     * in. No regions: keep the cover still. Use [CoverMotionFrame.encode], which also fits the
     * frame into [Protocol.MAX_FRAME_BYTES].
     */
    fun coverMotion(trackId: Long, artCrc: Long, size: Int, regions: List<MotionRegion>): ByteArray {
        val b = FrameBuilder(FrameType.COVER_MOTION, capacity = 64)
            .u32(trackId).u32(artCrc).u8(size.coerceIn(0, 255)).u8(regions.size)
        for (r in regions) {
            b.u8(r.rule.wire).u8(r.speed.coerceIn(-127, 127) and 0xFF).u8(r.amount.coerceIn(0, 255)).u8(r.patches.size)
            for (p in r.patches) {
                b.u8(p.x).u8(p.y).u8(p.w).u8(p.h).u16(p.runs.size)
                for (run in p.runs) b.u8(run)
            }
        }
        return b.build()
    }

    fun artBegin(
        artId: Long,
        trackId: Long,
        format: Int,
        width: Int,
        height: Int,
        size: Int,
        crc32: Long,
    ): ByteArray = FrameBuilder(FrameType.ART_BEGIN)
        .u32(artId)
        .u32(trackId)
        .u8(format)
        .u16(width)
        .u16(height)
        .u32(size.toLong())
        .u32(crc32)
        .build()

    fun artChunk(artId: Long, offset: Int, data: ByteArray, from: Int = 0, length: Int = data.size - from): ByteArray =
        FrameBuilder(FrameType.ART_CHUNK, capacity = 9 + length)
            .u32(artId)
            .u32(offset.toLong())
            .bytes(data, from, length)
            .build()

    fun artEnd(artId: Long): ByteArray = FrameBuilder(FrameType.ART_END).u32(artId).build()

    fun artClear(trackId: Long): ByteArray = FrameBuilder(FrameType.ART_CLEAR).u32(trackId).build()

    fun sessionClear(): ByteArray = FrameBuilder(FrameType.SESSION_CLEAR).build()

    /** §14.2: switch the display off (as its own power button does; it comes back on with that button). */
    fun powerOff(): ByteArray = FrameBuilder(FrameType.POWER_OFF).build()

    /** §10.2: hand over to the Wi-Fi updater; [secret] is its hotspot password and upload key. */
    fun updateMode(secret: String): ByteArray {
        require(UpdateSecrets.isValid(secret)) { "secret must be 8-63 characters of A-Z a-z 0-9" }
        return FrameBuilder(FrameType.UPDATE_MODE).str(secret).build()
    }
}

/** The UPDATE_MODE secret (§10.2): 8–63 characters, each A–Z a–z 0–9. */
object UpdateSecrets {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"

    fun isValid(secret: String): Boolean =
        secret.length in Protocol.MIN_UPDATE_SECRET..Protocol.MAX_UPDATE_SECRET && secret.all { it in ALPHABET }

    /** A fresh random secret ([length] characters, from [random] — pass a SecureRandom). */
    fun generate(random: java.util.Random, length: Int = 20): String {
        require(length in Protocol.MIN_UPDATE_SECRET..Protocol.MAX_UPDATE_SECRET)
        return buildString(length) { repeat(length) { append(ALPHABET[random.nextInt(ALPHABET.length)]) } }
    }
}

/** ESP32 → phone frames (§3.2). */
sealed interface DeviceMessage {

    /** Wire encoding (what the firmware sends); used by tests and simulators. */
    fun encode(): ByteArray

    data class Command(val code: Int, val arg: Int) : DeviceMessage {
        /** Null for command codes this app does not know (ignored). */
        val command: DeviceCommand? get() = DeviceCommand.fromWire(code)

        override fun encode(): ByteArray = FrameBuilder(FrameType.COMMAND).u8(code).i32(arg).build()
    }

    data class ArtStatus(val artId: Long, val code: Int) : DeviceMessage {
        val status: ArtStatusCode? get() = ArtStatusCode.fromWire(code)

        override fun encode(): ByteArray = FrameBuilder(FrameType.ART_STATUS).u32(artId).u8(code).build()
    }

    data object SyncRequest : DeviceMessage {
        override fun encode(): ByteArray = FrameBuilder(FrameType.SYNC_REQUEST).build()
    }

    /** §9.2: the settings actually in effect on the device. */
    data class DisplayState(val settings: DisplaySettings) : DeviceMessage {
        override fun encode(): ByteArray = DisplayCodec.encode(FrameType.DISPLAY_STATE, settings)
    }

    /** §10.2: the answer to UPDATE_MODE; [ssid] is the updater's hotspot on READY. */
    data class UpdateStatus(val code: Int, val ssid: String) : DeviceMessage {
        /** Null for status codes this app does not know. */
        val status: UpdateStatusCode? get() = UpdateStatusCode.fromWire(code)

        override fun encode(): ByteArray =
            FrameBuilder(FrameType.UPDATE_STATUS).u8(code).str(ssid, Protocol.MAX_SSID_BYTES).build()
    }

    /** §11.2: how a show transfer is going; [received] = bytes stored so far. */
    data class ShowStatus(val code: Int, val received: Long, val showId: String) : DeviceMessage {
        val status: ShowStatusCode? get() = ShowStatusCode.fromWire(code)

        override fun encode(): ByteArray =
            FrameBuilder(FrameType.SHOW_STATUS).u8(code).u32(received).str(showId, Protocol.MAX_SHOW_ID_BYTES).build()
    }

    /** §11.2: the shows the device keeps, its space and the screensaver. */
    data class Shows(val shows: DeviceShows) : DeviceMessage {
        override fun encode(): ByteArray = ShowFrames.encodeShows(shows)
    }

    /** §16: how much memory the display has free. */
    data class Memory(val memory: DisplayMemory) : DeviceMessage {
        override fun encode(): ByteArray = FrameBuilder(FrameType.MEMORY)
            .u32(memory.freeBytes).u32(memory.largestBlock).u32(memory.lowestFree).u8(memory.flags).build()
    }

    companion object {
        /**
         * Decodes one reassembled frame. Returns null for unknown frame types and for frames
         * shorter than their fixed fields; trailing bytes are ignored (forward compatibility).
         */
        fun decode(frame: ByteArray): DeviceMessage? {
            if (frame.isEmpty()) return null
            val reader = ByteReader(frame, position = 1)
            return when (frame[0].toInt() and 0xFF) {
                FrameType.COMMAND -> if (reader.remaining >= 5) Command(reader.u8(), reader.i32()) else null
                FrameType.ART_STATUS -> if (reader.remaining >= 5) ArtStatus(reader.u32(), reader.u8()) else null
                FrameType.SYNC_REQUEST -> SyncRequest
                FrameType.DISPLAY_STATE -> DisplayCodec.decodePayload(reader)?.let(::DisplayState)
                FrameType.UPDATE_STATUS -> if (reader.remaining >= 2) {
                    val code = reader.u8()
                    reader.strOrNull()?.let { UpdateStatus(code, it) }
                } else {
                    null
                }
                FrameType.SHOW_STATUS -> if (reader.remaining >= 6) {
                    val code = reader.u8()
                    val received = reader.u32()
                    reader.strOrNull()?.let { ShowStatus(code, received, it) }
                } else {
                    null
                }
                FrameType.SHOWS -> ShowFrames.decodeShows(reader)?.let(::Shows)
                FrameType.MEMORY -> if (reader.remaining >= 13) {
                    Memory(DisplayMemory(reader.u32(), reader.u32(), reader.u32(), reader.u8()))
                } else {
                    null
                }
                else -> null
            }
        }
    }
}

/** INFO characteristic codec (§4). */
object DeviceInfoCodec {
    private const val FIXED_BYTES = 12

    /** Null when the value is shorter than its fixed fields. Trailing bytes are ignored. */
    fun decode(value: ByteArray): DeviceInfo? {
        if (value.size < FIXED_BYTES) return null
        val reader = ByteReader(value)
        val version = reader.u8()
        val format = ArtFormat.fromWire(reader.u8())
        val width = reader.u16()
        val height = reader.u16()
        val maxBytes = reader.u32()
        val features = reader.u8()
        val jpegQuality = reader.u8()
        val nameField = reader.strOrNull()
        val name = nameField.orEmpty()
        // A cut-off name: what follows it can't be trusted, so no optional fields.
        val intact = nameField != null
        // §9.1: optional trailing u16 after the name (absent on v1.0 firmware).
        val maxLyricsBytes = if (intact && reader.remaining >= 2) reader.u16() else 0
        // §10.1: optional trailing buildId after that (absent before v1.2).
        val buildIdField = if (intact) reader.strOrNull() else null
        val buildId = buildIdField.orEmpty()
        // §14.1 (v1.6): features2, lineArtBytes, screen width and height after the buildId.
        val v16 = buildIdField != null && reader.remaining >= 7
        val features2 = if (v16) reader.u8() else 0
        val lineArtBytes = if (v16) reader.u16() else 0
        val screenWidth = if (v16) reader.u16() else 0
        val screenHeight = if (v16) reader.u16() else 0
        return DeviceInfo(
            protocolVersion = version,
            artFormat = format,
            artWidth = width,
            artHeight = height,
            maxArtBytes = maxBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            hasDisplay = features and 0x01 != 0,
            hasControls = features and 0x02 != 0,
            jpegQuality = if (jpegQuality in 1..100) jpegQuality else 0,
            firmwareName = name,
            supportsDisplaySettings = features and 0x04 != 0,
            supportsLyrics = features and 0x08 != 0 && maxLyricsBytes > 0,
            maxLyricsBytes = maxLyricsBytes,
            supportsUpdateMode = features and 0x10 != 0,
            buildId = buildId,
            supportsShows = features and 0x20 != 0,
            supportsEyes = features and 0x40 != 0,
            supportsColors = features and 0x80 != 0,
            supportsPowerOff = features2 and 0x01 != 0,
            supportsDrawnLyrics = features2 and 0x02 != 0,
            supportsPictures = features2 and 0x04 != 0,
            twoModes = features2 and 0x08 != 0,
            supportsCoverMotion = features2 and 0x10 != 0,
            lineArtBytes = lineArtBytes,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
        )
    }

    fun encode(info: DeviceInfo): ByteArray {
        val features = (if (info.hasDisplay) 0x01 else 0) or (if (info.hasControls) 0x02 else 0) or
            (if (info.supportsDisplaySettings) 0x04 else 0) or (if (info.supportsLyrics) 0x08 else 0) or
            (if (info.supportsUpdateMode) 0x10 else 0) or (if (info.supportsShows) 0x20 else 0) or
            (if (info.supportsEyes) 0x40 else 0) or (if (info.supportsColors) 0x80 else 0)
        // FrameBuilder always starts with a "type" byte: protocolVersion takes that slot.
        val builder = FrameBuilder(info.protocolVersion)
            .u8(info.artFormat.wire)
            .u16(info.artWidth)
            .u16(info.artHeight)
            .u32(info.maxArtBytes.toLong())
            .u8(features)
            .u8(info.jpegQuality)
            .str(info.firmwareName)
        val features2 = (if (info.supportsPowerOff) 0x01 else 0) or (if (info.supportsDrawnLyrics) 0x02 else 0) or
            (if (info.supportsPictures) 0x04 else 0) or (if (info.twoModes) 0x08 else 0) or
            (if (info.supportsCoverMotion) 0x10 else 0)
        val v16 = features2 != 0 || info.lineArtBytes > 0 || info.screenWidth > 0 || info.screenHeight > 0
        // §10.1: a buildId needs maxLyricsBytes (then always sent, 0 = none) in front of it.
        if (info.maxLyricsBytes > 0 || info.buildId.isNotEmpty() || v16) builder.u16(info.maxLyricsBytes.coerceIn(0, 0xFFFF))
        // §14.1: the v1.6 fields need the buildId (then always sent, "" = unknown) in front of them.
        if (info.buildId.isNotEmpty() || v16) builder.str(info.buildId, Protocol.MAX_BUILD_ID_BYTES)
        if (v16) {
            builder.u8(features2).u16(info.lineArtBytes.coerceIn(0, 0xFFFF))
                .u16(info.screenWidth.coerceIn(0, 0xFFFF)).u16(info.screenHeight.coerceIn(0, 0xFFFF))
        }
        return builder.build()
    }
}
