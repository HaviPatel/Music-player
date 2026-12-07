package com.havi.musiclink.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

/** The tabs of the main UI, in tab-bar order. */
enum class Tab(val root: Route) {
    NowPlaying(Route.NowPlaying),
    Library(Route.Library),
    Devices(Route.Devices),
    Settings(Route.Settings),
}

/** Every page that can appear in a tab's navigation stack. */
enum class Route {
    NowPlaying,
    Devices,
    DeviceDetail,
    Settings,
    Diagnostics,
    Display,
    Library,
}

/**
 * State-based navigation: the selected tab plus one push stack per tab (UITabBarController of
 * UINavigationControllers). Survives configuration changes and process death.
 */
@Stable
class AppNavigator internal constructor(
    initialTab: Tab,
    initialStacks: Map<Tab, List<Route>>,
) {
    var selectedTab by mutableStateOf(initialTab)
        private set

    private val stacks = mutableStateMapOf<Tab, List<Route>>().apply { putAll(initialStacks) }

    fun stack(tab: Tab): List<Route> = stacks[tab]?.takeIf { it.isNotEmpty() } ?: listOf(tab.root)

    val currentStack: List<Route> get() = stack(selectedTab)

    val currentRoute: Route get() = currentStack.last()

    /** Selects [tab]; re-selecting the current tab pops it to its root, as on iOS. */
    fun select(tab: Tab) {
        if (tab == selectedTab) popToRoot(tab) else selectedTab = tab
    }

    fun push(route: Route) {
        val current = currentStack
        if (current.last() != route) stacks[selectedTab] = current + route
    }

    /** Pops the current tab's top page. Returns false when already at the root. */
    fun pop(): Boolean {
        val current = currentStack
        if (current.size <= 1) return false
        stacks[selectedTab] = current.dropLast(1)
        return true
    }

    fun popToRoot(tab: Tab = selectedTab) {
        stacks[tab] = listOf(tab.root)
    }

    companion object {
        val Saver = listSaver<AppNavigator, String>(
            save = { navigator ->
                buildList {
                    add(navigator.selectedTab.name)
                    Tab.entries.forEach { tab ->
                        add(tab.name + ":" + navigator.stack(tab).joinToString(",") { it.name })
                    }
                }
            },
            restore = { saved ->
                val tab = Tab.entries.firstOrNull { it.name == saved.firstOrNull() } ?: Tab.NowPlaying
                val stacks = saved.drop(1).mapNotNull { entry ->
                    val tabName = entry.substringBefore(':')
                    val owner = Tab.entries.firstOrNull { it.name == tabName } ?: return@mapNotNull null
                    val routes = entry.substringAfter(':', "")
                        .split(',')
                        .mapNotNull { name -> Route.entries.firstOrNull { it.name == name } }
                    owner to routes
                }.toMap()
                AppNavigator(tab, stacks)
            },
        )
    }
}

@Composable
fun rememberAppNavigator(): AppNavigator =
    rememberSaveable(saver = AppNavigator.Saver) { AppNavigator(Tab.NowPlaying, emptyMap()) }
