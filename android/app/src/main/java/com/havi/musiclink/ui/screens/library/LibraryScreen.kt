package com.havi.musiclink.ui.screens.library

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.Build
import android.provider.Settings
import android.text.format.DateUtils
import android.widget.ImageView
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
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.havi.musiclink.R
import com.havi.musiclink.core.library.Rollback
import com.havi.musiclink.core.model.BuildId
import com.havi.musiclink.core.model.ConnectionState
import com.havi.musiclink.core.model.DeviceShows
import com.havi.musiclink.core.model.DisplayProgram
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
import com.havi.musiclink.ui.components.CheckmarkRow
import com.havi.musiclink.ui.components.FilledCapsuleButton
import com.havi.musiclink.ui.components.GroupedRow
import com.havi.musiclink.ui.components.GroupedSection
import com.havi.musiclink.ui.components.IOSActivityIndicator
import com.havi.musiclink.ui.components.IOSAlertDialog
import com.havi.musiclink.ui.components.IOSSwitch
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
import java.io.File

/**
 * The Library: programs and screensavers (shows) published on GitHub (firmware/library) that install
 * on the display with one tap. The install runs in the core (PROTOCOL.md §10, §11 for shows); this
 * page shows its steps inline in the item's card and the outcome in an alert. Installed shows get a
 * "Use as Screensaver" switch and Remove; the screensaver's delay is picked below them.
 */
