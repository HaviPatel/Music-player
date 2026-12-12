package com.havi.musiclink.core.pictures

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

// Pure Kotlin (no android.* imports), unit-tested on the JVM.

/**
 * Small animated pixel-art scenes for song art (PROTOCOL.md §17): a scene, a sky and some weather,
 * drawn at half the screen's size (the display doubles each pixel, sharp). Every animation loops:
 * frame f of n is drawn at phase f / n, and everything that moves is periodic in that phase.
 */
object PixelScenes {
    enum class Scene(val wire: String) {
        CAGE_AND_BIRD("cage_and_bird"),
        ALONE_IN_CROWD("alone_in_crowd"),
        BURNING_HEART("burning_heart"),
        CRACKED_MIRROR("cracked_mirror"),
        MOON_FIELD("moon_field"),
        RAIN_WINDOW("rain_window"),
        NIGHT_DRIVE("night_drive"),
        SUNRISE_HILLS("sunrise_hills"),
        OCEAN_WAVES("ocean_waves"),
        DANCE_FLOOR("dance_floor"),
        STARRY_SPACE("starry_space"),
        BROKEN_HEART("broken_heart"),

        /** Built from [Look.things] on a [Look.ground] (song art from PROMPT_VERSION 2). */
        COMPOSED("composed");

        companion object {
            fun of(word: String): Scene? = entries.firstOrNull { it.wire == word.trim().lowercase().replace(' ', '_').replace('-', '_') }
        }
    }

    enum class Sky(val wire: String, val top: Int, val bottom: Int, val ground: Int) {
        DUSK("dusk", 0x2b1a4a, 0xf08a5d, 0x3a2433),
        NIGHT("night", 0x0a0820, 0x1d1440, 0x1a1430),
        DEEP_NIGHT("deep_night", 0x020414, 0x0d1638, 0x0f1a2a),
        DAWN("dawn", 0x1e2a5a, 0xffb38a, 0x2a3a2a),
        DAY("day", 0x3d7bd9, 0xa8dcff, 0x3f7a3a),
        VIOLET("violet", 0x120624, 0x2c0d45, 0x1a0a2c),
        STORM("storm", 0x0d1117, 0x2b3440, 0x161b22),
        DARK("dark", 0x0b0405, 0x2a0810, 0x1a0a0c);

        companion object {
            fun of(word: String): Sky? = entries.firstOrNull { it.wire == word.trim().lowercase().replace(' ', '_') }
        }
    }

    enum class Weather(val wire: String) {
        NONE("none"),
        RAIN("rain"),
        SNOW("snow"),
        PETALS("petals"),
        FIREFLIES("fireflies"),
        STARS("stars"),
        SPARKLES("sparkles");

        companion object {
            fun of(word: String): Weather? = entries.firstOrNull { it.wire == word.trim().lowercase() }
        }
    }

    /**
     * One part of a song as a picture: one of the ready-made [scene]s, or ([Scene.COMPOSED]) the
     * [things] the AI picked for this part, standing on [ground], in the part's [accent] colour.
     */
    data class Look(
        val scene: Scene,
        val sky: Sky,
        val weather: Weather = Weather.NONE,
        val seed: Int = 1,
        val ground: PixelThings.Ground = PixelThings.Ground.GRASS,
        val things: List<PixelThings.Thing> = emptyList(),
        val accent: PixelThings.Accent = PixelThings.Accent.RED,
    ) {
        companion object {
            fun composed(
                sky: Sky,
                ground: PixelThings.Ground,
                things: List<PixelThings.Thing>,
                weather: Weather = Weather.NONE,
                accent: PixelThings.Accent = PixelThings.Accent.RED,
                seed: Int = 1,
            ) = Look(Scene.COMPOSED, sky, weather, seed, ground, things, accent)
        }
    }

    /** The scene's natural sky, when the recipe gives none. */
    fun defaultSky(scene: Scene): Sky = when (scene) {
        Scene.CAGE_AND_BIRD -> Sky.DUSK
        Scene.ALONE_IN_CROWD -> Sky.NIGHT
        Scene.BURNING_HEART, Scene.BROKEN_HEART -> Sky.DARK
        Scene.CRACKED_MIRROR -> Sky.VIOLET
        Scene.MOON_FIELD, Scene.STARRY_SPACE -> Sky.DEEP_NIGHT
        Scene.RAIN_WINDOW -> Sky.STORM
        Scene.NIGHT_DRIVE, Scene.DANCE_FLOOR -> Sky.NIGHT
        Scene.SUNRISE_HILLS -> Sky.DAWN
        Scene.OCEAN_WAVES -> Sky.DAY
        Scene.COMPOSED -> Sky.NIGHT
    }

    /** The pixel canvas for a screen: each canvas pixel is [scale] x [scale] screen pixels. */
    data class CanvasSize(val width: Int, val height: Int, val scale: Int)

    fun canvasFor(screenW: Int, screenH: Int): CanvasSize {
        val scale = maxOf(1, (minOf(screenW, screenH) / 120f).roundToInt())
        return CanvasSize(screenW / scale, screenH / scale, scale)
    }

