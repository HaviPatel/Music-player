package com.havi.musiclink.ui.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.Context
import android.os.Bundle

/**
 * Shared provider behaviour: every system callback asks [WidgetController] for a fresh render
 * (it knows what's playing and draws at each widget's size) and keeps the broadcast alive with
 * `goAsync()` until that's done.
 */
abstract class MusicWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        refresh()
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        // Resized (or the launcher reported a new size): redraw the glass at the new size.
        refresh()
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        WidgetController.onWidgetsDeleted(appWidgetIds)
    }

    private fun refresh() {
        // goAsync() hands out its PendingResult once per broadcast (null if already taken).
        val pending: BroadcastReceiver.PendingResult? = goAsync()
        WidgetController.refreshFromProvider { pending?.finish() }
    }
}

/** "Now Playing": the 4x2 widget with cover, progress, clocks and controls. */
class PrismWidgetProvider : MusicWidgetProvider()

/** "Mini Player": the 4x1 pill with cover, title and controls. */
class DropletWidgetProvider : MusicWidgetProvider()

/**
 * "Display Mode": the 2x1 glass with Lyrics, Eyes and Album. Drawn by [ModeWidgetController],
 * which follows the display's mode rather than what's playing.
 */
class ModeWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        refresh()
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        refresh()
    }

    private fun refresh() {
        val pending: BroadcastReceiver.PendingResult? = goAsync()
        ModeWidgetController.refreshFromProvider { pending?.finish() }
    }
}
