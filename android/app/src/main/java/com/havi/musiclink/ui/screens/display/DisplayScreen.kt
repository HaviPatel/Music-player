package com.havi.musiclink.ui.screens.display

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.havi.musiclink.R
import com.havi.musiclink.core.lyrics.LyricsNudge
import com.havi.musiclink.core.model.ConnectionState
import com.havi.musiclink.core.model.DisplayMode
import com.havi.musiclink.core.model.DisplaySettings
import com.havi.musiclink.ui.LocalMusicLink
import com.havi.musiclink.ui.components.ActionRow
import com.havi.musiclink.ui.components.AlertAction
import com.havi.musiclink.ui.components.AlertActionStyle
import com.havi.musiclink.ui.components.AppleText
import com.havi.musiclink.ui.components.CheckmarkRow
import com.havi.musiclink.ui.components.GroupedRow
import com.havi.musiclink.ui.components.GroupedSection
import com.havi.musiclink.ui.components.IOSAlertDialog
import com.havi.musiclink.ui.components.IOSSegmentedControl
import com.havi.musiclink.ui.components.IOSSlider
import com.havi.musiclink.ui.components.LargeTitleScaffold
import com.havi.musiclink.ui.components.SeparatorInset
import com.havi.musiclink.ui.components.SwitchRow
import com.havi.musiclink.ui.components.SymbolIcon
import com.havi.musiclink.ui.components.TintedCapsuleButton
import com.havi.musiclink.ui.icons.Symbols
import com.havi.musiclink.ui.theme.AppleShapes
import com.havi.musiclink.ui.theme.AppleTheme
import com.havi.musiclink.ui.theme.LocalAppHaptics
import java.util.Locale
import kotlin.math.roundToInt

/** The four `rotation` values (PROTOCOL.md §9.2) in the order they're listed. */
private val Orientations = listOf(0, 1, 2, 3)

/**
 * Display: the ESP32 screen's settings, like the firmware's Serial menu but with sliders.
 * Every change is sent as you make it ([com.havi.musiclink.core.MusicLinkFacade.updateDisplay],
 * which coalesces drags) and the device stores it, so there's nothing to save. When the device
 * isn't connected or its firmware predates display settings, the controls show the defaults,
 * greyed out, with a note explaining why.
 */
