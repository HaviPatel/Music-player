package com.havi.musiclink.ui.widget

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentCallbacks
import android.content.ComponentName
import android.content.res.Configuration
import android.os.SystemClock
import android.util.Log
import com.havi.musiclink.core.MusicLinkFacade
import com.havi.musiclink.core.model.MediaCommand
import com.havi.musiclink.core.model.NowPlaying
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
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Keeps the home-screen widgets in step with what's playing. Started once from `MusicLinkApp`.
 *
 * - Follows the facade's now-playing and notification-access state; rapid changes (a track change
 *   brings title, then state, then artwork) are settled for [SETTLE_MS] before one update.
 * - Full updates draw the glass/cover bitmaps at each widget's size (cached per size and track).
 * - While something plays and a widget exists, the progress line is refreshed every
 *   [PROGRESS_REFRESH_MS] with a partial update (the clocks tick by themselves).
 * - Re-renders when a widget is added or resized, the phone rotates, or the wallpaper changes
 *   between light and dark.
 */
internal class WidgetController private constructor(
    private val app: Application,
    private val musicLink: MusicLinkFacade,
    private val manager: AppWidgetManager,
) {
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> Log.w(TAG, "Widget update failed", e) },
    )
    private val renderer = WidgetRenderer(app)
    private val wallpaper = WallpaperTone(app)

    /** Bumped to force a full re-render (widget added/resized, rotation, wallpaper). */
    private val revision = MutableStateFlow(0)

    /** Any Prism widget on a home screen (only Prism has a progress line to refresh). */
    private val hasPrism = MutableStateFlow(false)

    @Volatile
    private var hasAny = false

    /** Layout each widget id was last given (partial updates must target the same layout). */
    @Volatile
    private var layouts: Map<Int, Int> = emptyMap()

    @Volatile
    private var prismIds: Set<Int> = emptySet()

    private val startedAt = SystemClock.elapsedRealtime()

    @Volatile
    private var lastRendered: WidgetContent? = null

    /** Run after the next full render: providers' `goAsync()` completions. */
    private val afterRender = ConcurrentLinkedQueue<() -> Unit>()

    private fun start() {
        scope.launch {
            combine(
                musicLink.nowPlaying,
                musicLink.permissions.map { it.notificationAccess }.distinctUntilChanged(),
                revision,
            ) { nowPlaying, access, _ -> contentFor(nowPlaying, access) }
                .collectLatest { content ->
                    delay(settleDelay(content))
                    renderAll(content)
                    lastRendered = content
                }
        }
        scope.launch {
            combine(musicLink.nowPlaying, hasPrism) { nowPlaying, present -> nowPlaying.takeIf { present } }
                .collectLatest { nowPlaying ->
                    if (nowPlaying == null || !nowPlaying.isPlaying || nowPlaying.durationMs <= 0) return@collectLatest
                    while (true) {
                        delay(PROGRESS_REFRESH_MS)
                        refreshProgress(musicLink.nowPlaying.value ?: return@collectLatest)
                    }
                }
        }
        app.registerComponentCallbacks(
            object : ComponentCallbacks {
                override fun onConfigurationChanged(newConfig: Configuration) {
                    // Rotation changes the widgets' size; locale/RTL/density change the layout.
                    if (hasAny) requestRender()
                }

                @Deprecated("Deprecated in Java")
                override fun onLowMemory() {
                    renderer.clearCaches()
                }
            },
        )
    }

    /**
     * How long to let a change settle before drawing it. Usually [SETTLE_MS]; longer when the
     * next state would look like a flash: "Not Playing" just after the app started (the player
     * is usually found a moment later), or a new track whose artwork hasn't arrived yet (keep
     * the old picture briefly instead of flashing the placeholder). A newer state cancels the wait.
     */
    private fun settleDelay(content: WidgetContent): Long {
        val sinceStart = SystemClock.elapsedRealtime() - startedAt
        if (content is WidgetContent.NotPlaying && sinceStart < STARTUP_GRACE_MS) {
            return maxOf(SETTLE_MS, STARTUP_GRACE_MS - sinceStart)
        }
        val previous = (lastRendered as? WidgetContent.Playing)?.track
        if (content is WidgetContent.Playing && content.track.artwork == null && previous?.artwork != null) {
            return ARTWORK_GRACE_MS
        }
        return SETTLE_MS
    }

    private fun contentFor(nowPlaying: NowPlaying?, notificationAccess: Boolean): WidgetContent = when {
        !notificationAccess -> WidgetContent.NeedsSetup
        nowPlaying == null -> WidgetContent.NotPlaying
        else -> WidgetContent.Playing(nowPlaying)
    }

    private fun requestRender() {
        revision.update { it + 1 }
    }

    /** Full update of every widget of both kinds. Runs on [Dispatchers.Default]. */
    private fun renderAll(content: WidgetContent) {
        try {
            val now = SystemClock.elapsedRealtime()
            val newLayouts = HashMap<Int, Int>()
            val newPrismIds = HashSet<Int>()
            var light: Boolean? = null
            for (kind in WidgetKind.entries) {
                val ids = manager.getAppWidgetIds(ComponentName(app, kind.providerClass)) ?: continue
                for (id in ids) {
                    val lightWallpaper = light ?: wallpaper.isLight().also { light = it }
                    try {
                        val views = renderer.build(kind, manager.getAppWidgetOptions(id), content, lightWallpaper, now)
                        manager.updateAppWidget(id, views)
                        newLayouts[id] = kind.layout(lightWallpaper)
                        if (kind == WidgetKind.PRISM) newPrismIds.add(id)
                    } catch (e: Exception) {
                        Log.w(TAG, "Couldn't update widget $id", e)
                    } catch (e: OutOfMemoryError) {
                        // Drop the cached bitmaps and keep going; the next update tries again.
                        renderer.clearCaches()
                        Log.w(TAG, "Out of memory drawing widget $id", e)
                    }
                }
            }
            layouts = newLayouts
            prismIds = newPrismIds
            hasAny = newLayouts.isNotEmpty()
            hasPrism.value = newPrismIds.isNotEmpty()
            if (hasAny) wallpaper.listen(::requestRender)
        } catch (e: Exception) {
            // e.g. the widget service is restarting; the next change or provider callback retries.
            Log.w(TAG, "Couldn't update widgets", e)
        } finally {
            while (true) afterRender.poll()?.invoke() ?: break
        }
    }

    private fun refreshProgress(track: NowPlaying) {
        val now = SystemClock.elapsedRealtime()
        for (id in prismIds) {
            val layout = layouts[id] ?: continue
            val views = renderer.progressUpdate(layout, track, now) ?: continue
            try {
                manager.partiallyUpdateAppWidget(id, views)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Couldn't refresh widget $id", e)
            }
        }
    }

    /** A control was tapped: flip play/pause right away; the player's answer follows. */
    private fun onCommand(command: MediaCommand) {
        if (command != MediaCommand.TOGGLE && command != MediaCommand.PLAY && command != MediaCommand.PAUSE) return
        val track = musicLink.nowPlaying.value ?: return
        val playing = when (command) {
            MediaCommand.PLAY -> true
            MediaCommand.PAUSE -> false
            else -> !track.isPlaying
        }
        scope.launch {
            for ((id, layout) in layouts) {
                try {
                    manager.partiallyUpdateAppWidget(id, renderer.playGlyphUpdate(layout, playing))
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Couldn't update widget $id", e)
                }
            }
        }
    }

    /** Re-render now; [done] runs once that render finished (or after a safety timeout). */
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

    private fun forget(ids: IntArray) {
        layouts = layouts - ids.toSet()
        prismIds = prismIds - ids.toSet()
        hasPrism.value = prismIds.isNotEmpty()
    }

    companion object {
        private const val TAG = "MusicLinkWidget"
        private const val SETTLE_MS = 150L
        private const val STARTUP_GRACE_MS = 1_500L
        private const val ARTWORK_GRACE_MS = 700L
        private const val PROGRESS_REFRESH_MS = 5_000L
        /** Broadcast receivers must finish well within 10 s. */
        private const val DONE_TIMEOUT_MS = 8_000L

        @Volatile
        private var instance: WidgetController? = null

        /** Starts following the facade. Call once, from `Application.onCreate`. */
        fun start(app: Application, musicLink: MusicLinkFacade) {
            if (instance != null) return
            val manager = AppWidgetManager.getInstance(app) ?: return // no widget support on this device
            instance = WidgetController(app, musicLink, manager).also { it.start() }
        }

        /** From a widget provider: re-render, then call [done] (finish its `goAsync`). */
        fun refreshFromProvider(done: () -> Unit) {
            instance?.refresh(done) ?: done()
        }

        fun onWidgetsDeleted(ids: IntArray) {
            instance?.forget(ids)
        }

        fun onCommandSent(command: MediaCommand) {
            instance?.onCommand(command)
        }
    }
}