@Composable
fun LibraryScreen(modifier: Modifier = Modifier, onShowDevices: () -> Unit = {}) {
    val musicLink = LocalMusicLink.current
    val library by musicLink.library.collectAsStateWithLifecycle()
    val install by musicLink.install.collectAsStateWithLifecycle()
    val connection by musicLink.connection.collectAsStateWithLifecycle()
    val settings by musicLink.settings.collectAsStateWithLifecycle()
    val deviceShows by musicLink.deviceShows.collectAsStateWithLifecycle()
    val displayPrograms by musicLink.displayPrograms.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptics = LocalAppHaptics.current
    val colors = AppleTheme.colors

    val connected = connection as? ConnectionState.Connected
    val deviceBuild = connected?.info?.buildId.orEmpty()
    val canInstall = connected?.info?.supportsUpdateMode == true
    val canInstallShows = connected?.info?.supportsShows == true
    val running = install as? InstallState.Running
    val programs = library.items.filterNot { it.isShow }
    val shows = library.items.filter { it.isShow }
    var removing by remember { mutableStateOf<LibraryItem?>(null) }

    // Android 13+: "nearby Wi-Fi devices" sits with the Bluetooth permission the app already has,
    // so asking normally grants it without a dialog. The install goes ahead either way.
    // (saveable: Android may recreate the activity while its permission question is open)
    var pendingId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingOverWifi by rememberSaveable { mutableStateOf(false) }
    var pendingBuild by rememberSaveable { mutableStateOf<String?>(null) }
    // how the last install went (Try Again repeats it)
    var lastOverWifi by rememberSaveable { mutableStateOf(false) }
    var lastBuild by rememberSaveable { mutableStateOf<String?>(null) }
    var pickingVersion by remember { mutableStateOf<LibraryItem?>(null) }
    val nearbyLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        pendingId?.let { id -> musicLink.installFromLibrary(id, pendingOverWifi, pendingBuild) }
        pendingId = null
    }

    /** [build]: one of the item's earlier versions (Roll Back); null = its current one. */
    fun startInstall(itemId: String, overWifi: Boolean = false, build: String? = null) {
        haptics.tap()
        lastOverWifi = overWifi
        lastBuild = build
        // (a show goes over Bluetooth: no Wi-Fi permission needed)
        val isShow = library.items.firstOrNull { it.id == itemId }?.isShow == true
        val needsAsking = !isShow && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.NEARBY_WIFI_DEVICES) !=
            PackageManager.PERMISSION_GRANTED
        if (needsAsking) {
            pendingId = itemId
            pendingOverWifi = overWifi
            pendingBuild = build
            nearbyLauncher.launch(Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            musicLink.installFromLibrary(itemId, overWifi, build)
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

    // A display waiting on its update Wi-Fi ("Didn't start") can't be found over Bluetooth, even
    // after Forget: this phone can still reach it there and install the program again.
    val rescue = remember(connection, install) { if (connected == null) musicLink.rescueDisplay() else null }
    // What the display runs, or ran when last seen (docs/LIBRARY-ROLLBACK.md)
    val shownDevice = connected?.device ?: settings.savedDevice ?: rescue
    val seen = shownDevice?.let { displayPrograms[it.address] }
    // the program that display last tried or ran (once the Library lists more than one board's)
    val rescueProgram = run {
        val ids = listOfNotNull(seen?.didntStart, seen?.build).mapNotNull { BuildId.from(it)?.id }
        ids.firstNotNullOfOrNull { id -> programs.firstOrNull { it.id == id } } ?: programs.firstOrNull()
    }
    // Roll Back: over Bluetooth when connected, else over the Wi-Fi of a display stuck in its updater
    val canRollBack = (canInstall || (connected == null && rescue != null)) && running == null
    fun rollBack(entry: LibraryItem, to: LibraryItem) = startInstall(entry.id, overWifi = connected == null, build = to.build)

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
                val programText = displayProgramText(connected != null, deviceBuild, seen, library)
                if (programText != null) {
                    GroupedRow(title = stringResource(R.string.library_running), value = programText)
                }
            }
        }
        if (rescue != null && rescueProgram != null) {
            item(key = "rescue") {
                GroupedSection(footer = stringResource(R.string.library_rescue_footer, rescue.displayName)) {
                    ActionRow(
                        title = stringResource(R.string.library_rescue),
                        onClick = { startInstall(rescueProgram.id, overWifi = true) },
                        enabled = running == null,
                    )
                }
            }
        }
        if (library.items.isEmpty()) {
            item(key = "empty") { EmptyLibrary(library) }
        }
        programs.forEach { entry ->
            item(key = "item/${entry.id}") {
                val runs = if (connected != null) deviceBuild else seen?.build.orEmpty()
                val back = Rollback.target(entry, runs, seen?.versionsOf(entry.id).orEmpty())
                LibraryItemCard(
                    item = entry,
                    previewPath = library.previews[entry.id],
                    action = InstallAction.of(entry, deviceBuild),
                    running = running?.takeIf { it.itemId == entry.id },
                    enabled = canInstall && running == null,
                    onInstall = { startInstall(entry.id) },
                    onCancel = musicLink::cancelInstall,
                    extra = back?.let { to ->
                        {
                            RollbackRow(
                                version = to.version,
                                ranHere = to.version in seen?.versionsOf(entry.id).orEmpty(),
                                more = Rollback.others(entry, runs).size > 1,
                                enabled = canRollBack,
                                onRollBack = { rollBack(entry, to) },
                                onMore = {
                                    haptics.tap()
                                    pickingVersion = entry
                                },
                            )
                        }
                    },
                )
            }
        }
        shows.forEachIndexed { index, entry ->
            item(key = "show/${entry.id}") {
                val onDisplay = deviceShows?.entry(entry.id) != null
                LibraryItemCard(
                    item = entry,
                    previewPath = library.previews[entry.id],
                    action = InstallAction.ofShow(entry, deviceShows),
                    running = running?.takeIf { it.itemId == entry.id },
                    enabled = canInstallShows && running == null,
                    onInstall = { startInstall(entry.id) },
                    onCancel = musicLink::cancelInstall,
                    header = if (index == 0) stringResource(R.string.library_shows_header) else null,
                    footer = if (index == shows.lastIndex && !canInstallShows) {
                        stringResource(if (connected == null) R.string.library_shows_footer_connect else R.string.library_shows_footer_unsupported)
                    } else {
                        null
                    },
                    extra = if (onDisplay && running?.itemId != entry.id) {
                        {
                            ShowControls(
                                isScreensaver = deviceShows?.screensaver == entry.id,
                                onScreensaver = { on -> musicLink.setScreensaver(if (on) entry.id else "") },
                                onRemove = {
                                    haptics.tap()
                                    removing = entry
                                },
                            )
                        }
                    } else {
                        null
                    },
                )
            }
        }
        val saver = deviceShows?.takeIf { it.screensaver.isNotEmpty() }
        if (saver != null && canInstallShows) {
            item(key = "screensaver") { ScreensaverDelay(saver, onPick = { musicLink.setScreensaver(saver.screensaver, it) }) }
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

    val toRemove = removing
    IOSAlertDialog(
        visible = toRemove != null,
        title = stringResource(R.string.library_remove_title, toRemove?.name ?: ""),
        message = stringResource(R.string.library_remove_message),
        onDismissRequest = { removing = null },
        actions = listOf(
            AlertAction(stringResource(R.string.common_cancel), AlertActionStyle.Cancel) { removing = null },
            AlertAction(stringResource(R.string.library_remove), AlertActionStyle.Destructive) {
                toRemove?.let { musicLink.deleteShow(it.id) }
                removing = null
            },
        ),
    )

    val picking = pickingVersion
    IOSAlertDialog(
        visible = picking != null,
        title = stringResource(R.string.library_versions_title),
        message = stringResource(R.string.library_versions_message, picking?.name ?: ""),
        onDismissRequest = { pickingVersion = null },
        actions = buildList {
            if (picking != null) {
                val runs = if (connected != null) deviceBuild else seen?.build.orEmpty()
                Rollback.others(picking, runs).forEach { to ->
                    add(
                        AlertAction(stringResource(R.string.library_version_action, to.version)) {
                            pickingVersion = null
                            if (canRollBack) rollBack(picking, to)
                        },
                    )
                }
            }
            add(AlertAction(stringResource(R.string.common_cancel), AlertActionStyle.Cancel) { pickingVersion = null })
        },
    )

    // ---- outcome ----------------------------------------------------------------------------
    val done = install as? InstallState.Done
    val doneItem = done?.let { d -> library.items.firstOrNull { it.id == d.itemId } }
    IOSAlertDialog(
        visible = done != null,
        title = stringResource(R.string.library_done_title),
        message = doneItem?.let {
            if (it.isShow) {
                val saverNow = deviceShows?.screensaver == it.id
                stringResource(if (saverNow) R.string.library_done_show_saver else R.string.library_done_show, it.name)
            } else {
                stringResource(R.string.library_done_message, it.name, BuildId.from(done.build)?.version ?: it.version)
            }
        },
        onDismissRequest = musicLink::dismissInstall,
        actions = listOf(AlertAction(stringResource(R.string.common_done), AlertActionStyle.Cancel, musicLink::dismissInstall)),
    )

    val failed = (install as? InstallState.Failed)?.takeIf { it.problem != InstallProblem.CANCELLED }
    val failedItem = failed?.let { f -> library.items.firstOrNull { it.id == f.itemId } }
    val device = settings.savedDevice
    // Failures after the hand-over: the display waits in its updater (on its own Wi-Fi), where
    // Bluetooth can't reach it, so a retry has to go over its Wi-Fi.
    val inUpdater = failed != null && failedItem?.isShow != true && failed.problem in setOf(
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
                    startInstall(failedItem.id, overWifi = true, build = lastBuild)
                },
            )
        }
        // (not when only the Wi-Fi way can work: a Bluetooth retry would just say "not connected")
        if (failedItem != null && failed?.problem?.retryable() == true && !(inUpdater && offerWifi)) {
            val overWifi = lastOverWifi
            val build = lastBuild
            add(
                AlertAction(stringResource(R.string.library_try_again)) {
                    musicLink.dismissInstall()
                    startInstall(failedItem.id, overWifi, build)
                },
            )
        }
    }
    IOSAlertDialog(
        visible = failed != null,
        title = stringResource(R.string.library_failed_title, failedItem?.name ?: ""),
        message = failed?.let { problemText(it, isShow = failedItem?.isShow == true) },
        onDismissRequest = musicLink::dismissInstall,
        actions = actions,
    )
}

