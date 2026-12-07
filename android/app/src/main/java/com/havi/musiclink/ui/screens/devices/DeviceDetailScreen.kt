package com.havi.musiclink.ui.screens.devices

import android.os.SystemClock
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.havi.musiclink.R
import com.havi.musiclink.core.model.ArtFormat
import com.havi.musiclink.core.model.BleDevice
import com.havi.musiclink.core.model.ConnectionState
import com.havi.musiclink.core.model.DeviceInfo
import com.havi.musiclink.ui.LocalMusicLink
import com.havi.musiclink.ui.components.ActionRow
import com.havi.musiclink.ui.components.AlertAction
import com.havi.musiclink.ui.components.AlertActionStyle
import com.havi.musiclink.ui.components.GroupedRow
import com.havi.musiclink.ui.components.GroupedSection
import com.havi.musiclink.ui.components.IOSActivityIndicator
import com.havi.musiclink.ui.components.IOSAlertDialog
import com.havi.musiclink.ui.components.LargeTitleScaffold
import com.havi.musiclink.ui.components.RowAccessory
import com.havi.musiclink.ui.components.SignalBars
import com.havi.musiclink.ui.components.signalBarsFor
import com.havi.musiclink.ui.components.tileIcon
import com.havi.musiclink.ui.icons.Symbols
import com.havi.musiclink.ui.theme.AppleTheme
import com.havi.musiclink.ui.util.formatByteCount
import java.util.Date

/**
 * The ⓘ page for the remembered ESP32: what it asked for (INFO), live link details,
 * Connect/Disconnect and "Forget This Device".
 */
