package com.havi.musiclink.ui.screens.nowplaying

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.havi.musiclink.R
import com.havi.musiclink.core.model.ConnectionState
import com.havi.musiclink.core.model.MediaCommand
import com.havi.musiclink.core.model.NowPlaying
import com.havi.musiclink.core.model.PlaybackStatus
import com.havi.musiclink.core.model.SourceFilter
import com.havi.musiclink.ui.LocalMusicLink
import com.havi.musiclink.ui.components.AppleText
import com.havi.musiclink.ui.components.FilledCapsuleButton
import com.havi.musiclink.ui.components.IOSActivityIndicator
import com.havi.musiclink.ui.components.IconTile
import com.havi.musiclink.ui.components.LocalBottomBarInset
import com.havi.musiclink.ui.components.MarqueeText
import com.havi.musiclink.ui.components.PlainTextButton
import com.havi.musiclink.ui.components.StatusDot
import com.havi.musiclink.ui.components.StatusPill
import com.havi.musiclink.ui.components.TintedCapsuleButton
import com.havi.musiclink.ui.icons.Symbols
import com.havi.musiclink.ui.system.RestrictedSettingsMayApply
import com.havi.musiclink.ui.system.rememberSystemActions
import com.havi.musiclink.ui.theme.AppleShapes
import com.havi.musiclink.ui.theme.AppleTheme
import com.havi.musiclink.ui.theme.DarkAppearance
import kotlinx.coroutines.delay

/** Identity of a track, used to key crossfades (artwork, ambient background). */
@Immutable
data class TrackKey(val packageName: String, val title: String, val artist: String, val album: String)

private val NowPlaying.key: TrackKey get() = TrackKey(packageName, title, artist, album)

/** Playing or about to play — Apple Music keeps the artwork large while buffering. */
private val NowPlaying.isActivelyPlaying: Boolean
    get() = status == PlaybackStatus.PLAYING || status == PlaybackStatus.BUFFERING

/** How long a tapped play/pause state is trusted before the player has confirmed it. */
private const val OptimisticStateMillis = 1_500L

/**
 * The hero screen: Apple Music's full-screen player, mirrored from the phone. Always dark.
 */
@Composable
fun NowPlayingScreen(onShowDevices: () -> Unit, modifier: Modifier = Modifier) {
    val musicLink = LocalMusicLink.current
    val nowPlaying by musicLink.nowPlaying.collectAsStateWithLifecycle()
    val connection by musicLink.connection.collectAsStateWithLifecycle()
    val permissions by musicLink.permissions.collectAsStateWithLifecycle()
    val settings by musicLink.settings.collectAsStateWithLifecycle()
    // (artProgress, not stats: watching stats would read the signal strength every 5 s)
    val artProgress by musicLink.artProgress.collectAsStateWithLifecycle()
    val coverMotion by musicLink.phoneCoverMotion.collectAsStateWithLifecycle()
    val systemActions = rememberSystemActions()

    DarkAppearance {
        CompositionLocalProvider(
            LocalPhoneCoverMotion provides coverMotion,
            LocalShowMovingParts provides settings.showMovingParts,
        ) {
            NowPlayingContent(
                nowPlaying = nowPlaying,
                connection = connection,
                hasNotificationAccess = permissions.notificationAccess,
                appleMusicInstalled = permissions.appleMusicInstalled,
                sourceFilter = settings.sourceFilter,
                artProgress = if (settings.sendArtwork) artProgress else null,
                onShowDevices = onShowDevices,
                onCommand = musicLink::sendMediaCommand,
                onSeek = musicLink::seekTo,
                onGrantAccess = systemActions::openNotificationAccessSettings,
                onOpenAppInfo = systemActions::openAppDetails,
                onOpenAppleMusic = { systemActions.openAppleMusic() },
                modifier = modifier,
            )
        }
    }
}

