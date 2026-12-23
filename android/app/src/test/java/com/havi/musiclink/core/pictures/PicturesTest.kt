package com.havi.musiclink.core.pictures

import com.havi.musiclink.core.protocol.LyricLine
import com.havi.musiclink.core.protocol.ShowFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageTypeSpecifier
import javax.imageio.metadata.IIOMetadataNode
import kotlin.math.log10
import kotlin.math.sqrt

class PicturesTest {
    // ---- JPEG ----

    private fun photo(w: Int, h: Int) = IntArray(w * h) { i ->
        val x = i % w
        val y = i / w
        val r = (x * 255 / (w - 1))
        val g = (y * 255 / (h - 1))
        val b = ((x + y) * 3) and 0xFF
        (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun psnr(a: IntArray, b: IntArray): Double {
        var sum = 0.0
        for (i in a.indices) for (s in intArrayOf(0, 8, 16)) {
            val d = ((a[i] shr s) and 0xFF) - ((b[i] shr s) and 0xFF)
            sum += d * d
        }
        val mse = sum / (a.size * 3)
        return if (mse == 0.0) 99.0 else 10 * log10(255.0 * 255.0 / mse)
    }

    private fun decode(jpeg: ByteArray): Triple<Int, Int, IntArray> {
        val img = ImageIO.read(ByteArrayInputStream(jpeg))
        return Triple(img.width, img.height, img.getRGB(0, 0, img.width, img.height, null, 0, img.width))
    }

    @Test
    fun jpegDecodesAndLooksRight() {
        for ((w, h) in listOf(240 to 320, 13 to 7, 8 to 8, 120 to 160)) {
            val src = photo(w, h)
            val jpeg = JpegEncoder.encode(src, w, h, 95)
            assertEquals(0xFF.toByte(), jpeg[0]); assertEquals(0xD8.toByte(), jpeg[1])
            val (dw, dh, px) = decode(jpeg)
            assertEquals(w, dw); assertEquals(h, dh)
            assertTrue("psnr ${psnr(src, px)} at ${w}x$h", psnr(src, px) > 36)
        }
    }

    @Test
    fun jpegKeepsColourEdgesSharp() {
        // 1-pixel red/blue stripes: 4:2:0 smears them to purple, 4:4:4 keeps them
        val w = 64
        val h = 64
        val src = IntArray(w * h) { i -> if ((i % w) % 2 == 0) 0xFFFF0000.toInt() else 0xFF0000FF.toInt() }
        val (_, _, px) = decode(JpegEncoder.encode(src, w, h, 92))
        val red = px[10 * w + 20]
        assertTrue("red stays red: ${Integer.toHexString(red)}", (red shr 16 and 0xFF) > 200 && (red and 0xFF) < 60)
    }

    @Test
    fun lowerQualityIsSmaller() {
        val src = photo(240, 320)
        assertTrue(JpegEncoder.encode(src, 240, 320, 60).size < JpegEncoder.encode(src, 240, 320, 95).size)
    }

    // ---- GIF ----

    private fun gif(frames: List<IntArray>, w: Int, h: Int, delayCs: Int): ByteArray {
        val writer = ImageIO.getImageWritersBySuffix("gif").next()
        val out = ByteArrayOutputStream()
        val ios = ImageIO.createImageOutputStream(out)
        writer.output = ios
        writer.prepareWriteSequence(null)
        for (f in frames) {
            val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
            img.setRGB(0, 0, w, h, f, 0, w)
            val type = ImageTypeSpecifier.createFromRenderedImage(img)
            val meta = writer.getDefaultImageMetadata(type, writer.defaultWriteParam)
            val format = meta.nativeMetadataFormatName
            val root = meta.getAsTree(format) as IIOMetadataNode
            val gce = IIOMetadataNode("GraphicControlExtension")
            gce.setAttribute("disposalMethod", "none")
            gce.setAttribute("userInputFlag", "FALSE")
            gce.setAttribute("transparentColorFlag", "FALSE")
            gce.setAttribute("delayTime", delayCs.toString())
            gce.setAttribute("transparentColorIndex", "0")
            root.appendChild(gce)
            val apps = IIOMetadataNode("ApplicationExtensions")
            val app = IIOMetadataNode("ApplicationExtension")
            app.setAttribute("applicationID", "NETSCAPE")
            app.setAttribute("authenticationCode", "2.0")
            app.userObject = byteArrayOf(1, 0, 0)
            apps.appendChild(app)
            root.appendChild(apps)
            meta.setFromTree(format, root)
            writer.writeToSequence(IIOImage(img, null, meta), writer.defaultWriteParam)
        }
        writer.endWriteSequence()
        ios.close()
        return out.toByteArray()
    }

    private fun solid(w: Int, h: Int, rgb: Int) = IntArray(w * h) { 0xFF000000.toInt() or rgb }

    @Test
    fun gifFramesAndTiming() {
        val frames = listOf(solid(20, 10, 0xff0000), solid(20, 10, 0x00ff00), solid(20, 10, 0x0000ff))
        val g = GifDecoder.decode(gif(frames, 20, 10, 7))!!
        assertEquals(20, g.width); assertEquals(10, g.height)
        assertEquals(3, g.frames.size)
        assertTrue(g.loops)
        assertEquals(listOf(70, 70, 70), g.frames.map { it.delayMs })
        for ((i, f) in g.frames.withIndex()) assertEquals(frames[i][55] and 0xFFFFFF, f.argb[55] and 0xFFFFFF)
    }

    @Test
    fun gifFramesShrinkAsTheyAreRead() {
        val frames = listOf(solid(20, 10, 0xff0000), solid(20, 10, 0x00ff00))
        val shrink = GifDecoder.Shrink(5, 4) { px, w, h -> PixelScale.resize(px, w, h, 5, 4, PixelScale.Fit.FILL) }
        val g = GifDecoder.decode(gif(frames, 20, 10, 7), shrink = shrink)!!
        assertEquals(5, g.width); assertEquals(4, g.height)
        assertEquals(listOf(20, 20), g.frames.map { it.argb.size })
        assertEquals(0x00ff00, g.frames[1].argb[7] and 0xFFFFFF)
    }

    @Test
    fun gifWithAGiantFrameIsRefusedNotCrashed() {
        // a 4 x 4 canvas whose image claims 65535 x 65535 (65535 * 65535 overflows an Int)
        val bytes = "GIF89a".toByteArray() + byteArrayOf(4, 0, 4, 0, 0, 0, 0) +
            byteArrayOf(0x2C, 0, 0, 0, 0, -1, -1, -1, -1, 0, 2, 1, 0, 0, 0x3B)
        assertNull(GifDecoder.decode(bytes))
    }

    @Test
    fun gifRejectsJunk() {
        assertNull(GifDecoder.decode(ByteArray(40)))
        assertNull(GifDecoder.decode("GIF89a".toByteArray()))
        val good = gif(listOf(solid(8, 8, 0x123456)), 8, 8, 10)
        assertNotNull(GifDecoder.decode(good.copyOf(good.size - 3))) // (a cut-off end keeps what it has)
    }

    // ---- shows ----

    @Test
    fun stillPictureFillsTheScreen() {
        val r = PictureShowMaker.make(PictureShowMaker.Source.still(400, 300, photo(400, 300)), 240, 320, PixelScale.Fit.FILL, 1_400_000)!!
        val info = ShowFile.parse(r.file)!!
        assertEquals(240, info.width); assertEquals(320, info.height)
        assertEquals(1, info.frameCount)
        assertFalse(info.loops)
        assertEquals(PictureShowMaker.BEST_QUALITY, r.quality)
    }

    @Test
    fun fastGifIsSlowedToWhatTheDisplayDraws() {
        val frames = (0 until 30).map { solid(32, 32, it * 0x080808) }
        val g = GifDecoder.decode(gif(frames, 32, 32, 2))!! // 20 ms frames, 50 fps
        val r = PictureShowMaker.make(PictureShowMaker.Source.of(g), 240, 320, PixelScale.Fit.FIT, 1_000_000)!!
        val info = ShowFile.parse(r.file)!!
        assertTrue(info.frameMs >= PictureShowMaker.MIN_FRAME_MS)
        assertTrue(info.loops)
        assertTrue(r.slowed)
        assertFalse(r.shortened)
    }

    @Test
    fun aTightBudgetLowersQualityThenFramesThenLength() {
        val frames = (0 until 20).map { k -> photo(240, 320).map { it xor (k * 0x050301) }.toIntArray() }
        val src = PictureShowMaker.Source(240, 320, frames, List(20) { 100 }, loops = true)
        val roomy = PictureShowMaker.make(src, 240, 320, PixelScale.Fit.FILL, 1_000_000)!!
        val tight = PictureShowMaker.make(src, 240, 320, PixelScale.Fit.FILL, roomy.file.size / 3)!!
        assertTrue(tight.file.size <= roomy.file.size / 3)
        assertTrue(tight.qualityLowered || tight.slowed || tight.shortened)
        assertNull(PictureShowMaker.make(src, 240, 320, PixelScale.Fit.FILL, 2000))
    }

    @Test
    fun timelineHoldsLongFrames() {
        assertArrayEquals(intArrayOf(0, 0, 0, 1, 2, 2), PictureShowMaker.timeline(listOf(300, 100, 200), 100, 10_000))
        assertArrayEquals(intArrayOf(0), PictureShowMaker.timeline(listOf(500), 100, 10_000))
    }

    @Test
    fun resizeFillAndFit() {
        val src = solid(100, 50, 0xffffff)
        val fill = PixelScale.resize(src, 100, 50, 40, 40, PixelScale.Fit.FILL)
        assertTrue(fill.all { it == 0xFFFFFFFF.toInt() })
        val fit = PixelScale.resize(src, 100, 50, 40, 40, PixelScale.Fit.FIT)
        assertEquals(0xFF000000.toInt(), fit[0]) // a bar
        assertEquals(0xFFFFFFFF.toInt(), fit[20 * 40 + 20])
    }

    // ---- song art ----

    @Test
    fun everySceneDrawsAndLoops() {
        for (scene in PixelScenes.Scene.entries) for (weather in PixelScenes.Weather.entries) {
            for ((w, h) in listOf(120 to 160, 160 to 120)) {
                val look = PixelScenes.Look(scene, PixelScenes.defaultSky(scene), weather, 3)
                val first = PixelScenes.draw(look, w, h, 0, 8)
                val again = PixelScenes.draw(look, w, h, 8, 8)
                assertArrayEquals("$scene $weather ${w}x$h loops", first, again)
                assertTrue(first.all { it ushr 24 == 0xFF })
            }
        }
    }

    @Test
    fun sceneShowsAreSmallAndSharp() {
        var biggest = 0
        for (scene in PixelScenes.Scene.entries) {
            val file = SongArt.PIXELS.render(PixelScenes.Look(scene, PixelScenes.defaultSky(scene)), 240, 320)
            val info = ShowFile.parse(file)!!
            assertEquals(120, info.width); assertEquals(160, info.height)
            assertTrue(info.loops)
            assertEquals(ShowFileWriter.FLAG_PIXELS, file[14].toInt() and ShowFileWriter.FLAG_PIXELS)
            biggest = maxOf(biggest, file.size)
        }
        println("biggest song art scene: $biggest bytes")
        assertTrue("a scene goes over Bluetooth in seconds: $biggest", biggest < 90_000)
    }

    private val madeUp = listOf(
        LyricLine(5_000, "Walking down an empty street tonight"),
        LyricLine(9_000, "Paper lanterns floating out of sight"),
        LyricLine(30_000, "Hold my hand and never let go"),
        LyricLine(34_000, "Your love is the only light I know"),
        LyricLine(60_000, "The music fades and I'm alone"),
    )

    @Test
    fun aiAnswerBecomesAPlan() {
        val answer = """
            <think>planning</think>
            1|night_drive|night|none|restless
            3 | burning_heart | dark | sparkles | devoted
            5|moon_field|deep_night|fireflies|calm
            7|not_a_scene|dusk|none|lost
        """.trimIndent()
        val plan = SongArt.parse(answer, madeUp, 200_000)!!
        assertTrue(plan.fromAi)
        assertEquals(listOf(0L, 30_000L, 60_000L), plan.parts.map { it.startMs })
        assertEquals(PixelScenes.Scene.BURNING_HEART, plan.parts[1].look.scene)
        assertEquals("devoted", plan.parts[1].mood)
        assertEquals(1, plan.partAt(45_000))
        assertEquals(0, plan.partAt(1_000))
        assertNull(SongArt.parse("I can't help with that.", madeUp, 200_000))
    }

    @Test
    fun withoutLyricsPartsShareTheSong() {
        val plan = SongArt.parse("1|ocean_waves|day|none|free\n2|starry_space|deep_night|none|dreamy", emptyList(), 180_000)!!
        assertEquals(listOf(0L, 90_000L), plan.parts.map { it.startMs })
    }

    @Test
    fun promptNeverAsksForWordsBack() {
        val prompt = SongArt.userPrompt("Made Up Song", "Nobody", madeUp)
        assertTrue(prompt.contains("1. [0:05] Walking down"))
        assertTrue(SongArt.SYSTEM_PROMPT.contains("Never quote"))
    }

    @Test
    fun fallbackBuildsThePicturesFromTheSong() {
        val plan = SongArt.fallback(madeUp, linesPerPart = 2, title = "Made Up Song")
        assertFalse(plan.fromAi)
        assertEquals(0L, plan.parts[0].startMs)
        assertTrue(plan.parts.all { it.look.scene == PixelScenes.Scene.COMPOSED && it.look.things.isNotEmpty() })
        // "street" puts the first part on a street; the love lines bring in the couple
        assertEquals(PixelThings.Ground.STREET, plan.parts[0].look.ground)
        assertTrue(plan.parts.any { p -> p.look.things.any { it.name == "couple" } })
        // the parts never repeat the same things back to back
        for (i in 1 until plan.parts.size) assertTrue(plan.parts[i].look.things.toSet() != plan.parts[i - 1].look.things.toSet())
        val fast = SongArt.fallback(emptyList(), bpm = 128f, title = "Made Up")
        assertEquals(2, fast.parts.size)
        assertNotEquals(fast.parts[0].look, fast.parts[1].look)
    }

    @Test
    fun fallbackNeverFallsBackToSpace() {
        val dreamy = listOf(
            LyricLine(1_000, "Stars in my dreams, the moon is shining bright"),
            LyricLine(5_000, "Sapne mein taare, chand ki roshni"),
            LyricLine(9_000, "Shining like the stars tonight"),
            LyricLine(13_000, "Dreams that sparkle in the light"),
        )
        val plan = SongArt.fallback(dreamy, linesPerPart = 2)
        assertTrue(plan.parts.none { it.look.scene == PixelScenes.Scene.STARRY_SPACE })
        assertTrue(plan.parts[0].look.things.any { it.name == "moon" || it.name == "star" })
    }

    @Test
    fun composedAnswerBecomesPictures() {
        val answer = """
            Here are the parts:
            **1 | dusk | rooftop | none | gold | longing | person@center, birds@sky_left, cloud@sky_right**
            - 3|night|street|light rain|blue|lonely|street lamp (left), a person, umbrella@right
            5. 5|dark|floor|shooting stars|crimson|devoted|couple@center, heart@air+big, big candle on the left
            7|day|grass|none|green|hopeful|spaceship, unicorn
        """.trimIndent()
        val plan = SongArt.parse(answer, madeUp, 200_000)!!
        assertEquals(listOf(0L, 30_000L, 60_000L), plan.parts.map { it.startMs })
        val first = plan.parts[0].look
        assertEquals(PixelScenes.Scene.COMPOSED, first.scene)
        assertEquals(PixelScenes.Sky.DUSK, first.sky)
        assertEquals(PixelThings.Ground.ROOFTOP, first.ground)
        assertEquals(PixelThings.Accent.GOLD, first.accent)
        assertEquals(listOf("person", "birds", "cloud"), first.things.map { it.name })
        assertEquals(PixelThings.Slot.SKY_LEFT, first.things[1].slot)
        val second = plan.parts[1].look
        assertEquals(PixelScenes.Weather.RAIN, second.weather)
        assertEquals(listOf("street_lamp", "person", "umbrella"), second.things.map { it.name })
        assertEquals(PixelThings.Slot.LEFT, second.things[0].slot)
        val third = plan.parts[2].look
        assertEquals(PixelScenes.Weather.STARS, third.weather)
        assertEquals(PixelThings.Thing("heart", PixelThings.Slot.AIR, big = true), third.things[1])
        assertEquals(PixelThings.Thing("candle", PixelThings.Slot.LEFT, big = true), third.things[2])
        assertEquals("devoted", plan.parts[2].mood)
        // line 7 is past the lyrics we sent: left out (its things weren't on the list anyway)
        assertEquals(3, plan.parts.size)
    }

    @Test
    fun everyThingDrawsAndLoops() {
        for ((i, sprite) in PixelThings.SPRITES.withIndex()) {
            assertTrue("${sprite.name} rows", sprite.rows.all { row -> row.all { it == '.' || it == 'A' || it == 'a' || it.isLetter() } })
            val ground = if (i % 2 == 0) PixelThings.Ground.WATER else PixelThings.Ground.ROOFTOP
            val look = PixelScenes.Look.composed(PixelScenes.Sky.entries[i % 8], ground, listOf(PixelThings.Thing(sprite.name), PixelThings.Thing("moon")), seed = i)
            val first = PixelScenes.draw(look, 120, 160, 0, 8)
            assertArrayEquals("${sprite.name} loops", first, PixelScenes.draw(look, 120, 160, 8, 8))
            assertTrue(first.all { it ushr 24 == 0xFF })
        }
        assertEquals(PixelThings.SPRITES.size, PixelThings.NAMES.toSet().size)
        assertNotNull(PixelThings.sprite("Shooting star"))
        assertNotNull(PixelThings.sprite("lovers"))
    }

    @Test
    fun thingsGetTheirOwnSpots() {
        val placed = PixelThings.place(listOf(PixelThings.Thing("moon"), PixelThings.Thing("couple"), PixelThings.Thing("tree", PixelThings.Slot.CENTER), PixelThings.Thing("heart")), seed = 2)
        assertEquals(4, placed.map { it.slot }.toSet().size)
        assertEquals(PixelThings.Slot.CENTER, placed.first { it.sprite.name == "tree" }.slot)
        assertEquals(PixelThings.Kind.SKY, placed.first { it.sprite.name == "moon" }.slot.kind)
        assertEquals(PixelThings.Kind.AIR, placed.first { it.sprite.name == "heart" }.slot.kind)
    }

    @Test
    fun composedShowsAreSmall() {
        var biggest = 0
        for (ground in PixelThings.Ground.entries) {
            val look = PixelScenes.Look.composed(PixelScenes.Sky.NIGHT, ground, listOf(PixelThings.Thing("city"), PixelThings.Thing("couple"), PixelThings.Thing("full_moon"), PixelThings.Thing("music_notes")), PixelScenes.Weather.SPARKLES)
            biggest = maxOf(biggest, SongArt.PIXELS.render(look, 240, 320).size)
        }
        println("biggest composed song art: $biggest bytes")
        assertTrue("a picture goes over Bluetooth in seconds: $biggest", biggest < 90_000)
    }
}
