package com.havi.musiclink.ui.navigation

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.havi.musiclink.ui.theme.AppleMotion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Parallax of the page underneath during a push/pop, as a fraction of the width (UIKit ≈ 0.3). */
private const val UnderlayParallax = 0.3f

/** Dimming of the page underneath while it is covered. */
private const val UnderlayDim = 0.08f

@Immutable
private data class StackTransition<T>(val top: T, val below: T)

/**
 * A UINavigationController-style stack: pushed pages slide in from the trailing edge over the
 * previous page (which parallaxes and dims), popped pages slide back out. The system back
 * gesture drives the pop interactively (predictive back, API 34+) like iOS's edge swipe.
 *
 * Each entry gets its own saveable state (scroll positions survive pushes and tab switches);
 * state of popped entries is discarded.
 *
 * @param stateKey stable, unique key per entry (used for saveable state and composition keys).
 */
@Composable
fun <T : Any> IOSNavigationStack(
    backStack: List<T>,
    onPop: () -> Unit,
    stateKey: (T) -> String,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit,
) {
    require(backStack.isNotEmpty()) { "backStack must not be empty" }
    val holder = rememberSaveableStateHolder()
    val scope = rememberCoroutineScope()
    val reveal = remember { Animatable(0f) }
    var rendered by remember { mutableStateOf(backStack) }
    var transition by remember { mutableStateOf<StackTransition<T>?>(null) }
    val pending = remember { PendingGesturePop() }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val direction = if (rtl) -1f else 1f

    LaunchedEffect(backStack) {
        val old = rendered
        val new = backStack
        val oldKeys = old.map(stateKey)
        val newKeys = new.map(stateKey)
        if (oldKeys == newKeys) {
            rendered = new
            return@LaunchedEffect
        }
        val discarded = oldKeys.filterNot { it in newKeys }
        val gestureTarget = pending.targetKey
        pending.targetKey = null
        if (gestureTarget != null && gestureTarget == newKeys.last()) {
            // The interactive pop already animated the page away.
            rendered = new
            transition = null
            reveal.snapTo(0f)
        } else if (oldKeys.last() == newKeys.last()) {
            rendered = new
            transition = null
        } else {
            val isPop = new.size < old.size && oldKeys.take(new.size) == newKeys
            val mine = if (isPop) {
                StackTransition(top = old.last(), below = new.last())
            } else {
                StackTransition(top = new.last(), below = old.last())
            }
            try {
                // Position first so the incoming page never flashes at its resting place.
                reveal.snapTo(if (isPop) 0f else 1f)
                transition = mine
                rendered = new
                reveal.animateTo(if (isPop) 1f else 0f, AppleMotion.navigation())
            } catch (interrupted: CancellationException) {
                // A back gesture took over the animation; finish bookkeeping unless we were
                // cancelled ourselves.
                currentCoroutineContext().ensureActive()
            } finally {
                // A back gesture may have taken over mid-animation; leave its transition alone.
                if (transition === mine) {
                    transition = null
                    reveal.snapTo(0f)
                }
            }
        }
        discarded.forEach(holder::removeState)
    }

    PredictiveBackHandler(enabled = backStack.size > 1) { progress ->
        val stack = rendered
        if (stack.size < 2) return@PredictiveBackHandler
        val top = stack.last()
        val below = stack[stack.size - 2]
        reveal.snapTo(0f)
        transition = StackTransition(top = top, below = below)
        try {
            progress.collect { event -> reveal.snapTo(event.progress) }
            reveal.animateTo(1f, AppleMotion.navigation())
            pending.targetKey = stateKey(below)
            onPop()
        } catch (cancelled: CancellationException) {
            // Gesture cancelled: settle the page back in place.
            scope.launch {
                reveal.animateTo(0f, AppleMotion.navigation())
                if (transition?.top == top) transition = null
            }
            throw cancelled
        }
    }

    val active = transition
    val visible: List<T> = if (active == null) listOf(rendered.last()) else listOf(active.below, active.top)

    Box(modifier.fillMaxSize()) {
        visible.forEach { entry ->
            val entryKey = stateKey(entry)
            val role = when {
                active == null -> PageRole.Resting
                entry == active.top -> PageRole.Top
                else -> PageRole.Below
            }
            key(entryKey) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            translationX = when (role) {
                                PageRole.Resting -> 0f
                                PageRole.Top -> direction * size.width * reveal.value
                                PageRole.Below -> -direction * UnderlayParallax * size.width * (1f - reveal.value)
                            }
                        }
                        .drawWithContent {
                            drawContent()
                            when (role) {
                                PageRole.Below -> drawRect(Color.Black.copy(alpha = UnderlayDim * (1f - reveal.value)))
                                PageRole.Top -> {
                                    // Soft shadow cast by the leading edge of the page on top.
                                    val width = 14.dp.toPx()
                                    val edgeX = if (rtl) size.width else 0f
                                    val startX = if (rtl) edgeX + width else edgeX - width
                                    drawRect(
                                        brush = Brush.horizontalGradient(
                                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.10f * (1f - reveal.value))),
                                            startX = startX,
                                            endX = edgeX,
                                        ),
                                        topLeft = Offset(minOf(startX, edgeX), 0f),
                                        size = Size(width, size.height),
                                    )
                                }
                                PageRole.Resting -> Unit
                            }
                        },
                ) {
                    holder.SaveableStateProvider(entryKey) {
                        content(entry)
                    }
                }
            }
        }
    }
}

private enum class PageRole { Resting, Top, Below }

/** Key of the page an interactive pop is landing on (consumed by the next stack change). */
private class PendingGesturePop {
    var targetKey: String? = null
}