private fun InstallProblem.retryable(): Boolean = when (this) {
    InstallProblem.OLD_ANDROID, InstallProblem.TOO_BIG, InstallProblem.NO_ROOM, InstallProblem.NOT_SUPPORTED, InstallProblem.NO_UPDATER,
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
    header: String? = null,
    footer: String? = null,
    /** Below the install button (installed shows: the screensaver switch and Remove). */
    extra: (@Composable () -> Unit)? = null,
) {
    val colors = AppleTheme.colors
    val typography = AppleTheme.typography
    GroupedSection(header = header, footer = footer) {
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
                        .aspectRatio(if (item.isShow) 1f else 3f / 4f),
                )
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    AppleText(text = item.name, style = typography.title3, maxLines = 2)
                    AppleText(
                        text = stringResource(
                            if (item.isShow) R.string.library_show_meta else R.string.library_item_meta,
                            item.version,
                            formatByteCount(item.size),
                        ),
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
                InstallProgress(running, item.isShow, onCancel)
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
                extra?.invoke()
            }
        }
    }
}

/** An installed show: the screensaver switch and Remove. */
@Composable
private fun ShowControls(isScreensaver: Boolean, onScreensaver: (Boolean) -> Unit, onRemove: () -> Unit) {
    val colors = AppleTheme.colors
    Column(Modifier.fillMaxWidth()) {
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            AppleText(
                stringResource(R.string.library_use_as_screensaver),
                style = AppleTheme.typography.body,
                modifier = Modifier.weight(1f),
            )
            IOSSwitch(checked = isScreensaver, onCheckedChange = onScreensaver)
        }
        PlainTextButton(
            text = stringResource(R.string.library_remove_from_display),
            onClick = onRemove,
            color = colors.systemRed,
        )
    }
}

