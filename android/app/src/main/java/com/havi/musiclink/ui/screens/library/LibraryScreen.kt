package com.havi.musiclink.ui.screens.library

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Build
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.havi.musiclink.R
import com.havi.musiclink.core.model.BuildId
import com.havi.musiclink.core.model.ConnectionState
import com.havi.musiclink.core.model.InstallAction
import com.havi.musiclink.core.model.InstallProblem
import com.havi.musiclink.core.model.InstallState
import com.havi.musiclink.core.model.InstallStep
import com.havi.musiclink.core.model.LibraryItem
import com.havi.musiclink.core.model.LibraryState
import com.havi.musiclink.ui.LocalMusicLink
import com.havi.musiclink.ui.components.ActionRow
import com.havi.musiclink.ui.components.AlertAction
import com.havi.musiclink.ui.components.AlertActionStyle
import com.havi.musiclink.ui.components.AppleText
import com.havi.musiclink.ui.components.FilledCapsuleButton
import com.havi.musiclink.ui.components.GroupedRow
import com.havi.musiclink.ui.components.GroupedSection
import com.havi.musiclink.ui.components.IOSActivityIndicator
import com.havi.musiclink.ui.components.IOSAlertDialog
import com.havi.musiclink.ui.components.LargeTitleScaffold
import com.havi.musiclink.ui.components.PlainTextButton
import com.havi.musiclink.ui.components.SymbolIcon
import com.havi.musiclink.ui.components.TintedCapsuleButton
import com.havi.musiclink.ui.components.tileIcon
import com.havi.musiclink.ui.icons.Symbols
import com.havi.musiclink.ui.theme.AppleShapes
import com.havi.musiclink.ui.theme.AppleTheme
import com.havi.musiclink.ui.theme.LocalAppHaptics
import com.havi.musiclink.ui.util.formatByteCount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The Library: programs published on GitHub (firmware/library) that install on the display with
 * one tap. The install runs in the core (PROTOCOL.md §10); this page shows its steps inline in the
 * item's card and the outcome in an alert.
 */
