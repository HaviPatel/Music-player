package com.havi.musiclink.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.havi.musiclink.R
import com.havi.musiclink.ui.LocalMusicLink
import com.havi.musiclink.ui.components.IOSTabBar
import com.havi.musiclink.ui.components.LocalBottomBarInset
import com.havi.musiclink.ui.components.LocalTabBarScrollEdge
import com.havi.musiclink.ui.components.TabBarHeight
import com.havi.musiclink.ui.components.TabBarItem
import com.havi.musiclink.ui.components.TabBarScrollEdge
import com.havi.musiclink.ui.components.backdropSource
import com.havi.musiclink.ui.components.rememberBackdropState
import com.havi.musiclink.ui.icons.Symbols
import com.havi.musiclink.ui.navigation.AppNavigator
import com.havi.musiclink.ui.navigation.IOSNavigationStack
import com.havi.musiclink.ui.navigation.Route
import com.havi.musiclink.ui.navigation.Tab
import com.havi.musiclink.ui.screens.devices.DeviceDetailScreen
import com.havi.musiclink.ui.screens.devices.DevicesScreen
import com.havi.musiclink.ui.screens.display.DisplayScreen
import com.havi.musiclink.ui.screens.library.LibraryScreen
import com.havi.musiclink.ui.screens.nowplaying.NowPlayingScreen
import com.havi.musiclink.ui.screens.settings.DiagnosticsScreen
import com.havi.musiclink.ui.screens.settings.SettingsScreen
import com.havi.musiclink.ui.theme.DarkAppearance

/** True when the immersive (always-dark) Now Playing page is what's on screen. */
val AppNavigator.isShowingNowPlaying: Boolean
    get() = selectedTab == Tab.NowPlaying && currentRoute == Route.NowPlaying

/**
 * UITabBarController: Now Playing / Library / Devices / Settings, each with its own navigation stack whose
 * pages (and scroll positions) survive tab switches. Content scrolls under the frosted tab bar.
 */
@Composable
fun MainScreen(navigator: AppNavigator, modifier: Modifier = Modifier) {
    val tabBackdrop = rememberBackdropState()
    val tabStates = rememberSaveableStateHolder()
    val tabBarScrollEdge = remember { TabBarScrollEdge() }
    val navigationBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    // Back from the root of Library/Devices/Settings returns to Now Playing before leaving the app.
    BackHandler(enabled = navigator.selectedTab != Tab.NowPlaying && navigator.currentStack.size == 1) {
        navigator.select(Tab.NowPlaying)
    }

    val tabItems = listOf(
        TabBarItem(stringResource(R.string.tab_now_playing), Symbols.PlayCircleFill),
        TabBarItem(stringResource(R.string.tab_library), Symbols.SquareGrid2x2Fill),
        TabBarItem(stringResource(R.string.tab_devices), Symbols.AntennaRadiowaves),
        TabBarItem(stringResource(R.string.tab_settings), Symbols.GearshapeFill),
    )

    CompositionLocalProvider(LocalTabBarScrollEdge provides tabBarScrollEdge) {
        Box(modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .backdropSource(tabBackdrop),
            ) {
                CompositionLocalProvider(LocalBottomBarInset provides TabBarHeight + navigationBarBottom) {
                    val tab = navigator.selectedTab
                    tabStates.SaveableStateProvider("tab/${tab.name}") {
                        key(tab) {
                            IOSNavigationStack(
                                backStack = navigator.stack(tab),
                                onPop = { navigator.pop() },
                                stateKey = { route -> "${tab.name}/${route.name}" },
                            ) { route ->
                                RouteContent(route = route, navigator = navigator)
                            }
                        }
                    }
                }
            }

            Box(Modifier.align(Alignment.BottomCenter)) {
                // Over the immersive player the bar takes the dark material, like Apple Music's.
                DarkAppearance(enabled = navigator.isShowingNowPlaying) {
                    IOSTabBar(
                        items = tabItems,
                        selectedIndex = navigator.selectedTab.ordinal,
                        onSelect = { index -> navigator.select(Tab.entries[index]) },
                        backdrop = tabBackdrop,
                    )
                }
            }
        }
    }
}

@Composable
private fun RouteContent(route: Route, navigator: AppNavigator) {
    when (route) {
        Route.NowPlaying -> NowPlayingScreen(onShowDevices = { navigator.select(Tab.Devices) })
        Route.Devices -> DevicesScreen(onShowDeviceDetail = { navigator.push(Route.DeviceDetail) })
        Route.DeviceDetail -> DeviceDetailScreen(
            onBack = { navigator.pop() },
            onShowDisplay = { navigator.push(Route.Display) },
        )
        Route.Settings -> SettingsScreen(
            onShowDiagnostics = { navigator.push(Route.Diagnostics) },
            onShowDisplay = { navigator.push(Route.Display) },
        )
        Route.Diagnostics -> DiagnosticsScreen(onBack = { navigator.pop() })
        Route.Display -> DisplayScreen(onBack = { navigator.pop() }, backTitle = displayBackTitle(navigator))
        Route.Library -> LibraryScreen(onShowDevices = { navigator.select(Tab.Devices) })
    }
}

/**
 * The back button names the page underneath: Settings, or the device's name when Display was
 * opened from its detail page. Captured when the page appears, so it doesn't change while the
 * page slides away (by then Display is no longer in the stack).
 */
@Composable
private fun displayBackTitle(navigator: AppNavigator): String? {
    val previous = remember {
        navigator.currentStack.let { stack -> stack.getOrNull(stack.lastIndexOf(Route.Display) - 1) }
    }
    val settings by LocalMusicLink.current.settings.collectAsStateWithLifecycle()
    return when (previous) {
        Route.Settings -> stringResource(R.string.settings_title)
        Route.DeviceDetail -> settings.savedDevice?.displayName ?: stringResource(R.string.devices_title)
        else -> null
    }
}
