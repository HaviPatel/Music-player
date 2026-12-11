package com.havi.musiclink.ui.screens.devices

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.havi.musiclink.R
import com.havi.musiclink.core.MusicLinkFacade
import com.havi.musiclink.core.model.BleDevice
import com.havi.musiclink.core.model.ConnectionState
import com.havi.musiclink.core.model.PermissionStatus
import com.havi.musiclink.core.model.ScannedDevice
import com.havi.musiclink.ui.LocalMusicLink
import com.havi.musiclink.ui.components.ActionRow
import com.havi.musiclink.ui.components.AppleText
import com.havi.musiclink.ui.components.GroupedRow
import com.havi.musiclink.ui.components.GroupedSection
import com.havi.musiclink.ui.components.IOSActivityIndicator
import com.havi.musiclink.ui.components.LargeTitleScaffold
import com.havi.musiclink.ui.components.PlainTextButton
import com.havi.musiclink.ui.components.SignalBars
import com.havi.musiclink.ui.components.SymbolButton
import com.havi.musiclink.ui.components.signalBarsFor
import com.havi.musiclink.ui.components.tileIcon
import com.havi.musiclink.ui.icons.Symbols
import com.havi.musiclink.ui.system.EnableBluetoothNeedsConnectPermission
import com.havi.musiclink.ui.system.SystemActions
import com.havi.musiclink.ui.system.rememberLocationServicesEnabled
import com.havi.musiclink.ui.system.rememberSystemActions
import com.havi.musiclink.ui.theme.AppleShapes
import com.havi.musiclink.ui.theme.AppleTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Pause before restarting a scan that stopped on its own (scans time out after ~30 s). */
private const val ScanRestartDelayMillis = 2_000L

/** After this long without a running scan, offer "Scan Again" (e.g. Android throttled us). */
private const val ScanStalledMillis = 4_000L

/**
 * iOS Settings ▸ Bluetooth: the remembered ESP32 under "My Device" (with an ⓘ detail button)
 * and a live "Nearby Devices" scan. Scanning runs only while this page is visible and resumed,
 * restarts by itself when the scanner times out, and pauses during a connection attempt.
 */
@Composable
fun DevicesScreen(onShowDeviceDetail: () -> Unit, modifier: Modifier = Modifier) {
    val musicLink = LocalMusicLink.current
    val connection by musicLink.connection.collectAsStateWithLifecycle()
    val scan by musicLink.scan.collectAsStateWithLifecycle()
    val settings by musicLink.settings.collectAsStateWithLifecycle()
    val permissions by musicLink.permissions.collectAsStateWithLifecycle()
    val systemActions = rememberSystemActions()
    val locationOn = rememberLocationServicesEnabled()
    val scope = rememberCoroutineScope()

    // Connecting to a known address needs Bluetooth but not Location (Android 11 and older need
    // Location only for scanning).
    val canConnect = permissions.bluetoothSupported && permissions.bluetoothPermissions && permissions.bluetoothEnabled
    val canScan = canConnect && locationOn
    val connecting = connection is ConnectionState.Connecting
    LifecycleResumeEffect(canScan, connecting) {
        val scanning = if (canScan && !connecting) scope.launch { keepScanning(musicLink) } else null
        onPauseOrDispose {
            scanning?.cancel()
            musicLink.stopScan()
        }
    }

    // "Scan Again" only once scanning has really stopped, not during an automatic restart.
    var scanStalled by remember { mutableStateOf(false) }
    LaunchedEffect(scan.isScanning) {
        scanStalled = false
        if (!scan.isScanning) {
            delay(ScanStalledMillis)
            scanStalled = true
        }
    }
    val offerScanAgain = canScan && !connecting && !scan.isScanning && (scan.error != null || scanStalled)

    val savedDevice = settings.savedDevice
    val nearby = scan.devices.filter { device ->
        device.address != savedDevice?.address && (settings.showAllDevices || device.isMusicLink)
    }

    LargeTitleScaffold(title = stringResource(R.string.devices_title), modifier = modifier) {
        item(key = "prompts") {
            SetupPrompts(permissions = permissions, locationOn = locationOn, actions = systemActions)
        }
        if (savedDevice != null) {
            item(key = "myDevice") {
                GroupedSection(header = stringResource(R.string.devices_my_device)) {
                    SavedDeviceRow(
                        device = savedDevice,
                        connection = connection,
                        enabled = canConnect || connection is ConnectionState.Connected,
                        onConnect = { musicLink.connect(savedDevice) },
                        onCancel = musicLink::disconnect,
                        onShowDetail = onShowDeviceDetail,
                    )
                }
            }
        }
        if (canScan) {
            item(key = "nearby") {
                GroupedSection(
                    header = stringResource(R.string.devices_nearby),
                    headerAccessory = {
                        if (scan.isScanning) {
                            IOSActivityIndicator(
                                size = 13.dp,
                                contentDescription = stringResource(R.string.devices_scanning_a11y),
                            )
                        }
                    },
                    footer = scan.error ?: stringResource(R.string.devices_footer),
                ) {
                    nearby.forEach { device ->
                        NearbyDeviceRow(
                            device = device,
                            connecting = (connection as? ConnectionState.Connecting)?.device?.address == device.address,
                            onClick = { musicLink.connect(device.device) },
                        )
                    }
                    if (nearby.isEmpty() && offerScanAgain) {
                        GroupedRow(
                            title = stringResource(R.string.devices_none_found),
                            titleColor = AppleTheme.colors.secondaryLabel,
                        )
                    }
                    if (offerScanAgain) {
                        ActionRow(
                            title = stringResource(R.string.devices_scan_again),
                            onClick = musicLink::startScan,
                        )
                    }
                }
            }
        }
    }
}

