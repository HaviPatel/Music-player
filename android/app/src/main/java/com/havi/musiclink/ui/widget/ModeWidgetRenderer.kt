package com.havi.musiclink.ui.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.havi.musiclink.R
import com.havi.musiclink.core.model.DisplayMode
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** What the mode widget shows, apart from where its lens is. */
internal data class ModeContent(
    /** The display is connected and reports its settings, so taps switch it. */
    val connected: Boolean,
    /** The connected display has the Eyes screen (or we don't know yet: assume it does). */
    val eyesAvailable: Boolean,
    /** The buttons left to right: three, or Album and Picture on a two-mode display. */
    val order: List<DisplayMode> = ModeWidgetMath.ORDER,
)

/**
 * Draws the "Display Mode" widget (mode-widget/design-render.html) with a software Canvas, in two
 * layers the size of the widget:
 *
 * - the **panel**: frosted glass slab and the darker inner track (drawn once per size and tone);
 * - the **content**: the three icons and labels, and the clear glass lens over the active mode.
 *   Under the lens the icons turn Music Link red and are bent at its rim, the way the render's
 *   SVG displacement filter bends them (same lens map, same three colour offsets).
 *
 * Android widgets can't blur or sample the wallpaper, so the panel is a clear tint rather than a
 * backdrop blur and the lens bends the icons, not the wallpaper behind them.
 */
internal class ModeWidgetRenderer(private val context: Context) {

    private data class PanelKey(val widthPx: Int, val heightPx: Int, val light: Boolean)
    private data class RowKey(val widthPx: Int, val heightPx: Int, val light: Boolean, val active: Boolean, val content: ModeContent)

