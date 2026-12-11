package com.havi.musiclink.ui.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.havi.musiclink.BuildConfig
import com.havi.musiclink.R
import com.havi.musiclink.core.model.AppUpdateState
import com.havi.musiclink.core.model.ArtFormat
import com.havi.musiclink.core.model.ArtQuality
import com.havi.musiclink.core.model.ConnectionState
import com.havi.musiclink.core.model.DeviceInfo
import com.havi.musiclink.core.model.LyricsStatus
import com.havi.musiclink.core.model.SourceFilter
import com.havi.musiclink.ui.LocalMusicLink
import com.havi.musiclink.ui.components.ActionRow
import com.havi.musiclink.ui.components.IOSActivityIndicator
import com.havi.musiclink.ui.components.AppleText
import com.havi.musiclink.ui.components.CheckmarkRow
import com.havi.musiclink.ui.components.GroupedRow
import com.havi.musiclink.ui.components.GroupedSection
import com.havi.musiclink.ui.components.LargeTitleScaffold
import com.havi.musiclink.ui.components.RowAccessory
import com.havi.musiclink.ui.components.SwitchRow
import com.havi.musiclink.ui.components.SymbolIcon
import com.havi.musiclink.ui.components.tileIcon
import com.havi.musiclink.ui.icons.Symbols
import com.havi.musiclink.ui.screens.devices.artFormatLabel
import com.havi.musiclink.ui.system.RestrictedSettingsMayApply
import com.havi.musiclink.ui.system.rememberSystemActions
import com.havi.musiclink.ui.theme.AppleTheme
import com.havi.musiclink.ui.theme.LocalAppHaptics

/** Protocol version this app speaks (docs/PROTOCOL.md). */
private const val ProtocolVersion = 1

