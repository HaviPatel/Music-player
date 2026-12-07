package com.havi.musiclink.ui.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import com.havi.musiclink.R
import com.havi.musiclink.core.media.APPLE_MUSIC_PACKAGE
import com.havi.musiclink.core.model.NowPlaying
import com.havi.musiclink.ui.MainActivity
import kotlin.math.roundToInt

/** The two home-screen widgets. */
internal enum class WidgetKind(
    private val darkContentLayout: Int,
    private val lightContentLayout: Int,
    val fallbackSize: SizeDp,
) {
    /** 4x2: cover, title, progress, clocks, controls. */
    PRISM(R.layout.widget_prism, R.layout.widget_prism_light, SizeDp(360f, 184f)),

    /** 4x1: a pill with cover, title and controls. */
    DROPLET(R.layout.widget_droplet, R.layout.widget_droplet_light, SizeDp(360f, 76f));

    /** Dark text and glyphs on light wallpapers, white (with a soft shadow) otherwise. */
    fun layout(lightWallpaper: Boolean): Int = if (lightWallpaper) lightContentLayout else darkContentLayout

    val providerClass: Class<out AppWidgetProvider>
        get() = when (this) {
            PRISM -> PrismWidgetProvider::class.java
            DROPLET -> DropletWidgetProvider::class.java
        }
}

/** What a widget shows. */
internal sealed interface WidgetContent {
    /** Notification access is missing, so we can't see the player: tap opens Music Link. */
    data object NeedsSetup : WidgetContent

    /** No player session: tap opens Apple Music (or Music Link if it isn't installed). */
    data object NotPlaying : WidgetContent

    data class Playing(val track: NowPlaying) : WidgetContent
}

/**
 * Builds the widgets' RemoteViews: the glass, cover and capsule bitmaps (drawn by
 * [GlassRenderer] at the widget's real size and cached), the texts, the progress line, the two
 * self-ticking clocks and the click actions.
 *
 * A full update must set every property it ever changes: when the layout stays the same, the
 * launcher re-applies the new actions to the existing views rather than inflating fresh ones.
 */
internal class WidgetRenderer(private val context: Context) {

    private data class CoverKey(val identity: Int, val generation: Int, val sizePx: Int, val radiusDp: Float)
    private data class PlaceholderKey(val sizePx: Int, val radiusDp: Float, val light: Boolean)
    private data class CapsuleKey(val widthDp: Float, val heightDp: Float, val light: Boolean, val density: Float)

    private val glassCache = BitmapLru<GlassRenderer.GlassSpec>(4)
    private val coverCache = BitmapLru<CoverKey>(4)
    private val placeholderCache = BitmapLru<PlaceholderKey>(4)
    private val capsuleCache = BitmapLru<CapsuleKey>(4)

    /** Where things sit, in dp (mirrors the layouts). */
    private data class Geometry(
        val glassWidthPx: Int,
        val glassHeightPx: Int,
        val cornerDp: Float,
        val coverDp: Float,
        val coverRadiusDp: Float,
        val coverLeftDp: Float,
        val coverTopDp: Float,
        val capsuleWidthDp: Float,
        val capsuleHeightDp: Float,
        val shadowOffsetDp: Float,
        val shadowBlurDp: Float,
        val shadowAlpha: Float,
    )

    fun clearCaches() {
        glassCache.clear()
        coverCache.clear()
        placeholderCache.clear()
        capsuleCache.clear()
    }

    // -----------------------------------------------------------------------------------------
    // Full update
    // -----------------------------------------------------------------------------------------

