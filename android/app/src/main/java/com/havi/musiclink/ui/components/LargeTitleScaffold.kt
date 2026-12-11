package com.havi.musiclink.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.havi.musiclink.ui.theme.AppleMotion
import com.havi.musiclink.ui.theme.AppleTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val LargeTitleItemKey = "musiclink:largeTitle"

/** Large titles grow with the user's text size, but less than body text (they're already 34 sp). */
private const val LargeTitleMaxFontScale = 1.3f

/**
 * A UINavigationController page with an inset-grouped list.
 *
 * With [largeTitle] the 34 sp title scrolls with the content, slides *under* the bar edge and
 * hands over to the 17 sp inline title; scrolling stops snap to fully expanded or collapsed, and
 * pulling down stretches the large title. The bar is transparent at the scroll edge and turns into
 * frosted glass with a hairline once content scrolls beneath it (iOS 15+ behaviour).
 *
 * @param backTitle title of the previous page, shown in the back button when [onBack] is set.
 */
@Composable
fun LargeTitleScaffold(
    title: String,
    modifier: Modifier = Modifier,
    largeTitle: Boolean = true,
    backTitle: String? = null,
    onBack: (() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    listState: LazyListState = rememberLazyListState(),
    content: LazyListScope.() -> Unit,
) {
    val colors = AppleTheme.colors
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottomInset = LocalBottomBarInset.current
    val horizontalInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
    val backdrop = rememberBackdropState()
    val bounce = remember { BounceOverscrollEffect() }
    var titleHeight by remember { mutableIntStateOf(0) }

    // Booleans derived from the scroll position: they only change at thresholds, so scrolling
    // doesn't recompose this page every frame.
    val inlineTitleShown by remember(largeTitle) {
        derivedStateOf {
            when {
                !largeTitle -> true
                listState.firstVisibleItemIndex > 0 -> true
                titleHeight == 0 -> false
                else -> listState.firstVisibleItemScrollOffset >= titleHeight * 0.9f
            }
        }
    }
    val contentUnderBar by remember(largeTitle) {
        derivedStateOf {
            if (largeTitle) {
                listState.firstVisibleItemIndex > 0 ||
                    (titleHeight > 0 && listState.firstVisibleItemScrollOffset >= titleHeight)
            } else {
                listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0
            }
        }
    }
    val barAlpha = animateFloatAsState(
        targetValue = if (contentUnderBar) 1f else 0f,
        animationSpec = tween(durationMillis = 200),
        label = "navigationBarBackground",
    )
    val inlineTitleAlpha = animateFloatAsState(
        targetValue = if (inlineTitleShown) 1f else 0f,
        animationSpec = tween(durationMillis = 200),
        label = "inlineTitle",
    )

    if (largeTitle) {
        // Like UIKit, never come to rest with the large title half-collapsed.
        LaunchedEffect(listState) {
            snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
                val height = titleHeight
                if (!scrolling && height > 0 && listState.firstVisibleItemIndex == 0) {
                    val offset = listState.firstVisibleItemScrollOffset
                    if (offset in 1 until height) {
                        val delta = if (offset < height / 2) -offset else height - offset
                        try {
                            listState.animateScrollBy(delta.toFloat(), AppleMotion.smooth())
                        } catch (interrupted: CancellationException) {
                            // A new touch interrupted the snap; keep collecting unless we were
                            // cancelled ourselves.
                            currentCoroutineContext().ensureActive()
                        }
                    }
                }
            }
        }
    }

    ReportTabBarScrollEdge(listState)

    Box(modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .backdropSource(backdrop)
                .background(colors.systemGroupedBackground),
        ) {
            LazyColumn(
                state = listState,
                overscrollEffect = bounce,
                contentPadding = PaddingValues(
                    top = statusBarTop + NavigationBarHeight,
                    bottom = bottomInset + 32.dp,
                ),
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(horizontalInsets),
            ) {
                if (largeTitle) {
                    item(key = LargeTitleItemKey, contentType = LargeTitleItemKey) {
                        LargeTitle(
                            title = title,
                            listState = listState,
                            bounce = bounce,
                            onHeightChanged = { titleHeight = it },
                        )
                    }
                }
                content()
            }
        }
        NavigationBarOverlay(
            title = title,
            statusBarTop = statusBarTop,
            backdrop = backdrop,
            barAlpha = barAlpha,
            inlineTitleAlpha = inlineTitleAlpha,
            inlineTitleIsHeading = !largeTitle,
            backTitle = backTitle,
            onBack = onBack,
            trailing = trailing,
        )
    }
}

