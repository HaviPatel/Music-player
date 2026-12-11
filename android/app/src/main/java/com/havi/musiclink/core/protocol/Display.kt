package com.havi.musiclink.core.protocol

import com.havi.musiclink.core.model.DisplayMode
import com.havi.musiclink.core.model.DisplaySettings
import kotlin.math.roundToInt

/** `DisplaySettings` on the wire (§9.2): SET_DISPLAY (phone → device) and DISPLAY_STATE (device → phone). */
object DisplayCodec {
    const val PAYLOAD_BYTES = 12

    private const val FLAG_LANDSCAPE_LYRICS = 0x01
    private const val FLAG_SHOW_PROGRESS = 0x02

    val CONTRAST_RANGE = 500..2000
    val BLACK_LEVEL_RANGE = 0..300
    val GAMMA_RANGE = 500..2000
    val SATURATION_RANGE = 0..2000

    /** SET_DISPLAY with every value clamped to its §9.2 range. */
    fun setDisplay(settings: DisplaySettings): ByteArray = encode(FrameType.SET_DISPLAY, settings)

    fun encode(type: Int, s: DisplaySettings): ByteArray {
        val flags = (if (s.landscapeLyrics) FLAG_LANDSCAPE_LYRICS else 0) or (if (s.showProgress) FLAG_SHOW_PROGRESS else 0)
        return FrameBuilder(type)
            .u8(s.brightness.coerceIn(0, 255))
            .u16(milli(s.contrast, CONTRAST_RANGE))
            .u16(milli(s.blackLevel, BLACK_LEVEL_RANGE))
            .u16(milli(s.gamma, GAMMA_RANGE))
            .u16(milli(s.saturation, SATURATION_RANGE))
            .u8(s.rotation.coerceIn(0, 3))
            .u8(s.mode.wire)
            .u8(flags)
            .build()
    }

    /** Clamps [settings] the way the device does, so the optimistic UI value matches what will be sent. */
    fun clamp(settings: DisplaySettings): DisplaySettings =
        decodePayload(ByteReader(setDisplay(settings), position = 1)) ?: settings

    internal fun decodePayload(reader: ByteReader): DisplaySettings? {
        if (reader.remaining < PAYLOAD_BYTES) return null
        val brightness = reader.u8()
        val contrast = reader.u16()
        val blackLevel = reader.u16()
        val gamma = reader.u16()
        val saturation = reader.u16()
        val rotation = reader.u8()
        val mode = reader.u8()
        val flags = reader.u8()
        return DisplaySettings(
            brightness = brightness,
            contrast = contrast / 1000f,
            blackLevel = blackLevel / 1000f,
            gamma = gamma / 1000f,
            saturation = saturation / 1000f,
            rotation = rotation and 0x03,
            mode = DisplayMode.fromWire(mode),
            landscapeLyrics = flags and FLAG_LANDSCAPE_LYRICS != 0,
            showProgress = flags and FLAG_SHOW_PROGRESS != 0,
        )
    }

    private fun milli(value: Float, range: IntRange): Int =
        if (value.isNaN()) range.first else (value * 1000f).roundToInt().coerceIn(range)
}