@Composable
private fun NowPlayingContent(
    nowPlaying: NowPlaying?,
    connection: ConnectionState,
    hasNotificationAccess: Boolean,
    appleMusicInstalled: Boolean,
    sourceFilter: SourceFilter,
    artProgress: Float?,
    onShowDevices: () -> Unit,
    onCommand: (MediaCommand) -> Unit,
    onSeek: (Long) -> Unit,
    onGrantAccess: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onOpenAppleMusic: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val track = nowPlaying.takeIf { hasNotificationAccess }

    // Flip play/pause (and the artwork size) the instant it's tapped; the player confirms shortly.
    var optimisticPlaying by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(track?.status) { optimisticPlaying = null }
    LaunchedEffect(optimisticPlaying) {
        if (optimisticPlaying != null) {
            delay(OptimisticStateMillis)
            optimisticPlaying = null
        }
    }
    val isPlaying = optimisticPlaying ?: (track?.isActivelyPlaying == true)
    val sendCommand: (MediaCommand) -> Unit = { command ->
        when (command) {
            MediaCommand.PLAY -> optimisticPlaying = true
            MediaCommand.PAUSE -> optimisticPlaying = false
            else -> Unit
        }
        onCommand(command)
    }

    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottomInset = LocalBottomBarInset.current

    Box(modifier.fillMaxSize()) {
        AmbientBackground(
            artwork = track?.artwork,
            trackKey = track?.key,
            animate = isPlaying,
        )
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .padding(top = statusBarTop, bottom = bottomInset)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .padding(horizontal = 24.dp),
        ) {
            val landscape = maxWidth > maxHeight
            val header: @Composable () -> Unit = {
                NowPlayingHeader(
                    sourceLabel = track?.appLabel,
                    connection = connection,
                    onShowDevices = onShowDevices,
                )
            }
            // In landscape the player puts the header beside the artwork, above its controls.
            val headerInControls = landscape && hasNotificationAccess && track != null
            Column(Modifier.fillMaxSize()) {
                if (!headerInControls) header()
                when {
                    !hasNotificationAccess -> AccessRequired(
                        onGrantAccess = onGrantAccess,
                        onOpenAppInfo = onOpenAppInfo,
                        modifier = Modifier.weight(1f),
                    )
                    track == null -> NotPlaying(
                        appleMusicInstalled = appleMusicInstalled,
                        sourceFilter = sourceFilter,
                        onOpenAppleMusic = onOpenAppleMusic,
                        modifier = Modifier.weight(1f),
                    )
                    landscape -> LandscapePlayer(
                        track = track,
                        isPlaying = isPlaying,
                        artProgress = artProgress,
                        onCommand = sendCommand,
                        onSeek = onSeek,
                        header = header,
                        modifier = Modifier.weight(1f),
                    )
                    else -> PortraitPlayer(
                        track = track,
                        isPlaying = isPlaying,
                        artProgress = artProgress,
                        onCommand = sendCommand,
                        onSeek = onSeek,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Player layouts
// ---------------------------------------------------------------------------------------------

@Composable
private fun PortraitPlayer(
    track: NowPlaying,
    isPlaying: Boolean,
    artProgress: Float?,
    onCommand: (MediaCommand) -> Unit,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        BoxWithConstraints(
            Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            val side = min(maxWidth, maxHeight - 24.dp).coerceAtLeast(120.dp)
            ArtworkView(
                artwork = track.artwork,
                trackKey = track.key,
                isPlaying = isPlaying,
                size = side,
                contentDescription = artworkDescription(track),
            )
        }
        PlayerControls(track, isPlaying, artProgress, onCommand, onSeek)
    }
}

@Composable
private fun LandscapePlayer(
    track: NowPlaying,
    isPlaying: Boolean,
    artProgress: Float?,
    onCommand: (MediaCommand) -> Unit,
    onSeek: (Long) -> Unit,
    header: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
        BoxWithConstraints(
            Modifier
                .weight(1f)
                .fillMaxHeight(),
            contentAlignment = Alignment.Center,
        ) {
            val side = min(maxWidth, maxHeight - 16.dp).coerceAtLeast(96.dp)
            ArtworkView(
                artwork = track.artwork,
                trackKey = track.key,
                isPlaying = isPlaying,
                size = side,
                contentDescription = artworkDescription(track),
            )
        }
        Spacer(Modifier.width(28.dp))
        // Landscape phones are short: compact controls, and scrolling as a last resort at very
        // large text sizes rather than clipping.
        Column(
            Modifier
                .weight(1.1f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.Center,
        ) {
            header()
            Spacer(Modifier.height(4.dp))
            PlayerControls(track, isPlaying, artProgress, onCommand, onSeek, compact = true)
        }
    }
}

@Composable
private fun PlayerControls(
    track: NowPlaying,
    isPlaying: Boolean,
    artProgress: Float?,
    onCommand: (MediaCommand) -> Unit,
    onSeek: (Long) -> Unit,
    compact: Boolean = false,
) {
    Column(Modifier.fillMaxWidth()) {
        TrackTitles(track)
        Spacer(Modifier.height(if (compact) 10.dp else 18.dp))
        Scrubber(nowPlaying = track, onSeek = onSeek)
        Spacer(Modifier.height(if (compact) 0.dp else 4.dp))
        TransportControls(isPlaying = isPlaying, actions = track.actions, onCommand = onCommand, compact = compact)
        ArtTransferStatus(progress = artProgress)
    }
}

@Composable
private fun TrackTitles(track: NowPlaying) {
    val typography = AppleTheme.typography
    val secondLine = track.artist.ifBlank { track.album }
    Column(Modifier.fillMaxWidth()) {
        MarqueeText(
            text = track.title.ifBlank { stringResource(R.string.nowplaying_unknown_title) },
            style = typography.title2.copy(fontWeight = FontWeight.SemiBold),
            color = Color.White,
            modifier = Modifier.fillMaxWidth(),
        )
        if (secondLine.isNotBlank()) {
            MarqueeText(
                text = secondLine,
                style = typography.title3.copy(fontWeight = FontWeight.Normal),
                color = Color.White.copy(alpha = 0.6f),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun artworkDescription(track: NowPlaying): String {
    val album = track.album.ifBlank { track.title }
    return stringResource(R.string.nowplaying_artwork_description, album)
}

/** "Sending artwork to ESP32…" with a hairline progress capsule, only while a transfer runs. */
@Composable
private fun ArtTransferStatus(progress: Float?) {
    var lastProgress by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(progress) {
        if (progress != null) lastProgress = progress
    }
    val shown by animateFloatAsState(targetValue = lastProgress, label = "artTransferProgress")
    Box(
        Modifier
            .fillMaxWidth()
            .height(28.dp),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedVisibility(visible = progress != null, enter = fadeIn(), exit = fadeOut()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AppleText(
                    text = stringResource(R.string.nowplaying_sending_artwork),
                    style = AppleTheme.typography.caption1,
                    color = Color.White.copy(alpha = 0.6f),
                )
                Box(
                    Modifier
                        .width(44.dp)
                        .height(3.dp)
                        .clip(AppleShapes.capsule)
                        .background(Color.White.copy(alpha = 0.2f)),
                ) {
                    Box(
                        Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(shown.coerceIn(0f, 1f))
                            .background(Color.White.copy(alpha = 0.85f)),
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Header
// ---------------------------------------------------------------------------------------------

@Composable
private fun NowPlayingHeader(
    sourceLabel: String?,
    connection: ConnectionState,
    onShowDevices: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            if (sourceLabel != null) {
                AppleText(
                    text = stringResource(R.string.nowplaying_playing_from).uppercase(),
                    style = AppleTheme.typography.caption2.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White.copy(alpha = 0.55f),
                    maxLines = 1,
                )
                AppleText(
                    text = sourceLabel,
                    style = AppleTheme.typography.subheadline.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                    maxLines = 1,
                )
            }
        }
        DeviceStatusPill(connection = connection, onClick = onShowDevices)
    }
}

@Composable
private fun DeviceStatusPill(connection: ConnectionState, onClick: () -> Unit) {
    val colors = AppleTheme.colors
    val text = when (connection) {
        is ConnectionState.Connected ->
            stringResource(R.string.nowplaying_device_connected, connection.device.displayName)
        is ConnectionState.Connecting -> stringResource(R.string.nowplaying_device_connecting)
        ConnectionState.BluetoothOff -> stringResource(R.string.nowplaying_device_bluetooth_off)
        else -> stringResource(R.string.nowplaying_device_not_connected)
    }
    StatusPill(
        text = text,
        modifier = Modifier.widthIn(max = 220.dp),
        containerColor = Color.White.copy(alpha = 0.14f),
        contentColor = Color.White.copy(alpha = 0.92f),
        onClick = onClick,
        onClickLabel = stringResource(R.string.nowplaying_device_pill_action),
        leading = {
            when (connection) {
                is ConnectionState.Connected -> StatusDot(colors.systemGreen)
                is ConnectionState.Connecting -> IOSActivityIndicator(size = 13.dp, color = Color.White)
                else -> StatusDot(Color.White.copy(alpha = 0.4f))
            }
        },
    )
}

// ---------------------------------------------------------------------------------------------
// Empty states
// ---------------------------------------------------------------------------------------------

@Composable
private fun NotPlaying(
    appleMusicInstalled: Boolean,
    sourceFilter: SourceFilter,
    onOpenAppleMusic: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val typography = AppleTheme.typography
    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val artSide: Dp = min(maxWidth * 0.78f, maxHeight * 0.48f)
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            ArtworkView(
                artwork = null,
                trackKey = null,
                isPlaying = false,
                size = artSide,
                contentDescription = null,
            )
            Spacer(Modifier.height(20.dp))
            AppleText(
                text = stringResource(R.string.nowplaying_not_playing_title),
                style = typography.title2,
                color = Color.White,
                textAlign = TextAlign.Center,
            )
            AppleText(
                text = stringResource(
                    if (sourceFilter == SourceFilter.APPLE_MUSIC) {
                        R.string.nowplaying_not_playing_apple_music
                    } else {
                        R.string.nowplaying_not_playing_any_app
                    },
                ),
                style = typography.subheadline,
                color = Color.White.copy(alpha = 0.6f),
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(top = 6.dp)
                    .widthIn(max = 320.dp),
            )
            Spacer(Modifier.height(22.dp))
            if (appleMusicInstalled) {
                TintedCapsuleButton(
                    text = stringResource(R.string.nowplaying_open_apple_music),
                    onClick = onOpenAppleMusic,
                    symbol = Symbols.MusicNote,
                    tint = Color.White,
                    containerColor = Color.White.copy(alpha = 0.16f),
                )
            } else {
                AppleText(
                    text = stringResource(R.string.nowplaying_apple_music_missing),
                    style = typography.footnote,
                    color = Color.White.copy(alpha = 0.5f),
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun AccessRequired(onGrantAccess: () -> Unit, onOpenAppInfo: () -> Unit, modifier: Modifier = Modifier) {
    val colors = AppleTheme.colors
    val typography = AppleTheme.typography
    Box(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .padding(vertical = 16.dp)
                .widthIn(max = 420.dp)
                .fillMaxWidth()
                .clip(AppleShapes.card)
                .background(Color.White.copy(alpha = 0.10f))
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            IconTile(
                symbol = Symbols.Waveform,
                background = colors.accent,
                size = 56.dp,
                glyphSize = 32.dp,
            )
            Spacer(Modifier.height(16.dp))
            AppleText(
                text = stringResource(R.string.nowplaying_access_title),
                style = typography.title3,
                color = Color.White,
                textAlign = TextAlign.Center,
            )
            AppleText(
                text = stringResource(R.string.nowplaying_access_message),
                style = typography.subheadline,
                color = Color.White.copy(alpha = 0.7f),
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 6.dp),
            )
            Spacer(Modifier.height(20.dp))
            FilledCapsuleButton(
                text = stringResource(R.string.nowplaying_access_button),
                onClick = onGrantAccess,
                shape = AppleShapes.largeButton,
                modifier = Modifier.fillMaxWidth(),
            )
            if (RestrictedSettingsMayApply) {
                // Sideloaded apps (like a CI build) get Notification Access greyed out on
                // Android 13+ until "Allow restricted settings" is chosen in App Info.
                AppleText(
                    text = stringResource(R.string.permissions_restricted_hint),
                    style = typography.footnote,
                    color = Color.White.copy(alpha = 0.6f),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 16.dp),
                )
                PlainTextButton(
                    text = stringResource(R.string.permissions_open_app_info),
                    onClick = onOpenAppInfo,
                    color = Color.White,
                    style = typography.subheadline.copy(fontWeight = FontWeight.SemiBold),
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}
