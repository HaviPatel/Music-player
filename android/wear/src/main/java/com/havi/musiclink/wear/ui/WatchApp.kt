package com.havi.musiclink.wear.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.havi.musiclink.wear.R
import com.havi.musiclink.wear.WatchLink
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val PAGE_NOW = 0
private const val PAGE_LYRICS = 1
private const val PAGE_QUEUE = 2
private const val PAGE_DISPLAY = 3
private const val PAGES = 4

/** Crown travel (px) for one volume step. */
private const val PX_PER_STEP = 36f

/**
 * Swipe sideways between Now Playing, Lyrics, Up Next and Display. The crown sets the phone's
 * volume on Now Playing and Lyrics, and scrolls the list on Up Next.
 */
@Composable
fun WatchApp(link: WatchLink) {
    val state by link.state.collectAsStateWithLifecycle()
    val loaded by link.loaded.collectAsStateWithLifecycle()
    val linkHint by link.linkHint.collectAsStateWithLifecycle()
    val song = state.song
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        CoverBackdrop(state)
        if (song == null) {
            NoSongScreen(phoneSeen = state.phoneSeen, loaded = loaded, hint = linkHint, onRetry = link::sync)
        } else {
            val pager = rememberPagerState { PAGES }
            val queueList = rememberLazyListState()
            val focus = remember { FocusRequester() }
            val scope = rememberCoroutineScope()
            val haptics = LocalHapticFeedback.current
            var crownPx by remember { mutableStateOf(0f) }
            var queuedSteps by remember { mutableIntStateOf(0) }
            var sendJob by remember { mutableStateOf<Job?>(null) }
            var volumeShownAt by remember { mutableStateOf(0L) }

            HorizontalPager(
                state = pager,
                modifier = Modifier
                    .fillMaxSize()
                    .onRotaryScrollEvent { event ->
                        when (pager.currentPage) {
                            PAGE_QUEUE -> scope.launch { queueList.scrollBy(event.verticalScrollPixels) }
                            PAGE_NOW, PAGE_LYRICS -> {
                                crownPx += event.verticalScrollPixels
                                val steps = (crownPx / PX_PER_STEP).toInt()
                                if (steps != 0) {
                                    crownPx -= steps * PX_PER_STEP
                                    queuedSteps += steps
                                    volumeShownAt = System.currentTimeMillis()
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    // A few crown ticks go to the phone together.
                                    if (sendJob?.isActive != true) {
                                        sendJob = scope.launch {
                                            delay(60)
                                            val n = queuedSteps
                                            queuedSteps = 0
                                            link.volume(n)
                                        }
                                    }
                                }
                            }
                        }
                        true
                    }
                    .focusRequester(focus)
                    .focusable(),
            ) { page ->
                when (page) {
                    PAGE_NOW -> NowPlayingPage(state, song, link)
                    PAGE_LYRICS -> LyricsPage(song, state.songLyrics, visible = pager.currentPage == PAGE_LYRICS, link = link)
                    PAGE_QUEUE -> UpNextPage(state.queue, queueList, link)
                    PAGE_DISPLAY -> DisplayPage(state.display, link)
                }
            }
            LaunchedEffect(pager.currentPage) { focus.requestFocus() }

            PageDots(pager.currentPage, Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp))
            VolumeArc(state.volume, volumeShownAt)
        }
    }
}

@Composable
private fun PageDots(current: Int, modifier: Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(PAGES) { i ->
            val width by animateDpAsState(if (i == current) 12.dp else 5.dp, label = "dot")
            Box(
                Modifier
                    .size(width, 5.dp)
                    .clip(CircleShape)
                    .background(if (i == current) Color.White else Color.White.copy(alpha = 0.35f)),
            )
        }
    }
}

/** The phone's volume on an arc at the right edge while the crown turns. */
@Composable
private fun VolumeArc(volume: Int, shownAt: Long) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(shownAt) {
        if (shownAt == 0L) return@LaunchedEffect
        visible = true
        delay(1300)
        visible = false
    }
    val level by animateFloatAsState(volume / 100f, label = "volume")
    AnimatedVisibility(visible, enter = fadeIn(), exit = fadeOut()) {
        Box(Modifier.fillMaxSize()) {
            Canvas(Modifier.fillMaxSize().padding(10.dp)) {
                val stroke = 6.dp.toPx()
                val inset = stroke / 2
                val arc = Size(size.width - stroke, size.height - stroke)
                // 70° on the right side, bottom to top.
                drawArc(Color.White.copy(alpha = 0.2f), 35f, -70f, false, Offset(inset, inset), arc, style = Stroke(stroke, cap = StrokeCap.Round))
                drawArc(Red, 35f, -70f * level, false, Offset(inset, inset), arc, style = Stroke(stroke, cap = StrokeCap.Round))
            }
            Column(
                Modifier.align(Alignment.CenterEnd).padding(end = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Image(painterResource(R.drawable.ic_volume), null, Modifier.size(14.dp), colorFilter = ColorFilter.tint(Color.White))
                Txt("$volume", 11.sp, Color.White, FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun NoSongScreen(phoneSeen: Boolean, loaded: Boolean, hint: String?, onRetry: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(30.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Image(painterResource(R.drawable.ic_note), null, Modifier.size(30.dp), colorFilter = ColorFilter.tint(Red))
        Spacer(Modifier.height(8.dp))
        Txt(
            when {
                !loaded -> "Connecting…"
                phoneSeen -> "Nothing playing on your phone"
                else -> "Open Music Link on your phone"
            },
            14.sp,
            maxLines = 3,
        )
        if (hint != null && !phoneSeen) {
            Spacer(Modifier.height(6.dp))
            Txt(hint, 11.sp, color = Color.White.copy(alpha = 0.65f), maxLines = 4)
        }
        if (loaded) {
            Spacer(Modifier.height(10.dp))
            GlassPill("Try Again", onClick = onRetry)
        }
    }
}
