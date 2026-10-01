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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.havi.musiclink.ui.icons.Symbols
import com.havi.musiclink.ui.theme.AppleShapes
import com.havi.musiclink.ui.theme.AppleTheme
import java.util.Locale

/** Leading inset of the hairline separator above a row (iOS aligns it with the row's text). */
@Immutable
data class SeparatorInset(val start: Dp)

/** Row text starts here when the row has a 29 dp icon tile: 16 + 29 + 15. */
val RowTextInsetWithIcon = 60.dp
val RowTextInset = 16.dp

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
            .padding(horizontal = 16.dp)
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

@Immutable
private data class SeparatorLine(val y: Int, val startInset: Int)

/** The rounded card: stacks rows vertically and draws separators between them. */
@Composable
private fun SectionCard(content: @Composable () -> Unit) {
    val colors = AppleTheme.colors
    val separatorColor = colors.separator
    var separators by remember { mutableStateOf(emptyList<SeparatorLine>()) }
    Layout(
        content = content,
        modifier = Modifier
            .fillMaxWidth()
            .clip(AppleShapes.groupedSection)
            .background(colors.secondarySystemGroupedBackground)
            .drawWithContent {
                drawContent()
                for (line in separators) {
                    val y = line.y + 0.5f
                    val (startX, endX) = if (layoutDirection == LayoutDirection.Ltr) {
                        line.startInset.toFloat() to size.width
                    } else {
                        0f to size.width - line.startInset
                    }
                    drawLine(
                        color = separatorColor,
                        start = Offset(startX, y),
                        end = Offset(endX, y),
                        strokeWidth = 0f, // hairline: one physical pixel
                    )
                }
            },
    ) { measurables, constraints ->
        val rowConstraints = constraints.copy(minHeight = 0)
        val placeables = measurables.map { it.measure(rowConstraints) }
        val defaultInset = RowTextInset.roundToPx()
        val lines = ArrayList<SeparatorLine>(placeables.size)
        var height = 0
        placeables.forEachIndexed { index, placeable ->
            if (index > 0 && placeable.height > 0) {
                val inset = (measurables[index].layoutId as? SeparatorInset)?.start?.roundToPx() ?: defaultInset
                lines += SeparatorLine(height, inset)
            }
            height += placeable.height
        }
        separators = lines
        layout(constraints.maxWidth, height) {
            var y = 0
            placeables.forEach { placeable ->
                placeable.placeRelative(0, y)
                y += placeable.height
            }
        }
    }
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
 */
@Composable
fun GroupedRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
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
) {
    val colors = AppleTheme.colors
    val typography = AppleTheme.typography
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val highlight by animateColorAsState(
        targetValue = if (pressed) colors.rowHighlight else colors.rowHighlight.copy(alpha = 0f),
        animationSpec = tween(durationMillis = if (pressed) 0 else 350),
        label = "rowHighlight",
    )
    val clickable = if (onClick != null) {
        Modifier.clickable(
            interactionSource = interaction,
            indication = null,
            enabled = enabled,
            onClickLabel = onClickLabel,
            role = role,
            onClick = onClick,
        )
    } else {
        Modifier.semantics(mergeDescendants = true) {}
    }
    Row(
        modifier
            .layoutId(SeparatorInset(if (icon != null) RowTextInsetWithIcon else RowTextInset))
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .background(highlight)
            .then(clickable)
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
                    color = colors.secondaryLabel,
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
                tint = colors.systemBlue,
                size = 19.dp,
                modifier = Modifier.padding(start = 10.dp),
            )
            RowAccessory.None -> Unit
        }
    }
}

/** A row with a trailing [IOSSwitch]; the whole row is announced as one switch. */
@Composable
fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
) {
    GroupedRow(
        title = title,
        subtitle = subtitle,
        icon = icon,
        enabled = enabled,
        modifier = modifier,
        trailing = {
            IOSSwitch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
        },
    )
}

/** A tinted action row ("Resync Now", "Forget This Device"). */
@Composable
fun ActionRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = AppleTheme.colors.systemBlue,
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
) {
    GroupedRow(
        title = title,
        subtitle = subtitle,
        accessory = if (selected) RowAccessory.Checkmark else RowAccessory.None,
        enabled = enabled,
        role = Role.RadioButton,
        onClick = onClick,
        modifier = modifier.semantics { this.selected = selected },
    )
}