    /** Frame [frame] of [frames] of [look], [w] x [h] pixels, 0xAARRGGBB. */
    fun draw(look: Look, w: Int, h: Int, frame: Int, frames: Int): IntArray {
        val c = Canvas(w, h)
        val t = if (frames <= 0) 0f else (frame % frames).toFloat() / frames
        Painter(c, look, t).paint()
        return c.px
    }

    // ---- drawing ---------------------------------------------------------------------------------

    class Canvas(val w: Int, val h: Int) {
        val px = IntArray(w * h) { OPAQUE }

        fun dot(x: Int, y: Int, rgb: Int, alpha: Float = 1f) {
            if (x !in 0 until w || y !in 0 until h) return
            val i = y * w + x
            px[i] = if (alpha >= 1f) OPAQUE or rgb else blend(px[i], rgb, alpha)
        }

        fun rect(x: Int, y: Int, rw: Int, rh: Int, rgb: Int, alpha: Float = 1f) {
            for (yy in maxOf(0, y) until minOf(h, y + rh)) for (xx in maxOf(0, x) until minOf(w, x + rw)) dot(xx, yy, rgb, alpha)
        }

        /** Top-to-bottom gradient in 6 flat bands per 100 rows, like pixel-art skies. */
        fun sky(top: Int, bottom: Int, from: Int = 0, to: Int = h) {
            val n = (to - from).coerceAtLeast(1)
            val bands = maxOf(4, n * 6 / 100)
            for (y in from until to) {
                val f = ((y - from).toFloat() / (n - 1).coerceAtLeast(1) * bands).roundToInt().toFloat() / bands
                rect(0, y, w, 1, mix(top, bottom, f))
            }
        }

        fun disc(cx: Int, cy: Int, r: Int, rgb: Int, alpha: Float = 1f) {
            for (y in -r..r) for (x in -r..r) if (x * x + y * y <= r * r + r) dot(cx + x, cy + y, rgb, alpha)
        }

        companion object {
            const val OPAQUE = 0xFF000000.toInt()

            fun mix(a: Int, b: Int, f: Float): Int {
                val g = f.coerceIn(0f, 1f)
                fun ch(s: Int) = (((a shr s) and 0xFF) + (((b shr s) and 0xFF) - ((a shr s) and 0xFF)) * g).roundToInt()
                return (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
            }

            fun blend(under: Int, rgb: Int, alpha: Float): Int = OPAQUE or mix(under and 0xFFFFFF, rgb, alpha)
        }
    }

    /** A tiny repeatable random sequence (the same scene always looks the same). */
    private class Rnd(seed: Int) {
        private var v = (seed * 9301 + 49297) % 233280

        fun next(): Float {
            v = (v * 9301 + 49297) % 233280
            return v / 233280f
        }
    }

    private class Painter(val c: Canvas, val look: Look, val t: Float) {
        val w = c.w
        val h = c.h

        /** sin/cos that loop [n] times per animation. */
        fun s(n: Int, offset: Float = 0f) = sin((t * n + offset) * 2 * PI).toFloat()
        fun co(n: Int, offset: Float = 0f) = cos((t * n + offset) * 2 * PI).toFloat()
        fun X(f: Float) = (f * w).roundToInt()
        fun Y(f: Float) = (f * h).roundToInt()

        val horizon get() = Y(0.74f)

        fun paint() {
            c.sky(look.sky.top, look.sky.bottom)
            when (look.scene) {
                Scene.CAGE_AND_BIRD -> cageAndBird()
                Scene.ALONE_IN_CROWD -> aloneInCrowd()
                Scene.BURNING_HEART -> burningHeart()
                Scene.CRACKED_MIRROR -> crackedMirror()
                Scene.MOON_FIELD -> moonField()
                Scene.RAIN_WINDOW -> rainWindow()
                Scene.NIGHT_DRIVE -> nightDrive()
                Scene.SUNRISE_HILLS -> sunriseHills()
                Scene.OCEAN_WAVES -> oceanWaves()
                Scene.DANCE_FLOOR -> danceFloor()
                Scene.STARRY_SPACE -> starrySpace()
                Scene.BROKEN_HEART -> brokenHeart()
                Scene.COMPOSED -> composed()
            }
            weather()
        }

        // -- pieces --

        fun ground(rgb: Int = look.sky.ground) {
            c.rect(0, horizon, w, h - horizon, rgb)
            for (x in 0 until w step 6) c.rect(x, horizon - 1 + (if (x % 12 == 0) 1 else 0), 4, 2, darker(rgb, 0.75f))
        }

        fun person(x: Int, y: Int, rgb: Int) {
            c.rect(x + 1, y, 3, 3, rgb)
            c.rect(x, y + 3, 5, 7, rgb)
            c.rect(x, y + 10, 2, 5, rgb)
            c.rect(x + 3, y + 10, 2, 5, rgb)
        }

