package com.havi.musiclink.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.dialog
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.havi.musiclink.ui.theme.AppleShapes
import com.havi.musiclink.ui.theme.AppleTheme
import com.havi.musiclink.ui.theme.LocalAppHaptics
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

// ---------------------------------------------------------------------------------------------
// Host
// ---------------------------------------------------------------------------------------------

/**
 * Renders alerts and sheets above the whole app (including the tab bar), declared inline by the
 * screens that own them — a tiny portal system. Also drives the iOS card-presentation effect:
 * while a sheet is up, the app shrinks back behind it.
 */
@Stable
class OverlayHost {
    private var nextId = 0L
    internal val entries = mutableStateListOf<OverlayEntry>()
    internal var presentedSheets by mutableIntStateOf(0)

    /** True while at least one card-style sheet is presented. */
    val isSheetPresented: Boolean get() = presentedSheets > 0

    internal fun add(content: @Composable () -> Unit): OverlayEntry =
        OverlayEntry(nextId++, content).also { entries += it }

    internal fun remove(entry: OverlayEntry) {
        entries.remove(entry)
    }
}

@Immutable
internal class OverlayEntry(val id: Long, val content: @Composable () -> Unit)

val LocalOverlayHost = staticCompositionLocalOf<OverlayHost?> { null }

/** Backdrop of the whole app, sampled by alerts for their frosted material. */
val LocalRootBackdrop = staticCompositionLocalOf<BackdropState?> { null }

/**
 * Hosts [content] plus every registered overlay. Applies the card-presentation transform to
 * [content] while a sheet is presented.
 */
@Composable
fun OverlayHostLayout(
    host: OverlayHost,
    backdrop: BackdropState?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val presentation by animateFloatAsState(
        targetValue = if (host.isSheetPresented) 1f else 0f,
        animationSpec = spring(dampingRatio = 1f, stiffness = 300f),
        label = "sheetPresentation",
    )
    Box(modifier.fillMaxSize().background(Color.Black)) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val p = presentation
                    val scale = 1f - 0.07f * p
                    scaleX = scale
                    scaleY = scale
                    // Pin the shrunken card's top edge just below the status bar, like iOS.
                    val shrink = size.height * (1f - scale) / 2f
                    translationY = statusBarTop.toPx() * p - shrink
                    shape = RoundedCornerShape((12f * p).dp)
                    clip = p > 0f
                }
                .drawWithContent {
                    drawContent()
                    if (presentation > 0f) drawRect(Color.Black.copy(alpha = 0.18f * presentation))
                },
        ) {
            Box(Modifier.fillMaxSize().then(if (backdrop != null) Modifier.backdropSource(backdrop) else Modifier)) {
                content()
            }
        }
        CompositionLocalProvider(LocalRootBackdrop provides backdrop) {
            host.entries.forEach { entry ->
                key(entry.id) { entry.content() }
            }
        }
    }
}

/** Renders [content] in the root overlay layer for as long as this call stays composed. */
@Composable
fun Overlay(content: @Composable () -> Unit) {
    val host = LocalOverlayHost.current
    if (host == null) {
        // Previews without a host: draw in place.
        content()
        return
    }
    val latest = rememberUpdatedState(content)
    DisposableEffect(host) {
        val entry = host.add { latest.value() }
        onDispose { host.remove(entry) }
    }
}

// ---------------------------------------------------------------------------------------------
// Alert
// ---------------------------------------------------------------------------------------------

enum class AlertActionStyle { Default, Cancel, Destructive }

@Immutable
data class AlertAction(
    val title: String,
    val style: AlertActionStyle = AlertActionStyle.Default,
    val onClick: () -> Unit,
)

/**
 * UIAlertController(.alert): 270 dp frosted card, centred title and message, hairline-separated
 * buttons. Two buttons sit side by side with Cancel on the leading side; three or more stack with
 * Cancel at the bottom. Cancel is bold, destructive is red, the rest use the app tint. Modal —
 * only the buttons or Back dismiss it.
 */
