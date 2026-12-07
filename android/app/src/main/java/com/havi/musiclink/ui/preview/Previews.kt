package com.havi.musiclink.ui.preview

import android.content.res.Configuration
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import com.havi.musiclink.core.MusicLinkFacade
import com.havi.musiclink.core.model.AppSettings
import com.havi.musiclink.core.model.ConnectionState
import com.havi.musiclink.core.model.DisplayMode
import com.havi.musiclink.core.model.DisplaySettings
import com.havi.musiclink.core.model.LinkStats
import com.havi.musiclink.core.model.PermissionStatus
import com.havi.musiclink.core.model.PlaybackStatus
import com.havi.musiclink.ui.LocalMusicLink
import com.havi.musiclink.ui.components.LocalBottomBarInset
import com.havi.musiclink.ui.components.TabBarHeight
import com.havi.musiclink.ui.navigation.rememberAppNavigator
import com.havi.musiclink.ui.screens.MainScreen
import com.havi.musiclink.ui.screens.devices.DeviceDetailScreen
import com.havi.musiclink.ui.screens.devices.DevicesScreen
import com.havi.musiclink.ui.screens.display.DisplayScreen
import com.havi.musiclink.ui.screens.nowplaying.NowPlayingScreen
import com.havi.musiclink.ui.screens.onboarding.PermissionsScreen
import com.havi.musiclink.ui.screens.onboarding.WelcomeScreen
import com.havi.musiclink.ui.screens.settings.DiagnosticsScreen
import com.havi.musiclink.ui.screens.settings.SettingsScreen
import com.havi.musiclink.ui.theme.MusicLinkTheme
import com.havi.musiclink.ui.theme.ProvideAppHaptics

/** Light + dark previews at iPhone 15-ish proportions. */
@Preview(name = "Light", showBackground = true, widthDp = 393, heightDp = 852)
@Preview(
    name = "Dark",
    showBackground = true,
    backgroundColor = 0xFF000000,
    uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL,
    widthDp = 393,
    heightDp = 852,
)
annotation class ScreenPreviews

/**
 * Wraps a screen for previews: fake facade, theme, and an inert activity-result registry so
 * permission launchers can be created outside an Activity.
 */
@Composable
fun PreviewHost(
    musicLink: MusicLinkFacade = remember { FakeMusicLink() },
    insideTabs: Boolean = true,
    content: @Composable () -> Unit,
) {
    val registryOwner = remember { InertActivityResultRegistryOwner() }
    CompositionLocalProvider(
        LocalMusicLink provides musicLink,
        LocalActivityResultRegistryOwner provides registryOwner,
        LocalBottomBarInset provides if (insideTabs) TabBarHeight else 0.dp,
    ) {
        MusicLinkTheme {
            ProvideAppHaptics(enabled = false, content = content)
        }
    }
}

private class InertActivityResultRegistryOwner : ActivityResultRegistryOwner {
    override val activityResultRegistry: ActivityResultRegistry = object : ActivityResultRegistry() {
        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) = Unit
    }
}

// ---------------------------------------------------------------------------------------------
// Screens
// ---------------------------------------------------------------------------------------------

@ScreenPreviews
@Composable
private fun WelcomePreview() {
    PreviewHost(insideTabs = false) { WelcomeScreen(onContinue = {}) }
}

@ScreenPreviews
@Composable
private fun PermissionsPreview() {
    val fake = remember {
        FakeMusicLink(
            permissions = PermissionStatus(
                notificationAccess = true,
                bluetoothPermissions = false,
                postNotifications = false,
                bluetoothEnabled = true,
                appleMusicInstalled = true,
            ),
            settings = AppSettings(),
        )
    }
    PreviewHost(musicLink = fake, insideTabs = false) { PermissionsScreen(onDone = {}, onSetUpLater = {}) }
}

@ScreenPreviews
@Composable
private fun NowPlayingPreview() {
    PreviewHost { NowPlayingScreen(onShowDevices = {}) }
}

@ScreenPreviews
@Composable
private fun NowPlayingPausedPreview() {
    val fake = remember {
        FakeMusicLink(
            nowPlaying = FakeMusicLink.sampleNowPlaying(status = PlaybackStatus.PAUSED),
            stats = LinkStats(artTransferProgress = 0.45f),
            connection = ConnectionState.Connecting(FakeMusicLink.SampleDevice, attempt = 2),
        )
    }
    PreviewHost(musicLink = fake) { NowPlayingScreen(onShowDevices = {}) }
}

@ScreenPreviews
@Composable
private fun NowPlayingEmptyPreview() {
    val fake = remember { FakeMusicLink(nowPlaying = null, connection = ConnectionState.Idle) }
    PreviewHost(musicLink = fake) { NowPlayingScreen(onShowDevices = {}) }
}

@ScreenPreviews
@Composable
private fun NowPlayingNoAccessPreview() {
    val fake = remember {
        FakeMusicLink(permissions = FakeMusicLink.AllGranted.copy(notificationAccess = false))
    }
    PreviewHost(musicLink = fake) { NowPlayingScreen(onShowDevices = {}) }
}

@ScreenPreviews
@Composable
private fun DevicesPreview() {
    PreviewHost { DevicesScreen(onShowDeviceDetail = {}) }
}

@ScreenPreviews
@Composable
private fun DevicesBluetoothOffPreview() {
    val fake = remember {
        FakeMusicLink(
            connection = ConnectionState.BluetoothOff,
            permissions = FakeMusicLink.AllGranted.copy(bluetoothEnabled = false),
        )
    }
    PreviewHost(musicLink = fake) { DevicesScreen(onShowDeviceDetail = {}) }
}

@ScreenPreviews
@Composable
private fun DeviceDetailPreview() {
    PreviewHost { DeviceDetailScreen(onBack = {}) }
}

@ScreenPreviews
@Composable
private fun SettingsPreview() {
    PreviewHost { SettingsScreen(onShowDiagnostics = {}) }
}

@ScreenPreviews
@Composable
private fun DisplayPreview() {
    PreviewHost { DisplayScreen(onBack = {}, backTitle = "Settings") }
}

@ScreenPreviews
@Composable
private fun DisplayLandscapeLyricsPreview() {
    val fake = remember {
        FakeMusicLink(display = DisplaySettings(rotation = 1, mode = DisplayMode.LYRICS, brightness = 220))
    }
    PreviewHost(musicLink = fake) { DisplayScreen(onBack = {}, backTitle = "MusicLink-2B3C") }
}

@ScreenPreviews
@Composable
private fun DisplayUnavailablePreview() {
    val fake = remember {
        FakeMusicLink(
            connection = ConnectionState.Disconnected(FakeMusicLink.SampleDevice),
            display = null,
        )
    }
    PreviewHost(musicLink = fake) { DisplayScreen(onBack = {}, backTitle = "Settings") }
}

@ScreenPreviews
@Composable
private fun DiagnosticsPreview() {
    PreviewHost { DiagnosticsScreen(onBack = {}) }
}

@ScreenPreviews
@Composable
private fun MainScreenPreview() {
    PreviewHost(insideTabs = false) { MainScreen(navigator = rememberAppNavigator()) }
}