    fun build(
        kind: WidgetKind,
        options: Bundle?,
        content: WidgetContent,
        lightWallpaper: Boolean,
        nowElapsed: Long,
    ): RemoteViews {
        val resources = context.resources
        val metrics = resources.displayMetrics
        val density = metrics.density
        val glassRenderer = GlassRenderer(density)
        val rtl = resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val size = sizeOf(kind, options)
        val geometry = geometry(kind, size, rtl, density)
        val views = RemoteViews(context.packageName, kind.layout(lightWallpaper))
        val fontScale = WidgetMath.cappedFontScale(resources.configuration.fontScale)
        bindTextSizes(views, kind, fontScale)

        // Bitmaps: cover (or a placeholder), capsule, then the glass within what's left of the budget.
        val track = (content as? WidgetContent.Playing)?.track
        val art = track?.artwork?.takeIf { !it.isRecycled }
        val coverPx = px(geometry.coverDp, density)
        val artCover = art?.let { coverBitmap(glassRenderer, it, coverPx, geometry.coverRadiusDp) }
        val cover = artCover ?: placeholderBitmap(glassRenderer, coverPx, geometry.coverRadiusDp, lightWallpaper)
        val capsule = capsuleCache.getOrPut(
            CapsuleKey(geometry.capsuleWidthDp, geometry.capsuleHeightDp, lightWallpaper, density),
        ) { glassRenderer.capsule(geometry.capsuleWidthDp, geometry.capsuleHeightDp, lightWallpaper) }
        val budget = WidgetMath.bitmapBudgetBytes(metrics.widthPixels, metrics.heightPixels)
        val otherBytes = cover.allocationByteCount.toLong() + capsule.allocationByteCount
        val spec = GlassRenderer.GlassSpec(
            widthPx = geometry.glassWidthPx,
            heightPx = geometry.glassHeightPx,
            cornerRadiusDp = geometry.cornerDp,
            light = lightWallpaper,
            coverShadow = if (artCover != null) {
                GlassRenderer.CoverShadow(
                    leftDp = geometry.coverLeftDp,
                    topDp = geometry.coverTopDp,
                    sizeDp = geometry.coverDp,
                    radiusDp = geometry.coverRadiusDp,
                    offsetYDp = geometry.shadowOffsetDp,
                    blurDp = geometry.shadowBlurDp,
                    alpha = geometry.shadowAlpha,
                )
            } else {
                null
            },
            scale = WidgetMath.glassScale(geometry.glassWidthPx, geometry.glassHeightPx, otherBytes, budget),
        )
        val glass = glassCache.getOrPut(spec) { glassRenderer.glass(spec) }
        views.setImageViewBitmap(R.id.widget_glass, glass)
        views.setImageViewBitmap(R.id.widget_cover, cover)
        views.setImageViewBitmap(R.id.widget_capsule, capsule)

        when (content) {
            is WidgetContent.Playing -> bindTrack(views, kind, content.track, nowElapsed)
            WidgetContent.NotPlaying -> bindNotPlaying(views, kind)
            WidgetContent.NeedsSetup -> bindSetup(views, kind)
        }
        if (kind == WidgetKind.PRISM) {
            // A short widget (or big system text) drops the clocks, then the artist line,
            // rather than clipping the controls.
            val detail = WidgetMath.prismDetail(size.height - 2 * WidgetMath.PRISM_PADDING_DP, fontScale)
            views.setViewVisibility(
                R.id.widget_times,
                if (detail == WidgetMath.PrismDetail.FULL) View.VISIBLE else View.GONE,
            )
            if (detail == WidgetMath.PrismDetail.MINIMAL) views.setViewVisibility(R.id.widget_artist, View.GONE)
        }
        return views
    }

    /** Text follows the system font size, capped (see [WidgetMath.MAX_FONT_SCALE]). */
    private fun bindTextSizes(views: RemoteViews, kind: WidgetKind, fontScale: Float) {
        fun size(viewId: Int, sp: Float) = views.setTextViewTextSize(viewId, TypedValue.COMPLEX_UNIT_DIP, sp * fontScale)
        when (kind) {
            WidgetKind.PRISM -> {
                size(R.id.widget_title, 20f)
                size(R.id.widget_artist, 14f)
                size(R.id.widget_mark_label, 11f)
                for (id in intArrayOf(
                    R.id.widget_elapsed_live,
                    R.id.widget_elapsed_static,
                    R.id.widget_remaining_live,
                    R.id.widget_remaining_static,
                )) {
                    size(id, 10.5f)
                }
            }
            WidgetKind.DROPLET -> {
                size(R.id.widget_title, 16f)
                size(R.id.widget_artist, 12.5f)
            }
        }
    }

    private fun bindTrack(views: RemoteViews, kind: WidgetKind, track: NowPlaying, nowElapsed: Long) {
        val title = track.title.ifBlank { track.appLabel }
        val artist = track.artist.ifBlank { track.album }
        views.setTextViewText(R.id.widget_title, title)
        setSecondary(views, artist)
        val player = track.appLabel.ifBlank { context.getString(R.string.widget_apple_music) }
        views.setContentDescription(
            R.id.widget_root,
            if (artist.isBlank()) {
                context.getString(R.string.widget_cd_track_no_artist, title, player)
            } else {
                context.getString(R.string.widget_cd_track, title, artist, player)
            },
        )
        views.setOnClickPendingIntent(R.id.widget_root, openPlayer(track.packageName))
        bindControls(
            views,
            playing = track.isPlaying,
            previousEnabled = track.actions.previous,
            nextEnabled = track.actions.next,
            onPrevious = command(WidgetActionReceiver.ACTION_PREVIOUS, REQUEST_PREVIOUS),
            onPlay = command(WidgetActionReceiver.ACTION_TOGGLE, REQUEST_TOGGLE),
            onNext = command(WidgetActionReceiver.ACTION_NEXT, REQUEST_NEXT),
        )
        if (kind == WidgetKind.PRISM) {
            bindMark(views, track.packageName, track.appLabel)
            bindProgress(views, track, nowElapsed)
        }
    }

