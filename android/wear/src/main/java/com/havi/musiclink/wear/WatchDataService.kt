package com.havi.musiclink.wear

import androidx.wear.tiles.TileService
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.WearableListenerService
import com.havi.musiclink.wear.tile.MusicTileService

/** A new song or play/pause from the phone while the app is closed: the tile redraws. */
class WatchDataService : WearableListenerService() {
    override fun onDataChanged(events: DataEventBuffer) {
        try {
            TileService.getUpdater(this).requestUpdate(MusicTileService::class.java)
        } catch (e: Exception) {
            // No tile added.
        }
    }
}
