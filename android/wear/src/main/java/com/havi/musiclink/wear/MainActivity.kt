package com.havi.musiclink.wear

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.havi.musiclink.wear.ui.WatchApp

class MainActivity : ComponentActivity() {
    private val link by lazy { WatchLink.get(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { WatchApp(link) }
    }

    override fun onResume() {
        super.onResume()
        // Ask the phone for everything fresh (position, cover, lyrics).
        link.sync()
    }
}
