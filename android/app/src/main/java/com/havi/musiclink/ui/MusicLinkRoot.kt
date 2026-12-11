package com.havi.musiclink.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.havi.musiclink.core.MusicLinkFacade
import com.havi.musiclink.ui.components.LocalBottomBarInset
import com.havi.musiclink.ui.components.LocalOverlayHost
import com.havi.musiclink.ui.components.OverlayHost
import com.havi.musiclink.ui.components.OverlayHostLayout
import com.havi.musiclink.ui.components.SystemBarsAppearance
import com.havi.musiclink.ui.components.rememberBackdropState
import com.havi.musiclink.ui.navigation.rememberAppNavigator
import com.havi.musiclink.ui.screens.MainScreen
import com.havi.musiclink.ui.screens.isShowingNowPlaying
import com.havi.musiclink.ui.screens.onboarding.OnboardingFlow
import com.havi.musiclink.ui.theme.AppleTheme
import com.havi.musiclink.ui.theme.MusicLinkTheme
import com.havi.musiclink.ui.theme.ProvideAppHaptics

/**
 * The whole UI: theme, haptics, the overlay host for alerts/sheets, and onboarding until the user
 * has finished it, then the tabbed main screen.
 */
@Composable
fun MusicLinkRoot(musicLink: MusicLinkFacade) {
    CompositionLocalProvider(LocalMusicLink provides musicLink) {
        val settings by musicLink.settings.collectAsStateWithLifecycle()
        MusicLinkTheme {
            ProvideAppHaptics(enabled = settings.haptics) {
                val overlayHost = remember { OverlayHost() }
                val rootBackdrop = rememberBackdropState()
                val navigator = rememberAppNavigator()
                val showOnboarding = !settings.onboardingComplete
                val navigationBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

                SystemBarsAppearance(
                    lightIcons = AppleTheme.colors.isDark ||
                        overlayHost.isSheetPresented ||
                        (!showOnboarding && navigator.isShowingNowPlaying),
                )

                CompositionLocalProvider(
                    LocalOverlayHost provides overlayHost,
                    LocalBottomBarInset provides navigationBarBottom,
                ) {
                    OverlayHostLayout(host = overlayHost, backdrop = rootBackdrop) {
                        AnimatedContent(
                            targetState = showOnboarding,
                            transitionSpec = {
                                (fadeIn(tween(durationMillis = 450)) + scaleIn(tween(durationMillis = 450), initialScale = 0.96f))
                                    .togetherWith(fadeOut(tween(durationMillis = 250)))
                            },
                            modifier = Modifier
                                .fillMaxSize()
                                .background(AppleTheme.colors.systemBackground),
                            label = "onboardingToMain",
                        ) { onboarding ->
                            if (onboarding) {
                                OnboardingFlow(
                                    onFinished = { musicLink.updateSettings { it.copy(onboardingComplete = true) } },
                                )
                            } else {
                                MainScreen(navigator = navigator)
                            }
                        }
                    }
                }
            }
        }
    }
}