@Composable
fun DisplayScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    backTitle: String? = null,
) {
    val musicLink = LocalMusicLink.current
    val display by musicLink.display.collectAsStateWithLifecycle()
    val connection by musicLink.connection.collectAsStateWithLifecycle()
    val nowPlaying by musicLink.nowPlaying.collectAsStateWithLifecycle()
    val settings by musicLink.settings.collectAsStateWithLifecycle()
    val memory by musicLink.displayMemory.collectAsStateWithLifecycle()
    val pictures by musicLink.pictures.collectAsStateWithLifecycle()
    val shows by musicLink.deviceShows.collectAsStateWithLifecycle()
    val lyricsNudge by musicLink.lyricsNudge.collectAsStateWithLifecycle()
    val pickPicture = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) musicLink.addPicture(uri)
    }
    val haptics = LocalAppHaptics.current
    val colors = AppleTheme.colors

    val live = display
    val enabled = live != null
    val shown = live ?: DisplaySettings()
    val update: ((DisplaySettings) -> DisplaySettings) -> Unit = { transform ->
        if (enabled) musicLink.updateDisplay(transform)
    }

    val connected = connection as? ConnectionState.Connected
    // §14.2: only firmware that can switch itself off gets the button.
    val canTurnOff = connected?.info?.supportsPowerOff == true
    var confirmOff by remember { mutableStateOf(false) }
    val unavailableNote = when {
        enabled -> null
        connected != null && !connected.info.supportsDisplaySettings ->
            stringResource(R.string.display_unavailable_firmware)
        connected != null -> stringResource(R.string.display_unavailable_waiting)
        else -> stringResource(R.string.display_unavailable_disconnected)
    }

    LargeTitleScaffold(
        title = stringResource(R.string.display_title),
        largeTitle = false,
        backTitle = backTitle,
        onBack = onBack,
        modifier = modifier,
    ) {
        item(key = "mockup") {
            ScreenMockup(
                settings = shown,
                title = nowPlaying?.title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.display_mock_title),
                artist = nowPlaying?.artist?.takeIf { it.isNotBlank() } ?: stringResource(R.string.display_mock_artist),
                artwork = nowPlaying?.artwork,
                contentDescription = stringResource(R.string.display_mock_description),
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        if (unavailableNote != null) {
            item(key = "unavailable") {
                AppleText(
                    text = unavailableNote,
                    style = AppleTheme.typography.footnote,
                    color = colors.secondaryLabel,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 32.dp, vertical = 4.dp),
                )
            }
        }
        item(key = "mode") {
            GroupedSection(
                header = stringResource(R.string.display_mode_header),
                footer = when {
                    shown.mode == DisplayMode.LYRICS && !settings.sendLyrics ->
                        stringResource(R.string.display_mode_footer_lyrics_off)
                    shown.mode == DisplayMode.LYRICS -> stringResource(R.string.display_mode_footer_lyrics)
                    shown.mode == DisplayMode.NOW_PLAYING && settings.autoMode && settings.sendLyrics &&
                        connected?.info?.supportsLyrics == true ->
                        stringResource(R.string.display_mode_footer_now_playing_auto)
                    shown.mode == DisplayMode.EYES -> stringResource(R.string.display_mode_footer_eyes)
                    shown.mode == DisplayMode.PICTURE -> stringResource(R.string.display_mode_footer_picture)
                    connected?.info?.twoModes == true -> stringResource(R.string.display_mode_footer_two_modes)
                    else -> stringResource(R.string.display_mode_footer_now_playing)
                },
            ) {
                // What the device offers (Eyes and Picture only where it has them, v1.9 two-mode
                // displays only Now Playing and Picture), plus whatever it shows now.
                val offered = connected?.info?.displayModes
                    ?: listOf(DisplayMode.NOW_PLAYING, DisplayMode.LYRICS)
                val modes = DisplayMode.entries.filter { it in offered || it == shown.mode }
                Box(
                    Modifier
                        .layoutId(SeparatorInset(16.dp))
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    IOSSegmentedControl(
                        segments = modes.map { mode ->
                            stringResource(
                                when (mode) {
                                    DisplayMode.NOW_PLAYING -> R.string.display_mode_now_playing
                                    DisplayMode.LYRICS -> R.string.display_mode_lyrics
                                    DisplayMode.EYES -> R.string.display_mode_eyes
                                    DisplayMode.PICTURE -> R.string.display_mode_picture
                                },
                            )
                        },
                        selectedIndex = modes.indexOf(shown.mode).coerceAtLeast(0),
                        // A pick (even of the mode already showing) says what the user wants:
                        // Lyrics lets it switch to Album and back by itself, Album or Eyes holds.
                        onSelect = { index -> if (enabled) musicLink.selectDisplayMode(modes[index]) },
                        enabled = enabled,
                        reselect = true,
                    )
                }
            }
        }
        // The current song's lyrics timing, while it has synced lyrics and the display shows lyrics.
        val nudge = lyricsNudge
        if (nudge != null && shown.mode == DisplayMode.LYRICS && settings.sendLyrics) {
            item(key = "lyricsTiming") {
                GroupedSection(
                    header = stringResource(R.string.display_lyrics_timing_header),
                    footer = stringResource(R.string.display_lyrics_timing_footer),
                ) {
                    LyricsTimingRow(
                        nudgeMs = nudge,
                        enabled = enabled,
                        onNudge = { delta -> musicLink.nudgeLyrics(delta) },
                    )
                    if (nudge != 0) {
                        ActionRow(
                            title = stringResource(R.string.display_lyrics_timing_reset),
                            enabled = enabled,
                            onClick = { musicLink.resetLyricsNudge() },
                        )
                    }
                }
            }
        }
        if (connected?.info?.canShowPictures == true && shown.mode == DisplayMode.PICTURE) {
            item(key = "pictures") {
                PictureSection(
                    state = pictures,
                    shows = shows,
                    enabled = enabled,
                    onAdd = { pickPicture.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    onChoose = musicLink::choosePicture,
                    onDelete = musicLink::deleteShow,
                    onSongArt = musicLink::setSongArt,
                )
            }
        }
        item(key = "orientation") {
            GroupedSection(header = stringResource(R.string.display_orientation_header)) {
                Orientations.forEach { rotation ->
                    CheckmarkRow(
                        title = stringResource(orientationTitle(rotation)),
                        selected = shown.rotation == rotation,
                        enabled = enabled,
                        icon = { OrientationGlyph(rotation = rotation, enabled = enabled) },
                        onClick = {
                            if (shown.rotation != rotation) haptics.selection()
                            update { it.copy(rotation = rotation) }
                        },
                    )
                }
            }
        }
        item(key = "options") {
            GroupedSection(footer = stringResource(R.string.display_options_footer)) {
                SwitchRow(
                    title = stringResource(R.string.display_landscape_lyrics),
                    checked = shown.landscapeLyrics,
                    enabled = enabled,
                    onCheckedChange = { on -> update { it.copy(landscapeLyrics = on) } },
                )
                SwitchRow(
                    title = stringResource(R.string.display_show_progress),
                    checked = shown.showProgress,
                    enabled = enabled,
                    onCheckedChange = { on -> update { it.copy(showProgress = on) } },
                )
            }
        }
        item(key = "brightness") {
            GroupedSection(header = stringResource(R.string.display_brightness_header)) {
                val brightnessText = percentText(shown.brightness / 255f)
                Row(
                    Modifier
                        .layoutId(SeparatorInset(16.dp))
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SymbolIcon(
                        symbol = Symbols.SunMinFill,
                        contentDescription = null,
                        tint = colors.secondaryLabel,
                        size = 17.dp,
                    )
                    Spacer(Modifier.width(10.dp))
                    IOSSlider(
                        value = shown.brightness.toFloat(),
                        onValueChange = { value ->
                            val brightness = value.roundToInt().coerceIn(0, 255)
                            update { it.copy(brightness = brightness) }  // (unchanged values are skipped there)
                        },
                        valueRange = 0f..255f,
                        contentDescription = stringResource(R.string.display_brightness_header),
                        stateText = brightnessText,
                        enabled = enabled,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(10.dp))
                    SymbolIcon(
                        symbol = Symbols.SunMaxFill,
                        contentDescription = null,
                        tint = colors.secondaryLabel,
                        size = 22.dp,
                    )
                }
            }
        }
        item(key = "color") {
            GroupedSection(
                header = stringResource(R.string.display_color_header),
                footer = stringResource(R.string.display_color_footer),
            ) {
                TuningSlider(
                    title = stringResource(R.string.display_contrast),
                    valueText = decimalText(shown.contrast),
                    value = shown.contrast,
                    valueRange = 0.5f..2f,
                    enabled = enabled,
                    onValueChange = { value -> update { it.copy(contrast = value) } },
                )
                TuningSlider(
                    title = stringResource(R.string.display_black_level),
                    valueText = decimalText(shown.blackLevel),
                    value = shown.blackLevel,
                    valueRange = 0f..0.3f,
                    enabled = enabled,
                    onValueChange = { value -> update { it.copy(blackLevel = value) } },
                )
                TuningSlider(
                    title = stringResource(R.string.display_gamma),
                    valueText = decimalText(shown.gamma),
                    value = shown.gamma,
                    valueRange = 0.5f..2f,
                    enabled = enabled,
                    onValueChange = { value -> update { it.copy(gamma = value) } },
                )
                TuningSlider(
                    title = stringResource(R.string.display_saturation),
                    valueText = percentText(shown.saturation),
                    value = shown.saturation,
                    valueRange = 0f..2f,
                    enabled = enabled,
                    onValueChange = { value -> update { it.copy(saturation = value) } },
                )
            }
        }
        item(key = "reset") {
            val defaults = DisplaySettings()
            val isDefault = shown.brightness == defaults.brightness &&
                shown.contrast == defaults.contrast &&
                shown.blackLevel == defaults.blackLevel &&
                shown.gamma == defaults.gamma &&
                shown.saturation == defaults.saturation
            GroupedSection(footer = stringResource(R.string.display_saved_footer)) {
                ActionRow(
                    title = stringResource(R.string.display_reset),
                    enabled = enabled && !isDefault,
                    onClick = {
                        haptics.success()
                        update {
                            it.copy(
                                brightness = defaults.brightness,
                                contrast = defaults.contrast,
                                blackLevel = defaults.blackLevel,
                                gamma = defaults.gamma,
                                saturation = defaults.saturation,
                            )
                        }
                    },
                )
            }
        }
        memory?.let { mem ->
            item(key = "memory") {
                GroupedSection(
                    header = stringResource(R.string.display_memory_header),
                    footer = when {
                        mem.recovered -> stringResource(R.string.display_memory_footer_recovered)
                        shown.mode == DisplayMode.LYRICS && !mem.lyricsStripReady ->
                            stringResource(R.string.display_memory_footer_no_strip)
                        mem.largestBlock * 2 < mem.freeBytes ->
                            stringResource(R.string.display_memory_footer_pieces)
                        else -> stringResource(R.string.display_memory_footer)
                    },
                ) {
                    GroupedRow(title = stringResource(R.string.display_memory_free), value = kbText(mem.freeBytes))
                    GroupedRow(title = stringResource(R.string.display_memory_largest), value = kbText(mem.largestBlock))
                    GroupedRow(title = stringResource(R.string.display_memory_lowest), value = kbText(mem.lowestFree))
                }
            }
        }
        if (canTurnOff) {
            item(key = "power") {
                GroupedSection(footer = stringResource(R.string.display_turn_off_footer)) {
                    ActionRow(
                        title = stringResource(R.string.display_turn_off),
                        color = colors.systemRed,
                        onClick = { confirmOff = true },
                    )
                }
            }
        }
    }

    IOSAlertDialog(
        visible = confirmOff && canTurnOff,
        title = stringResource(R.string.display_turn_off_title),
        message = stringResource(R.string.display_turn_off_message),
        onDismissRequest = { confirmOff = false },
        actions = listOf(
            AlertAction(stringResource(R.string.common_cancel), AlertActionStyle.Cancel) { confirmOff = false },
            AlertAction(stringResource(R.string.display_turn_off_confirm), AlertActionStyle.Destructive) {
                confirmOff = false
                haptics.success()
                musicLink.turnOffDisplay()
            },
        ),
    )
}