/** Starts scanning and restarts it whenever the scanner stops by itself without an error. */
private suspend fun keepScanning(musicLink: MusicLinkFacade) {
    musicLink.startScan()
    musicLink.scan.collectLatest { state ->
        if (!state.isScanning && state.error == null) {
            delay(ScanRestartDelayMillis)
            musicLink.startScan()
        }
    }
}

@Composable
private fun SetupPrompts(permissions: PermissionStatus, locationOn: Boolean, actions: SystemActions) {
    val colors = AppleTheme.colors
    when {
        !permissions.bluetoothSupported -> GroupedSection {
            GroupedRow(
                title = stringResource(R.string.devices_unsupported_title),
                subtitle = stringResource(R.string.devices_unsupported_message),
                icon = tileIcon(Symbols.ExclamationTriangleFill, colors.systemGray),
            )
        }
        !permissions.bluetoothPermissions -> GroupedSection {
            GroupedRow(
                title = stringResource(R.string.devices_permission_title),
                subtitle = stringResource(R.string.devices_permission_message),
                icon = tileIcon(Symbols.Bluetooth, colors.systemBlue),
                value = stringResource(R.string.permission_action_allow),
                valueColor = colors.tint,
                onClick = actions::requestBluetoothPermissions,
            )
        }
        !permissions.bluetoothEnabled -> GroupedSection {
            GroupedRow(
                title = stringResource(R.string.devices_bluetooth_off_title),
                subtitle = stringResource(R.string.devices_bluetooth_off_message),
                icon = tileIcon(Symbols.Bluetooth, colors.systemBlue),
                value = stringResource(R.string.permission_action_turn_on),
                valueColor = colors.tint,
                enabled = !EnableBluetoothNeedsConnectPermission || permissions.bluetoothPermissions,
                onClick = actions::requestEnableBluetooth,
            )
        }
        !locationOn -> GroupedSection {
            GroupedRow(
                title = stringResource(R.string.devices_location_title),
                subtitle = stringResource(R.string.devices_location_message),
                icon = tileIcon(Symbols.ExclamationTriangleFill, colors.systemOrange),
                value = stringResource(R.string.permission_action_open),
                valueColor = colors.tint,
                onClick = actions::openLocationSettings,
            )
        }
    }
}

@Composable
private fun SavedDeviceRow(
    device: BleDevice,
    connection: ConnectionState,
    enabled: Boolean,
    onConnect: () -> Unit,
    onCancel: () -> Unit,
    onShowDetail: () -> Unit,
) {
    val colors = AppleTheme.colors
    val isThisDevice = { other: BleDevice -> other.address == device.address }
    val connected = connection is ConnectionState.Connected && isThisDevice(connection.device)
    val connecting = connection is ConnectionState.Connecting && isThisDevice(connection.device)
    val disconnectReason = (connection as? ConnectionState.Disconnected)
        ?.takeIf { isThisDevice(it.device) }
        ?.reason
        ?.takeIf { it.isNotBlank() }
    GroupedRow(
        title = device.displayName,
        // While connecting the status moves under the name to make room for "Cancel".
        subtitle = if (connecting) stringResource(R.string.devices_status_connecting) else disconnectReason,
        value = when {
            connecting -> null
            connected -> stringResource(R.string.devices_status_connected)
            else -> stringResource(R.string.devices_status_not_connected)
        },
        onClickLabel = if (connected) null else stringResource(R.string.devices_connect_action),
        onClick = when {
            connected -> onShowDetail
            connecting || !enabled -> null
            else -> onConnect
        },
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                if (connecting) {
                    IOSActivityIndicator(size = 16.dp)
                    PlainTextButton(text = stringResource(R.string.common_cancel), onClick = onCancel)
                }
                SymbolButton(
                    symbol = Symbols.InfoCircle,
                    contentDescription = stringResource(R.string.devices_info_button, device.displayName),
                    onClick = onShowDetail,
                    tint = colors.tint,
                )
            }
        },
    )
}

@Composable
private fun NearbyDeviceRow(device: ScannedDevice, connecting: Boolean, onClick: () -> Unit) {
    val colors = AppleTheme.colors
    val bars = signalBarsFor(device.rssi)
    GroupedRow(
        title = device.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.devices_unknown_device),
        onClick = if (connecting) null else onClick,
        onClickLabel = stringResource(R.string.devices_connect_action),
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (device.isMusicLink) MusicLinkBadge()
                if (connecting) {
                    IOSActivityIndicator(size = 16.dp)
                } else {
                    SignalBars(
                        bars = bars,
                        activeColor = colors.secondaryLabel,
                        contentDescription = stringResource(R.string.devices_signal, bars),
                    )
                }
            }
        },
    )
}

@Composable
private fun MusicLinkBadge() {
    val colors = AppleTheme.colors
    AppleText(
        text = stringResource(R.string.devices_badge_musiclink),
        style = AppleTheme.typography.caption2.copy(fontWeight = FontWeight.SemiBold),
        color = colors.accent,
        maxLines = 1,
        modifier = Modifier
            .clip(AppleShapes.capsule)
            .background(colors.accent.copy(alpha = 0.12f))
            .padding(horizontal = 7.dp, vertical = 3.dp),
    )
}