        fun stars(n: Int, seed: Int, maxY: Int, twinkle: Boolean = true) {
            val r = Rnd(seed)
            repeat(n) { i ->
                val x = (r.next() * w).toInt()
                val y = (r.next() * maxY).toInt()
                val p = r.next()
                if (!twinkle || s(2, p * 3f) > -0.4f) c.dot(x, y, if (i % 7 == 0) 0xfff2c4 else 0xffffff, if (i % 3 == 0) 0.6f else 1f)
            }
        }

        val heartRows = listOf(
            "..##...##..", ".####.####.", "###########", "###########", ".#########.",
            "..#######..", "...#####...", "....###....", ".....#.....",
        )

        fun heart(x0: Int, y0: Int, cell: Int, top: Int, rest: Int, split: Int = -1, gap: Int = 0) {
            for ((j, row) in heartRows.withIndex()) for ((i, ch) in row.withIndex()) {
                if (ch != '#') continue
                val shift = if (split >= 0) (if (i < split) -gap else if (i > split) gap else 0) else 0
                if (split >= 0 && i == split && (j % 2 == 0)) continue // the crack
                c.rect(x0 + i * cell + shift, y0 + j * cell, cell, cell, if (j < 3) top else rest)
            }
        }

        // -- scenes --

        fun cageAndBird() {
            val sunX = X(0.66f)
            val sunY = Y(0.46f)
            c.disc(sunX, sunY, 7, 0xffd27a)
            c.disc(sunX, sunY, 4, 0xffe6a8)
            ground()
            // the tree and the cage hanging from it
            val treeX = X(0.2f)
            c.rect(treeX, Y(0.35f), 2, horizon - Y(0.35f), 0x1d1219)
            c.rect(treeX - 7, Y(0.34f), 16, 2, 0x1d1219)
            val cx = X(0.06f)
            val cy = Y(0.46f)
            val gold = 0xc9a35a
            c.rect(cx + 9, cy - 8, 2, 6, gold)
            c.rect(cx + 2, cy - 3, 17, 2, gold)
            for (i in 0 until 5) c.rect(cx + i * 5, cy, 1, 22, gold)
            c.rect(cx, cy, 21, 1, gold)
            c.rect(cx, cy + 22, 21, 1, gold)
            // two birds flying across (once per loop), wings beating
            for ((k, col) in listOf(0xffffff, 0xf5e8ff).withIndex()) {
                val bx = ((t + k * 0.18f) % 1f * (w + 20)).toInt() - 10
                val by = Y(0.3f) + k * 9 + (s(2, k * 0.3f) * 5).toInt()
                val up = s(8, k * 0.25f) > 0
                c.rect(bx, by, 5, 3, col)
                c.rect(bx + 5, by - 1, 2, 2, col)
                c.rect(bx + 7, by, 2, 1, 0xffb347)
                if (up) c.rect(bx + 1, by - 4, 3, 4, col) else c.rect(bx + 1, by + 3, 3, 3, col)
            }
        }

        fun aloneInCrowd() {
            // city behind
            for (i in 0 until 8) {
                val bw = w / 8
                val bh = Y(0.22f) + ((i * 37) % 25)
                val bx = i * bw
                c.rect(bx + 1, Y(0.62f) - bh, bw - 2, bh + Y(0.1f), 0x141030)
                for (win in 0 until 6) if (s(1, i * 0.37f + win * 0.21f) > 0) {
                    c.rect(bx + 3 + (win % 2) * 6, Y(0.62f) - bh + 4 + (win / 2) * 7, 2, 2, 0xffcf6b)
                }
            }
            // party lights
            val cols = intArrayOf(0xfa2d48, 0x3de0ff, 0xb96bff, 0xffd24d)
            for (i in 0 until w / 8) c.rect(4 + i * 8, Y(0.06f) + (i % 3) * 3, 3, 3, cols[i % 4], if (s(4, i * 0.27f) > 0) 0.95f else 0.25f)
            c.rect(0, Y(0.8f), w, h - Y(0.8f), 0x1a1430)
            // the crowd sways; one stands still, apart
            val y = Y(0.66f)
            val lone = (w * 0.64f).toInt()
            var x = 2
            var i = 0
            while (x < w - 4) {
                if (abs(x - lone) > 7) person(x, y + (i % 2) * 2 + (s(4, i * 0.3f) * 1.4f).roundToInt(), 0x3a2f5e)
                x += 10
                i++
            }
            person(lone, y + 1, 0xe8e8f0)
            // a tear, now and then
            if (t < 0.4f) c.rect(lone + 3, y + 4 + (t * 15).toInt(), 1, 2, 0x7fd4ff)
        }