@Composable
fun DeviceDetailScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onShowDisplay: () -> Unit = {},
) {
    val musicLink = LocalMusicLink.current
    val settings by musicLink.settings.collectAsStateWithLifecycle()
    val connection by musicLink.connection.collectAsStateWithLifecycle()
    val stats by musicLink.stats.collectAsStateWithLifecycle()
    val permissions by musicLink.permissions.collectAsStateWithLifecycle()

    // Keep showing the device while this page animates away after "Forget".
    var device by remember { mutableStateOf(settings.savedDevice) }
    LaunchedEffect(settings.savedDevice) {
        val saved = settings.savedDevice
        if (saved != null) device = saved else onBack()
    }
    val shown: BleDevice = device ?: return

    var confirmForget by rememberSaveable { mutableStateOf(false) }
    val colors = AppleTheme.colors
    val none = stringResource(R.string.common_none)

    val connected = (connection as? ConnectionState.Connected)?.takeIf { it.device.address == shown.address }
    val connecting = (connection as? ConnectionState.Connecting)?.device?.address == shown.address
    val disconnectReason = (connection as? ConnectionState.Disconnected)
        ?.takeIf { it.device.address == shown.address }
        ?.reason
        ?.takeIf { it.isNotBlank() }
    val info: DeviceInfo? = connected?.info
    val bluetoothReady = permissions.bluetoothPermissions && permissions.bluetoothEnabled

    LargeTitleScaffold(
        title = shown.displayName,
        largeTitle = false,
        backTitle = stringResource(R.string.devices_title),
        onBack = onBack,
        modifier = modifier,
    ) {
        item(key = "connect") {
            GroupedSection(footer = disconnectReason) {
                when {
                    connected != null -> ActionRow(
                        title = stringResource(R.string.device_detail_disconnect),
                        onClick = musicLink::disconnect,
                    )
                    connecting -> {
                        GroupedRow(
                            title = stringResource(R.string.devices_status_connecting),
                            titleColor = colors.secondaryLabel,
                            trailing = { IOSActivityIndicator(size = 16.dp) },
                        )
                        // A user disconnect also stops the retries of an attempt in progress.
                        ActionRow(
                            title = stringResource(R.string.device_detail_cancel_connecting),
                            onClick = musicLink::disconnect,
                        )
                    }
                    else -> ActionRow(
                        title = stringResource(R.string.device_detail_connect),
                        onClick = { musicLink.connect(shown) },
                        enabled = bluetoothReady,
                    )
                }
            }
        }
        item(key = "display") {
            GroupedSection(
                footer = if (info != null && !info.supportsDisplaySettings) {
                    stringResource(R.string.display_unavailable_firmware)
                } else {
                    null
                },
            ) {
                GroupedRow(
                    title = stringResource(R.string.display_title),
                    icon = tileIcon(Symbols.Display, colors.systemBlue),
                    accessory = RowAccessory.Chevron,
                    onClick = onShowDisplay,
                )
            }
        }
        item(key = "device") {
            GroupedSection(
                header = stringResource(R.string.device_detail_device_header),
                footer = if (info == null) stringResource(R.string.device_detail_info_footer) else null,
            ) {
                GroupedRow(title = stringResource(R.string.device_detail_name), value = shown.displayName)
                GroupedRow(
                    title = stringResource(R.string.device_detail_firmware),
                    value = info?.firmwareName?.takeIf { it.isNotBlank() } ?: none,
                )
                val program = info?.buildId.orEmpty()
                if (program.isNotBlank()) {
                    GroupedRow(title = stringResource(R.string.device_detail_program), value = program)
                }
                GroupedRow(
                    title = stringResource(R.string.device_detail_protocol),
                    value = info?.let { stringResource(R.string.common_protocol_version, it.protocolVersion) } ?: none,
                )
                GroupedRow(
                    title = stringResource(R.string.device_detail_artwork),
                    value = info?.let { artworkSummary(it) } ?: none,
                )
                GroupedRow(
                    title = stringResource(R.string.device_detail_artwork_limit),
                    value = info?.takeIf { it.wantsArtwork }?.let { formatByteCount(it.maxArtBytes.toLong()) } ?: none,
                )
                GroupedRow(
                    title = stringResource(R.string.device_detail_display),
                    value = info?.let { yesNo(it.hasDisplay) } ?: none,
                )
                GroupedRow(
                    title = stringResource(R.string.device_detail_controls),
                    value = info?.let { yesNo(it.hasControls) } ?: none,
                )
            }
        }
        item(key = "connection") {
            GroupedSection(header = stringResource(R.string.device_detail_connection_header)) {
                GroupedRow(
                    title = stringResource(R.string.device_detail_status),
                    value = stringResource(
                        when {
                            connected != null -> R.string.devices_status_connected
                            connecting -> R.string.devices_status_connecting
                            else -> R.string.devices_status_not_connected
                        },
                    ),
                )
                GroupedRow(
                    title = stringResource(R.string.diagnostics_mtu),
                    value = if (connected != null) stats.mtu.toString() else none,
                )
                GroupedRow(
                    title = stringResource(R.string.diagnostics_phy),
                    value = if (connected != null) stats.phy else none,
                )
                val rssi = stats.rssi
                GroupedRow(
                    title = stringResource(R.string.diagnostics_signal),
                    value = if (connected != null && rssi != null) stringResource(R.string.common_dbm_value, rssi) else none,
                    trailing = if (connected != null && rssi != null) {
                        {
                            SignalBars(bars = signalBarsFor(rssi), activeColor = colors.secondaryLabel)
                        }
                    } else {
                        null
                    },
                )
                GroupedRow(
                    title = stringResource(R.string.device_detail_connected_since),
                    value = if (connected != null) connectedSinceText(stats.connectedSince) ?: none else none,
                )
                GroupedRow(title = stringResource(R.string.device_detail_address), value = shown.address)
            }
        }
        item(key = "forget") {
            GroupedSection {
                ActionRow(
                    title = stringResource(R.string.device_detail_forget),
                    color = colors.systemRed,
                    onClick = { confirmForget = true },
                )
            }
        }
    }

    IOSAlertDialog(
        visible = confirmForget,
        title = stringResource(R.string.device_detail_forget_title, shown.displayName),
        message = stringResource(R.string.device_detail_forget_message),
        onDismissRequest = { confirmForget = false },
        actions = listOf(
            AlertAction(
                title = stringResource(R.string.device_detail_forget_confirm),
                style = AlertActionStyle.Destructive,
                onClick = {
                    confirmForget = false
                    musicLink.forgetDevice()
                    onBack()
                },
            ),
            AlertAction(
                title = stringResource(R.string.common_cancel),
                style = AlertActionStyle.Cancel,
                onClick = { confirmForget = false },
            ),
        ),
    )
}

@Composable
private fun yesNo(value: Boolean): String =
    stringResource(if (value) R.string.common_yes else R.string.common_no)

/** "JPEG · 240 × 240", "RGB565 · 128 × 128" or "None". */
@Composable
internal fun artworkSummary(info: DeviceInfo): String = when {
    !info.wantsArtwork -> stringResource(R.string.device_detail_artwork_none)
    else -> stringResource(
        R.string.device_detail_artwork_value,
        artFormatLabel(info.artFormat),
        info.artWidth,
        info.artHeight,
    )
}

internal fun artFormatLabel(format: ArtFormat): String = when (format) {
    ArtFormat.JPEG -> "JPEG"
    ArtFormat.RGB565 -> "RGB565"
    ArtFormat.NONE -> "—"
}

/** Wall-clock time the connection was established ("14:03" / "2:03 PM"). */
@Composable
private fun connectedSinceText(connectedSince: Long?): String? {
    if (connectedSince == null) return null
    val context = LocalContext.current
    val wallClock = System.currentTimeMillis() - (SystemClock.elapsedRealtime() - connectedSince)
    return DateFormat.getTimeFormat(context).format(Date(wallClock))
}