/**
 * "Earlier  [−0.5 s]  Later": moves this song's lyrics by half a second a tap (saved per song).
 * Positive = the lyrics show later (they were ahead of the voice).
 */
@Composable
private fun LyricsTimingRow(nudgeMs: Int, enabled: Boolean, onNudge: (Int) -> Unit) {
    val colors = AppleTheme.colors
    Row(
        Modifier
            .layoutId(SeparatorInset(16.dp))
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TintedCapsuleButton(
            text = stringResource(R.string.display_lyrics_timing_earlier),
            onClick = { onNudge(-LyricsNudge.STEP_MS) },
            enabled = enabled && nudgeMs > -LyricsNudge.MAX_MS,
        )
        AppleText(
            text = LyricsNudge.label(nudgeMs),
            color = if (nudgeMs == 0) colors.secondaryLabel else colors.label,
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        TintedCapsuleButton(
            text = stringResource(R.string.display_lyrics_timing_later),
            onClick = { onNudge(LyricsNudge.STEP_MS) },
            enabled = enabled && nudgeMs < LyricsNudge.MAX_MS,
        )
    }
}

/**
 * A colour-tuning row: name and current value on top, the slider underneath. Values are
 * rounded to hundredths, so a drag only sends changes you could actually see.
 */
@Composable
private fun TuningSlider(
    title: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    onValueChange: (Float) -> Unit,
) {
    val colors = AppleTheme.colors
    Column(
        Modifier
            .layoutId(SeparatorInset(16.dp))
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 11.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AppleText(
                text = title,
                color = if (enabled) colors.label else colors.tertiaryLabel,
                modifier = Modifier.weight(1f),
            )
            AppleText(text = valueText, color = colors.secondaryLabel, maxLines = 1)
        }
        IOSSlider(
            value = value,
            onValueChange = { raw ->
                // every value goes on: the link skips unchanged ones against the current setting
                // (comparing with `value` here would drop a report made before the redraw)
                onValueChange((raw * 100f).roundToInt() / 100f)
            },
            valueRange = valueRange,
            contentDescription = title,
            stateText = valueText,
            enabled = enabled,
        )
    }
}

