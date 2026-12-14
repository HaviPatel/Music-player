package com.havi.musiclink.ui.screens.nowplaying

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.havi.musiclink.core.art.PhoneCoverMotion

/** The moving parts of the cover now playing (Moving Covers on), for the Now Playing cover. */
val LocalPhoneCoverMotion = compositionLocalOf<PhoneCoverMotion?> { null }

/** About 30 frames a second, like the display. */
private const val FrameMillis = 33L

/**
 * The cover with its parts moving: the cover's own pixels, moved by the same rules as the display.
 * Still while [animate] is false (paused).
 */
@Composable
fun MovingCoverImage(motion: PhoneCoverMotion, animate: Boolean, modifier: Modifier = Modifier) {
    val n = motion.n
    val bitmap = remember(motion) {
        Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888).also { it.setPixels(motion.pixels, 0, n, 0, 0, n, n) }
    }
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    val buffer = remember(motion) { IntArray(n * n) }
    var frame by remember(motion) { mutableLongStateOf(0L) }
    LaunchedEffect(motion, animate) {
        if (!animate) {
            bitmap.setPixels(motion.pixels, 0, n, 0, 0, n, n)
            frame++
            return@LaunchedEffect
        }
        val start = withFrameMillis { it }
        var last = Long.MIN_VALUE
        while (true) {
            withFrameMillis { now ->
                if (now - last >= FrameMillis) {
                    last = now
                    motion.player.render(now - start, buffer)
                    bitmap.setPixels(buffer, 0, n, 0, 0, n, n)
                    frame++
                }
            }
        }
    }
    Canvas(modifier) {
        frame // (read so each new frame redraws)
        drawImage(
            image = image,
            srcOffset = IntOffset.Zero,
            srcSize = IntSize(n, n),
            dstOffset = IntOffset.Zero,
            dstSize = IntSize(size.width.toInt(), size.height.toInt()),
            filterQuality = FilterQuality.High,
        )
    }
}
