package com.havi.musiclink.core.protocol

import com.havi.musiclink.core.model.ArtFormat
import com.havi.musiclink.core.model.DeviceInfo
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
        val name = reader.strOrNull().orEmpty()
        // §9.1: optional trailing u16 after the name (absent on v1.0 firmware).
        val maxLyricsBytes = if (reader.remaining >= 2) reader.u16() else 0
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
        )
    }

    fun encode(info: DeviceInfo): ByteArray {
        val features = (if (info.hasDisplay) 0x01 else 0) or (if (info.hasControls) 0x02 else 0) or
            (if (info.supportsDisplaySettings) 0x04 else 0) or (if (info.supportsLyrics) 0x08 else 0)
        // FrameBuilder always starts with a "type" byte: protocolVersion takes that slot.
        val builder = FrameBuilder(info.protocolVersion)
            .u8(info.artFormat.wire)
            .u16(info.artWidth)
            .u16(info.artHeight)
            .u32(info.maxArtBytes.toLong())
            .u8(features)
            .u8(info.jpegQuality)
            .str(info.firmwareName)
        if (info.maxLyricsBytes > 0) builder.u16(info.maxLyricsBytes.coerceAtMost(0xFFFF))
        return builder.build()
    }
}