@Composable
fun LibraryScreen(modifier: Modifier = Modifier, onShowDevices: () -> Unit = {}) {
    val musicLink = LocalMusicLink.current
    val library by musicLink.library.collectAsStateWithLifecycle()
    val install by musicLink.install.collectAsStateWithLifecycle()
    val connection by musicLink.connection.collectAsStateWithLifecycle()
    val settings by musicLink.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptics = LocalAppHaptics.current
    val colors = AppleTheme.colors

    val connected = connection as? ConnectionState.Connected
    val deviceBuild = connected?.info?.buildId.orEmpty()
    val canInstall = connected?.info?.supportsUpdateMode == true
    val running = install as? InstallState.Running

    // Android 13+: "nearby Wi-Fi devices" sits with the Bluetooth permission the app already has,
    // so asking normally grants it without a dialog. The install goes ahead either way.
    // (saveable: Android may recreate the activity while its permission question is open)
    var pendingId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingOverWifi by rememberSaveable { mutableStateOf(false) }
    // how the last install went (Try Again repeats it)
    var lastOverWifi by rememberSaveable { mutableStateOf(false) }
    val nearbyLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        pendingId?.let { id -> musicLink.installFromLibrary(id, pendingOverWifi) }
        pendingId = null
    }
    fun startInstall(itemId: String, overWifi: Boolean = false) {
        haptics.tap()
        lastOverWifi = overWifi
        val needsAsking = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.NEARBY_WIFI_DEVICES) !=
            PackageManager.PERMISSION_GRANTED
        if (needsAsking) {
            pendingId = itemId
            pendingOverWifi = overWifi
            nearbyLauncher.launch(Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            musicLink.installFromLibrary(itemId, overWifi)
        }
    }

    // Look for a newer list when the page opens (not more than every 10 minutes).
    LaunchedEffect(Unit) {
        val checked = library.checkedAt
        if (checked == null || System.currentTimeMillis() - checked > 10 * 60_000L) musicLink.refreshLibrary()
    }

    LaunchedEffect(install) {
        val s = install
        if (s is InstallState.Done) haptics.success()
        if (s is InstallState.Failed && s.problem != InstallProblem.CANCELLED) haptics.warning()
        if (s is InstallState.Failed && s.problem == InstallProblem.CANCELLED) musicLink.dismissInstall() // just goes away
    }

    LargeTitleScaffold(title = stringResource(R.string.library_title), modifier = modifier) {
        item(key = "display") {
            GroupedSection(
                header = stringResource(R.string.library_display_header),
                footer = stringResource(
                    when {
                        connected == null -> R.string.library_footer_connect
                        !canInstall -> R.string.library_footer_unsupported
                        else -> R.string.library_footer_ready
                    },
                ),
            ) {
                GroupedRow(
                    title = settings.savedDevice?.displayName ?: stringResource(R.string.library_no_display),
                    icon = tileIcon(Symbols.Display, colors.systemBlue),
                    value = stringResource(
                        if (connected != null) R.string.devices_status_connected else R.string.devices_status_not_connected,
                    ),
                    onClick = if (connected == null) onShowDevices else null,
                )
                if (connected != null) {
                    GroupedRow(title = stringResource(R.string.library_running), value = runningText(deviceBuild, library))
                }
            }
        }
        if (library.items.isEmpty()) {
            item(key = "empty") { EmptyLibrary(library) }
        }
        library.items.forEach { entry ->
            item(key = "item/${entry.id}") {
                LibraryItemCard(
                    item = entry,
                    previewPath = library.previews[entry.id],
                    action = InstallAction.of(entry, deviceBuild),
                    running = running?.takeIf { it.itemId == entry.id },
                    enabled = canInstall && running == null,
                    onInstall = { startInstall(entry.id) },
                    onCancel = musicLink::cancelInstall,
                )
            }
        }
        item(key = "source") {
            GroupedSection(footer = sourceFooter(library)) {
                ActionRow(
                    title = stringResource(R.string.library_check),
                    onClick = {
                        haptics.tap()
                        musicLink.refreshLibrary()
                    },
                    enabled = !library.loading,
                    trailing = if (library.loading) {
                        { IOSActivityIndicator(size = 16.dp) }
                    } else {
                        null
                    },
                )
            }
        }
    }

    // ---- outcome ----------------------------------------------------------------------------
    val done = install as? InstallState.Done
    val doneItem = done?.let { d -> library.items.firstOrNull { it.id == d.itemId } }
    IOSAlertDialog(
        visible = done != null,
        title = stringResource(R.string.library_done_title),
        message = doneItem?.let { stringResource(R.string.library_done_message, it.name, it.version) },
        onDismissRequest = musicLink::dismissInstall,
        actions = listOf(AlertAction(stringResource(R.string.common_done), AlertActionStyle.Cancel, musicLink::dismissInstall)),
    )

    val failed = (install as? InstallState.Failed)?.takeIf { it.problem != InstallProblem.CANCELLED }
    val failedItem = failed?.let { f -> library.items.firstOrNull { it.id == f.itemId } }
    val device = settings.savedDevice
    // Failures after the hand-over: the display waits in its updater (on its own Wi-Fi), where
    // Bluetooth can't reach it, so a retry has to go over its Wi-Fi.
    val inUpdater = failed != null && failed.problem in setOf(
        InstallProblem.WIFI_NOT_JOINED,
        InstallProblem.UPDATER_UNREACHABLE,
        InstallProblem.UPLOAD_FAILED,
        InstallProblem.REJECTED,
    )
    val knowsHotspot = device != null && musicLink.knowsUpdateHotspot(device)
    val offerWifi = failed != null && !lastOverWifi && knowsHotspot &&
        (inUpdater || failed.problem == InstallProblem.DIDNT_COME_BACK)
    val actions = buildList {
        add(AlertAction(stringResource(R.string.common_cancel), AlertActionStyle.Cancel, musicLink::dismissInstall))
        if (failed?.problem == InstallProblem.WIFI_OFF) {
            add(
                AlertAction(stringResource(R.string.library_open_wifi)) {
                    musicLink.dismissInstall()
                    val action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        Settings.Panel.ACTION_WIFI
                    } else {
                        Settings.ACTION_WIFI_SETTINGS
                    }
                    runCatching { context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                },
            )
        }
        if (offerWifi && failedItem != null) {
            add(
                AlertAction(stringResource(R.string.library_try_over_wifi)) {
                    musicLink.dismissInstall()
                    startInstall(failedItem.id, overWifi = true)
                },
            )
        }
        // (not when only the Wi-Fi way can work: a Bluetooth retry would just say "not connected")
        if (failedItem != null && failed?.problem?.retryable() == true && !(inUpdater && offerWifi)) {
            val overWifi = lastOverWifi
            add(
                AlertAction(stringResource(R.string.library_try_again)) {
                    musicLink.dismissInstall()
                    startInstall(failedItem.id, overWifi)
                },
            )
        }
    }
    IOSAlertDialog(
        visible = failed != null,
        title = stringResource(R.string.library_failed_title, failedItem?.name ?: ""),
        message = failed?.let { problemText(it) },
        onDismissRequest = musicLink::dismissInstall,
        actions = actions,
    )
}