        fun burningHeart() {
            val cell = maxOf(2, w / 40)
            val hw = 11 * cell
            val x0 = (w - hw) / 2
            val y0 = Y(0.45f)
            val flicker = (t * 12).toInt() % 3
            // a soft round glow that breathes with the flame
            val gx = x0 + hw / 2
            val gy = y0 + 4 * cell
            val glow = 0.05f + 0.015f * flicker
            for (r in intArrayOf(hw, hw * 3 / 4, hw / 2)) c.disc(gx, gy, r, 0xff6a3d, glow)
            heart(x0, y0, cell, 0xff3b5c, 0xd0122f)
            c.rect(x0 + 2 * cell, y0 + cell, cell, cell, 0xff9db0)
            // the flame on top
            val fh = intArrayOf(16, 19, 17)[flicker]
            val fx = x0 + hw / 2
            for (k in 0 until fh) {
                val fw = maxOf(1, ((fh - k) / 2.2f).roundToInt())
                val col = if (k < 4) 0xffe9a8 else if (k < 9) 0xffb12b else 0xff5a1f
                c.rect(fx - fw / 2 + (sin(t * 2 * PI * 3 + k).toFloat() * 0.9f).roundToInt(), y0 - 3 - k, fw, 1, col)
            }
            // embers rising
            for (i in 0 until 6) {
                val e = ((t + i / 6f) % 1f) * Y(0.4f)
                c.dot(fx - 8 + (i * 7) % 16, y0 - e.toInt(), 0xffb12b)
            }
            c.rect(0, Y(0.88f), w, h - Y(0.88f), 0x1a0a0c)
        }

        fun crackedMirror() {
            // swirling smoke
            for (i in 0 until 160) {
                val a = i / 160f * PI.toFloat() * 6 + t * 2 * PI.toFloat()
                val r = 6 + i * 0.3f * w / 96
                val px = w / 2 + cos(a) * r
                val py = h / 2 + sin(a) * r * 0.85f
                c.rect(px.toInt(), py.toInt(), 2, 2, if (i % 3 == 0) 0xd97bff else 0x9b4dff, 0.5f)
            }
            val mw = X(0.3f)
            val mh = Y(0.42f)
            val mx = (w - mw) / 2
            val my = Y(0.24f)
            c.rect(mx - 2, my - 2, mw + 4, mh + 4, 0x6d6d7a)
            c.rect(mx, my, mw, mh, 0xc9d2e8)
            c.rect(mx + 2, my + 2, mw / 4, mh / 4, 0xe9eefb)
            // the crack, zig-zagging down
            var x = mx + mw / 2
            var y = my
            var k = 0
            while (y < my + mh) {
                c.rect(x, y, 2, 6, 0x2c0d45)
                x += if (k % 2 == 0) -2 else 3
                y += 6
                k++
            }
            c.rect(mx + 3, my + mh / 2, mw / 3, 1, 0x2c0d45)
            c.rect(mx + mw / 2, my + mh / 3, mw / 3, 1, 0x2c0d45)
            c.rect(w / 2 - 4, my + mh + 2, 8, 10, 0x3d3d47)
            c.rect(w / 2 - 10, my + mh + 12, 20, 3, 0x3d3d47)
            // a small potion glowing
            val glow = if (s(2) > 0) 0.8f else 0.4f
            c.rect(X(0.72f), Y(0.66f), 6, 8, 0x7dff8a)
            c.rect(X(0.72f) + 1, Y(0.66f) - 4, 4, 4, 0x3a7d44)
            c.rect(X(0.7f), Y(0.6f) - (glow * 3).toInt(), 2, 2, 0xb6ffbe, glow)
        }

        fun moonField() {
            stars(46, look.seed + 6, Y(0.6f))
            val mx = X(0.7f)
            val my = Y(0.16f)
            c.disc(mx, my, 14, 0xe9ecff, 0.12f)
            c.disc(mx, my, 8, 0xe9ecff)
            c.rect(mx - 3, my - 2, 4, 4, 0xcfd5f5)
            c.rect(mx + 2, my + 3, 3, 3, 0xcfd5f5)
            ground(0x0f1a2a)
            for (i in 0 until 12) {
                val gx = (i * 11 + 5) % w + if (s(1, i * 0.4f) > 0) 1 else 0
                c.rect(gx, horizon - 4, 1, 4, 0x1e3349)
            }
            val px = X(0.25f)
            person(px, horizon - 13, 0x05070d)
            c.rect(px + 6, horizon - 12, 1, 12, 0x05070d)
            c.rect(px + 4, horizon - 12, 5, 1, 0x05070d)
            c.rect(px - 4, horizon + 1, 14, 1, 0xe9ecff, 0.25f)
        }