    private fun bindNotPlaying(views: RemoteViews, kind: WidgetKind) {
        views.setTextViewText(R.id.widget_title, context.getString(R.string.widget_not_playing))
        setSecondary(views, null)
        val open = openPlayer(null)
        val player = if (launchIntent(APPLE_MUSIC_PACKAGE) != null) {
            context.getString(R.string.widget_apple_music)
        } else {
            context.getString(R.string.app_name)
        }
        views.setContentDescription(R.id.widget_root, context.getString(R.string.widget_cd_open, player))
        views.setOnClickPendingIntent(R.id.widget_root, open)
        // Nothing to control yet: play opens the player; previous/next are greyed out.
        bindControls(views, playing = false, previousEnabled = false, nextEnabled = false, onPrevious = open, onPlay = open, onNext = open)
        if (kind == WidgetKind.PRISM) {
            bindMark(views, null, null)
            hideProgress(views)
        }
    }

    private fun bindSetup(views: RemoteViews, kind: WidgetKind) {
        views.setTextViewText(R.id.widget_title, context.getString(R.string.widget_setup_title))
        setSecondary(views, context.getString(R.string.widget_setup_subtitle))
        val open = openApp()
        views.setContentDescription(R.id.widget_root, context.getString(R.string.widget_cd_setup))
        views.setOnClickPendingIntent(R.id.widget_root, open)
        bindControls(views, playing = false, previousEnabled = false, nextEnabled = false, onPrevious = open, onPlay = open, onNext = open)
        if (kind == WidgetKind.PRISM) {
            bindMark(views, null, null)
            hideProgress(views)
        }
    }

    private fun setSecondary(views: RemoteViews, text: String?) {
        if (text.isNullOrBlank()) {
            views.setTextViewText(R.id.widget_artist, "")
            views.setViewVisibility(R.id.widget_artist, View.GONE)
        } else {
            views.setTextViewText(R.id.widget_artist, text)
            views.setViewVisibility(R.id.widget_artist, View.VISIBLE)
        }
    }

    private fun bindMark(views: RemoteViews, packageName: String?, appLabel: String?) {
        views.setTextViewText(
            R.id.widget_mark_label,
            WidgetMath.playerMark(packageName, appLabel, APPLE_MUSIC_PACKAGE, context.getString(R.string.widget_mark_music)),
        )
    }

    private fun bindControls(
        views: RemoteViews,
        playing: Boolean,
        previousEnabled: Boolean,
        nextEnabled: Boolean,
        onPrevious: PendingIntent,
        onPlay: PendingIntent,
        onNext: PendingIntent,
    ) {
        bindPlayGlyph(views, playing)
        views.setContentDescription(R.id.widget_previous, context.getString(R.string.widget_cd_previous))
        views.setContentDescription(R.id.widget_next, context.getString(R.string.widget_cd_next))
        views.setInt(R.id.widget_previous_glyph, "setImageAlpha", if (previousEnabled) FULL_ALPHA else DIMMED_ALPHA)
        views.setInt(R.id.widget_next_glyph, "setImageAlpha", if (nextEnabled) FULL_ALPHA else DIMMED_ALPHA)
        views.setOnClickPendingIntent(R.id.widget_previous, onPrevious)
        views.setOnClickPendingIntent(R.id.widget_play, onPlay)
        views.setOnClickPendingIntent(R.id.widget_next, onNext)
    }

    private fun bindPlayGlyph(views: RemoteViews, playing: Boolean) {
        views.setImageViewResource(
            R.id.widget_play_glyph,
            if (playing) R.drawable.ic_widget_pause else R.drawable.ic_widget_play,
        )
        views.setContentDescription(
            R.id.widget_play,
            context.getString(if (playing) R.string.widget_cd_pause else R.string.widget_cd_play),
        )
    }

    // -----------------------------------------------------------------------------------------
    // Progress and clocks (Prism)
    // -----------------------------------------------------------------------------------------

