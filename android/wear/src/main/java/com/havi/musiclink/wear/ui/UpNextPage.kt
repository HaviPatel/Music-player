package com.havi.musiclink.wear.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.havi.musiclink.wear.QueueSong
import com.havi.musiclink.wear.WatchLink

/** The songs after this one in the player's queue; tap one to play it. */
@Composable
fun UpNextPage(queue: List<QueueSong>, list: LazyListState, link: WatchLink) {
    if (queue.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(36.dp), contentAlignment = Alignment.Center) {
            Txt("Nothing queued after this song", 14.sp, Dim, maxLines = 3)
        }
        return
    }
    LazyColumn(
        state = list,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 26.dp, end = 26.dp, top = 30.dp, bottom = 46.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item { Txt("Up Next", 13.sp, Red, FontWeight.SemiBold, Modifier.padding(bottom = 4.dp)) }
        items(queue, key = { it.id }) { song ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .press { link.playQueueItem(song.id) }
                    .glass(RoundedCornerShape(18.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Txt(song.title, 13.sp, weight = FontWeight.Medium)
                if (song.artist.isNotEmpty()) Txt(song.artist, 11.sp, Dim)
            }
        }
    }
}
