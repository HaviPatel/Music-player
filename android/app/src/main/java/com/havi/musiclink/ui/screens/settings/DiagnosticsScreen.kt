package com.havi.musiclink.ui.screens.settings

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.havi.musiclink.R
import com.havi.musiclink.core.model.ConnectionState
import com.havi.musiclink.core.model.LogEntry
import com.havi.musiclink.ui.LocalMusicLink
import com.havi.musiclink.ui.components.ActionRow
import com.havi.musiclink.ui.components.AlertAction
import com.havi.musiclink.ui.components.AlertActionStyle
import com.havi.musiclink.ui.components.AppleText
import com.havi.musiclink.ui.components.GroupedRow
import com.havi.musiclink.ui.components.GroupedSection
import com.havi.musiclink.ui.components.IOSAlertDialog
import com.havi.musiclink.ui.components.LargeTitleScaffold
import com.havi.musiclink.ui.components.SectionHeader
import com.havi.musiclink.ui.components.SignalBars
import com.havi.musiclink.ui.components.SwitchRow
import com.havi.musiclink.ui.components.groupedHorizontalMargin
import com.havi.musiclink.ui.components.signalBarsFor
import com.havi.musiclink.ui.theme.AppleShapes
import com.havi.musiclink.ui.theme.AppleTheme
import com.havi.musiclink.ui.util.formatByteCount
import com.havi.musiclink.ui.util.formatCount
import com.havi.musiclink.ui.util.formatUptime
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Settings ▸ Diagnostics: live link numbers, the last artwork exactly as the ESP32 received it,
 * and the scrolling log.
 */
@Composable
fun DiagnosticsScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val musicLink = LocalMusicLink.current
    val connection by musicLink.connection.collectAsStateWithLifecycle()
    val stats by musicLink.stats.collectAsStateWithLifecycle()
    val logs by musicLink.logs.collectAsStateWithLifecycle()
    val settings by musicLink.settings.collectAsStateWithLifecycle()
    val colors = AppleTheme.colors
    val none = stringResource(R.string.common_none)
    val connected = connection as? ConnectionState.Connected

    var confirmClear by rememberSaveable { mutableStateOf(false) }

    val connectedSince = stats.connectedSince
    val uptime by produceState(initialValue = 0L, connectedSince) {
        while (connectedSince != null) {
            value = SystemClock.elapsedRealtime() - connectedSince
            delay(1_000)
            withFrameNanos { } // sleeps while the app is stopped
        }
    }

    LargeTitleScaffold(
        title = stringResource(R.string.diagnostics_title),
        largeTitle = false,
        backTitle = stringResource(R.string.settings_title),
        onBack = onBack,
        modifier = modifier,
    ) {
        item(key = "link") {
            GroupedSection(header = stringResource(R.string.diagnostics_link_header)) {
                GroupedRow(
                    title = stringResource(R.string.device_detail_status),
                    value = connectionStatusText(connection),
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
                        { SignalBars(bars = signalBarsFor(rssi), activeColor = colors.secondaryLabel) }
                    } else {
                        null
                    },
                )
                GroupedRow(
                    title = stringResource(R.string.diagnostics_connected_for),
                    value = if (connected != null && connectedSince != null) formatUptime(uptime) else none,
                )
            }
        }
        item(key = "traffic") {
            GroupedSection(header = stringResource(R.string.diagnostics_traffic_header)) {
                GroupedRow(title = stringResource(R.string.diagnostics_bytes_sent), value = formatByteCount(stats.bytesSent))
                GroupedRow(title = stringResource(R.string.diagnostics_packets_sent), value = formatCount(stats.packetsSent))
                GroupedRow(
                    title = stringResource(R.string.diagnostics_commands_received),
                    value = formatCount(stats.commandsReceived),
                )
            }
        }
        item(key = "artwork") {
            GroupedSection(
                header = stringResource(R.string.diagnostics_artwork_header),
                footer = stringResource(R.string.diagnostics_artwork_footer),
            ) {
                GroupedRow(
                    title = stringResource(R.string.diagnostics_last_art_size),
                    value = if (stats.lastArtBytes > 0) formatByteCount(stats.lastArtBytes.toLong()) else none,
                )
                GroupedRow(
                    title = stringResource(R.string.diagnostics_last_art_time),
                    value = if (stats.lastArtMillis > 0) {
                        stringResource(R.string.common_milliseconds_value, stats.lastArtMillis)
                    } else {
                        none
                    },
                )
                val status = stats.lastArtStatus
                GroupedRow(
                    title = stringResource(R.string.diagnostics_last_art_status),
                    value = status ?: none,
                    valueColor = when (status) {
                        null -> colors.secondaryLabel
                        "OK" -> colors.systemGreen
                        else -> colors.systemRed
                    },
                )
                ArtPreviewRow(preview = stats.lastArtPreview)
            }
        }
        item(key = "debug") {
            GroupedSection(
                header = stringResource(R.string.diagnostics_debug_header),
                footer = stringResource(R.string.diagnostics_show_all_footer),
            ) {
                SwitchRow(
                    title = stringResource(R.string.diagnostics_show_all_devices),
                    checked = settings.showAllDevices,
                    onCheckedChange = { enabled -> musicLink.updateSettings { it.copy(showAllDevices = enabled) } },
                )
            }
        }
        item(key = "logHeader") {
            Column(Modifier.padding(horizontal = groupedHorizontalMargin()).padding(top = 17.dp)) {
                SectionHeader(text = stringResource(R.string.diagnostics_log_header))
            }
        }
        item(key = "logClear") {
            LogCell(position = if (logs.isEmpty()) CellPosition.Single else CellPosition.First) {
                ActionRow(
                    title = stringResource(R.string.diagnostics_clear_logs),
                    color = colors.systemRed,
                    enabled = logs.isNotEmpty(),
                    onClick = { confirmClear = true },
                )
            }
        }
        items(items = logs, key = { entry -> entry.id }, contentType = { "log" }) { entry ->
            LogCell(position = if (entry === logs.lastOrNull()) CellPosition.Last else CellPosition.Middle) {
                LogEntryRow(entry)
            }
        }
    }

    IOSAlertDialog(
        visible = confirmClear,
        title = stringResource(R.string.diagnostics_clear_logs_title),
        message = stringResource(R.string.diagnostics_clear_logs_message),
        onDismissRequest = { confirmClear = false },
        actions = listOf(
            AlertAction(
                title = stringResource(R.string.diagnostics_clear_logs),
                style = AlertActionStyle.Destructive,
                onClick = {
                    confirmClear = false
                    musicLink.clearLogs()
                },
            ),
            AlertAction(
                title = stringResource(R.string.common_cancel),
                style = AlertActionStyle.Cancel,
                onClick = { confirmClear = false },
            ),
        ),
    )
}