private fun InstallProblem.retryable(): Boolean = when (this) {
    InstallProblem.OLD_ANDROID, InstallProblem.TOO_BIG, InstallProblem.NOT_SUPPORTED, InstallProblem.NO_UPDATER,
    InstallProblem.UPDATER_TOO_OLD, InstallProblem.NOT_CONNECTED, InstallProblem.WIFI_OFF, InstallProblem.CANCELLED,
    -> false
    else -> true
}

@Composable
private fun LibraryItemCard(
    item: LibraryItem,
    previewPath: String?,
    action: InstallAction,
    running: InstallState.Running?,
    enabled: Boolean,
    onInstall: () -> Unit,
    onCancel: () -> Unit,
) {
    val colors = AppleTheme.colors
    val typography = AppleTheme.typography
    GroupedSection {
        Column(
            Modifier
                .fillMaxWidth()
                .animateContentSize()
                .padding(16.dp),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                PreviewPicture(
                    path = previewPath,
                    description = stringResource(R.string.library_preview_description, item.name),
                    modifier = Modifier
                        .width(92.dp)
                        .aspectRatio(3f / 4f),
                )
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    AppleText(text = item.name, style = typography.title3, maxLines = 2)
                    AppleText(
                        text = stringResource(R.string.library_item_meta, item.version, formatByteCount(item.size)),
                        style = typography.footnote,
                        color = colors.secondaryLabel,
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(8.dp))
                    AppleText(text = item.summary, style = typography.subheadline, color = colors.secondaryLabel)
                }
            }
            Spacer(Modifier.height(16.dp))
            if (running != null) {
                InstallProgress(running, onCancel)
            } else {
                when (action) {
                    InstallAction.INSTALLED -> Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            SymbolIcon(Symbols.Checkmark, contentDescription = null, tint = colors.systemGreen, size = 17.dp)
                            Spacer(Modifier.width(6.dp))
                            AppleText(stringResource(R.string.library_installed), style = typography.headline, color = colors.systemGreen)
                        }
                        PlainTextButton(text = stringResource(R.string.library_reinstall), onClick = onInstall, enabled = enabled)
                    }
                    InstallAction.UPDATE -> FilledCapsuleButton(
                        text = stringResource(R.string.library_update),
                        onClick = onInstall,
                        enabled = enabled,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    InstallAction.INSTALL -> TintedCapsuleButton(
                        text = stringResource(R.string.library_install),
                        onClick = onInstall,
                        enabled = enabled,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun InstallProgress(running: InstallState.Running, onCancel: () -> Unit) {
    val colors = AppleTheme.colors
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IOSActivityIndicator(size = 16.dp)
            Spacer(Modifier.width(8.dp))
            AppleText(
                text = stringResource(
                    when (running.step) {
                        InstallStep.DOWNLOADING -> R.string.library_step_downloading
                        InstallStep.ASKING_DISPLAY -> R.string.library_step_asking
                        InstallStep.JOINING_WIFI -> R.string.library_step_joining
                        InstallStep.SENDING -> R.string.library_step_sending
                        InstallStep.RESTARTING -> R.string.library_step_restarting
                    },
                ),
                style = AppleTheme.typography.subheadline,
                modifier = Modifier.weight(1f),
            )
            PlainTextButton(text = stringResource(R.string.common_cancel), onClick = onCancel)
        }
        Spacer(Modifier.height(8.dp))
        ProgressBar(progress = overallProgress(running), tint = colors.tint, track = colors.systemFill)
    }
}

/** The whole install as one bar: downloading, then sending, are the long parts. */
private fun overallProgress(running: InstallState.Running): Float {
    val p = running.progress ?: 0f
    return when (running.step) {
        InstallStep.DOWNLOADING -> 0.25f * p
        InstallStep.ASKING_DISPLAY -> 0.27f
        InstallStep.JOINING_WIFI -> 0.32f
        InstallStep.SENDING -> 0.35f + 0.55f * p
        InstallStep.RESTARTING -> 0.93f
    }.coerceIn(0f, 1f)
}

@Composable
private fun ProgressBar(progress: Float, tint: Color, track: Color) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(5.dp)
            .clip(AppleShapes.capsule)
            .background(track)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f) },
    ) {
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(progress)
                .clip(AppleShapes.capsule)
                .background(tint),
        )
    }
}