/**
 * A 29 dp tile with the module drawn the way it's held for [rotation]: a little screen with its
 * pin header, turned a quarter turn per step (matching the mock-up above).
 */
@Composable
private fun OrientationGlyph(rotation: Int, enabled: Boolean) {
    val colors = AppleTheme.colors
    val tile = if (enabled) colors.systemIndigo else colors.systemGray3
    Box(
        Modifier
            .size(29.dp)
            .background(tile, AppleShapes.iconTile),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(29.dp)) {
            val bodyWidth = 12.dp.toPx()
            val bodyHeight = 17.dp.toPx()
            val stroke = 1.5.dp.toPx()
            rotate(degrees = rotation * 90f) {
                val left = (size.width - bodyWidth) / 2f
                val top = (size.height - bodyHeight) / 2f
                drawRoundRect(
                    color = Color.White,
                    topLeft = Offset(left, top),
                    size = Size(bodyWidth, bodyHeight),
                    cornerRadius = CornerRadius(2.5.dp.toPx()),
                )
                // The screen, inset in the white body.
                drawRect(
                    color = tile,
                    topLeft = Offset(left + stroke, top + stroke),
                    size = Size(bodyWidth - stroke * 2, bodyHeight - stroke * 4),
                )
                // Its "top" line of content, so upside-down reads as upside-down.
                drawRect(
                    color = Color.White,
                    topLeft = Offset(left + stroke * 2, top + stroke * 2),
                    size = Size(bodyWidth - stroke * 4, stroke),
                )
            }
        }
    }
}

private fun orientationTitle(rotation: Int): Int = when (rotation) {
    1 -> R.string.display_orientation_landscape
    2 -> R.string.display_orientation_portrait_flipped
    3 -> R.string.display_orientation_landscape_flipped
    else -> R.string.display_orientation_portrait
}

@Composable
private fun percentText(fraction: Float): String =
    stringResource(R.string.display_percent_value, (fraction * 100f).roundToInt())

@Composable
private fun kbText(bytes: Long): String = stringResource(R.string.display_memory_kb, ((bytes + 512) / 1024).toInt())

private fun decimalText(value: Float): String = String.format(Locale.getDefault(), "%.2f", value)
