package com.havi.musiclink.core.art

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import com.havi.musiclink.core.model.ArtFormat
import com.havi.musiclink.core.model.ArtQuality
import com.havi.musiclink.core.model.DeviceInfo
import com.havi.musiclink.core.protocol.ArtMath
import com.havi.musiclink.core.protocol.Crc32
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.lang.ref.WeakReference

/** Artwork ready for the wire: exactly `width × height` in [format], ≤ the device's max size. */
internal class EncodedArt(
    val format: ArtFormat,
    val width: Int,
    val height: Int,
    val bytes: ByteArray,
    val crc32: Long,
    /** JPEG quality used, or 0 for RGB565. */
    val quality: Int,
    /** The encoded bytes decoded back: exactly what the ESP32 will show. */
    val preview: Bitmap,
)

/** Produces the wire image for a device; null when artwork can't be sent (format NONE, or it doesn't fit). */
internal fun interface ArtworkEncoder {
    suspend fun encode(source: Bitmap, info: DeviceInfo, quality: ArtQuality): EncodedArt?
}

/**
 * Turns player artwork into what the device asked for in INFO (PROTOCOL.md §5): center-crop to
 * its aspect ratio, high-quality downscale, alpha flattened onto black, then baseline JPEG
 * (stepping quality down until it fits) or RGB565 little-endian. Results are cached per source
 * bitmap and device parameters, so re-syncs and repeated metadata don't re-encode.
 */
internal class ArtEncoder : ArtworkEncoder {

    private data class Params(
        val format: ArtFormat,
        val width: Int,
        val height: Int,
        val maxBytes: Int,
        val deviceQuality: Int,
        val phoneQuality: Int,
    )

    private class CacheEntry(source: Bitmap, val params: Params, val result: EncodedArt?) {
        val source = WeakReference(source)
    }

    private val cache = ArrayDeque<CacheEntry>()

    override suspend fun encode(source: Bitmap, info: DeviceInfo, quality: ArtQuality): EncodedArt? {
        if (!info.wantsArtwork) return null
        val params = Params(
            format = info.artFormat,
            width = info.artWidth,
            height = info.artHeight,
            maxBytes = info.maxArtBytes,
            deviceQuality = info.jpegQuality,
            phoneQuality = quality.jpegQuality,
        )
        synchronized(cache) {
            cache.firstOrNull { it.source.get() === source && it.params == params }?.let { return it.result }
        }
        val result = encodeNow(source, params)
        synchronized(cache) {
            cache.removeAll { it.source.get() == null }
            cache.addFirst(CacheEntry(source, params, result))
            while (cache.size > CACHE_SIZE) cache.removeLast()
        }
        return result
    }

    private suspend fun encodeNow(source: Bitmap, params: Params): EncodedArt? = withContext(Dispatchers.Default) {
        val image = render(source, params.width, params.height) ?: return@withContext null
        try {
            when (params.format) {
                ArtFormat.JPEG -> {
                    for (q in ArtMath.jpegQualityLadder(params.deviceQuality, params.phoneQuality)) {
                        ensureActive()
                        val out = ByteArrayOutputStream(params.maxBytes.coerceIn(1024, 256 * 1024))
                        if (!image.compress(Bitmap.CompressFormat.JPEG, q, out)) return@withContext null
                        val bytes = out.toByteArray()
                        if (bytes.size <= params.maxBytes) {
                            val preview = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                                ?: image.copyOpaque()
                                ?: return@withContext null
                            return@withContext EncodedArt(
                                ArtFormat.JPEG, params.width, params.height, bytes, Crc32.of(bytes), q, preview,
                            )
                        }
                    }
                    null
                }
                ArtFormat.RGB565 -> {
                    val pixelCount = params.width * params.height
                    if (pixelCount.toLong() * 2 > params.maxBytes) return@withContext null
                    val pixels = IntArray(pixelCount)
                    image.getPixels(pixels, 0, params.width, 0, 0, params.width, params.height)
                    val bytes = ArtMath.packRgb565(pixels)
                    val preview = Bitmap.createBitmap(
                        ArtMath.unpackRgb565(bytes), params.width, params.height, Bitmap.Config.ARGB_8888,
                    )
                    EncodedArt(ArtFormat.RGB565, params.width, params.height, bytes, Crc32.of(bytes), 0, preview)
                }
                ArtFormat.NONE -> null
            }
        } finally {
            image.recycle()
        }
    }

    /**
     * Center-crops [source] to the target aspect ratio and scales it to exactly [width]×[height],
     * halving first for large reductions (a single bilinear step from e.g. 1024 px to 240 px
     * would skip most source pixels and alias). Alpha is composited onto black.
     */
    private fun render(source: Bitmap, width: Int, height: Int): Bitmap? {
        if (source.isRecycled || source.width <= 0 || source.height <= 0) return null
        // Hardware bitmaps can't be drawn into a software Canvas.
        val src = if (source.config == Bitmap.Config.HARDWARE) {
            source.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        } else {
            source
        }
        val crop = ArtMath.centerCrop(src.width, src.height, width, height)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        var current = src
        var currentRect = Rect(crop.left, crop.top, crop.left + crop.width, crop.top + crop.height)
        val steps = ArtMath.downscaleSteps(crop.width, crop.height, width, height)
        for ((index, step) in steps.withIndex()) {
            val (w, h) = step
            val next = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(next)
            if (index == steps.lastIndex) canvas.drawColor(Color.BLACK)
            canvas.drawBitmap(current, currentRect, Rect(0, 0, w, h), paint)
            if (current !== source) current.recycle()
            current = next
            currentRect = Rect(0, 0, w, h)
        }
        return current
    }

    private fun Bitmap.copyOpaque(): Bitmap? = copy(Bitmap.Config.ARGB_8888, false)

    private companion object {
        const val CACHE_SIZE = 4
    }
}