/** When the screensaver starts: an inline choice (the display keeps it). */
@Composable
private fun ScreensaverDelay(shows: DeviceShows, onPick: (Int) -> Unit) {
    val haptics = LocalAppHaptics.current
    GroupedSection(
        header = stringResource(R.string.library_screensaver_header),
        footer = stringResource(R.string.library_screensaver_footer),
    ) {
        for (seconds in SCREENSAVER_DELAYS) {
            CheckmarkRow(
                title = delayLabel(seconds),
                selected = shows.delaySec == seconds,
                onClick = {
                    haptics.tap()
                    onPick(seconds)
                },
            )
        }
    }
}

private val SCREENSAVER_DELAYS = listOf(30, 60, 120, 300)

@Composable
private fun delayLabel(seconds: Int): String =
    if (seconds < 60) {
        stringResource(R.string.library_screensaver_after_seconds, seconds)
    } else {
        val minutes = seconds / 60
        androidx.compose.ui.res.pluralStringResource(R.plurals.library_screensaver_after_minutes, minutes, minutes)
    }

@Composable
private fun InstallProgress(running: InstallState.Running, isShow: Boolean, onCancel: () -> Unit) {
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
                        InstallStep.SENDING -> if (isShow) R.string.library_step_sending_show else R.string.library_step_sending
                        InstallStep.RESTARTING -> R.string.library_step_restarting
                    },
                ),
                style = AppleTheme.typography.subheadline,
                modifier = Modifier.weight(1f),
            )
            PlainTextButton(text = stringResource(R.string.common_cancel), onClick = onCancel)
        }
        Spacer(Modifier.height(8.dp))
        ProgressBar(progress = overallProgress(running, isShow), tint = colors.tint, track = colors.systemFill)
    }
}

/** The whole install as one bar: downloading, then sending, are the long parts. */
private fun overallProgress(running: InstallState.Running, isShow: Boolean): Float {
    val p = running.progress ?: 0f
    if (isShow) { // download (quick, small), then Bluetooth
        return (if (running.step == InstallStep.DOWNLOADING) 0.15f * p else 0.15f + 0.85f * p).coerceIn(0f, 1f)
    }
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

/** A decoded preview: a still picture, or (Android 9+) an animation (a show's animated WebP). */
private sealed interface PreviewImage {
    class Still(val bitmap: ImageBitmap) : PreviewImage

    /** An AnimatedImageDrawable (Android 9+); only used through [Animatable]. */
    class Animated(val drawable: Drawable) : PreviewImage {
        fun start() = (drawable as? Animatable)?.start()

        fun stop() = (drawable as? Animatable)?.stop()
    }
}

private fun loadPreview(path: String): PreviewImage? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val drawable = runCatching { ImageDecoder.decodeDrawable(ImageDecoder.createSource(File(path))) }.getOrNull()
        if (drawable is Animatable) return PreviewImage.Animated(drawable)
    }
    return BitmapFactory.decodeFile(path)?.let { PreviewImage.Still(it.asImageBitmap()) }
}

