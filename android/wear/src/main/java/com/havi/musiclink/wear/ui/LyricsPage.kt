package com.havi.musiclink.wear.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.havi.musiclink.wear.Line
import com.havi.musiclink.wear.Lyrics
import com.havi.musiclink.wear.Song
import com.havi.musiclink.wear.WatchLink

/**
 * Karaoke lyrics: the sung line stays in the middle and fills word by word as it's sung (the
 * phone's word times, the same as the display's sweep). Tap a line to jump there.
 */
@Composable
fun LyricsPage(song: Song, lyrics: Lyrics?, visible: Boolean, link: WatchLink) {
    if (lyrics == null || lyrics.lines.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(36.dp), contentAlignment = Alignment.Center) {
            Txt(if (lyrics == null) "Looking for lyrics…" else "No lyrics for this song", 14.sp, Dim, maxLines = 3)
        }
        return
    }
    val lines = lyrics.lines
    val position = rememberPosition(song, smooth = visible && lyrics.synced)
    val current by remember(lyrics) {
        derivedStateOf { if (lyrics.synced) lines.indexOfLast { it.startMs <= position.value } else -1 }
    }
    val list = rememberLazyListState()
    LaunchedEffect(current, visible) {
        if (current >= 0) {
            if (visible) list.animateScrollToItem(current) else list.scrollToItem(current)
        }
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 76.dp, bottom = 110.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(lines, key = { i, l -> "$i:${l.startMs}" }) { i, line ->
                val next = lines.getOrNull(i + 1)?.startMs
                val slot = if (next != null && next > line.startMs) next - line.startMs else LAST_LINE_MS
                KaraokeLine(
                    line = line,
                    state = when {
                        !lyrics.synced -> LineState.PLAIN
                        i == current -> LineState.SINGING
                        i < current -> LineState.SUNG
                        else -> LineState.COMING
                    },
                    elapsed = { position.value - line.startMs },
                    slotMs = slot,
                    modifier = Modifier.fillMaxWidth().press(enabled = lyrics.synced && song.canSeek) { link.seekTo(line.startMs) },
                )
            }
        }
        if (lyrics.synced) {
            Row(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassPill("−0.5s") { link.nudgeLyrics(-500) }
                Box(Modifier.width(46.dp), contentAlignment = Alignment.Center) {
                    val nudge = song.nudgeMs
                    Txt(
                        if (nudge == null) "on time" else "%+.1fs".format(nudge / 1000f),
                        10.sp,
                        if (nudge == null) Faint else Red,
                        modifier = Modifier.press(enabled = nudge != null) { link.nudgeLyrics(0) },
                    )
                }
                GlassPill("+0.5s") { link.nudgeLyrics(500) }
            }
        }
    }
}

enum class LineState { PLAIN, COMING, SINGING, SUNG }

private const val LAST_LINE_MS = 4000L

@Composable
private fun KaraokeLine(line: Line, state: LineState, elapsed: () -> Long, slotMs: Long, modifier: Modifier) {
    val singing = state == LineState.SINGING
    val scale by animateFloatAsState(if (singing) 1.08f else 1f, label = "scale")
    val alpha by animateFloatAsState(
        when (state) {
            LineState.PLAIN -> 0.85f
            LineState.SINGING -> 1f
            LineState.SUNG -> 0.45f
            LineState.COMING -> 0.3f
        },
        label = "alpha",
    )
    val text = line.text.ifBlank { "♪" }
    val style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, lineHeight = 20.sp)
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Box(modifier.graphicsLayer { scaleX = scale; scaleY = scale }) {
        BasicText(
            text,
            Modifier.fillMaxWidth().graphicsLayer { this.alpha = if (singing) 0.35f else alpha },
            style = style.copy(color = Color.White),
            onTextLayout = { layout = it },
        )
        if (singing) {
            BasicText(
                text,
                Modifier.fillMaxWidth().drawWithContent {
                    val l = layout ?: return@drawWithContent
                    val sung = sungChars(line, text.length, elapsed(), slotMs)
                    for (row in 0 until l.lineCount) {
                        val start = l.getLineStart(row)
                        val end = l.getLineEnd(row, visibleEnd = true)
                        if (sung <= start) break
                        val right = if (sung >= end) {
                            size.width
                        } else {
                            val c = sung.toInt().coerceIn(start, end)
                            val x0 = l.getHorizontalPosition(c, true)
                            val x1 = l.getHorizontalPosition((c + 1).coerceAtMost(end), true)
                            x0 + (x1 - x0) * (sung - c)
                        }
                        clipRect(0f, l.getLineTop(row), right, l.getLineBottom(row)) {
                            this@drawWithContent.drawContent()
                        }
                    }
                },
                style = style.copy(color = Color.White),
            )
        }
    }
}

/**
 * How far into the line the sweep is, in characters (fractional): each word fills from its sing
 * time to the next word's; the last word is held up to 0.7 s. Without word times the line fills
 * evenly over 90% of its slot.
 */
internal fun sungChars(line: Line, length: Int, t: Long, slotMs: Long): Float {
    val times = line.wordMs
    val chars = line.wordChars
    if (times.isEmpty() || chars.size != times.size || line.text.isBlank()) {
        val span = (slotMs * 0.9f).coerceAtLeast(1f)
        return length * (t / span).coerceIn(0f, 1f)
    }
    if (t < times[0]) return chars[0].toFloat()
    for (k in times.indices) {
        val start = times[k].toLong()
        val end = if (k + 1 < times.size) times[k + 1].toLong() else start + (slotMs - start).coerceIn(250, 700)
        val from = chars[k]
        val to = if (k + 1 < chars.size) chars[k + 1] else length
        if (t < end) return from + (to - from) * ((t - start).toFloat() / (end - start).coerceAtLeast(1)).coerceIn(0f, 1f)
    }
    return length.toFloat()
}
