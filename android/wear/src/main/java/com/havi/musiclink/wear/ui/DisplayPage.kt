package com.havi.musiclink.wear.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.havi.musiclink.wear.DisplayState
import com.havi.musiclink.wear.WatchLink
import com.havi.musiclink.wear.modeLabel

/** The Music Link display's mode (Album, Lyrics, Eyes, Picture) and its off button. */
@Composable
fun DisplayPage(display: DisplayState, link: WatchLink) {
    Box(Modifier.fillMaxSize().padding(horizontal = 26.dp, vertical = 30.dp), contentAlignment = Alignment.Center) {
        if (!display.connected) {
            Txt("Display not connected to your phone", 14.sp, Dim, maxLines = 3)
        } else {
            DisplayControls(display, link)
        }
    }
}

@Composable
private fun DisplayControls(display: DisplayState, link: WatchLink) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Txt("Display", 13.sp, Red, FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        if (display.modes.isEmpty()) {
            Txt("This display has one mode", 12.sp, Dim, maxLines = 2)
        } else {
            // Two to a row, like the Mode widget's segments.
            display.modes.chunked(2).forEach { row ->
                Row(horizontalArrangement = Arrangement.Center) {
                    row.forEachIndexed { i, mode ->
                        if (i > 0) Spacer(Modifier.width(6.dp))
                        GlassPill(modeLabel(mode), Modifier.width(66.dp), active = mode == display.mode) { link.selectMode(mode) }
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
        }
        if (display.canTurnOff) {
            Spacer(Modifier.height(4.dp))
            GlassPill("Turn Off Display", Modifier.fillMaxWidth(0.8f), onClick = link::turnOffDisplay)
        }
    }
}
