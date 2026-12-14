package com.havi.musiclink.ui.screens.nowplaying

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.havi.musiclink.core.art.PhoneCoverMotion
import com.havi.musiclink.core.protocol.MotionRule

/** The moving parts of the cover now playing (Moving Covers on), for the Now Playing cover. */
val LocalPhoneCoverMotion = compositionLocalOf<PhoneCoverMotion?> { null }

/** Settings ▸ Moving Covers ▸ Show Moving Parts: outline where the AI said each part is. */
val LocalShowMovingParts = compositionLocalOf { false }

/** About 30 frames a second, like the display. */
private const val FrameMillis = 33L

/**
 * The cover with its parts moving: the cover's own pixels, moved by the same rules as the display.
 * Still while [animate] is false (paused). With [outline], each part the AI picked gets a box.
 *
 * Two bitmaps take turns: a frame is drawn into the one not on screen, then shown, so the screen
 * always gets a fresh image (and never one half written).
 */
@Composable
fun MovingCoverImage(motion: PhoneCoverMotion, animate: Boolean, modifier: Modifier = Modifier, outline: Boolean = false) {
    val n = motion.n
    val bitmaps = remember(motion) {
        List(2) { Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888).also { it.setPixels(motion.pixels, 0, n, 0, 0, n, n) } }
    }
    val images = remember(bitmaps) { bitmaps.map { it.asImageBitmap() } }
    val buffer = remember(motion) { IntArray(n * n) }
    var shown by remember(motion) { mutableIntStateOf(0) }
    var frame by remember(motion) { mutableLongStateOf(0L) }
    LaunchedEffect(motion, animate) {
        if (!animate) {
            val next = 1 - shown
            bitmaps[next].setPixels(motion.pixels, 0, n, 0, 0, n, n)
            shown = next
            frame++
            return@LaunchedEffect
        }
        val start = withFrameMillis { it }
        val gate = FrameGate(FrameMillis)
        while (true) {
            withFrameMillis { now ->
                if (gate.due(now)) {
                    motion.player.render(now - start, buffer)
                    val next = 1 - shown
                    bitmaps[next].setPixels(buffer, 0, n, 0, 0, n, n)
                    shown = next
                    frame++
                }
            }
        }
    }
    val measurer = rememberTextMeasurer()
    Canvas(modifier) {
        @Suppress("UNUSED_EXPRESSION")
        frame // read here so every new frame redraws
        drawImage(
            image = images[shown],
            srcOffset = IntOffset.Zero,
            srcSize = IntSize(n, n),
            dstOffset = IntOffset.Zero,
            dstSize = IntSize(size.width.toInt(), size.height.toInt()),
            filterQuality = FilterQuality.High,
        )
        if (outline) {
            val k = size.width / n
            val stroke = 2.dp.toPx()
            for (part in motion.parts) {
                val color = if (part.still) Color.LightGray else outlineColor(part.rule)
                val topLeft = Offset(part.x0 * k, part.y0 * k)
                drawRect(color, topLeft, Size((part.x1 - part.x0) * k, (part.y1 - part.y0) * k), style = Stroke(stroke))
                val label = "${if (part.still) "still" else part.rule.word} ${part.what}".trim()
                drawText(
                    measurer,
                    label,
                    topLeft = Offset(topLeft.x + stroke * 2, topLeft.y + stroke * 2),
                    style = TextStyle(color = color, fontSize = 11.sp, background = Color.Black.copy(alpha = 0.55f)),
                    maxLines = 1,
                    size = Size(((part.x1 - part.x0) * k - stroke * 4).coerceAtLeast(1f), 40.dp.toPx()),
                )
            }
        }
    }
}

/**
 * About one frame every [everyMs]: the first frame is always due. (The first version started from
 * Long.MIN_VALUE, and "now - Long.MIN_VALUE" overflows to a negative number, so no frame was ever
 * due and the cover never moved.)
 */
internal class FrameGate(private val everyMs: Long) {
    private var last: Long? = null

    private companion object {
        const val SLACK_MS = 4L
    }

    fun due(now: Long): Boolean {
        val l = last
        if (l != null && now - l < everyMs - SLACK_MS) return false // screen frames come a ms early or late
        last = now
        return true
    }
}

private fun outlineColor(rule: MotionRule): Color = when (rule) {
    MotionRule.SPIN -> Color(0xFF64D2FF)
    MotionRule.TWINKLE, MotionRule.BLINK, MotionRule.PULSE -> Color(0xFFFFD60A)
    MotionRule.FLICKER -> Color(0xFFFF9F0A)
    MotionRule.RIPPLE, MotionRule.SCROLL -> Color(0xFF30D158)
    MotionRule.DRIFT, MotionRule.SWAY -> Color(0xFFBF5AF2)
}