        fun rainWindow() {
            // blurry city lights through the glass
            val cols = intArrayOf(0xffcf6b, 0xfa2d48, 0x3de0ff, 0xffffff)
            val r = Rnd(look.seed + 11)
            repeat(26) { i ->
                val x = (r.next() * w).toInt()
                val y = Y(0.35f) + (r.next() * Y(0.4f)).toInt()
                c.disc(x, y, 2 + (i % 3), cols[i % 4], 0.35f + 0.25f * (if (s(1, i * 0.13f) > 0) 1 else 0))
            }
            // the window frame
            val frame = 0x1b1f27
            c.rect(0, 0, w, 4, frame)
            c.rect(0, h - Y(0.2f), w, Y(0.2f), frame)
            c.rect(0, 0, 4, h, frame)
            c.rect(w - 4, 0, 4, h, frame)
            c.rect(w / 2 - 1, 0, 3, h - Y(0.2f), frame)
            c.rect(0, Y(0.42f), w, 3, frame)
            // a mug on the sill, steam rising
            val mx = X(0.66f)
            val my = h - Y(0.2f) - 9
            c.rect(mx, my, 9, 9, 0xd9d2c5)
            c.rect(mx + 9, my + 2, 2, 4, 0xd9d2c5)
            for (k in 0 until 3) c.dot(mx + 3 + k + (s(2, k * 0.3f) * 1.5f).roundToInt(), my - 3 - k * 2, 0xffffff, 0.4f)
            // drops sliding down the glass
            repeat(14) { i ->
                val x = 6 + (i * 37) % (w - 12)
                val y = (((t * (1 + i % 2)) + i / 14f) % 1f * (h - Y(0.2f))).toInt()
                c.rect(x, y, 1, 3, 0x9fc8ff, 0.8f)
            }
        }

        fun nightDrive() {
            stars(20, look.seed + 3, Y(0.35f))
            c.rect(0, Y(0.45f), w, h - Y(0.45f), 0x0c0b18)
            // hills
            for (x in 0 until w) {
                val hh = (sin(x / 9.0) * 3 + sin(x / 23.0) * 5).toInt()
                c.rect(x, Y(0.45f) - 6 + hh, 1, 8, 0x17142c)
            }
            // the road narrowing to the horizon
            val top = Y(0.47f)
            for (y in top until h) {
                val f = (y - top).toFloat() / (h - top)
                val half = (4 + f * w * 0.55f).toInt()
                c.rect(w / 2 - half, y, half * 2, 1, 0x26232f)
                // dashes moving toward us
                val dash = ((f * f * 10 - t * 2) % 1f + 1f) % 1f
                if (dash < 0.45f) c.rect(w / 2 - (1 + f * 2).toInt() / 2, y, 1 + (f * 2).toInt(), 1, 0xf6d36b)
            }
            // tail lights ahead, and street lamps passing
            c.rect(w / 2 + 4, top + 6, 2, 1, 0xff2d3a)
            c.rect(w / 2 + 9, top + 6, 2, 1, 0xff2d3a)
            for (k in 0 until 3) {
                val f = ((t * 2 + k / 3f) % 1f)
                val y = top + (f * f * (h - top)).toInt()
                val x = w / 2 + (8 + f * w * 0.55f).toInt()
                c.rect(x, y - (f * 20).toInt(), 1, (f * 20).toInt() + 1, 0x3a3850)
                c.disc(x - 1, y - (f * 20).toInt(), (1 + f * 2).toInt(), 0xffe29a, 0.9f)
            }
        }

        fun sunriseHills() {
            val rise = (s(1) * 2).toInt()
            c.disc(w / 2, Y(0.58f) - rise, 12, 0xffe08a)
            c.disc(w / 2, Y(0.58f) - rise, 16, 0xffd06a, 0.25f)
            // rays turning slowly
            for (k in 0 until 10) {
                val a = (k / 10f + t / 4) * 2 * PI.toFloat()
                for (r in 20..30 step 2) c.dot(w / 2 + (cos(a) * r).toInt(), Y(0.58f) - rise + (sin(a) * r).toInt(), 0xffe8b0, 0.5f)
            }
            for (x in 0 until w) {
                val a = Y(0.62f) + (sin(x / 14.0) * 5).toInt()
                val b = Y(0.7f) + (sin(x / 9.0 + 2) * 4).toInt()
                c.rect(x, a, 1, h - a, 0x2f5a3a)
                c.rect(x, b, 1, h - b, 0x3f7a3a)
            }
            // birds far away
            for (k in 0 until 3) {
                val bx = ((t + k * 0.3f) % 1f * w).toInt()
                val by = Y(0.25f) + k * 6
                val up = s(6, k * 0.2f) > 0
                c.dot(bx, by, 0x2b1a2a); c.dot(bx + 2, by, 0x2b1a2a)
                c.dot(bx + 1, by + if (up) -1 else 1, 0x2b1a2a)
            }
        }

        fun oceanWaves() {
            c.disc(X(0.25f), Y(0.2f), 8, 0xfff3c4)
            // clouds drifting
            for (k in 0 until 2) {
                val cx = ((t + k * 0.5f) % 1f * (w + 30)).toInt() - 15
                c.rect(cx, Y(0.12f) + k * 12, 16, 3, 0xffffff, 0.85f)
                c.rect(cx + 3, Y(0.12f) + k * 12 - 2, 8, 2, 0xffffff, 0.85f)
            }
            val sea = Y(0.5f)
            c.rect(0, sea, w, h - sea, 0x1f5fa8)
            for (row in 0 until 7) {
                val y = sea + row * (h - sea) / 7
                val col = if (row % 2 == 0) 0x2a74c4 else 0x184e8c
                for (x in 0 until w) {
                    val wave = (sin(x / 6.0 + row * 1.3 + t * 2 * PI) * (1 + row * 0.4)).toInt()
                    c.dot(x, y + wave, col)
                    if ((x + row * 5) % 17 == 0) c.dot(x, y + wave - 1, 0xdff1ff)
                }
            }
            // a little boat bobbing
            val bx = X(0.62f)
            val by = sea + 4 + (s(1) * 2).toInt()
            c.rect(bx, by, 14, 3, 0x6b3d24)
            c.rect(bx + 6, by - 12, 1, 12, 0x3b2a20)
            c.rect(bx + 7, by - 11, 6, 9, 0xf4f1e6)
        }

