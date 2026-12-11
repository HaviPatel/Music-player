package com.havi.musiclink.core.art

import android.graphics.Bitmap
import com.havi.musiclink.core.protocol.CoverColors

/** v1.5 §13: the cover's colours from the player's artwork (a 64 × 64 copy is plenty); null if unreadable. */
internal fun coverColorsOf(artwork: Bitmap): CoverColors? = try {
    if (artwork.isRecycled || artwork.width <= 0 || artwork.height <= 0) {
        null
    } else {
        // (a HARDWARE bitmap can't be read pixel by pixel: a software copy first, as ArtEncoder does)
        val src = if (artwork.config == Bitmap.Config.HARDWARE) artwork.copy(Bitmap.Config.ARGB_8888, false) else artwork
        if (src == null) {
            null
        } else {
            val small = Bitmap.createScaledBitmap(src, 64, 64, true)
            val px = IntArray(64 * 64)
            small.getPixels(px, 0, 64, 0, 0, 64, 64)
            if (small !== artwork) small.recycle()
            if (src !== artwork && src !== small) src.recycle()
            CoverColorPicker.pick(px)
        }
    }
} catch (e: IllegalStateException) {
    null
} catch (e: IllegalArgumentException) {
    null
}
