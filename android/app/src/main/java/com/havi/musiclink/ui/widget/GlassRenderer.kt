package com.havi.musiclink.ui.widget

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
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Draws the widgets' clear "liquid glass" with a software Canvas, following the approved mock-up
 * (`.lg`, `.lg::before`, `.lg::after`, `.cap` in glass2.html). Android widgets can't blur what's
 * behind them, so the glass is clear: the wallpaper shows straight through a faint tint, and the
 * slab reads as glass from its light-catching rim, a soft top glint and a little inner glow.
 *
 * All sizes are in dp and converted with [density]. CSS blur radii are converted to Skia's
 * (CSS: σ = blur / 2; Skia: σ = 0.57735 × radius + 0.5).
 */
internal class GlassRenderer(private val density: Float) {

    /** A soft drop shadow under the cover, drawn into the glass (the cover itself is opaque). */
    data class CoverShadow(
        val leftDp: Float,
        val topDp: Float,
        val sizeDp: Float,
        val radiusDp: Float,
        val offsetYDp: Float,
        val blurDp: Float,
        val alpha: Float,
    )

    data class GlassSpec(
        val widthPx: Int,
        val heightPx: Int,
        /** Corner radius in dp; clamped to a full pill. */
        val cornerRadiusDp: Float,
        /** Light wallpaper: a frostier tint so dark content reads. */
        val light: Boolean,
        val coverShadow: CoverShadow?,
        /** < 1 when drawn smaller to fit the widget bitmap budget (stretched back by the ImageView). */
        val scale: Float = 1f,
    )

