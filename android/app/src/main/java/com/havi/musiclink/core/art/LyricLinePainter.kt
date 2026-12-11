package com.havi.musiclink.core.art

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import com.havi.musiclink.R
import com.havi.musiclink.core.lyrics.LineArtFonts
import com.havi.musiclink.core.lyrics.LineArtLayout
import com.havi.musiclink.core.protocol.LineArt
import com.havi.musiclink.core.protocol.LineArtFrames
import com.havi.musiclink.core.protocol.LineArtPainter
import com.havi.musiclink.core.protocol.LineArtWord
import kotlin.math.ceil

/**
 * v1.6 drawn lyrics: draws a full-screen lyric line the way the display would (same layout, Inter
 * Bold 48 / 36 / 28 and SemiBold 20), but with Android's text renderer, so the display only moves,
 * fades and colours the finished words instead of laying out and drawing text at every line change.
 * Each word is a small alpha picture; 4 bits a pixel when the line fits the device's slot, else 2.
 */
class LyricLinePainter(bold: Typeface, semibold: Typeface) : LineArtPainter, LineArtFonts {
    private val paints = Array(LineArtLayout.FONTS) { f ->
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = if (f == 3) semibold else bold
            textSize = SIZES[f]
            color = Color.WHITE
        }
    }
    private val heights = IntArray(LineArtLayout.FONTS) { f ->
        val m = paints[f].fontMetrics
        ceil(m.descent - m.ascent).toInt()
    }

    override fun height(font: Int): Int = heights[font]

    override fun width(font: Int, text: String): Int = ceil(paints[font].measureText(text)).toInt()

    override fun paint(trackId: Long, index: Int, text: String, width: Int, height: Int, maxBytes: Int): LineArt? {
        if (width <= 0 || height <= 0 || maxBytes <= 0) return null
        val placed = LineArtLayout.layout(LineArtFrames.sentText(text), index, width, height, this)
        if (placed.isEmpty()) return null
        val words = placed.map {
            LineArtWord(it.x, it.y, it.w.coerceIn(1, width), it.h.coerceIn(1, LineArtFrames.MAX_WORD_HEIGHT), it.at)
        }
        val bpp = intArrayOf(4, 2).firstOrNull { b -> words.sumOf { LineArtFrames.wordBytes(it.w, it.h, b) } <= maxBytes }
            ?: return null
        val out = java.io.ByteArrayOutputStream(words.sumOf { LineArtFrames.wordBytes(it.w, it.h, bpp) })
        for ((k, p) in placed.withIndex()) {
            val w = words[k]
            out.write(LineArtFrames.pack(drawWord(p.text, p.font, w.w, w.h), w.w, w.h, bpp))
        }
        return LineArt(trackId, index, LineArtFrames.textCrc(text), width, height, bpp, words, out.toByteArray())
    }

    /** The word's coverage, 8 bits a pixel, row-major. */
    private fun drawWord(word: String, font: Int, w: Int, h: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val paint = paints[font]
            Canvas(bitmap).drawText(word, 0f, -paint.fontMetrics.ascent, paint)
            val px = IntArray(w * h)
            bitmap.getPixels(px, 0, w, 0, 0, w, h)
            return ByteArray(px.size) { (px[it] ushr 24).toByte() }
        } finally {
            bitmap.recycle()
        }
    }

    companion object {
        /** The display's poster sizes (pixels), as its Inter VLW fonts. */
        private val SIZES = floatArrayOf(48f, 36f, 28f, 20f)

        /** With the app's Inter fonts; null (the display draws lines itself) if they can't be loaded. */
        fun create(context: Context): LyricLinePainter? = runCatching {
            LyricLinePainter(context.resources.getFont(R.font.inter_bold), context.resources.getFont(R.font.inter_semibold))
        }.getOrNull()
    }
}