@Composable
fun IOSAlertDialog(
    visible: Boolean,
    title: String,
    onDismissRequest: () -> Unit,
    actions: List<AlertAction>,
    message: String? = null,
) {
    Overlay {
        val colors = AppleTheme.colors
        BackHandler(enabled = visible, onBack = onDismissRequest)
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            AnimatedVisibility(
                visible = visible,
                enter = fadeIn(tween(durationMillis = 200)),
                exit = fadeOut(tween(durationMillis = 200)),
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(colors.alertScrim)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
                )
            }
            AnimatedVisibility(
                visible = visible,
                enter = fadeIn(tween(durationMillis = 150)) +
                    scaleIn(initialScale = 1.18f, animationSpec = spring(dampingRatio = 0.82f, stiffness = 700f)),
                exit = fadeOut(tween(durationMillis = 180)),
            ) {
                AlertCard(title = title, message = message, actions = actions)
            }
        }
    }
}

/** Long enough for the alert's scale-in spring to come to rest. */
private const val AlertSettleMillis = 450L

@Composable
private fun AlertCard(title: String, message: String?, actions: List<AlertAction>) {
    val colors = AppleTheme.colors
    val typography = AppleTheme.typography
    val separator = colors.separator
    // The glass is first sampled mid scale-in; sample again once the card is at rest.
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(AlertSettleMillis)
        settled = true
    }
    val sideBySide = actions.size == 2
    val ordered = if (sideBySide) {
        actions.sortedBy { if (it.style == AlertActionStyle.Cancel) 0 else 1 }
    } else {
        actions.sortedBy { if (it.style == AlertActionStyle.Cancel) 1 else 0 }
    }
    Box(
        Modifier
            .width(270.dp)
            .clip(AppleShapes.alert)
            .semantics { dialog() },
    ) {
        FrostedGlass(
            state = LocalRootBackdrop.current,
            tint = colors.alertMaterial,
            fallback = colors.alertMaterialOpaque,
            blurRadius = 36.dp,
            redrawKey = settled,
            modifier = Modifier.matchParentSize(),
        )
        Column(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 19.dp, bottom = 19.dp)) {
                AppleText(
                    text = title,
                    style = typography.headline,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (message != null) {
                    AppleText(
                        text = message,
                        style = typography.footnote,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    )
                }
            }
            if (sideBySide) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min)
                        .drawWithContent {
                            drawContent()
                            drawLine(separator, Offset(0f, 0.5f), Offset(size.width, 0.5f), strokeWidth = 0f)
                            val x = size.width / 2f
                            drawLine(separator, Offset(x, 0f), Offset(x, size.height), strokeWidth = 0f)
                        },
                ) {
                    ordered.forEach { action ->
                        AlertButton(action, Modifier.weight(1f).fillMaxHeight())
                    }
                }
            } else {
                ordered.forEach { action ->
                    AlertButton(
                        action,
                        Modifier
                            .fillMaxWidth()
                            .drawWithContent {
                                drawContent()
                                drawLine(separator, Offset(0f, 0.5f), Offset(size.width, 0.5f), strokeWidth = 0f)
                            },
                    )
                }
            }
        }
    }
}