/** Tells the tab bar (if any) whether this page's content continues beneath it. */
@Composable
private fun ReportTabBarScrollEdge(listState: LazyListState) {
    val edge = LocalTabBarScrollEdge.current ?: return
    val token = remember { Any() }
    val beneath by remember(listState) {
        derivedStateOf {
            // Before the first layout there's no information yet: keep the material.
            listState.layoutInfo.totalItemsCount == 0 || listState.canScrollForward
        }
    }
    DisposableEffect(edge, token, beneath) {
        edge.report(token, beneath)
        onDispose { }
    }
    DisposableEffect(edge, token) {
        onDispose { edge.release(token) }
    }
}

@Composable
private fun LargeTitle(
    title: String,
    listState: LazyListState,
    bounce: BounceOverscrollEffect,
    onHeightChanged: (Int) -> Unit,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    CappedFontScale(maxScale = LargeTitleMaxFontScale) {
        AppleText(
            text = title,
            style = AppleTheme.typography.largeTitle,
            maxLines = 1,
            modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { onHeightChanged(it.height) }
                .drawWithContent {
                    // The part scrolled above the bar's bottom edge is hidden, as in UIKit.
                    val hidden = if (listState.firstVisibleItemIndex == 0) {
                        listState.firstVisibleItemScrollOffset.toFloat()
                    } else {
                        size.height
                    }
                    clipRect(top = hidden.coerceAtMost(size.height)) { this@drawWithContent.drawContent() }
                }
                .graphicsLayer {
                    // Pulling down grows the title slightly, anchored at its leading edge.
                    val pull = bounce.overscrollOffset.y.coerceAtLeast(0f)
                    val scale = 1f + (pull / 900f).coerceAtMost(0.12f)
                    scaleX = scale
                    scaleY = scale
                    transformOrigin = TransformOrigin(if (rtl) 1f else 0f, 0.5f)
                }
                .semantics { heading() }
                .padding(start = 16.dp, end = 16.dp, top = 3.dp, bottom = 8.dp),
        )
    }
}

@Composable
private fun NavigationBarOverlay(
    title: String,
    statusBarTop: Dp,
    backdrop: BackdropState,
    barAlpha: State<Float>,
    inlineTitleAlpha: State<Float>,
    inlineTitleIsHeading: Boolean,
    backTitle: String?,
    onBack: (() -> Unit)?,
    trailing: (@Composable RowScope.() -> Unit)?,
) {
    val colors = AppleTheme.colors
    val separator = colors.separator
    Box(
        Modifier
            .fillMaxWidth()
            .height(statusBarTop + NavigationBarHeight)
            .interceptTouches(),
    ) {
        if (barAlpha.value > 0f) {
            Box(
                Modifier
                    .matchParentSize()
                    .graphicsLayer { alpha = barAlpha.value }
                    .drawWithContent {
                        drawContent()
                        val y = size.height - 0.5f
                        drawLine(separator, Offset(0f, y), Offset(size.width, y), strokeWidth = 0f)
                    },
            ) {
                FrostedGlass(
                    state = backdrop,
                    tint = colors.barMaterial,
                    fallback = colors.barMaterialOpaque,
                    modifier = Modifier.matchParentSize(),
                )
            }
        }
        CappedFontScale {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(top = statusBarTop)
                    .height(NavigationBarHeight)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
            ) {
                if (onBack != null) {
                    BarBackButton(
                        title = backTitle.orEmpty(),
                        onClick = onBack,
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = 6.dp),
                    )
                }
                AppleText(
                    text = title,
                    style = AppleTheme.typography.headline,
                    maxLines = 1,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 100.dp)
                        .graphicsLayer { alpha = inlineTitleAlpha.value }
                        .then(
                            if (inlineTitleIsHeading) {
                                Modifier.semantics { heading() }
                            } else {
                                Modifier.clearAndSetSemantics { }
                            },
                        ),
                )
                if (trailing != null) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        content = trailing,
                    )
                }
            }
        }
    }
}
