@file:OptIn(ExperimentalFoundationApi::class)

package com.havi.musiclink.wear.ui

import android.os.Build
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.havi.musiclink.wear.R
import com.havi.musiclink.wear.Song
import com.havi.musiclink.wear.WatchLink
import com.havi.musiclink.wear.WatchState
import com.havi.musiclink.wear.formatTime
import kotlinx.coroutines.delay

/** The song's live position: every frame when [smooth], else 4 times a second; still while paused. */
@Composable
fun rememberPosition(song: Song, smooth: Boolean): State<Long> = produceState(song.livePositionMs(), song, smooth) {
    while (true) {
        value = song.livePositionMs()
        if (!song.playing) break
        if (smooth) withFrameMillis { } else delay(250)
    }
}

/** The blurred cover behind every page, darkened toward the edge. */
@Composable
fun CoverBackdrop(state: WatchState) {
    Crossfade(state.songCover, label = "cover") { cover ->
        Box(Modifier.fillMaxSize()) {
            if (cover != null) {
                val blurred = if (Build.VERSION.SDK_INT >= 31) Modifier.blur(28.dp) else Modifier
                Image(
                    cover.asImageBitmap(),
                    null,
                    Modifier.fillMaxSize().then(blurred).alpha(if (Build.VERSION.SDK_INT >= 31) 0.6f else 0.3f),
                    contentScale = ContentScale.Crop,
                )
            }
            Box(
                Modifier.fillMaxSize().background(
                    Brush.radialGradient(listOf(Color.Black.copy(alpha = 0.25f), Color.Black.copy(alpha = 0.9f))),
                ),
            )
        }
    }
}

@Composable
fun NowPlayingPage(state: WatchState, song: Song, link: WatchLink) {
    val position by rememberPosition(song, smooth = false)
    Box(Modifier.fillMaxSize()) {
        ProgressRing(if (song.durationMs > 0) position.toFloat() / song.durationMs else 0f)
        Column(
            Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 30.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Txt(song.app.ifEmpty { "Music" }, 11.sp, Red, FontWeight.Medium)
            Spacer(Modifier.height(2.dp))
            Txt(song.title.ifEmpty { "Unknown song" }, 16.sp, Color.White, FontWeight.SemiBold, Modifier.basicMarquee())
            Txt(song.artist, 13.sp, Dim, modifier = Modifier.basicMarquee())
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlassIconButton(R.drawable.ic_previous, 40.dp, 18.dp, enabled = song.canPrev, onClick = link::previous)
                Spacer(Modifier.width(10.dp))
                GlassIconButton(
                    if (song.playing) R.drawable.ic_pause else R.drawable.ic_play,
                    54.dp,
                    26.dp,
                    tint = Red,
                    onClick = link::toggle,
                )
                Spacer(Modifier.width(10.dp))
                GlassIconButton(R.drawable.ic_next, 40.dp, 18.dp, enabled = song.canNext, onClick = link::next)
            }
            Spacer(Modifier.height(8.dp))
            if (song.buttons.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    song.buttons.take(2).forEach { b ->
                        GlassPill(b.name.ifEmpty { "More" }) { link.playerButton(b.id) }
                    }
                }
            } else if (song.durationMs > 0) {
                Txt("${formatTime(position)}  ·  -${formatTime(song.durationMs - position)}", 11.sp, Dim, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

/** The red song-progress ring around the screen's edge. */
@Composable
fun ProgressRing(progress: Float) {
    Canvas(Modifier.fillMaxSize().padding(3.dp)) {
        val stroke = 4.dp.toPx()
        val inset = stroke / 2
        val arcSize = Size(size.width - stroke, size.height - stroke)
        drawArc(Color.White.copy(alpha = 0.14f), -90f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(stroke))
        val sweep = 360f * progress.coerceIn(0f, 1f)
        if (sweep > 0f) {
            drawArc(Red, -90f, sweep, false, Offset(inset, inset), arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
        }
    }
}
