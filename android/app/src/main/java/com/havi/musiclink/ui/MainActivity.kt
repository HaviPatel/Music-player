package com.havi.musiclink.ui

import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.havi.musiclink.MusicLinkApp

/**
 * Single activity hosting the Compose UI edge to edge. The system bars are transparent; each
 * screen picks light or dark bar icons (see `SystemBarsAppearance`).
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Our translucent tab bar already provides contrast behind the navigation buttons.
            window.isNavigationBarContrastEnforced = false
        }

        val musicLink = MusicLinkApp.musicLink
        setContent {
            MusicLinkRoot(musicLink)
        }
    }

    override fun onResume() {
        super.onResume()
        MusicLinkApp.musicLink.refreshPermissions()
    }
}