@Composable
fun SettingsScreen(
    onShowDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
    onShowDisplay: () -> Unit = {},
) {
    val musicLink = LocalMusicLink.current
    val settings by musicLink.settings.collectAsStateWithLifecycle()
    val connection by musicLink.connection.collectAsStateWithLifecycle()
    val permissions by musicLink.permissions.collectAsStateWithLifecycle()
    val lyrics by musicLink.lyrics.collectAsStateWithLifecycle()
    val appUpdate by musicLink.appUpdate.collectAsStateWithLifecycle()
    val aiLyrics by musicLink.aiLyrics.collectAsStateWithLifecycle()
    val systemActions = rememberSystemActions()
    val haptics = LocalAppHaptics.current
    val colors = AppleTheme.colors
    var showAcknowledgements by rememberSaveable { mutableStateOf(false) }

    val deviceInfo = (connection as? ConnectionState.Connected)?.info
    val isConnected = connection is ConnectionState.Connected

    LargeTitleScaffold(title = stringResource(R.string.settings_title), modifier = modifier) {
        if (appUpdate.wantsAttention()) {
            item(key = "app-update") { AppUpdateSection(appUpdate, onInstall = musicLink::installAppUpdate) }
        }
        item(key = "source") {
            GroupedSection(
                header = stringResource(R.string.settings_source_header),
                footer = stringResource(R.string.settings_source_footer),
            ) {
                SourceFilter.entries.forEach { filter ->
                    CheckmarkRow(
                        title = stringResource(
                            when (filter) {
                                SourceFilter.APPLE_MUSIC -> R.string.settings_source_apple_music
                                SourceFilter.ANY_PLAYER -> R.string.settings_source_any
                            },
                        ),
                        selected = settings.sourceFilter == filter,
                        onClick = {
                            if (settings.sourceFilter != filter) haptics.selection()
                            musicLink.updateSettings { it.copy(sourceFilter = filter) }
                        },
                    )
                }
            }
        }
        item(key = "artwork") {
            GroupedSection(
                header = stringResource(R.string.settings_artwork_header),
                footer = artworkFooter(deviceInfo) + " " + stringResource(R.string.settings_lyrics_footer),
            ) {
                SwitchRow(
                    title = stringResource(R.string.settings_send_artwork),
                    checked = settings.sendArtwork,
                    onCheckedChange = { enabled -> musicLink.updateSettings { it.copy(sendArtwork = enabled) } },
                    icon = tileIcon(Symbols.Photo, colors.systemOrange),
                )
                SwitchRow(
                    title = stringResource(R.string.settings_lyrics),
                    checked = settings.sendLyrics,
                    onCheckedChange = { enabled -> musicLink.updateSettings { it.copy(sendLyrics = enabled) } },
                    icon = tileIcon(Symbols.LyricsBubble, colors.systemPurple),
                    value = if (settings.sendLyrics) lyricsStatusText(lyrics) else null,
                )
            }
        }
        if (settings.sendLyrics) {
            item(key = "ai-lyrics") { AiLyricsSection(settings, aiLyrics, musicLink) }
        }
        if (settings.sendArtwork) {
            item(key = "quality") {
                GroupedSection(
                    header = stringResource(R.string.settings_quality_header),
                    footer = qualityFooter(deviceInfo),
                ) {
                    ArtQuality.entries.forEach { quality ->
                        CheckmarkRow(
                            title = stringResource(quality.titleRes()),
                            subtitle = qualitySubtitle(quality),
                            selected = settings.artQuality == quality,
                            onClick = {
                                if (settings.artQuality != quality) haptics.selection()
                                musicLink.updateSettings { it.copy(artQuality = quality) }
                            },
                        )
                    }
                }
            }
        }
        item(key = "connection") {
            GroupedSection(
                header = stringResource(R.string.settings_connection_header),
                footer = stringResource(R.string.settings_connection_footer),
            ) {
                SwitchRow(
                    title = stringResource(R.string.settings_auto_reconnect),
                    checked = settings.autoReconnect,
                    onCheckedChange = { enabled -> musicLink.updateSettings { it.copy(autoReconnect = enabled) } },
                    icon = tileIcon(Symbols.AntennaRadiowaves, colors.systemGreen),
                )
                SwitchRow(
                    title = stringResource(R.string.settings_start_on_boot),
                    checked = settings.startOnBoot,
                    onCheckedChange = { enabled -> musicLink.updateSettings { it.copy(startOnBoot = enabled) } },
                    icon = tileIcon(Symbols.Power, colors.systemGray),
                )
                ActionRow(
                    title = stringResource(R.string.settings_resync),
                    enabled = isConnected,
                    onClick = {
                        haptics.success()
                        musicLink.resync()
                    },
                )
            }
        }
        item(key = "permissions") {
            val restrictedHint = RestrictedSettingsMayApply && !permissions.notificationAccess
            GroupedSection(
                header = stringResource(R.string.settings_permissions_header),
                footer = stringResource(
                    if (restrictedHint) R.string.permissions_restricted_hint else R.string.settings_permissions_footer,
                ),
            ) {
                PermissionStatusRow(
                    title = stringResource(R.string.permission_notification_access),
                    granted = permissions.notificationAccess,
                    icon = tileIcon(Symbols.MusicNote, colors.accent),
                    onClick = systemActions::openNotificationAccessSettings,
                )
                PermissionStatusRow(
                    title = stringResource(R.string.permission_bluetooth),
                    granted = permissions.bluetoothPermissions,
                    icon = tileIcon(Symbols.Bluetooth, colors.systemBlue),
                    onClick = systemActions::requestBluetoothPermissions,
                )
                PermissionStatusRow(
                    title = stringResource(R.string.permission_bluetooth_on),
                    granted = permissions.bluetoothEnabled,
                    icon = tileIcon(Symbols.AntennaRadiowaves, colors.systemBlue),
                    onClick = systemActions::requestEnableBluetooth,
                )
                PermissionStatusRow(
                    title = stringResource(R.string.permission_notifications),
                    granted = permissions.postNotifications,
                    icon = tileIcon(Symbols.BellFill, colors.systemRed),
                    onClick = systemActions::requestPostNotifications,
                )
                PermissionStatusRow(
                    title = stringResource(R.string.permission_battery),
                    granted = permissions.batteryOptimizationIgnored,
                    icon = tileIcon(Symbols.Battery100, colors.systemGreen),
                    onClick = { systemActions.requestIgnoreBatteryOptimizations(permissions.batteryOptimizationIgnored) },
                )
                if (restrictedHint) {
                    ActionRow(
                        title = stringResource(R.string.permissions_open_app_info),
                        onClick = systemActions::openAppDetails,
                    )
                }
            }
        }
        item(key = "app") {
            GroupedSection {
                GroupedRow(
                    title = stringResource(R.string.display_title),
                    icon = tileIcon(Symbols.Display, colors.systemBlue),
                    accessory = RowAccessory.Chevron,
                    onClick = onShowDisplay,
                )
                GroupedRow(
                    title = stringResource(R.string.settings_diagnostics),
                    icon = tileIcon(Symbols.Cpu, colors.systemGray),
                    accessory = RowAccessory.Chevron,
                    onClick = onShowDiagnostics,
                )
                SwitchRow(
                    title = stringResource(R.string.settings_haptics),
                    checked = settings.haptics,
                    onCheckedChange = { enabled -> musicLink.updateSettings { it.copy(haptics = enabled) } },
                    icon = tileIcon(Symbols.Waveform, colors.systemPink),
                )
            }
        }
        item(key = "about") {
            GroupedSection(
                header = stringResource(R.string.settings_about_header),
                footer = stringResource(R.string.settings_about_footer),
            ) {
                GroupedRow(title = stringResource(R.string.settings_version), value = BuildConfig.VERSION_NAME)
                ActionRow(
                    title = stringResource(R.string.app_update_check),
                    onClick = musicLink::checkAppUpdate,
                    enabled = appUpdate !is AppUpdateState.Checking,
                    trailing = if (appUpdate is AppUpdateState.Checking) {
                        { IOSActivityIndicator(size = 16.dp) }
                    } else {
                        null
                    },
                )
                appUpdateStatusText(appUpdate)?.let { status ->
                    GroupedRow(title = status, titleColor = colors.secondaryLabel)
                }
                GroupedRow(
                    title = stringResource(R.string.settings_protocol),
                    value = stringResource(R.string.common_protocol_version, ProtocolVersion),
                )
                GroupedRow(
                    title = stringResource(R.string.settings_acknowledgements),
                    accessory = RowAccessory.Chevron,
                    onClick = { showAcknowledgements = true },
                )
            }
        }
    }

    AcknowledgementsSheet(visible = showAcknowledgements, onDismissRequest = { showAcknowledgements = false })
}

