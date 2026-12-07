package com.havi.musiclink.ui.screens.nowplaying

import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.havi.musiclink.R
import com.havi.musiclink.core.model.NowPlaying
import com.havi.musiclink.ui.components.AppleText
import com.havi.musiclink.ui.theme.AppleMotion
import com.havi.musiclink.ui.theme.AppleTheme
import com.havi.musiclink.ui.theme.LocalAppHaptics
import com.havi.musiclink.ui.theme.TabularNumbers
import com.havi.musiclink.ui.util.formatPlaybackTime
import kotlinx.coroutines.delay

/** How often the elapsed time ticks while playing. */
private const val TickMillis = 250L

/** How long a requested seek is shown before trusting the player's position again. */
private const val SeekSettleMillis = 2_000L

@Immutable
private data class PendingSeek(val positionMs: Long, val requestedAt: Long)

/**
 * Apple Music's progress scrubber: a thin capsule (white 30 % track, white 80 % fill) that grows
 * thicker and brighter while you drag it. Dragging is relative to the finger (it never jumps to
 * the touch point); releasing seeks. Elapsed and −remaining times use tabular figures.
 */
@Composable
fun Scrubber(
    nowPlaying: NowPlaying,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalAppHaptics.current
    val duration = nowPlaying.durationMs
    val canSeek = nowPlaying.actions.seek && duration > 0

    // Extrapolated position, re-sampled only while playing. withFrameNanos suspends while the app
    // is stopped, so the ticker sleeps in the background.
    val livePosition by produceState(initialValue = nowPlaying.livePositionMs(), nowPlaying) {
        value = nowPlaying.livePositionMs()
        while (nowPlaying.isPlaying) {
            delay(TickMillis)
            withFrameNanos { }
            value = nowPlaying.livePositionMs()
        }
    }

    var dragFraction by remember { mutableStateOf<Float?>(null) }
    var pendingSeek by remember { mutableStateOf<PendingSeek?>(null) }
    LaunchedEffect(nowPlaying.positionUpdatedAt, pendingSeek) {
        val pending = pendingSeek ?: return@LaunchedEffect
        if (nowPlaying.positionUpdatedAt >= pending.requestedAt) {
            pendingSeek = null
        } else {
            delay(SeekSettleMillis)
            pendingSeek = null
        }
    }

    val positionMs = when {
        dragFraction != null -> ((dragFraction ?: 0f) * duration).toLong()
        pendingSeek != null -> pendingSeek?.positionMs ?: livePosition
        else -> livePosition
    }
    val fraction = if (duration > 0) (positionMs.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val latestFraction by rememberUpdatedState(fraction)
    val latestOnSeek by rememberUpdatedState(onSeek)

    val active = dragFraction != null
    val emphasis by animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = AppleMotion.snappy(),
        label = "scrubberEmphasis",
    )
    val timeColor by animateColorAsState(
        targetValue = Color.White.copy(alpha = if (active) 0.9f else 0.55f),
        label = "scrubberTimeColor",
    )

    val elapsedText = formatPlaybackTime(positionMs)
    val remainingText = if (duration > 0) "−" + formatPlaybackTime(duration - positionMs) else "−−:−−"
    val label = stringResource(R.string.nowplaying_scrubber)
    val state = if (duration > 0) {
        stringResource(R.string.nowplaying_scrubber_state, elapsedText, formatPlaybackTime(duration))
    } else {
        elapsedText
    }

    Column(modifier.fillMaxWidth()) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(44.dp)
                .systemGestureExclusion()
                .graphicsLayer {
                    val grow = 1f + 0.035f * emphasis
                    scaleX = grow
                }
                .semantics {
                    contentDescription = label
                    stateDescription = state
                    progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                    if (canSeek) {
                        setProgress { target ->
                            latestOnSeek((target.coerceIn(0f, 1f) * duration).toLong())
                            true
                        }
                    }
                }
                // keyed on the track too: a drag started on one song never seeks the next one
                .pointerInput(canSeek, duration, nowPlaying.title, nowPlaying.artist, nowPlaying.album) {
                    if (!canSeek) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var value = latestFraction
                        var moved = false
                        dragFraction = value
                        val completed = try {
                            drag(down.id) { change ->
                                val dx = change.positionChange().x
                                if (dx != 0f) {
                                    moved = true
                                    val next = (value + dx / size.width).coerceIn(0f, 1f)
                                    if (next != value && (next == 0f || next == 1f)) haptics.tick()
                                    value = next
                                    dragFraction = next
                                }
                                change.consume()
                            }
                        } finally {
                            dragFraction = null  // a cancelled drag (track change) must not stick
                        }
                        if (completed && moved) {
                            val target = (value * duration).toLong()
                            pendingSeek = PendingSeek(target, SystemClock.elapsedRealtime())
                            latestOnSeek(target)
                        }
                    }
                },
        ) {
            val thickness = (6f + 5f * emphasis).dp.toPx()
            val top = (this.size.height - thickness) / 2f
            val radius = CornerRadius(thickness / 2f)
            drawRoundRect(
                color = Color.White.copy(alpha = 0.28f),
                topLeft = Offset(0f, top),
                size = Size(this.size.width, thickness),
                cornerRadius = radius,
            )
            if (fraction > 0f) {
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.78f + 0.22f * emphasis),
                    topLeft = Offset(0f, top),
                    size = Size((this.size.width * fraction).coerceAtLeast(thickness), thickness),
                    cornerRadius = radius,
                )
            }
        }
        // Pull the times up under the bar; the 44 dp touch target is taller than the visual track.
        Row(Modifier.fillMaxWidth().offset(y = (-8).dp)) {
            val timeStyle = AppleTheme.typography.caption1.copy(fontFeatureSettings = TabularNumbers)
            AppleText(text = elapsedText, style = timeStyle, color = timeColor)
            Spacer(Modifier.weight(1f))
            AppleText(text = remainingText, style = timeStyle, color = timeColor, textAlign = TextAlign.End)
        }
    }
}