        fun danceFloor() {
            // the floor's glowing tiles
            val tile = maxOf(6, w / 10)
            val cols = intArrayOf(0xfa2d48, 0x3de0ff, 0xb96bff, 0xffd24d)
            val beat = (t * 8).toInt()
            for (ty in Y(0.7f) until h step tile) for (tx in 0 until w step tile) {
                val k = (tx / tile + ty / tile + beat) % 4
                c.rect(tx, ty, tile - 1, tile - 1, cols[k], 0.55f)
            }
            // the mirror ball and its beams
            val bx = w / 2
            val by = Y(0.16f)
            c.rect(bx, 0, 1, by - 6, 0x8a8a99)
            c.disc(bx, by, 7, 0xb8bccb)
            for (i in -6..6 step 3) for (j in -6..6 step 3) if (i * i + j * j < 40 && (i + j + beat) % 2 == 0) c.rect(bx + i, by + j, 2, 2, 0xffffff)
            for (k in 0 until 6) {
                val a = (k / 6f + t) * 2 * PI.toFloat()
                for (r in 10 until w step 4) c.dot(bx + (cos(a) * r).toInt(), by + (abs(sin(a)) * r).toInt(), cols[k % 4], 0.5f)
            }
            // dancers jumping on the beat
            for (i in 0 until 5) {
                val x = 6 + i * (w - 12) / 5
                val up = if ((beat + i) % 2 == 0) 3 else 0
                person(x, Y(0.6f) - up, 0x0d0a1a)
                c.rect(x - 1, Y(0.6f) + 1 - up, 1, 3, 0x0d0a1a)
                c.rect(x + 5, Y(0.6f) - 2 - up, 1, 3, 0x0d0a1a)
            }
        }

        fun starrySpace() {
            stars(90, look.seed + 2, h)
            // a ringed planet and a passing comet
            val px = X(0.32f)
            val py = Y(0.62f)
            c.disc(px, py, 13, 0x6b4bd6)
            c.disc(px - 4, py - 4, 6, 0x8f72f0)
            for (x in -24..24) c.dot(px + x, py + x / 5, 0xd6c7ff)
            val cx = ((t * (w + 40)) - 20).toInt()
            val cy = Y(0.2f) + (t * Y(0.15f)).toInt()
            for (k in 0 until 14) c.dot(cx - k, cy - k / 2, 0xbfe6ff, 1f - k / 14f)
            c.rect(cx, cy, 2, 2, 0xffffff)
            // someone small, sitting on the moon's edge
            c.disc(X(0.78f), h + 8, 26, 0x9aa0b5)
            person(X(0.74f), h - 30, 0x1a1830)
        }

        fun brokenHeart() {
            val cell = maxOf(2, w / 40)
            val hw = 11 * cell
            val x0 = (w - hw) / 2
            val y0 = Y(0.38f)
            val gap = 1 + ((s(1) + 1) * 1.5f).toInt()
            heart(x0, y0, cell, 0xb8243f, 0x7d0f24, split = 5, gap = gap)
            // tears of rain falling below
            repeat(10) { i ->
                val x = x0 + (i * 13) % hw
                val y = y0 + 9 * cell + (((t + i / 10f) % 1f) * Y(0.35f)).toInt()
                c.rect(x, y, 1, 2, 0x7fa8d4, 0.8f)
            }
            c.rect(0, Y(0.9f), w, h - Y(0.9f), 0x14070a)
        }

        // -- composed song art (PROMPT_VERSION 2): the AI's things on a ground --

        fun composed() {
            val dark = luma(look.sky.top) < 0.22f
            val cell = maxOf(1, (w / 40f).roundToInt())
            val placed = PixelThings.place(look.things, look.seed)
            val hasStar = placed.any { it.sprite.name in setOf("star", "comet", "sun") }
            if (dark) stars(if (hasStar) 14 else 24, look.seed + 3, Y(0.62f))
            for (p in placed) if (p.slot.kind == PixelThings.Kind.SKY) thing(p, cell)
            // people and houses don't stand on the sea: water with land things on it becomes a beach
            val onWater = look.ground == PixelThings.Ground.WATER && placed.any {
                it.slot.kind == PixelThings.Kind.GROUND && it.sprite.name !in setOf("boat", "wave", "lighthouse")
            }
            val ground = if (onWater) PixelThings.Ground.SAND else look.ground
            // a boat on a beach floats on the strip of sea behind the sand
            seaLine = if (ground == PixelThings.Ground.SAND) horizon + 7 else null
            groundFor(ground, placed)
            for (p in placed.filter { it.slot.kind == PixelThings.Kind.GROUND }.sortedBy { it.slot.fy }) thing(p, cell)
            for (p in placed) if (p.slot.kind == PixelThings.Kind.AIR) thing(p, cell)
        }