/** Settings ▸ Permissions row: green check when granted, red "Off" otherwise. */
@Composable
private fun PermissionStatusRow(
    title: String,
    granted: Boolean,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
) {
    val colors = AppleTheme.colors
    GroupedRow(
        title = title,
        icon = icon,
        accessory = RowAccessory.Chevron,
        onClick = onClick,
        trailing = {
            if (granted) {
                SymbolIcon(
                    symbol = Symbols.Checkmark,
                    contentDescription = stringResource(R.string.permission_granted),
                    tint = colors.systemGreen,
                    size = 19.dp,
                )
            } else {
                AppleText(text = stringResource(R.string.settings_permission_off), color = colors.systemRed)
            }
        },
    )
}

/** Lyrics lookup for the current song, shown beside the Lyrics switch (nothing when idle). */
@Composable
private fun lyricsStatusText(status: LyricsStatus): String? = when (status) {
    LyricsStatus.SYNCED -> stringResource(R.string.settings_lyrics_synced)
    LyricsStatus.UNSYNCED -> stringResource(R.string.settings_lyrics_plain)
    LyricsStatus.CONVERTED -> stringResource(R.string.core_lyrics_romanized)
    LyricsStatus.NONE -> stringResource(R.string.settings_lyrics_not_found)
    LyricsStatus.LOADING -> stringResource(R.string.settings_lyrics_searching)
    LyricsStatus.UNKNOWN, LyricsStatus.OFF -> null
}

/** "Your ESP32 requested 240 × 240 JPEG." — or why there's nothing to say yet. */
@Composable
private fun artworkFooter(info: DeviceInfo?): String = when {
    info == null -> stringResource(R.string.settings_artwork_footer_disconnected)
    info.wantsArtwork -> stringResource(
        R.string.settings_artwork_footer_requested,
        info.artWidth,
        info.artHeight,
        artFormatLabel(info.artFormat),
    )
    else -> stringResource(R.string.settings_artwork_footer_no_display)
}

@Composable
private fun qualityFooter(info: DeviceInfo?): String =
    if (info != null && info.artFormat == ArtFormat.JPEG && info.jpegQuality in 1..100) {
        stringResource(R.string.settings_quality_footer_device, info.jpegQuality)
    } else if (info != null && info.artFormat == ArtFormat.RGB565) {
        stringResource(R.string.settings_quality_footer_rgb565)
    } else {
        stringResource(R.string.settings_quality_footer)
    }

private fun ArtQuality.titleRes(): Int = when (this) {
    ArtQuality.AUTO -> R.string.settings_quality_auto
    ArtQuality.HIGH -> R.string.settings_quality_high
    ArtQuality.BALANCED -> R.string.settings_quality_balanced
    ArtQuality.SMALL -> R.string.settings_quality_small
}

@Composable
private fun qualitySubtitle(quality: ArtQuality): String =
    if (quality == ArtQuality.AUTO) {
        stringResource(R.string.settings_quality_auto_detail)
    } else {
        stringResource(R.string.settings_quality_value, quality.jpegQuality)
    }
