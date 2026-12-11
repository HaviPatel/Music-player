package com.havi.musiclink.core.protocol

import com.havi.musiclink.core.model.DeviceInfo
import kotlin.math.roundToInt

/** Pure artwork rules from §3.1 / §5 (sizes, JPEG quality ladder, RGB565 packing). */
object ArtMath {
    const val AUTO_JPEG_START_QUALITY = 85
    const val MIN_JPEG_QUALITY = 40
    const val JPEG_QUALITY_STEP = 5

    /** Sanity limits for what a device may ask for in INFO; beyond them we send no artwork. */
    const val MAX_ART_DIMENSION = 1024
    const val MAX_ART_BYTES = 1024 * 1024

    /**
     * True when the device wants artwork and its INFO is within sane limits (each side
     * 1..[MAX_ART_DIMENSION], at most [MAX_ART_BYTES]); a corrupt INFO must not make us allocate
     * huge bitmaps or buffers.
     */
    fun artworkSupported(info: DeviceInfo): Boolean =
        info.wantsArtwork &&
            info.artWidth in 1..MAX_ART_DIMENSION &&
            info.artHeight in 1..MAX_ART_DIMENSION &&
            info.maxArtBytes <= MAX_ART_BYTES

    /** ART_CHUNK header: type + artId + offset. */
    private const val CHUNK_HEADER_BYTES = 9

    /** Image bytes per ART_CHUNK so the frame fills exactly one packet: `min(MTU − 4, 511) − 9`. */
    fun chunkDataSize(mtu: Int): Int = (Protocol.maxPacketSize(mtu) - 1 - CHUNK_HEADER_BYTES).coerceAtLeast(1)

    data class Crop(val left: Int, val top: Int, val width: Int, val height: Int)

    /** Largest centered region of a [srcWidth]×[srcHeight] image with the aspect ratio of [dstWidth]×[dstHeight]. */
    fun centerCrop(srcWidth: Int, srcHeight: Int, dstWidth: Int, dstHeight: Int): Crop {
        require(srcWidth > 0 && srcHeight > 0 && dstWidth > 0 && dstHeight > 0)
        // Compare aspect ratios without floating point: src is wider if sw/sh > dw/dh.
        return if (srcWidth.toLong() * dstHeight > srcHeight.toLong() * dstWidth) {
            val width = (srcHeight.toDouble() * dstWidth / dstHeight).roundToInt().coerceIn(1, srcWidth)
            Crop((srcWidth - width) / 2, 0, width, srcHeight)
        } else {
            val height = (srcWidth.toDouble() * dstHeight / dstWidth).roundToInt().coerceIn(1, srcHeight)
            Crop(0, (srcHeight - height) / 2, srcWidth, height)
        }
    }

    /**
     * Intermediate sizes for a high-quality downscale: halve while the image is still at least
     * twice the target in both dimensions (each bilinear step then averages 2×2 blocks, avoiding
     * the aliasing of one big bilinear jump), then the exact target size last.
     */
    fun downscaleSteps(srcWidth: Int, srcHeight: Int, dstWidth: Int, dstHeight: Int): List<Pair<Int, Int>> {
        val steps = ArrayList<Pair<Int, Int>>()
        var w = srcWidth
        var h = srcHeight
        while (w / 2 >= dstWidth && h / 2 >= dstHeight && (w / 2 != dstWidth || h / 2 != dstHeight)) {
            w /= 2
            h /= 2
            steps += w to h
        }
        steps += dstWidth to dstHeight
        return steps
    }

    /**
     * JPEG qualities to try, best first.
     * - [deviceQuality] 1–100 (INFO.jpegQuality): the device decides — exactly that quality, no fallback.
     * - otherwise start at [phoneQuality] (1–100) or [AUTO_JPEG_START_QUALITY] when it is 0, and step
     *   down by 5 to [MIN_JPEG_QUALITY] until the image fits.
     */
    fun jpegQualityLadder(deviceQuality: Int, phoneQuality: Int): List<Int> {
        if (deviceQuality in 1..100) return listOf(deviceQuality)
        val start = if (phoneQuality in 1..100) phoneQuality else AUTO_JPEG_START_QUALITY
        if (start <= MIN_JPEG_QUALITY) return listOf(start)
        val ladder = ArrayList<Int>()
        var quality = start
        while (quality > MIN_JPEG_QUALITY) {
            ladder += quality
            quality -= JPEG_QUALITY_STEP
        }
        ladder += MIN_JPEG_QUALITY
        return ladder
    }

    /** Opaque ARGB pixels → RGB565, row-major, little-endian `uint16` per pixel. */
    fun packRgb565(argb: IntArray): ByteArray {
        val out = ByteArray(argb.size * 2)
        for (i in argb.indices) {
            val p = argb[i]
            val r = (p ushr 16) and 0xFF
            val g = (p ushr 8) and 0xFF
            val b = p and 0xFF
            val v = ((r ushr 3) shl 11) or ((g ushr 2) shl 5) or (b ushr 3)
            out[2 * i] = (v and 0xFF).toByte()
            out[2 * i + 1] = (v ushr 8).toByte()
        }
        return out
    }

    /** Inverse of [packRgb565] (bit replication to 8 bits per channel), for previews. */
    fun unpackRgb565(bytes: ByteArray): IntArray {
        val out = IntArray(bytes.size / 2)
        for (i in out.indices) {
            val v = (bytes[2 * i].toInt() and 0xFF) or ((bytes[2 * i + 1].toInt() and 0xFF) shl 8)
            val r5 = v ushr 11
            val g6 = (v ushr 5) and 0x3F
            val b5 = v and 0x1F
            val r = (r5 shl 3) or (r5 ushr 2)
            val g = (g6 shl 2) or (g6 ushr 4)
            val b = (b5 shl 3) or (b5 ushr 2)
            out[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return out
    }
}
