package com.havi.musiclink.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.havi.musiclink.ui.icons.Symbols
import com.havi.musiclink.ui.theme.AppleShapes
import com.havi.musiclink.ui.theme.AppleTheme
import com.havi.musiclink.ui.theme.LocalAppHaptics
import java.util.Locale

/** Leading inset of the hairline separator above a row (iOS aligns it with the row's text). */
@Immutable
data class SeparatorInset(val start: Dp)

/** Row text starts here when the row has a 29 dp icon tile: 16 + 29 + 15. */
val RowTextInsetWithIcon = 60.dp
val RowTextInset = 16.dp

/**
 * Side margin of inset-grouped sections: 16 dp on compact phones, 20 dp from 414 dp wide
 * (iOS uses the wider layout margins on Plus/Max-size screens and in landscape).
 */
@Composable
@ReadOnlyComposable
fun groupedHorizontalMargin(): Dp = if (LocalConfiguration.current.screenWidthDp >= 414) 20.dp else 16.dp

/**
 * An inset-grouped table section (iOS 17/18 Settings): optional uppercase footnote header,
 * a rounded card holding the rows with hairline separators inset to the text, and an optional
 * footer. Rows declare their separator inset with `Modifier.layoutId(SeparatorInset(...))`;
 * [GroupedRow] does this automatically.
 */
@Composable
fun GroupedSection(
    modifier: Modifier = Modifier,
    header: String? = null,
    footer: String? = null,
    headerAccessory: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = groupedHorizontalMargin())
            .padding(top = if (header != null) 17.dp else 35.dp),
    ) {
        if (header != null) {
            SectionHeader(text = header, accessory = headerAccessory)
        }
        SectionCard(content)
        if (footer != null) {
            SectionFooter(text = footer)
        }
    }
}

@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier, accessory: (@Composable () -> Unit)? = null) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, bottom = 7.dp)
            .heightIn(min = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        AppleText(
            text = text.uppercase(Locale.getDefault()),
            style = AppleTheme.typography.footnote,
            color = AppleTheme.colors.secondaryLabel,
            modifier = Modifier.semantics { heading() },
        )
        accessory?.invoke()
    }
}

@Composable
fun SectionFooter(text: String, modifier: Modifier = Modifier, textAlign: TextAlign = TextAlign.Start) {
    AppleText(
        text = text,
        style = AppleTheme.typography.footnote,
        color = AppleTheme.colors.secondaryLabel,
        textAlign = textAlign,
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 7.dp),
    )
}

private enum class SectionSlot { Rows, Separators }

/**
 * The rounded card: stacks rows vertically and draws a hairline between consecutive rows, inset
 * to each lower row's text. Separators are subcomposed once the rows are measured (so their
 * count and insets are known) and placed above the rows.
 */
@Composable
private fun SectionCard(content: @Composable () -> Unit) {
    val colors = AppleTheme.colors
    val separatorColor = colors.separator
    SubcomposeLayout(
        Modifier
            .fillMaxWidth()
            .clip(AppleShapes.groupedSection)
            .background(colors.secondarySystemGroupedBackground),
    ) { constraints ->
        val rowConstraints = constraints.copy(minHeight = 0)
        val rowMeasurables = subcompose(SectionSlot.Rows, content)
        val rows = rowMeasurables.map { it.measure(rowConstraints) }
        val defaultInset = RowTextInset.roundToPx()

        val boundaryY = ArrayList<Int>(rows.size)
        val boundaryInset = ArrayList<Int>(rows.size)
        var height = 0
        rows.forEachIndexed { index, row ->
            if (index > 0 && row.height > 0) {
                boundaryY += height
                boundaryInset += (rowMeasurables[index].layoutId as? SeparatorInset)?.start?.roundToPx() ?: defaultInset
            }
            height += row.height
        }

        val width = constraints.maxWidth
        val separators = subcompose(SectionSlot.Separators) {
            boundaryInset.forEach { inset -> SectionSeparator(startInsetPx = inset, color = separatorColor) }
        }.map { it.measure(Constraints.fixed(width, 1)) }

        layout(width, height) {
            var y = 0
            rows.forEach { row ->
                row.placeRelative(0, y)
                y += row.height
            }
            separators.forEachIndexed { index, separator -> separator.place(0, boundaryY[index]) }
        }
    }
}

/** A one-pixel hairline, inset from the leading edge. */
@Composable
private fun SectionSeparator(startInsetPx: Int, color: Color) {
    Spacer(
        Modifier.drawBehind {
            val ltr = layoutDirection == LayoutDirection.Ltr
            val startX = if (ltr) startInsetPx.toFloat() else 0f
            val endX = if (ltr) size.width else size.width - startInsetPx
            drawLine(color = color, start = Offset(startX, 0.5f), end = Offset(endX, 0.5f), strokeWidth = 0f)
        },
    )
}

/** Trailing accessories a [GroupedRow] can show. */
enum class RowAccessory { None, Chevron, Checkmark }

/**
 * A UITableViewCell for inset-grouped lists.
 *
 * - [icon]: usually an [IconTile]; shifts the separator inset to the text.
 * - [value]: secondary trailing text ("On", "Connected", "240 × 240").
 * - [trailing]: custom trailing content (switch, spinner, badge) shown before the accessory.
 * - Rows with [onClick] highlight while pressed like UIKit cells.
 * - Rows with [onToggle] are a single accessible switch (see [SwitchRow]).
 */