        private var seaLine: Int? = null

        private fun thing(p: PixelThings.Placed, cell: Int) {
            val size = cell + (if (p.sprite.name in PixelThings.BIG_BY_NATURE) 1 else 0) + (if (p.big) 1 else 0)
            val jitter = ((look.seed * 7 + p.index * 13) % 7) - 3
            val cx = X(p.slot.fx) + jitter
            val sea = seaLine
            val by = when {
                p.sprite.name == "boat" && sea != null && p.slot.kind == PixelThings.Kind.GROUND -> sea
                p.slot.kind == PixelThings.Kind.GROUND -> if (look.ground == PixelThings.Ground.NONE) Y(p.slot.fy) else Y(p.slot.fy) + 1
                else -> Y(p.slot.fy) + p.sprite.h * size / 2
            }
            PixelThings.draw(c, p.sprite, cx, by, size, look.accent.rgb, t, phase = p.index * 0.23f + look.seed * 0.07f)
        }

        private fun tint(rgb: Int): Int = Canvas.mix(rgb, look.sky.top, if (luma(look.sky.top) < 0.22f) 0.5f else 0.12f)

        private fun groundFor(g: PixelThings.Ground, placed: List<PixelThings.Placed>) {
            val hz = horizon
            when (g) {
                PixelThings.Ground.NONE -> Unit
                PixelThings.Ground.GRASS -> {
                    val base = tint(0x4c9a3c)
                    c.rect(0, hz, w, h - hz, base)
                    val r = Rnd(look.seed + 21)
                    repeat(w / 3) {
                        val x = (r.next() * w).toInt()
                        val y = hz + 2 + (r.next() * (h - hz - 2)).toInt()
                        c.rect(x, y, 1, 2, darker(base, 0.72f))
                        if (it % 9 == 0) c.dot(x + 1, y, tint(0xffe36a))
                    }
                    c.rect(0, hz, w, 1, Canvas.mix(base, 0xffffff, 0.15f))
                }
                PixelThings.Ground.HILLS -> {
                    val back = tint(0x3f8a4a)
                    val front = tint(0x2f6e38)
                    for (x in 0 until w) {
                        val y1 = hz - 10 + (sin(x / w.toFloat() * 2.6f * PI + look.seed).toFloat() * 6).roundToInt()
                        c.rect(x, y1, 1, h - y1, back)
                        val y2 = hz + 3 + (sin(x / w.toFloat() * 1.7f * PI + look.seed * 2).toFloat() * 5).roundToInt()
                        c.rect(x, y2, 1, h - y2, front)
                    }
                }
                PixelThings.Ground.SAND -> {
                    water(hz, hz + 9, placed)
                    val sand = tint(0xe3c48a)
                    c.rect(0, hz + 9, w, h - hz - 9, sand)
                    // the wet edge where the waves come in
                    val reach = (s(1) * 2).roundToInt()
                    c.rect(0, hz + 9, w, 2 + reach, Canvas.mix(sand, 0xffffff, 0.35f), 0.7f)
                    val r = Rnd(look.seed + 5)
                    repeat(w / 4) { c.dot((r.next() * w).toInt(), hz + 12 + (r.next() * (h - hz - 12)).toInt(), darker(sand, 0.82f)) }
                }
                PixelThings.Ground.WATER -> water(hz, h, placed)
                PixelThings.Ground.STREET -> {
                    c.rect(0, hz, w, 4, tint(0x8a8f99))
                    c.rect(0, hz + 4, w, 1, tint(0x5c616b))
                    val road = tint(0x2e3138)
                    c.rect(0, hz + 5, w, h - hz - 5, road)
                    val mid = hz + 5 + (h - hz - 5) / 2
                    val shift = (t * 16).toInt()
                    for (x in -16 until w step 16) c.rect(x + shift, mid, 8, 1, tint(0xffd65a))
                    // street lights' glow on wet road when it rains
                    if (look.weather == Weather.RAIN) for (x in 0 until w step 3) c.dot(x, mid + 4 + (x % 5), 0x9fc0e8, 0.25f)
                }
                PixelThings.Ground.SNOW -> {
                    val snow = tint(0xf2f6ff)
                    c.rect(0, hz, w, h - hz, snow)
                    for (x in 0 until w step 9) c.rect(x, hz + 6 + (x * 7) % 13, 6, 1, tint(0xb8c8e8))
                }
                PixelThings.Ground.FLOOR -> {
                    c.rect(0, hz - 18, w, 18, tint(0x5a3d5c), 0.55f)
                    val wood = tint(0x8b5a2b)
                    c.rect(0, hz, w, h - hz, wood)
                    var y = hz + 3
                    var k = 0
                    while (y < h) {
                        c.rect(0, y, w, 1, darker(wood, 0.7f))
                        val off = (k * 11) % 23
                        for (x in off until w step 23) c.rect(x, y - 3, 1, 3, darker(wood, 0.75f))
                        y += 4 + k
                        k++
                    }
                }
                PixelThings.Ground.ROOFTOP -> {
                    val r = Rnd(look.seed + 31)
                    var x = 0
                    while (x < w) {
                        val bw = 8 + (r.next() * 12).toInt()
                        val bh = 10 + (r.next() * 22).toInt()
                        val col = tint(0x2a2e3d)
                        c.rect(x, hz - bh, bw - 1, bh, col)
                        for (wy in hz - bh + 2 until hz - 1 step 4) for (wx in x + 2 until x + bw - 3 step 3) {
                            val on = r.next() > 0.55f
                            if (on && s(1, (wx * 31 + wy) * 0.013f) > -0.7f) c.dot(wx, wy, 0xffd65a, 0.85f)
                        }
                        x += bw
                    }
                    val roof = tint(0x55596a)
                    c.rect(0, hz, w, h - hz, roof)
                    c.rect(0, hz, w, 2, Canvas.mix(roof, 0xffffff, 0.2f))
                }
            }
        }