    private fun bindProgress(views: RemoteViews, track: NowPlaying, nowElapsed: Long) {
        val duration = track.durationMs
        if (duration <= 0) {
            hideProgress(views)
            return
        }
        views.setViewVisibility(R.id.widget_progress_block, View.VISIBLE)
        val position = track.livePositionMs(nowElapsed)
        views.setProgressBar(R.id.widget_progress, WidgetMath.PROGRESS_MAX, WidgetMath.progress(position, duration), false)
        bindClocks(views, track.isPlaying, position, duration, nowElapsed)
    }

    private fun hideProgress(views: RemoteViews) {
        views.setViewVisibility(R.id.widget_progress_block, View.INVISIBLE)
        views.setProgressBar(R.id.widget_progress, WidgetMath.PROGRESS_MAX, 0, false)
        stopClocks(views)
        views.setTextViewText(R.id.widget_elapsed_static, "")
        views.setTextViewText(R.id.widget_remaining_static, "")
        views.setViewVisibility(R.id.widget_elapsed_static, View.VISIBLE)
        views.setViewVisibility(R.id.widget_remaining_static, View.VISIBLE)
    }

    /**
     * While playing, two Chronometers count up and down by themselves (no widget updates needed
     * each second). Paused, static text shows the exact position.
     */
    private fun bindClocks(views: RemoteViews, playing: Boolean, positionMs: Long, durationMs: Long, nowElapsed: Long) {
        if (WidgetMath.clocksRun(playing, positionMs, durationMs)) {
            val bases = WidgetMath.chronometerBases(nowElapsed, positionMs, durationMs)
            views.setChronometer(R.id.widget_elapsed_live, bases.elapsedBase, null, true)
            views.setChronometerCountDown(R.id.widget_remaining_live, true)
            views.setChronometer(
                R.id.widget_remaining_live,
                bases.remainingBase,
                context.getString(R.string.widget_remaining_format),
                true,
            )
            views.setViewVisibility(R.id.widget_elapsed_live, View.VISIBLE)
            views.setViewVisibility(R.id.widget_remaining_live, View.VISIBLE)
            views.setViewVisibility(R.id.widget_elapsed_static, View.GONE)
            views.setViewVisibility(R.id.widget_remaining_static, View.GONE)
        } else {
            stopClocks(views)
            views.setTextViewText(R.id.widget_elapsed_static, WidgetMath.elapsedText(positionMs))
            views.setTextViewText(R.id.widget_remaining_static, WidgetMath.remainingText(positionMs, durationMs))
            views.setViewVisibility(R.id.widget_elapsed_static, View.VISIBLE)
            views.setViewVisibility(R.id.widget_remaining_static, View.VISIBLE)
        }
    }

    private fun stopClocks(views: RemoteViews) {
        views.setChronometer(R.id.widget_elapsed_live, 0L, null, false)
        views.setChronometer(R.id.widget_remaining_live, 0L, context.getString(R.string.widget_remaining_format), false)
        views.setViewVisibility(R.id.widget_elapsed_live, View.GONE)
        views.setViewVisibility(R.id.widget_remaining_live, View.GONE)
    }

    // -----------------------------------------------------------------------------------------
    // Partial updates (no bitmaps)
    // -----------------------------------------------------------------------------------------

    /** The progress line and clocks only, for the periodic refresh while playing (Prism). */
    fun progressUpdate(layoutId: Int, track: NowPlaying, nowElapsed: Long): RemoteViews? {
        if (track.durationMs <= 0) return null
        val views = RemoteViews(context.packageName, layoutId)
        val position = track.livePositionMs(nowElapsed)
        views.setProgressBar(R.id.widget_progress, WidgetMath.PROGRESS_MAX, WidgetMath.progress(position, track.durationMs), false)
        bindClocks(views, track.isPlaying, position, track.durationMs, nowElapsed)
        return views
    }

    /** Flips play/pause at once after a tap, before the player confirms. */
    fun playGlyphUpdate(layoutId: Int, playing: Boolean): RemoteViews =
        RemoteViews(context.packageName, layoutId).also { bindPlayGlyph(it, playing) }

    // -----------------------------------------------------------------------------------------
    // Geometry and bitmaps
    // -----------------------------------------------------------------------------------------