    private val panelCache = BitmapLru<PanelKey>(2)
    private val rowCache = BitmapLru<RowKey>(8)
    private val clear = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }

    private val medium: Typeface = font(R.font.inter_medium)
    private val semibold: Typeface = font(R.font.inter_semibold)

    fun clearCaches() {
        panelCache.clear()
        rowCache.clear()
    }

    // -----------------------------------------------------------------------------------------
    // Panel
    // -----------------------------------------------------------------------------------------

    fun panel(size: SizeDp, light: Boolean): Bitmap {
        val density = context.resources.displayMetrics.density
        val w = px(size.width, density)
        val h = px(size.height, density)
        return panelCache.getOrPut(PanelKey(w, h, light)) { drawPanel(ModeWidgetMath.geometry(size), w, h, density, light) }
    }

    private fun drawPanel(g: ModeGeometry, w: Int, h: Int, unit: Float, light: Boolean): Bitmap {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val panel = g.panel.toRect(unit)
        val radius = g.panelRadius * unit
        val slab = roundRect(panel, radius)

        // Its shadow, kept small enough to stay inside the bitmap, and cleared from under the glass.
        val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (light) Color.argb(alpha(0.14f), 60, 30, 120) else Color.argb(alpha(0.22f), 0, 0, 0)
            maskFilter = BlurMaskFilter(skiaBlur(3f, unit), BlurMaskFilter.Blur.NORMAL)
        }
        canvas.save()
        canvas.translate(0f, 1f * unit)
        canvas.drawPath(slab, shadow)
        canvas.restore()
        canvas.drawPath(slab, clear)

        // .pnl background: white 10 % (38 % on light wallpapers), a touch brighter at the top.
        canvas.drawPath(
            slab,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, panel.top, 0f, panel.bottom,
                    if (light) white(0.42f) else white(0.12f),
                    if (light) white(0.34f) else white(0.08f),
                    Shader.TileMode.CLAMP,
                )
            },
        )
        canvas.save()
        canvas.clipPath(slab)
        // inset 0 1px .5px white .45 / .95, inset 0 −1px 1px white .12 / .5.
        insetShadow(canvas, panel, radius, unit, dx = 0f, dy = 1f, blur = 0.5f, spread = 0f, color = white(if (light) 0.95f else 0.45f))
        insetShadow(canvas, panel, radius, unit, dx = 0f, dy = -1f, blur = 1f, spread = 0f, color = white(if (light) 0.5f else 0.12f))
        canvas.restore()
        // inset 0 0 0 .5px white .18 / .6: the hairline rim.
        hairline(canvas, panel, radius, 0.5f * unit, white(if (light) 0.6f else 0.18f))

        // .trk: the inner track, a little darker (lighter on light wallpapers), shadowed at the top.
        val track = g.track.toRect(unit)
        val trackRadius = g.trackRadius * unit
        val trackPath = roundRect(track, trackRadius)
        canvas.drawPath(trackPath, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (light) white(0.28f) else Color.argb(alpha(0.16f), 0, 0, 0) })
        canvas.save()
        canvas.clipPath(trackPath)
        insetShadow(
            canvas, track, trackRadius, unit, dx = 0f, dy = 1f, blur = 3f, spread = 0f,
            color = if (light) Color.argb(alpha(0.10f), 60, 30, 120) else Color.argb(alpha(0.25f), 0, 0, 0),
        )
        canvas.restore()
        return bitmap
    }

    // -----------------------------------------------------------------------------------------
    // Content: icons, labels and the lens
    // -----------------------------------------------------------------------------------------

    /**
     * The content layer with the lens at [lens]. [scale] < 1 draws it smaller (frames of a slide,
     * to keep each update light); the ImageView scales it back up.
     */
    fun content(size: SizeDp, light: Boolean, content: ModeContent, lens: LensState, scale: Float = 1f): Bitmap {
        val unit = context.resources.displayMetrics.density * scale
        val w = px(size.width, unit)
        val h = px(size.height, unit)
        val g = ModeWidgetMath.geometry(size, content.order.size)
        val inactive = rowCache.getOrPut(RowKey(w, h, light, false, content)) { drawRow(g, w, h, unit, light, active = false, content) }
        val active = rowCache.getOrPut(RowKey(w, h, light, true, content)) { drawRow(g, w, h, unit, light, active = true, content) }

        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawBitmap(inactive, 0f, 0f, null)

        val box = ModeWidgetMath.lensBox(g, lens)
        val rect = box.toRect(unit)
        val radius = min(g.lensRadius * unit, min(rect.width(), rect.height()) / 2f)
        val shape = roundRect(rect, radius)

        // 0 4px 12px black .22, then the lens covers what's under it (the render's lens is opaque).
        val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (light) Color.argb(alpha(0.16f), 60, 30, 120) else Color.argb(alpha(0.24f), 0, 0, 0)
            maskFilter = BlurMaskFilter(skiaBlur(12f, unit), BlurMaskFilter.Blur.NORMAL)
        }
        canvas.save()
        canvas.translate(0f, 4f * unit)
        canvas.drawPath(shape, shadow)
        canvas.restore()
        canvas.drawPath(shape, clear)

        // The glass itself: the render's lens brightens what it sits on.
        canvas.drawPath(shape, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = white(if (light) 0.40f else 0.13f) })

        // The red icons under it, bent at the rim.
        refracted(active, rect)?.let { bent ->
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                shader = BitmapShader(bent, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                    setLocalMatrix(Matrix().apply { setTranslate(floor(rect.left), floor(rect.top)) })
                }
            }
            canvas.drawPath(shape, paint)
        }

        specular(canvas, rect, radius, unit, shape)
        return bitmap
    }

    /** The three icons and labels in one colour: inactive (soft white / dark grey) or active (red). */
    private fun drawRow(g: ModeGeometry, w: Int, h: Int, unit: Float, light: Boolean, active: Boolean, content: ModeContent): Bitmap {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val labelPx = ModeWidgetMath.LABEL_DP * unit
        val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = if (active) semibold else medium
            textSize = labelPx
            letterSpacing = -0.015f
            textAlign = Paint.Align.CENTER
        }
        val lineHeight = labelPx * ModeWidgetMath.LABEL_LINE
        val column = ModeWidgetMath.ICON_DP * unit + ModeWidgetMath.ICON_GAP_DP * unit + lineHeight
        val top = g.track.centerY * unit - column / 2f
        val iconPx = ModeWidgetMath.ICON_DP * unit
        val metrics = text.fontMetrics
        val labelTop = top + iconPx + ModeWidgetMath.ICON_GAP_DP * unit
        val baseline = labelTop + (lineHeight - (metrics.descent - metrics.ascent)) / 2f - metrics.ascent

        for ((slot, mode) in content.order.withIndex()) {
            var colour = when {
                active -> ACCENT
                light -> Color.argb(alpha(0.58f), 30, 20, 50)
                else -> white(0.66f)
            }
            val dim = when {
                !content.connected -> 0.5f
                mode == DisplayMode.EYES && !content.eyesAvailable -> 0.4f
                else -> 1f
            }
            colour = Color.argb((Color.alpha(colour) * dim).roundToInt(), Color.red(colour), Color.green(colour), Color.blue(colour))
            val centerX = (g.track.left + (slot + 0.5f) * g.slot) * unit
            context.getDrawable(iconFor(mode))?.mutate()?.let { icon ->
                icon.setTint(colour)
                val left = (centerX - iconPx / 2f).roundToInt()
                val iconTop = top.roundToInt()
                icon.setBounds(left, iconTop, left + iconPx.roundToInt(), iconTop + iconPx.roundToInt())
                icon.draw(canvas)
            }
            text.color = colour
            canvas.drawText(context.getString(labelFor(mode)), centerX, baseline, text)
        }
        return bitmap
    }

    /**
     * The part of [source] under the lens [rect], bent like the render's `#liquid` filter: a
     * band along the rim (26/120 of the lens's width) pulls the picture inwards, with the red,
     * green and blue channels pulled 0.26, 0.23 and 0.20 of the lens's size, which gives the rim
     * its faint colour fringe. Null if the lens is off the bitmap.
     */
    private fun refracted(source: Bitmap, rect: RectF): Bitmap? {
        val left = floor(rect.left).toInt()
        val top = floor(rect.top).toInt()
        val lw = (rect.right - left).roundToInt()
        val lh = (rect.bottom - top).roundToInt()
        if (lw <= 2 || lh <= 2) return null
        val sw = source.width
        val sh = source.height
        val pixels = IntArray(sw * sh)
        source.getPixels(pixels, 0, sw, 0, 0, sw, sh)
        val out = IntArray(lw * lh)
        val scales = floatArrayOf(0.26f, 0.23f, 0.20f)
        for (y in 0 until lh) {
            for (x in 0 until lw) {
                // The lens map is built on a 120 × 150 pill with a 56 radius, stretched over the lens.
                val mx = (x + 0.5f) / lw * MAP_W
                val my = (y + 0.5f) / lh * MAP_H
                val d = -mapSdf(mx, my)
                var nx = 0f
                var ny = 0f
                var f = 0f
                if (d < MAP_BAND && d > -2f) {
                    val gx = mapSdf(mx + 1f, my) - mapSdf(mx - 1f, my)
                    val gy = mapSdf(mx, my + 1f) - mapSdf(mx, my - 1f)
                    val len = hypot(gx, gy).takeIf { it > 0f } ?: 1f
                    nx = gx / len
                    ny = gy / len
                    val t = max(0f, 1f - d / MAP_BAND)
                    f = t * t * (3f - 2f * t)
                }
                val sx0 = left + x + 0.5f
                val sy0 = top + y + 0.5f
                if (f <= 0f) {
                    out[y * lw + x] = sampleArgb(pixels, sw, sh, sx0, sy0)
                    continue
                }
                // Each channel pulled inwards by its own amount (feDisplacementMap: scale × (C − ½)).
                var a = 0f
                var r = 0f
                var gr = 0f
                var b = 0f
                for (c in 0 until 3) {
                    val pull = scales[c] * f * (127f / 255f)
                    val px = sampleArgb(pixels, sw, sh, sx0 - nx * pull * lw, sy0 - ny * pull * lh)
                    val pa = Color.alpha(px) / 255f
                    a = max(a, pa)
                    when (c) {
                        0 -> r = Color.red(px) * pa
                        1 -> gr = Color.green(px) * pa
                        else -> b = Color.blue(px) * pa
                    }
                }
                out[y * lw + x] = if (a <= 0f) {
                    0
                } else {
                    Color.argb(
                        (a * 255f).roundToInt(),
                        (r / a).roundToInt().coerceIn(0, 255),
                        (gr / a).roundToInt().coerceIn(0, 255),
                        (b / a).roundToInt().coerceIn(0, 255),
                    )
                }
            }
        }
        return Bitmap.createBitmap(out, lw, lh, Bitmap.Config.ARGB_8888)
    }

    /** The lens's light: the top-left glow, a softer one at the bottom, its rims and edges. */
    private fun specular(canvas: Canvas, rect: RectF, radius: Float, unit: Float, shape: Path) {
        // radial-gradient(120% 60% at 30% 0%, white .38, transparent 55%)
        canvas.drawPath(shape, ellipseGlow(rect, 0.30f, 0f, 1.2f, 0.6f, white(0.38f), 0.55f))
        // radial-gradient(80% 50% at 70% 100%, white .14, transparent 70%)
        canvas.drawPath(shape, ellipseGlow(rect, 0.70f, 1f, 0.8f, 0.5f, white(0.14f), 0.70f))
        canvas.save()
        canvas.clipPath(shape)
        insetShadow(canvas, rect, radius, unit, dx = 0f, dy = 1.2f, blur = 0.6f, spread = 0f, color = white(0.85f))
        insetShadow(canvas, rect, radius, unit, dx = 0f, dy = -0.8f, blur = 1f, spread = 0f, color = white(0.40f))
        insetShadow(canvas, rect, radius, unit, dx = 1f, dy = 0f, blur = 1f, spread = 0f, color = white(0.22f))
        insetShadow(canvas, rect, radius, unit, dx = -1f, dy = 0f, blur = 1f, spread = 0f, color = white(0.22f))
        canvas.restore()
    }

    private fun ellipseGlow(rect: RectF, cx: Float, cy: Float, rx: Float, ry: Float, colour: Int, end: Float): Paint {
        val radiusX = max(1f, rect.width() * rx)
        val radiusY = max(1f, rect.height() * ry)
        val centerX = rect.left + rect.width() * cx
        val centerY = rect.top + rect.height() * cy
        val gradient = RadialGradient(
            centerX, centerY, radiusX,
            intArrayOf(colour, Color.argb(0, 255, 255, 255)),
            floatArrayOf(0f, end),
            Shader.TileMode.CLAMP,
        )
        gradient.setLocalMatrix(Matrix().apply { setScale(1f, radiusY / radiusX, centerX, centerY) })
        return Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = gradient }
    }

    // -----------------------------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------------------------

    /**
     * A CSS inset box-shadow inside [box] (the caller clipped to it): everything outside a hole
     * (the box moved by dx/dy and shrunk by spread), blurred.
     */
    private fun insetShadow(
        canvas: Canvas,
        box: RectF,
        radius: Float,
        unit: Float,
        dx: Float,
        dy: Float,
        blur: Float,
        spread: Float,
        color: Int,
    ) {
        val s = spread * unit
        val hole = RectF(box).apply {
            inset(s, s)
            offset(dx * unit, dy * unit)
        }
        val margin = blur * unit * 2f + abs(dx * unit) + abs(dy * unit) + abs(s) + 2f
        val outer = RectF(box).apply { inset(-margin, -margin) }
        val shape = Path().apply {
            fillType = Path.FillType.EVEN_ODD
            addRect(outer, Path.Direction.CW)
            addRoundRect(hole, max(0f, radius - s), max(0f, radius - s), Path.Direction.CW)
        }
        canvas.drawPath(
            shape,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                maskFilter = BlurMaskFilter(skiaBlur(blur, unit), BlurMaskFilter.Blur.NORMAL)
            },
        )
    }

    private fun hairline(canvas: Canvas, box: RectF, radius: Float, width: Float, color: Int) {
        val ring = RectF(box).apply { inset(width / 2f, width / 2f) }
        val r = max(0f, radius - width / 2f)
        canvas.drawRoundRect(
            ring, r, r,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = width
                this.color = color
            },
        )
    }

    private fun roundRect(rect: RectF, radius: Float): Path =
        Path().apply { addRoundRect(rect, radius, radius, Path.Direction.CW) }

    private fun BoxDp.toRect(unit: Float) = RectF(left * unit, top * unit, right * unit, bottom * unit)

    private fun font(id: Int): Typeface =
        runCatching { context.resources.getFont(id) }.getOrNull() ?: Typeface.DEFAULT

    private fun px(dp: Float, unit: Float): Int = (dp * unit).roundToInt().coerceAtLeast(1)

    private fun white(opacity: Float): Int = Color.argb(alpha(opacity), 255, 255, 255)

    private fun alpha(opacity: Float): Int = (opacity.coerceIn(0f, 1f) * 255f).roundToInt()

    /** Skia blur radius for a CSS blur of [cssBlurDp] (CSS σ = blur / 2; Skia σ = 0.57735 r + 0.5). */
    private fun skiaBlur(cssBlurDp: Float, unit: Float): Float {
        val sigma = cssBlurDp * unit / 2f
        return max(0.5f, (sigma - 0.5f) / 0.57735f)
    }

    companion object {
        /** Music Link red, the app accent. */
        val ACCENT: Int = Color.rgb(0xFA, 0x2D, 0x48)

        private const val MAP_W = 120f
        private const val MAP_H = 150f
        private const val MAP_R = 56f
        private const val MAP_BAND = 26f

        fun iconFor(mode: DisplayMode): Int = when (mode) {
            DisplayMode.LYRICS -> R.drawable.ic_widget_mode_lyrics
            DisplayMode.EYES -> R.drawable.ic_widget_mode_eyes
            DisplayMode.NOW_PLAYING -> R.drawable.ic_widget_mode_album
            DisplayMode.PICTURE -> R.drawable.ic_widget_mode_picture
        }

        fun labelFor(mode: DisplayMode): Int = when (mode) {
            DisplayMode.LYRICS -> R.string.widget_mode_lyrics
            DisplayMode.EYES -> R.string.widget_mode_eyes
            DisplayMode.NOW_PLAYING -> R.string.widget_mode_album
            DisplayMode.PICTURE -> R.string.widget_mode_picture
        }

        /** Signed distance to the lens map's rounded rectangle (negative inside). */
        private fun mapSdf(x: Float, y: Float): Float {
            val qx = abs(x - MAP_W / 2f) - (MAP_W / 2f - MAP_R)
            val qy = abs(y - MAP_H / 2f) - (MAP_H / 2f - MAP_R)
            return hypot(max(qx, 0f), max(qy, 0f)) + min(max(qx, qy), 0f) - MAP_R
        }

        /** Bilinear sample (premultiplied while blending) at pixel-centre coordinates. */
        private fun sampleArgb(pixels: IntArray, w: Int, h: Int, x: Float, y: Float): Int {
            val fx = x - 0.5f
            val fy = y - 0.5f
            val x0 = floor(fx).toInt()
            val y0 = floor(fy).toInt()
            val tx = fx - x0
            val ty = fy - y0
            var a = 0f
            var r = 0f
            var g = 0f
            var b = 0f
            for (j in 0..1) {
                val yy = y0 + j
                if (yy < 0 || yy >= h) continue
                val wy = if (j == 0) 1f - ty else ty
                for (i in 0..1) {
                    val xx = x0 + i
                    if (xx < 0 || xx >= w) continue
                    val wx = if (i == 0) 1f - tx else tx
                    val p = pixels[yy * w + xx]
                    val pa = (p ushr 24) / 255f
                    if (pa == 0f) continue
                    val wt = wx * wy
                    a += pa * wt
                    r += ((p shr 16) and 0xFF) * pa * wt
                    g += ((p shr 8) and 0xFF) * pa * wt
                    b += (p and 0xFF) * pa * wt
                }
            }
            if (a <= 0.001f) return 0
            return Color.argb(
                (a * 255f).roundToInt().coerceIn(0, 255),
                (r / a).roundToInt().coerceIn(0, 255),
                (g / a).roundToInt().coerceIn(0, 255),
                (b / a).roundToInt().coerceIn(0, 255),
            )
        }
    }
}