@Composable
fun GroupedRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    subtitleColor: Color = AppleTheme.colors.secondaryLabel,
    icon: (@Composable () -> Unit)? = null,
    titleColor: Color = AppleTheme.colors.label,
    value: String? = null,
    valueColor: Color = AppleTheme.colors.secondaryLabel,
    accessory: RowAccessory = RowAccessory.None,
    trailing: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    onClickLabel: String? = null,
    role: Role? = Role.Button,
    onClick: (() -> Unit)? = null,
    toggleValue: Boolean = false,
    onToggle: ((Boolean) -> Unit)? = null,
    interactionSource: MutableInteractionSource? = null,
) {
    val colors = AppleTheme.colors
    val typography = AppleTheme.typography
    val ownInteraction = remember { MutableInteractionSource() }
    val interaction = interactionSource ?: ownInteraction
    val pressed by interaction.collectIsPressedAsState()
    // Switch rows don't highlight (UIKit); tappable rows flash grey.
    val highlighted = pressed && onClick != null && onToggle == null
    val highlight by animateColorAsState(
        targetValue = if (highlighted) colors.rowHighlight else colors.rowHighlight.copy(alpha = 0f),
        animationSpec = tween(durationMillis = if (highlighted) 0 else 350),
        label = "rowHighlight",
    )
    val interactive = when {
        onToggle != null -> Modifier.toggleable(
            value = toggleValue,
            interactionSource = interaction,
            indication = null,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = onToggle,
        )
        onClick != null -> Modifier.clickable(
            interactionSource = interaction,
            indication = null,
            enabled = enabled,
            onClickLabel = onClickLabel,
            role = role,
            onClick = onClick,
        )
        else -> Modifier.semantics(mergeDescendants = true) {}
    }
    Row(
        modifier
            .layoutId(SeparatorInset(if (icon != null) RowTextInsetWithIcon else RowTextInset))
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .background(highlight)
            .then(interactive)
            .padding(start = 16.dp, end = if (accessory == RowAccessory.Chevron) 14.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            icon()
            Spacer(Modifier.width(15.dp))
        }
        Column(
            Modifier
                .weight(1f)
                .padding(vertical = if (subtitle != null) 9.dp else 11.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            AppleText(
                text = title,
                style = typography.body,
                color = if (enabled) titleColor else colors.tertiaryLabel,
            )
            if (subtitle != null) {
                AppleText(
                    text = subtitle,
                    style = typography.footnote,
                    color = subtitleColor,
                    modifier = Modifier.padding(top = 1.dp),
                )
            }
        }
        if (value != null) {
            AppleText(
                text = value,
                style = typography.body,
                color = valueColor,
                maxLines = 1,
                textAlign = TextAlign.End,
                modifier = Modifier
                    .padding(start = 12.dp)
                    .widthIn(max = 210.dp),
            )
        }
        if (trailing != null) {
            Box(Modifier.padding(start = 10.dp), contentAlignment = Alignment.Center) { trailing() }
        }
        when (accessory) {
            RowAccessory.Chevron -> SymbolIcon(
                symbol = Symbols.ChevronRight,
                contentDescription = null,
                tint = colors.tertiaryLabel,
                size = 17.dp,
                modifier = Modifier.padding(start = 6.dp),
            )
            RowAccessory.Checkmark -> SymbolIcon(
                symbol = Symbols.Checkmark,
                contentDescription = null,
                tint = colors.tint,
                size = 19.dp,
                modifier = Modifier.padding(start = 10.dp),
            )
            RowAccessory.None -> Unit
        }
    }
}

/**
 * A row with a trailing [IOSSwitch]. The row itself is the toggle (announced as
 * "Title, switch, on/off"); the switch is a visual that shares the row's press state.
 */
@Composable
fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    value: String? = null,
) {
    val haptics = LocalAppHaptics.current
    val interaction = remember { MutableInteractionSource() }
    GroupedRow(
        title = title,
        subtitle = subtitle,
        icon = icon,
        value = value,
        enabled = enabled,
        modifier = modifier,
        toggleValue = checked,
        onToggle = { value ->
            haptics.toggle(value)
            onCheckedChange(value)
        },
        interactionSource = interaction,
        trailing = {
            IOSSwitch(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled,
                interactionSource = interaction,
            )
        },
    )
}

/** A tinted action row ("Resync Now", "Forget This Device"). */
@Composable
fun ActionRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = AppleTheme.colors.tint,
    enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
) {
    GroupedRow(
        title = title,
        titleColor = color,
        enabled = enabled,
        trailing = trailing,
        onClick = onClick,
        modifier = modifier,
    )
}

/** Convenience for a Settings-style row icon: `icon = tileIcon(Symbols.BellFill, colors.systemRed)`. */
fun tileIcon(symbol: ImageVector, background: Color): @Composable () -> Unit = {
    IconTile(symbol = symbol, background = background)
}

/** One option of an inline single-choice list (checkmark on the selected row). */
@Composable
fun CheckmarkRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
    icon: (@Composable () -> Unit)? = null,
) {
    GroupedRow(
        title = title,
        subtitle = subtitle,
        icon = icon,
        accessory = if (selected) RowAccessory.Checkmark else RowAccessory.None,
        enabled = enabled,
        role = Role.RadioButton,
        onClick = onClick,
        modifier = modifier.semantics { this.selected = selected },
    )
}