    private val clear = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }

    // -----------------------------------------------------------------------------------------
    // Glass slab
    // -----------------------------------------------------------------------------------------

    fun glass(spec: GlassSpec): Bitmap {
        val unit = density * spec.scale
        val width = max(1, (spec.widthPx * spec.scale).roundToInt())
        val height = max(1, (spec.heightPx * spec.scale).roundToInt())
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        // Room inside the bitmap for a tiny soft shadow: the glass is inset a hair from the edges.
        val box = RectF(2f * unit, 1f * unit, width - 2f * unit, height - 3f * unit)
        if (box.width() <= 0f || box.height() <= 0f) return bitmap
        val radius = min(spec.cornerRadiusDp * unit, box.height() / 2f)
        val slab = Path().apply { addRoundRect(box, radius, radius, Path.Direction.CW) }

        // 0. "0 1px 2px rgba(0,0,0,.12)" — kept inside the bitmap, and cleared from under the glass
        //    (CSS never paints an outer shadow beneath the element, and the glass is see-through).
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(alpha(0.12f), 0, 0, 0)
            maskFilter = BlurMaskFilter(skiaBlur(2f, unit), BlurMaskFilter.Blur.NORMAL)
        }
        canvas.save()
        canvas.translate(0f, 1f * unit)
        canvas.drawPath(slab, shadowPaint)
        canvas.restore()
        canvas.drawPath(slab, clear)

        // 1. Tint: white 14 % → 5 % (at 60 %) → 9 %; frostier on light wallpapers (38 % → 18 %).
        val tint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = if (spec.light) {
                LinearGradient(
                    0f, box.top, 0f, box.bottom,
                    intArrayOf(white(0.38f), white(0.18f)),
                    null,
                    Shader.TileMode.CLAMP,
                )
            } else {
                LinearGradient(
                    0f, box.top, 0f, box.bottom,
                    intArrayOf(white(0.14f), white(0.05f), white(0.09f)),
                    floatArrayOf(0f, 0.6f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
        }
        canvas.drawPath(slab, tint)

        canvas.save()
        canvas.clipPath(slab)
        // 2. Light caught inside the slab: "inset 0 0 18px rgba(255,255,255,.10)".
        insetShadow(canvas, box, radius, unit, offsetYDp = 0f, blurDp = 18f, spreadDp = 0f, color = white(0.10f))
        // 3. Thicker glass at the bottom edge: "inset 0 -10px 18px -12px rgba(255,255,255,.25)".
        insetShadow(canvas, box, radius, unit, offsetYDp = -10f, blurDp = 18f, spreadDp = -12f, color = white(0.25f))
        // 4. Lens glint along the top: 8 % in from each side, the top 40 %, white 18 % → 0.
        val glint = RectF(
            box.left + box.width() * 0.08f,
            box.top,
            box.right - box.width() * 0.08f,
            box.top + box.height() * 0.40f,
        )
        val glintRadius = min(radius, min(glint.width(), glint.height()) / 2f)
        val glintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, glint.top, 0f, glint.bottom,
                white(0.18f), white(0f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRoundRect(glint, glintRadius, glintRadius, glintPaint)
        canvas.restore()

        // 5. The hairline rim: bright where the light hits (top-left, bottom-right), faint between.
        rim(canvas, box, radius, strokeDp = 1f, unit = unit)

        // 6. The cover's shadow, which also falls on the glass around it.
        spec.coverShadow?.let { shadow ->
            val rect = RectF(
                shadow.leftDp * unit,
                (shadow.topDp + shadow.offsetYDp) * unit,
                (shadow.leftDp + shadow.sizeDp) * unit,
                (shadow.topDp + shadow.offsetYDp + shadow.sizeDp) * unit,
            )
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(alpha(shadow.alpha), 0, 0, 0)
                maskFilter = BlurMaskFilter(skiaBlur(shadow.blurDp, unit), BlurMaskFilter.Blur.NORMAL)
            }
            canvas.drawRoundRect(rect, shadow.radiusDp * unit, shadow.radiusDp * unit, paint)
        }
        return bitmap
    }

    /**
     * A CSS inset box-shadow inside [box]: everything outside a "hole" (the box grown by −spread
     * and moved by the offset), blurred. The caller has clipped to the box.
     */
    private fun insetShadow(
        canvas: Canvas,
        box: RectF,
        radius: Float,
        unit: Float,
        offsetYDp: Float,
        blurDp: Float,
        spreadDp: Float,
        color: Int,
    ) {
        val spread = spreadDp * unit
        val hole = RectF(box).apply {
            inset(spread, spread)
            offset(0f, offsetYDp * unit)
        }
        val holeRadius = max(0f, radius - spread)
        val margin = blurDp * unit * 2f + abs(offsetYDp * unit) + abs(spread)
        val outer = RectF(box).apply { inset(-margin, -margin) }
        val shape = Path().apply {
            fillType = Path.FillType.EVEN_ODD
            addRect(outer, Path.Direction.CW)
            addRoundRect(hole, holeRadius, holeRadius, Path.Direction.CW)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            maskFilter = BlurMaskFilter(skiaBlur(blurDp, unit), BlurMaskFilter.Blur.NORMAL)
        }
        canvas.drawPath(shape, paint)
    }

    /**
     * The 1 dp rim: a 150° linear gradient (CSS angle, clockwise from "to top") of white at
     * .95 / .25 / .08 / .22 / .75 along its length, stroked just inside the edge.
     */
    private fun rim(canvas: Canvas, box: RectF, radius: Float, strokeDp: Float, unit: Float) {
        val stroke = strokeDp * unit
        val ring = RectF(box).apply { inset(stroke / 2f, stroke / 2f) }
        val ringRadius = max(0f, radius - stroke / 2f)
        val angle = Math.toRadians(150.0)
        val dx = sin(angle).toFloat()
        val dy = -cos(angle).toFloat()
        val half = (abs(box.width() * dx) + abs(box.height() * dy)) / 2f
        val cx = box.centerX()
        val cy = box.centerY()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = stroke
            shader = LinearGradient(
                cx - dx * half, cy - dy * half, cx + dx * half, cy + dy * half,
                intArrayOf(white(0.95f), white(0.25f), white(0.08f), white(0.22f), white(0.75f)),
                floatArrayOf(0f, 0.22f, 0.5f, 0.78f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRoundRect(ring, ringRadius, ringRadius, paint)
    }

    // -----------------------------------------------------------------------------------------
    // Play/pause capsule
    // -----------------------------------------------------------------------------------------

    /**
     * The quiet glass capsule behind play/pause (`.cap`), [widthDp] × [heightDp] plus a
     * [CAPSULE_MARGIN_DP] margin all round (room for its shadow on light wallpapers).
     */
    fun capsule(widthDp: Float, heightDp: Float, light: Boolean): Bitmap {
        val margin = CAPSULE_MARGIN_DP * density
        val width = max(1, ((widthDp + 2 * CAPSULE_MARGIN_DP) * density).roundToInt())
        val height = max(1, ((heightDp + 2 * CAPSULE_MARGIN_DP) * density).roundToInt())
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val box = RectF(margin, margin, width - margin, height - margin)
        val radius = box.height() / 2f
        val shape = Path().apply { addRoundRect(box, radius, radius, Path.Direction.CW) }

        if (light) {
            // "0 1px 3px rgba(0,0,0,.08)", cleared from under the translucent capsule.
            val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(alpha(0.08f), 0, 0, 0)
                maskFilter = BlurMaskFilter(skiaBlur(3f, density), BlurMaskFilter.Blur.NORMAL)
            }
            canvas.save()
            canvas.translate(0f, 1f * density)
            canvas.drawPath(shape, shadow)
            canvas.restore()
            canvas.drawPath(shape, clear)
        }

        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = white(if (light) 0.45f else 0.16f) }
        canvas.drawPath(shape, fill)

        if (!light) {
            // "inset 0 1px 0 rgba(255,255,255,.45)": a 1 dp crescent of light along the top.
            val lowered = Path(shape).apply { offset(0f, 1f * density) }
            val crescent = Path(shape).apply { op(lowered, Path.Op.DIFFERENCE) }
            canvas.drawPath(crescent, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = white(0.45f) })
        }

        // "inset 0 0 0 .8px rgba(255,255,255,.35)" (.9 on light wallpapers).
        val rimWidth = 0.8f * density
        val ring = RectF(box).apply { inset(rimWidth / 2f, rimWidth / 2f) }
        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = rimWidth
            color = white(if (light) 0.9f else 0.35f)
        }
        canvas.drawRoundRect(ring, ring.height() / 2f, ring.height() / 2f, rimPaint)
        return bitmap
    }

    // -----------------------------------------------------------------------------------------
    // Cover
    // -----------------------------------------------------------------------------------------

    /**
     * The album art centre-cropped to a square, downscaled to [sizePx] (halving first, so a large
     * cover doesn't alias), with [radiusDp] corners and a 0.5 dp rim of white at 25 %.
     */
    fun cover(art: Bitmap, sizePx: Int, radiusDp: Float): Bitmap {
        val size = max(1, sizePx)
        val square = centerSquare(softwareCopy(art))
        val scaled = downscale(square, size)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val shader = BitmapShader(scaled, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            if (scaled.width != size) {
                val factor = size.toFloat() / scaled.width
                setLocalMatrix(Matrix().apply { setScale(factor, factor) })
            }
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { this.shader = shader }
        val radius = radiusDp * density
        val box = RectF(0f, 0f, size.toFloat(), size.toFloat())
        canvas.drawRoundRect(box, radius, radius, paint)
        coverRim(canvas, box, radius)
        return bitmap
    }

    /** Stand-in cover when nothing is playing: a faint tile with a music note. */
    fun placeholderCover(sizePx: Int, radiusDp: Float, light: Boolean, note: Drawable?): Bitmap {
        val size = max(1, sizePx)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val radius = radiusDp * density
        val box = RectF(0f, 0f, size.toFloat(), size.toFloat())
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (light) Color.argb(alpha(0.06f), 0, 0, 0) else white(0.12f)
        }
        canvas.drawRoundRect(box, radius, radius, fill)
        coverRim(canvas, box, radius)
        if (note != null) {
            val glyph = (size * 0.36f).roundToInt()
            val left = (size - glyph) / 2
            val top = (size - glyph) / 2
            note.setBounds(left, top, left + glyph, top + glyph)
            note.setTint(if (light) Color.argb(alpha(0.45f), 0x11, 0x11, 0x11) else white(0.6f))
            note.draw(canvas)
        }
        return bitmap
    }

    private fun coverRim(canvas: Canvas, box: RectF, radius: Float) {
        val width = 0.5f * density
        val ring = RectF(box).apply { inset(width / 2f, width / 2f) }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = width
            color = white(0.25f)
        }
        canvas.drawRoundRect(ring, max(0f, radius - width / 2f), max(0f, radius - width / 2f), paint)
    }

    private fun softwareCopy(source: Bitmap): Bitmap =
        if (source.config == Bitmap.Config.HARDWARE || source.config == null) {
            source.copy(Bitmap.Config.ARGB_8888, false) ?: source
        } else {
            source
        }

    private fun centerSquare(source: Bitmap): Bitmap {
        val side = min(source.width, source.height)
        if (source.width == source.height || side <= 0) return source
        return Bitmap.createBitmap(source, (source.width - side) / 2, (source.height - side) / 2, side, side)
    }

    private fun downscale(source: Bitmap, target: Int): Bitmap {
        var current = source
        repeat(WidgetMath.halvingSteps(source.width, target)) {
            current = Bitmap.createScaledBitmap(current, max(1, current.width / 2), max(1, current.height / 2), true)
        }
        return if (current.width == target) current else Bitmap.createScaledBitmap(current, target, target, true)
    }

    private fun white(opacity: Float): Int = Color.argb(alpha(opacity), 255, 255, 255)

    private fun alpha(opacity: Float): Int = (opacity.coerceIn(0f, 1f) * 255f).roundToInt()

    /** Skia blur radius for a CSS blur of [cssBlurDp]. */
    private fun skiaBlur(cssBlurDp: Float, unit: Float): Float {
        val sigma = cssBlurDp * unit / 2f
        return max(0.5f, (sigma - 0.5f) / 0.57735f)
    }

    companion object {
        /** Margin around the capsule bitmap (its shadow lives there). */
        const val CAPSULE_MARGIN_DP = 2f
    }
}
