package com.havi.musiclink.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.havi.musiclink.ui.theme.AppleTheme

@Immutable
data class TabBarItem(val title: String, val symbol: ImageVector)

/**
 * UITabBar: frosted glass with a hairline top border, filled symbols over 10 sp labels, the
 * selected item tinted with the accent. Selecting a tab gives its symbol a small bounce (iOS 18).
 * Like iOS 15+, the material and hairline fade out while the page is scrolled to its end
 * (see [TabBarScrollEdge]). The whole bar, including the inset below it, swallows touches.
 */
@Composable
fun IOSTabBar(
    items: List<TabBarItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    backdrop: BackdropState?,
    modifier: Modifier = Modifier,
) {
    val colors = AppleTheme.colors
    val separator = colors.separator
    val navigationBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val scrollEdge = LocalTabBarScrollEdge.current
    val materialAlpha = animateFloatAsState(
        targetValue = if (scrollEdge?.contentBeneath != false) 1f else 0f,
        animationSpec = tween(durationMillis = 200),
        label = "tabBarMaterial",
    )
    Box(
        modifier
            .fillMaxWidth()
            .interceptTouches()
            .drawWithContent {
                drawContent()
                drawLine(
                    color = separator.copy(alpha = separator.alpha * materialAlpha.value),
                    start = Offset(0f, 0.5f),
                    end = Offset(size.width, 0.5f),
                    strokeWidth = 0f,
                )
            },
    ) {
        if (materialAlpha.value > 0f) {
            FrostedGlass(
                state = backdrop,
                tint = colors.barMaterial,
                fallback = colors.barMaterialOpaque,
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer { alpha = materialAlpha.value },
            )
        }
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(TabBarHeight)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                    .selectableGroup(),
            ) {
                items.forEachIndexed { index, item ->
                    TabBarButton(
                        item = item,
                        selected = index == selectedIndex,
                        onClick = { onSelect(index) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                }
            }
            Spacer(Modifier.height(navigationBarBottom))
        }
    }
}

@Composable
private fun TabBarButton(
    item: TabBarItem,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AppleTheme.colors
    val tint by animateColorAsState(
        targetValue = if (selected) colors.accent else colors.systemGray,
        animationSpec = tween(durationMillis = 150),
        label = "tabTint",
    )
    val bounce = remember { Animatable(1f) }
    var appeared by remember { mutableStateOf(false) }
    LaunchedEffect(selected) {
        if (!selected) {
            bounce.snapTo(1f)  // a bounce cut short by picking another tab mustn't leave it small
        } else if (appeared) {
            bounce.animateTo(0.82f, tween(durationMillis = 90))
            bounce.animateTo(1f, spring(dampingRatio = 0.45f, stiffness = 650f))
        }
        appeared = true
    }
    Column(
        modifier
            .selectable(
                selected = selected,
                onClick = onClick,
                role = Role.Tab,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            )
            .padding(top = 5.dp, bottom = 3.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        SymbolIcon(
            symbol = item.symbol,
            contentDescription = null,
            tint = tint,
            size = 26.dp,
            modifier = Modifier.graphicsLayer {
                scaleX = bounce.value
                scaleY = bounce.value
            },
        )
        // Tab labels don't grow with accessibility text sizes on iOS (the bar can't grow).
        CappedFontScale {
            AppleText(
                text = item.title,
                style = AppleTheme.typography.caption2.copy(
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 0.1.sp,
                ),
                color = tint,
                maxLines = 1,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}