/** The preview picture from disk (decoded off the main thread, animated if it moves); a gradient until it's there. */
@Composable
private fun PreviewPicture(path: String?, description: String, modifier: Modifier = Modifier) {
    val preview by produceState<PreviewImage?>(initialValue = null, path) {
        value = path?.let { p -> withContext(Dispatchers.IO) { runCatching { loadPreview(p) }.getOrNull() } }
    }
    Box(modifier.clip(AppleShapes.smallArtwork)) {
        val shown = preview
        if (shown is PreviewImage.Animated) {
            DisposableEffect(shown) {
                shown.start()
                onDispose { shown.stop() }
            }
            AndroidView(
                factory = { context ->
                    ImageView(context).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        contentDescription = description
                    }
                },
                update = { view -> if (view.drawable !== shown.drawable) view.setImageDrawable(shown.drawable) },
                modifier = Modifier.fillMaxSize(),
            )
        } else if (shown is PreviewImage.Still) {
            Image(bitmap = shown.bitmap, contentDescription = description, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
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

/**
 * The Display Program row: what a connected display runs, else what it ran when last seen ("…, 2
 * hours ago"), or the version that didn't start after the last install; null = nothing known.
 */
@Composable
private fun displayProgramText(connected: Boolean, deviceBuild: String, seen: DisplayProgram?, library: LibraryState): String? {
    if (connected) return runningText(deviceBuild, library)
    seen ?: return null
    seen.didntStart?.let { failed ->
        val version = BuildId.from(failed)?.version ?: failed
        return stringResource(R.string.library_running_didnt_start, version)
    }
    if (seen.build.isEmpty()) return null
    val what = runningText(seen.build, library)
    if (seen.seenAt <= 0L) return what
    val ago = DateUtils.getRelativeTimeSpanString(seen.seenAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
    return stringResource(R.string.library_running_seen, what, ago.replaceFirstChar { it.lowercase() })
}

/** Under a program's button: the earlier version Roll Back puts back, and the others. */
@Composable
private fun RollbackRow(version: String, ranHere: Boolean, more: Boolean, enabled: Boolean, onRollBack: () -> Unit, onMore: () -> Unit) {
    val colors = AppleTheme.colors
    val typography = AppleTheme.typography
    Spacer(Modifier.height(8.dp))
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppleText(
            text = stringResource(if (ranHere) R.string.library_rollback_ran else R.string.library_rollback_earlier, version),
            style = typography.footnote,
            color = colors.secondaryLabel,
            modifier = Modifier.weight(1f),
        )
        if (more) PlainTextButton(text = stringResource(R.string.library_rollback_more), onClick = onMore, enabled = enabled)
        Spacer(Modifier.width(12.dp))
        PlainTextButton(text = stringResource(R.string.library_rollback), onClick = onRollBack, enabled = enabled)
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
private fun problemText(failed: InstallState.Failed, isShow: Boolean): String {
    val text = stringResource(
        when (failed.problem) {
            InstallProblem.NOT_CONNECTED -> R.string.library_problem_not_connected
            InstallProblem.NOT_SUPPORTED -> if (isShow) R.string.library_show_problem_not_supported else R.string.library_problem_not_supported
            InstallProblem.NO_UPDATER -> R.string.library_problem_no_updater
            InstallProblem.UPDATER_TOO_OLD -> R.string.library_problem_updater_too_old
            InstallProblem.NO_ANSWER -> if (isShow) R.string.library_show_problem_no_answer else R.string.library_problem_no_answer
            InstallProblem.OLD_ANDROID -> R.string.library_problem_old_android
            InstallProblem.WIFI_OFF -> R.string.library_problem_wifi_off
            InstallProblem.DOWNLOAD_FAILED -> R.string.library_problem_download_failed
            InstallProblem.CORRUPT_DOWNLOAD -> R.string.library_problem_corrupt_download
            InstallProblem.WIFI_NOT_JOINED -> R.string.library_problem_wifi_not_joined
            InstallProblem.UPDATER_UNREACHABLE -> R.string.library_problem_updater_unreachable
            InstallProblem.TOO_BIG -> if (isShow) R.string.library_show_problem_too_big else R.string.library_problem_too_big
            InstallProblem.NO_ROOM -> R.string.library_problem_no_room
            InstallProblem.UPLOAD_FAILED -> if (isShow) R.string.library_show_problem_interrupted else R.string.library_problem_upload_failed
            InstallProblem.REJECTED -> if (isShow) R.string.library_show_problem_rejected else R.string.library_problem_rejected
            InstallProblem.DIDNT_COME_BACK -> R.string.library_problem_didnt_come_back
            InstallProblem.WRONG_BUILD -> R.string.library_problem_wrong_build
            InstallProblem.CANCELLED -> R.string.library_problem_cancelled
            InstallProblem.INTERNAL -> R.string.library_problem_internal
        },
    )
    val detail = failed.detail?.takeIf { it.isNotBlank() } ?: return text
    return stringResource(R.string.library_problem_detail, text, detail)
}