@Composable
private fun connectionStatusText(connection: ConnectionState): String = when (connection) {
    is ConnectionState.Connected -> stringResource(R.string.nowplaying_device_connected, connection.device.displayName)
    is ConnectionState.Connecting -> stringResource(R.string.diagnostics_status_connecting, connection.attempt)
    is ConnectionState.Disconnected -> connection.reason?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.devices_status_not_connected)
    ConnectionState.BluetoothOff -> stringResource(R.string.nowplaying_device_bluetooth_off)
    ConnectionState.Idle -> stringResource(R.string.diagnostics_status_idle)
}

/** The decoded copy of the last image sent: pixel-exact (nearest-neighbour) at the ESP32's size. */
@Composable
private fun ArtPreviewRow(preview: Bitmap?) {
    val colors = AppleTheme.colors
    val image = remember(preview) { preview?.takeUnless { it.isRecycled }?.asImageBitmap() }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = stringResource(R.string.diagnostics_preview_description),
                contentScale = ContentScale.Fit,
                filterQuality = FilterQuality.None,
                modifier = Modifier
                    .size(112.dp)
                    .clip(AppleShapes.smallArtwork)
                    .border(0.5.dp, colors.separator, AppleShapes.smallArtwork),
            )
            Spacer(Modifier.width(14.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                AppleText(
                    text = stringResource(R.string.diagnostics_preview_size, image.width, image.height),
                    style = AppleTheme.typography.body.copy(fontWeight = FontWeight.Medium),
                )
                AppleText(
                    text = stringResource(R.string.diagnostics_preview_caption),
                    style = AppleTheme.typography.footnote,
                    color = colors.secondaryLabel,
                )
            }
        } else {
            AppleText(
                text = stringResource(R.string.diagnostics_preview_empty),
                color = colors.secondaryLabel,
            )
        }
    }
}

private enum class CellPosition { First, Middle, Last, Single }

/** One row of a grouped card built from separate lazy items (for the long log list). */
@Composable
private fun LogCell(position: CellPosition, content: @Composable () -> Unit) {
    val colors = AppleTheme.colors
    val separator = colors.separator
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val radius = 10.dp
    val shape: Shape = when (position) {
        CellPosition.First -> RoundedCornerShape(topStart = radius, topEnd = radius)
        CellPosition.Last -> RoundedCornerShape(bottomStart = radius, bottomEnd = radius)
        CellPosition.Single -> RoundedCornerShape(radius)
        CellPosition.Middle -> RoundedCornerShape(0.dp)
    }
    val drawSeparator = position == CellPosition.Middle || position == CellPosition.Last
    Column(
        Modifier
            .padding(horizontal = groupedHorizontalMargin())
            .fillMaxWidth()
            .clip(shape)
            .background(colors.secondarySystemGroupedBackground)
            .drawWithContent {
                drawContent()
                if (drawSeparator) {
                    val inset = 16.dp.toPx()
                    val start = if (rtl) 0f else inset
                    val end = if (rtl) size.width - inset else size.width
                    drawLine(separator, Offset(start, 0.5f), Offset(end, 0.5f), strokeWidth = 0f)
                }
            },
    ) {
        content()
    }
}

private val LogTimeFormat = ThreadLocal.withInitial { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }

@Composable
private fun LogEntryRow(entry: LogEntry) {
    val colors = AppleTheme.colors
    val mono = AppleTheme.typography.monoCaption
    val levelColor = when (entry.level) {
        LogEntry.Level.DEBUG -> colors.tertiaryLabel
        LogEntry.Level.INFO -> colors.systemBlue
        LogEntry.Level.WARN -> colors.systemOrange
        LogEntry.Level.ERROR -> colors.systemRed
    }
    val messageColor = when (entry.level) {
        LogEntry.Level.DEBUG -> colors.secondaryLabel
        LogEntry.Level.INFO -> colors.label
        LogEntry.Level.WARN -> colors.systemOrange
        LogEntry.Level.ERROR -> colors.systemRed
    }
    val time = remember(entry.timestamp) { LogTimeFormat.get().format(Date(entry.timestamp)) }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AppleText(text = time, style = mono, color = colors.tertiaryLabel, maxLines = 1)
            AppleText(
                text = entry.level.name.first().toString(),
                style = mono.copy(fontWeight = FontWeight.Bold),
                color = levelColor,
                maxLines = 1,
            )
            AppleText(text = entry.tag, style = mono, color = colors.secondaryLabel, maxLines = 1)
        }
        AppleText(text = entry.message, style = mono, color = messageColor)
    }
}