        /** Sea from [from] to [to]: moving light lines, and a path of light under a moon or sun. */
        private fun water(from: Int, to: Int, placed: List<PixelThings.Placed>) {
            val sea = tint(0x2a6fb0)
            for (y in from until to) c.rect(0, y, w, 1, Canvas.mix(sea, darker(sea, 0.6f), (y - from) / (to - from).coerceAtLeast(1).toFloat()))
            val light = placed.firstOrNull { it.slot.kind == PixelThings.Kind.SKY && it.sprite.name in setOf("moon", "full_moon", "sun") }
            for (y in from + 1 until to step 3) {
                val shift = ((s(1, y * 0.05f)) * 4).roundToInt()
                for (x in ((y * 7) % 11) - 11 until w step 11) c.rect(x + shift, y, 4, 1, Canvas.mix(sea, 0xffffff, 0.35f), 0.6f)
                if (light != null) {
                    val lx = X(light.slot.fx)
                    val spread = 2 + (y - from) / 4
                    if (s(2, y * 0.11f) > -0.3f) c.rect(lx - spread / 2 + ((y * 5) % 3) - 1, y, spread, 1, 0xfff1a8, 0.55f)
                }
            }
        }

        private fun luma(rgb: Int): Float = (((rgb shr 16) and 0xFF) * 0.3f + ((rgb shr 8) and 0xFF) * 0.59f + (rgb and 0xFF) * 0.11f) / 255f

        fun weather() {
            when (look.weather) {
                Weather.NONE -> Unit
                Weather.RAIN -> repeat(40) { i ->
                    val x = (i * 29 + 7) % w
                    val y = (((t * 2 + i / 40f) % 1f) * (h + 6)).toInt() - 6
                    c.rect(x, y, 1, 4, 0x9fc0e8, 0.6f)
                }
                Weather.SNOW -> repeat(34) { i ->
                    val x = (i * 31 + 3) % w + (sin(t * 2 * PI + i).toFloat() * 2).toInt()
                    val y = (((t + i / 34f) % 1f) * h).toInt()
                    c.rect(x, y, 2, 2, 0xffffff, 0.85f)
                }
                Weather.PETALS -> repeat(18) { i ->
                    val x = ((i * 41 + (t * w).toInt()) % w)
                    val y = (((t + i / 18f) % 1f) * h).toInt()
                    c.rect(x, y, 2, 1, 0xffb7d0, 0.9f)
                    c.dot(x + 1, y + 1, 0xff8fb5, 0.9f)
                }
                Weather.FIREFLIES -> repeat(14) { i ->
                    val x = (i * 23 + 9) % w + (s(1, i * 0.17f) * 4).toInt()
                    val y = Y(0.45f) + (i * 17) % Y(0.45f) + (co(1, i * 0.29f) * 3).toInt()
                    if (s(2, i * 0.37f) > -0.2f) {
                        c.dot(x, y, 0xfbff8a)
                        c.rect(x - 1, y - 1, 3, 3, 0xfbff8a, 0.25f)
                    }
                }
                Weather.STARS -> stars(30, look.seed + 9, Y(0.5f))
                Weather.SPARKLES -> repeat(16) { i ->
                    val x = (i * 37 + 11) % w
                    val y = (i * 53 + 5) % h
                    val on = s(2, i * 0.41f)
                    if (on > 0.3f) {
                        c.dot(x, y, 0xffffff)
                        c.dot(x - 1, y, 0xffffff, 0.5f); c.dot(x + 1, y, 0xffffff, 0.5f)
                        c.dot(x, y - 1, 0xffffff, 0.5f); c.dot(x, y + 1, 0xffffff, 0.5f)
                    }
                }
            }
        }

        fun darker(rgb: Int, f: Float) = Canvas.mix(0x000000, rgb, f)
    }
}