/** The preview picture from disk (decoded off the main thread); a gradient until it's there. */
@Composable
private fun PreviewPicture(path: String?, description: String, modifier: Modifier = Modifier) {
    val image by produceState<ImageBitmap?>(initialValue = null, path) {
        value = path?.let { p ->
            withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(p)?.asImageBitmap() }.getOrNull() }
        }
    }
    Box(modifier.clip(AppleShapes.smallArtwork)) {
        val bitmap = image
        if (bitmap != null) {
            Image(bitmap = bitmap, contentDescription = description, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Brush.linearGradient(listOf(Color(0xFF5E5CE6), Color(0xFFFA2D48)))),
            )
        }
    }
}

@Composable
private fun EmptyLibrary(library: LibraryState) {
    val colors = AppleTheme.colors
    GroupedSection {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (library.loading) {
                IOSActivityIndicator()
                Spacer(Modifier.height(10.dp))
                AppleText(stringResource(R.string.library_empty_loading), style = AppleTheme.typography.subheadline, color = colors.secondaryLabel)
            } else {
                AppleText(stringResource(R.string.library_empty_title), style = AppleTheme.typography.headline)
                Spacer(Modifier.height(6.dp))
                AppleText(
                    stringResource(R.string.library_empty_message),
                    style = AppleTheme.typography.subheadline,
                    color = colors.secondaryLabel,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }
    }
}

/** "Music player 1.2.0", "… (from your computer)", the raw build id, or "Unknown". */
@Composable
private fun runningText(deviceBuild: String, library: LibraryState): String {
    val build = BuildId.from(deviceBuild) ?: return deviceBuild.ifEmpty { stringResource(R.string.library_running_unknown) }
    val name = library.items.firstOrNull { it.id == build.id }?.name ?: build.id
    return if (build.isLocal) {
        stringResource(R.string.library_running_local, name, build.version)
    } else {
        stringResource(R.string.library_running_value, name, build.version)
    }
}

@Composable
private fun sourceFooter(library: LibraryState): String {
    val parts = mutableListOf(stringResource(R.string.library_source))
    val error = library.error
    if (error != null) {
        parts += stringResource(R.string.library_check_failed, error)
    } else {
        library.checkedAt?.let { at ->
            val ago = DateUtils.getRelativeTimeSpanString(at, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
            parts += stringResource(R.string.library_checked_ago, ago.replaceFirstChar { it.lowercase() })
        }
    }
    return parts.joinToString(" · ")
}

@Composable
private fun problemText(failed: InstallState.Failed): String {
    val text = stringResource(
        when (failed.problem) {
            InstallProblem.NOT_CONNECTED -> R.string.library_problem_not_connected
            InstallProblem.NOT_SUPPORTED -> R.string.library_problem_not_supported
            InstallProblem.NO_UPDATER -> R.string.library_problem_no_updater
            InstallProblem.UPDATER_TOO_OLD -> R.string.library_problem_updater_too_old
            InstallProblem.NO_ANSWER -> R.string.library_problem_no_answer
            InstallProblem.OLD_ANDROID -> R.string.library_problem_old_android
            InstallProblem.WIFI_OFF -> R.string.library_problem_wifi_off
            InstallProblem.DOWNLOAD_FAILED -> R.string.library_problem_download_failed
            InstallProblem.CORRUPT_DOWNLOAD -> R.string.library_problem_corrupt_download
            InstallProblem.WIFI_NOT_JOINED -> R.string.library_problem_wifi_not_joined
            InstallProblem.UPDATER_UNREACHABLE -> R.string.library_problem_updater_unreachable
            InstallProblem.TOO_BIG -> R.string.library_problem_too_big
            InstallProblem.UPLOAD_FAILED -> R.string.library_problem_upload_failed
            InstallProblem.REJECTED -> R.string.library_problem_rejected
            InstallProblem.DIDNT_COME_BACK -> R.string.library_problem_didnt_come_back
            InstallProblem.WRONG_BUILD -> R.string.library_problem_wrong_build
            InstallProblem.CANCELLED -> R.string.library_problem_cancelled
            InstallProblem.INTERNAL -> R.string.library_problem_internal
        },
    )
    val detail = failed.detail?.takeIf { it.isNotBlank() } ?: return text
    return stringResource(R.string.library_problem_detail, text, detail)
}