    private fun sizeOf(kind: WidgetKind, options: Bundle?): SizeDp {
        val portrait = context.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
        return WidgetMath.widgetSizeDp(
            minWidth = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH) ?: 0,
            minHeight = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT) ?: 0,
            maxWidth = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH) ?: 0,
            maxHeight = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT) ?: 0,
            portrait = portrait,
            fallback = kind.fallbackSize,
        )
    }

    private fun geometry(kind: WidgetKind, size: SizeDp, rtl: Boolean, density: Float): Geometry = when (kind) {
        WidgetKind.PRISM -> {
            val cover = WidgetMath.prismCoverDp(size.width, size.height)
            val padding = WidgetMath.PRISM_PADDING_DP
            Geometry(
                glassWidthPx = px(size.width, density),
                glassHeightPx = px(size.height, density),
                cornerDp = PRISM_CORNER_DP,
                coverDp = cover,
                coverRadiusDp = cover * WidgetMath.PRISM_COVER_RADIUS_RATIO,
                coverLeftDp = if (rtl) size.width - padding - cover else padding,
                coverTopDp = WidgetMath.centeredTopDp(size.height, padding, cover),
                capsuleWidthDp = 58f,
                capsuleHeightDp = 44f,
                shadowOffsetDp = 8f,
                shadowBlurDp = 22f,
                shadowAlpha = 0.28f,
            )
        }
        WidgetKind.DROPLET -> {
            val cover = WidgetMath.dropletCoverDp(size.height)
            val pill = WidgetMath.dropletPillHeightDp(cover)
            val padding = WidgetMath.DROPLET_PADDING_DP
            Geometry(
                glassWidthPx = px(size.width, density),
                glassHeightPx = px(pill, density),
                cornerDp = pill / 2f,
                coverDp = cover,
                coverRadiusDp = cover * WidgetMath.DROPLET_COVER_RADIUS_RATIO,
                coverLeftDp = if (rtl) size.width - padding - cover else padding,
                coverTopDp = WidgetMath.centeredTopDp(pill, padding, cover),
                capsuleWidthDp = 48f,
                capsuleHeightDp = 48f,
                shadowOffsetDp = 4f,
                shadowBlurDp = 12f,
                shadowAlpha = 0.25f,
            )
        }
    }

    private fun coverBitmap(renderer: GlassRenderer, art: Bitmap, sizePx: Int, radiusDp: Float): Bitmap? =
        runCatching {
            coverCache.getOrPut(CoverKey(System.identityHashCode(art), art.generationId, sizePx, radiusDp)) {
                renderer.cover(art, sizePx, radiusDp)
            }
        }.getOrNull()

    private fun placeholderBitmap(renderer: GlassRenderer, sizePx: Int, radiusDp: Float, light: Boolean): Bitmap =
        placeholderCache.getOrPut(PlaceholderKey(sizePx, radiusDp, light)) {
            renderer.placeholderCover(sizePx, radiusDp, light, context.getDrawable(R.drawable.ic_widget_note)?.mutate())
        }

    private fun px(dp: Float, density: Float): Int = (dp * density).roundToInt().coerceAtLeast(1)

    // -----------------------------------------------------------------------------------------
    // Intents
    // -----------------------------------------------------------------------------------------

    private fun command(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            requestCode,
            Intent(context, WidgetActionReceiver::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun launchIntent(packageName: String): Intent? =
        runCatching { context.packageManager.getLaunchIntentForPackage(packageName) }.getOrNull()

    /** The current player; else Apple Music; else Music Link itself. */
    private fun openPlayer(packageName: String?): PendingIntent {
        val intent = listOfNotNull(packageName, APPLE_MUSIC_PACKAGE)
            .distinct()
            .firstNotNullOfOrNull(::launchIntent)
            ?: return openApp()
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(
            context,
            REQUEST_OPEN_PLAYER,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun openApp(): PendingIntent =
        PendingIntent.getActivity(
            context,
            REQUEST_OPEN_APP,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private companion object {
        const val PRISM_CORNER_DP = 32f
        const val FULL_ALPHA = 255
        /** Unavailable controls: present but quiet. */
        const val DIMMED_ALPHA = 89

        const val REQUEST_OPEN_PLAYER = 1
        const val REQUEST_OPEN_APP = 2
        const val REQUEST_TOGGLE = 10
        const val REQUEST_NEXT = 11
        const val REQUEST_PREVIOUS = 12
    }
}

/** A tiny thread-safe LRU of rendered bitmaps (never recycled: a RemoteViews may still use one). */
internal class BitmapLru<K : Any>(private val capacity: Int) {
    private val map = object : LinkedHashMap<K, Bitmap>(capacity + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, Bitmap>?): Boolean = size > capacity
    }

    @Synchronized
    fun getOrPut(key: K, create: () -> Bitmap): Bitmap = map[key] ?: create().also { map[key] = it }

    @Synchronized
    fun clear() = map.clear()
}