@Composable
private fun AlertButton(action: AlertAction, modifier: Modifier) {
    val colors = AppleTheme.colors
    val haptics = LocalAppHaptics.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val highlight = colors.systemFill
    Box(
        modifier
            .heightIn(min = 44.dp)
            .drawWithContent {
                if (pressed) drawRect(highlight)
                drawContent()
            }
            .clickable(interactionSource = interaction, indication = null, role = Role.Button) {
                if (action.style == AlertActionStyle.Destructive) haptics.warning()
                action.onClick()
            }
            .padding(horizontal = 8.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        AppleText(
            text = action.title,
            style = AppleTheme.typography.body.copy(
                fontWeight = if (action.style == AlertActionStyle.Cancel) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = if (action.style == AlertActionStyle.Destructive) colors.systemRed else colors.tint,
            maxLines = 1,
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Sheet
// ---------------------------------------------------------------------------------------------

/**
 * Card-style page sheet (iOS 13+): slides up over the app — which shrinks back behind it — with
 * a grabber, an inline title and a bold "Done" button. Drag the header down or press Back to
 * dismiss.
 */
@Composable
fun IOSSheet(
    visible: Boolean,
    title: String,
    doneLabel: String,
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val host = LocalOverlayHost.current
    DisposableEffect(host, visible) {
        if (host != null && visible) {
            host.presentedSheets += 1
            onDispose { host.presentedSheets -= 1 }
        } else {
            onDispose { }
        }
    }
    Overlay {
        val colors = AppleTheme.colors
        val density = LocalDensity.current
        var dragOffset by remember { mutableFloatStateOf(0f) }
        val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        BackHandler(enabled = visible, onBack = onDismissRequest)
        LaunchedEffect(visible) {
            if (visible) dragOffset = 0f
        }

        Box(Modifier.fillMaxSize()) {
            AnimatedVisibility(visible = visible, enter = fadeIn(), exit = fadeOut()) {
                // Tapping the exposed strip of the presenting card dismisses, as on iOS.
                Box(
                    Modifier
                        .fillMaxSize()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onDismissRequest,
                        ),
                )
            }
            AnimatedVisibility(
                visible = visible,
                enter = slideInVertically(
                    animationSpec = spring(dampingRatio = 1f, stiffness = 300f, visibilityThreshold = IntOffset.VisibilityThreshold),
                    initialOffsetY = { it },
                ),
                exit = slideOutVertically(
                    animationSpec = spring(dampingRatio = 1f, stiffness = 400f, visibilityThreshold = IntOffset.VisibilityThreshold),
                    targetOffsetY = { it },
                ),
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                Column(
                    Modifier
                        .padding(top = statusBarTop + 10.dp)
                        .fillMaxSize()
                        .offset { IntOffset(0, dragOffset.roundToInt()) }
                        .clip(AppleShapes.sheet)
                        .background(colors.systemGroupedBackground)
                        // Taps on empty parts of the sheet must not reach the dismiss area behind it.
                        .interceptTouches()
                        .semantics { dialog() },
                ) {
                    val dismissThreshold = with(density) { 140.dp.toPx() }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .draggable(
                                state = rememberDraggableState { delta ->
                                    dragOffset = (dragOffset + delta).coerceAtLeast(0f)
                                },
                                orientation = Orientation.Vertical,
                                onDragStopped = { velocity ->
                                    if (dragOffset > dismissThreshold || velocity > 1_800f) {
                                        onDismissRequest()
                                    } else {
                                        animate(
                                            initialValue = dragOffset,
                                            targetValue = 0f,
                                            initialVelocity = velocity,
                                            animationSpec = spring(dampingRatio = 0.85f, stiffness = 500f),
                                        ) { value, _ -> dragOffset = value }
                                    }
                                },
                            ),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            Modifier
                                .padding(top = 5.dp)
                                .size(width = 36.dp, height = 5.dp)
                                .clip(AppleShapes.capsule)
                                .background(colors.tertiaryLabel),
                        )
                        CappedFontScale {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(NavigationBarHeight),
                            ) {
                                AppleText(
                                    text = title,
                                    style = AppleTheme.typography.headline,
                                    maxLines = 1,
                                    modifier = Modifier
                                        .align(Alignment.Center)
                                        .padding(horizontal = 80.dp),
                                )
                                PlainTextButton(
                                    text = doneLabel,
                                    onClick = onDismissRequest,
                                    style = AppleTheme.typography.headline,
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .padding(end = 8.dp),
                                )
                            }
                        }
                    }
                    content()
                }
            }
        }
    }
}
