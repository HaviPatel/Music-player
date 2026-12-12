package com.havi.musiclink.ui.widget

import android.app.Application
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentCallbacks
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.widget.RemoteViews
import com.havi.musiclink.R
import com.havi.musiclink.core.MusicLinkFacade
import com.havi.musiclink.core.lyrics.LyricsNudge
import com.havi.musiclink.core.model.ConnectionState
import com.havi.musiclink.core.model.DisplayMode
import com.havi.musiclink.core.model.DisplaySettings
import com.havi.musiclink.ui.MainActivity
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Runs the "Display Mode" widget (Lyrics / Eyes / Album). Started once from `MusicLinkApp`.
 *
 * - Follows the display's mode ([MusicLinkFacade.display]) and connection. Whatever changes the
 *   mode (the widget, the app's Display tab, the device itself) slides the lens to it.
 * - The slide: the render's spring, simulated at 60 Hz and sent to the launcher as ~30 frames a
 *   second of the content layer only, drawn at [FRAME_SCALE] to keep each update light; then
 *   one full update with the settled, full-resolution lens (which also resets the launcher's
 *   copy of the frames).
 * - A tap while the display is still connecting is kept for [PENDING_TAP_MS] and applied once
 *   the display reports its settings.
 */
internal class ModeWidgetController private constructor(
    private val app: Application,
    private val musicLink: MusicLinkFacade,
    private val manager: AppWidgetManager,
) {
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> Log.w(TAG, "Mode widget update failed", e) },
    )
    private val renderer = ModeWidgetRenderer(app)
    private val wallpaper = WallpaperTone(app)
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Bumped to force a full re-render (widget added/resized, rotation, wallpaper). */
    private val revision = MutableStateFlow(0)

    /** Where the lens is now; only the render coroutine moves it. */
    @Volatile
    private var lens = LensState(ModeWidgetMath.slotOf(savedMode(), ModeWidgetMath.orderFor(savedTwoModes())).toFloat())

    @Volatile
    private var hasAny = false

    @Volatile
    private var pendingTap: Pair<DisplayMode, Long>? = null

    private val afterRender = ConcurrentLinkedQueue<() -> Unit>()

    /** [nudge]: the current song's lyrics timing in ms, null when it has no timed lyrics. */
    private data class Shown(val mode: DisplayMode, val content: ModeContent, val nudge: Int? = null)

    private fun start() {
        scope.launch {
            combine(musicLink.display, musicLink.connection, musicLink.lyricsNudge, revision) { display, connection, nudge, rev ->
                shownFor(display, connection).copy(nudge = nudge) to rev
            }
                .distinctUntilChanged()
                .collectLatest { (shown, _) -> show(shown) }
        }
        scope.launch {
            musicLink.display.collectLatest { display ->
                if (display == null) return@collectLatest
                savedModeIs(display.mode)
                (musicLink.connection.value as? ConnectionState.Connected)?.info?.let { savedTwoModesIs(it.twoModes) }
                val (mode, until) = pendingTap ?: return@collectLatest
                pendingTap = null
                if (SystemClock.elapsedRealtime() <= until) switchTo(mode)
            }
        }
        app.registerComponentCallbacks(
            object : ComponentCallbacks {
                override fun onConfigurationChanged(newConfig: Configuration) {
                    if (hasAny) requestRender()
                }

                @Deprecated("Deprecated in Java")
                override fun onLowMemory() {
                    renderer.clearCaches()
                }
            },
        )
    }

    private fun shownFor(display: DisplaySettings?, connection: ConnectionState): Shown {
        val info = (connection as? ConnectionState.Connected)?.info
        val mode = display?.mode ?: savedMode()
        val order = ModeWidgetMath.orderFor(info?.twoModes ?: savedTwoModes())
        return Shown(
            mode = mode,
            content = ModeContent(
                connected = display != null,
                // Unknown (not connected) counts as available, so the icon isn't dimmed for nothing.
                eyesAvailable = info == null || info.supportsEyes || mode == DisplayMode.EYES,
                order = order,
            ),
        )
    }

    /** Slides the lens to [shown]'s mode if it isn't there yet, then draws it settled. */
    private suspend fun show(shown: Shown) {
        val ids = widgetIds()
        val target = ModeWidgetMath.slotOf(shown.mode, shown.content.order)
        if (ids.isNotEmpty() && shown.content.connected && !ModeWidgetMath.landed(lens, target.toFloat())) {
            for (frame in ModeWidgetMath.slide(lens, target)) {
                val began = SystemClock.elapsedRealtime()
                lens = frame
                renderFrame(ids, shown.content, frame)
                delay((FRAME_MS - (SystemClock.elapsedRealtime() - began)).coerceAtLeast(1L))
            }
        }
        lens = LensState(target.toFloat())
        renderFull(ids, shown)
    }

    private fun requestRender() {
        revision.update { it + 1 }
    }

    private fun widgetIds(): IntArray =
        runCatching { manager.getAppWidgetIds(ComponentName(app, ModeWidgetProvider::class.java)) }.getOrNull() ?: IntArray(0)

    /** One frame of a slide: the content layer only. */
    private fun renderFrame(ids: IntArray, content: ModeContent, frame: LensState) {
        val light = wallpaper.isLight()
        for (id in ids) {
            try {
                val cell = cellSize(manager.getAppWidgetOptions(id))
                val timing = timingRowFor(content, cell)
                val size = ModeWidgetMath.bitmapSizeDp(ModeWidgetMath.glassCell(cell, timing))
                val views = RemoteViews(app.packageName, layoutFor(content, timing))
                views.setImageViewBitmap(R.id.mode_content, renderer.content(size, light, content, frame, FRAME_SCALE))
                manager.partiallyUpdateAppWidget(id, views)
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't draw a frame for widget $id", e)
            } catch (e: OutOfMemoryError) {
                renderer.clearCaches()
                Log.w(TAG, "Out of memory drawing widget $id", e)
            }
        }
    }

    private fun renderFull(ids: IntArray, shown: Shown) {
        try {
            if (ids.isEmpty()) {
                hasAny = false
                return
            }
            val light = wallpaper.isLight()
            for (id in ids) {
                try {
                    manager.updateAppWidget(id, build(manager.getAppWidgetOptions(id), shown, light))
                } catch (e: Exception) {
                    Log.w(TAG, "Couldn't update widget $id", e)
                } catch (e: OutOfMemoryError) {
                    renderer.clearCaches()
                    Log.w(TAG, "Out of memory drawing widget $id", e)
                }
            }
            hasAny = true
            wallpaper.listen(::requestRender)
        } finally {
            while (true) afterRender.poll()?.invoke() ?: break
        }
    }

    private fun build(options: Bundle?, shown: Shown, light: Boolean): RemoteViews {
        val cell = cellSize(options)
        val timing = timingRowFor(shown.content, cell)
        val size = ModeWidgetMath.bitmapSizeDp(ModeWidgetMath.glassCell(cell, timing))
        val views = RemoteViews(app.packageName, layoutFor(shown.content, timing))
        if (timing) bindTiming(views, shown, light)
        views.setImageViewBitmap(R.id.mode_panel, renderer.panel(size, light))
        views.setImageViewBitmap(R.id.mode_content, renderer.content(size, light, shown.content, lens))
        for (mode in shown.content.order) {
            val viewId = buttonFor(mode)
            val name = app.getString(ModeWidgetRenderer.labelFor(mode))
            val usable = shown.content.connected && (mode != DisplayMode.EYES || shown.content.eyesAvailable)
            views.setOnClickPendingIntent(viewId, if (usable) switchIntent(mode) else openApp())
            views.setContentDescription(
                viewId,
                when {
                    !shown.content.connected -> app.getString(R.string.widget_mode_cd_disconnected, name)
                    !usable -> app.getString(R.string.widget_mode_cd_no_eyes, name)
                    mode == shown.mode -> app.getString(R.string.widget_mode_cd_selected, name)
                    else -> app.getString(R.string.widget_mode_cd_switch, name)
                },
            )
        }
        return views
    }

    private fun layoutFor(content: ModeContent, timing: Boolean = false): Int = when {
        content.order.size == 2 -> R.layout.widget_mode_two
        timing -> R.layout.widget_mode_timing
        else -> R.layout.widget_mode
    }

    /** Stretched to two rows on a display with lyrics: the timing row goes under the glass. */
    private fun timingRowFor(content: ModeContent, cell: SizeDp): Boolean =
        content.order.size == ModeWidgetMath.SLOTS && ModeWidgetMath.hasTimingRow(cell)

    /** The timing row: Earlier / "Lyrics +0.5 s" / Later; dimmed (taps open the app) without timed lyrics. */
    private fun bindTiming(views: RemoteViews, shown: Shown, light: Boolean) {
        val nudge = shown.nudge
        val usable = shown.content.connected && nudge != null
        val ink = if (light) 0xFF1C1C1E.toInt() else 0xFFFFFFFF.toInt()
        val dim = (ink and 0x00FFFFFF) or 0x66000000
        val red = 0xFFFA2D48.toInt() // the widget's active-mode red
        views.setInt(R.id.timing_row, "setBackgroundResource", if (light) R.drawable.widget_timing_bg_light else R.drawable.widget_timing_bg)
        views.setTextViewText(
            R.id.timing_value,
            if (nudge == null) app.getString(R.string.widget_timing_none) else app.getString(R.string.widget_timing_value, LyricsNudge.label(nudge)),
        )
        views.setTextColor(R.id.timing_value, if (nudge == null) dim else if (nudge != 0) red else ink)
        views.setTextColor(R.id.timing_earlier, if (usable) ink else dim)
        views.setTextColor(R.id.timing_later, if (usable) ink else dim)
        views.setOnClickPendingIntent(R.id.timing_earlier, if (usable) nudgeIntent(ACTION_LYRICS_EARLIER) else openApp())
        views.setOnClickPendingIntent(R.id.timing_later, if (usable) nudgeIntent(ACTION_LYRICS_LATER) else openApp())
        views.setContentDescription(R.id.timing_earlier, app.getString(R.string.widget_timing_cd_earlier))
        views.setContentDescription(R.id.timing_later, app.getString(R.string.widget_timing_cd_later))
    }

    private fun nudgeIntent(action: String): PendingIntent =
        PendingIntent.getBroadcast(
            app,
            if (action == ACTION_LYRICS_EARLIER) REQUEST_EARLIER else REQUEST_LATER,
            Intent(app, WidgetActionReceiver::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun cellSize(options: Bundle?): SizeDp {
        val portrait = app.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
        return WidgetMath.widgetSizeDp(
            minWidth = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH) ?: 0,
            minHeight = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT) ?: 0,
            maxWidth = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH) ?: 0,
            maxHeight = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT) ?: 0,
            portrait = portrait,
            fallback = SizeDp(ModeWidgetMath.DESIGN_WIDTH_DP, ModeWidgetMath.DESIGN_HEIGHT_DP),
        )
    }

    private fun switchIntent(mode: DisplayMode): PendingIntent =
        PendingIntent.getBroadcast(
            app,
            REQUEST_MODE + mode.wire,
            Intent(app, WidgetActionReceiver::class.java).setAction(actionFor(mode)),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun openApp(): PendingIntent =
        PendingIntent.getActivity(
            app,
            REQUEST_OPEN_APP,
            Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /** A mode was tapped: switch the display (it answers with its new settings). */
    private fun onTap(mode: DisplayMode) {
        if (musicLink.display.value == null) {
            // Probably still connecting (e.g. the tap started the app): apply it once connected.
            pendingTap = mode to SystemClock.elapsedRealtime() + PENDING_TAP_MS
            return
        }
        switchTo(mode)
    }

    private fun switchTo(mode: DisplayMode) {
        musicLink.selectDisplayMode(mode)
    }

    private fun refresh(done: () -> Unit) {
        val finished = AtomicBoolean(false)
        val once = { if (finished.compareAndSet(false, true)) done() }
        afterRender.add(once)
        requestRender()
        scope.launch {
            delay(DONE_TIMEOUT_MS)
            once()
        }
    }

    private fun savedMode(): DisplayMode = DisplayMode.fromWire(prefs.getInt(KEY_MODE, DisplayMode.NOW_PLAYING.wire))

    private fun savedModeIs(mode: DisplayMode) {
        if (prefs.getInt(KEY_MODE, -1) != mode.wire) prefs.edit().putInt(KEY_MODE, mode.wire).apply()
    }

    private fun savedTwoModes(): Boolean = prefs.getBoolean(KEY_TWO_MODES, false)

    private fun savedTwoModesIs(two: Boolean) {
        if (prefs.getBoolean(KEY_TWO_MODES, !two) != two) prefs.edit().putBoolean(KEY_TWO_MODES, two).apply()
    }

    companion object {
        private const val TAG = "MusicLinkWidget"
        private const val PREFS = "mode_widget"
        private const val KEY_MODE = "last_mode"
        private const val KEY_TWO_MODES = "two_modes"

        /** ~30 frames a second on the home screen. */
        private const val FRAME_MS = 33L
        /** Frames of a slide are drawn at this scale; the settled lens at full resolution. */
        private const val FRAME_SCALE = 0.75f
        private const val PENDING_TAP_MS = 20_000L
        private const val DONE_TIMEOUT_MS = 8_000L

        private const val REQUEST_OPEN_APP = 30
        private const val REQUEST_MODE = 31 // (31 + the mode's wire value: 31..34)
        private const val REQUEST_EARLIER = 40
        private const val REQUEST_LATER = 41

        const val ACTION_LYRICS = "com.havi.musiclink.widget.MODE_LYRICS"
        const val ACTION_EYES = "com.havi.musiclink.widget.MODE_EYES"
        const val ACTION_ALBUM = "com.havi.musiclink.widget.MODE_ALBUM"
        const val ACTION_PICTURE = "com.havi.musiclink.widget.MODE_PICTURE"
        const val ACTION_LYRICS_EARLIER = "com.havi.musiclink.widget.LYRICS_EARLIER"
        const val ACTION_LYRICS_LATER = "com.havi.musiclink.widget.LYRICS_LATER"

        @Volatile
        private var instance: ModeWidgetController? = null

        fun start(app: Application, musicLink: MusicLinkFacade) {
            if (instance != null) return
            val manager = AppWidgetManager.getInstance(app) ?: return
            instance = ModeWidgetController(app, musicLink, manager).also { it.start() }
        }

        fun refreshFromProvider(done: () -> Unit) {
            instance?.refresh(done) ?: done()
        }

        /** From [WidgetActionReceiver]: true if [action] was one of this widget's. */
        fun onAction(action: String?, musicLink: MusicLinkFacade): Boolean {
            if (action == ACTION_LYRICS_EARLIER || action == ACTION_LYRICS_LATER) {
                musicLink.nudgeLyrics(if (action == ACTION_LYRICS_LATER) LyricsNudge.STEP_MS else -LyricsNudge.STEP_MS)
                return true
            }
            val mode = when (action) {
                ACTION_LYRICS -> DisplayMode.LYRICS
                ACTION_EYES -> DisplayMode.EYES
                ACTION_ALBUM -> DisplayMode.NOW_PLAYING
                ACTION_PICTURE -> DisplayMode.PICTURE
                else -> return false
            }
            instance?.onTap(mode) ?: musicLink.selectDisplayMode(mode)
            return true
        }

        fun actionFor(mode: DisplayMode): String = when (mode) {
            DisplayMode.LYRICS -> ACTION_LYRICS
            DisplayMode.EYES -> ACTION_EYES
            DisplayMode.NOW_PLAYING -> ACTION_ALBUM
            DisplayMode.PICTURE -> ACTION_PICTURE
        }

        fun buttonFor(mode: DisplayMode): Int = when (mode) {
            DisplayMode.LYRICS -> R.id.mode_lyrics
            DisplayMode.EYES -> R.id.mode_eyes
            DisplayMode.NOW_PLAYING -> R.id.mode_album
            DisplayMode.PICTURE -> R.id.mode_picture
        }
    }
}
