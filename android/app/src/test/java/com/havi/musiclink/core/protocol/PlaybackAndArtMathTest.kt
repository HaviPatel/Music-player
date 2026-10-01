package com.havi.musiclink.core.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackAndArtMathTest {

    private val playing = PlaybackWire(PlayState.PLAYING, 10_000, 1000, ActionBits.PLAY or ActionBits.PAUSE)

    @Test
    fun firstPlaybackAlwaysSent() {
        assertTrue(PlaybackSync.needsUpdate(null, 0, playing, 0))
    }

    @Test
    fun steadyPlaybackNeedsNoUpdate() {
        // 3 s later the player is at 13 s: exactly what the device extrapolates.
        assertFalse(PlaybackSync.needsUpdate(playing, 1_000, playing.copy(positionMs = 13_000), 4_000))
        // Small jitter is tolerated.
        assertFalse(PlaybackSync.needsUpdate(playing, 1_000, playing.copy(positionMs = 13_500), 4_000))
    }

    @Test
    fun seekStateRateAndActionChangesNeedUpdate() {
        assertTrue(PlaybackSync.needsUpdate(playing, 1_000, playing.copy(positionMs = 60_000), 4_000))
        assertTrue(PlaybackSync.needsUpdate(playing, 1_000, playing.copy(state = PlayState.PAUSED, rate = 0), 1_000))
        assertTrue(PlaybackSync.needsUpdate(playing, 1_000, playing.copy(rate = 1500), 1_000))
        assertTrue(PlaybackSync.needsUpdate(playing, 1_000, playing.copy(actions = 0), 1_000))
    }

    @Test
    fun pausedPositionDoesNotAdvance() {
        val paused = PlaybackWire(PlayState.PAUSED, 5_000, 0, 0)
        assertEquals(5_000, paused.positionAfter(60_000))
        assertFalse(PlaybackSync.needsUpdate(paused, 0, paused, 60_000))
    }

    @Test
    fun rateAndHeartbeat() {
        assertEquals(1000, PlaybackWire.rateFor(true, 1f))
        assertEquals(1500, PlaybackWire.rateFor(true, 1.5f))
        assertEquals(0, PlaybackWire.rateFor(false, 1f))
        assertFalse(PlaybackSync.heartbeatDue(0, 4_999, playing = true))
        assertTrue(PlaybackSync.heartbeatDue(0, 5_000, playing = true))
        assertFalse(PlaybackSync.heartbeatDue(0, 50_000, playing = false))
    }

    @Test
    fun centerCrop() {
        assertEquals(ArtMath.Crop(0, 0, 500, 500), ArtMath.centerCrop(500, 500, 240, 240))
        assertEquals(ArtMath.Crop(140, 0, 360, 360), ArtMath.centerCrop(640, 360, 240, 240))
        assertEquals(ArtMath.Crop(0, 140, 360, 360), ArtMath.centerCrop(360, 640, 240, 240))
        // Square source onto a 320x240 (4:3) display: crop height to 300 of 400.
        assertEquals(ArtMath.Crop(0, 50, 400, 300), ArtMath.centerCrop(400, 400, 320, 240))
    }

    @Test
    fun downscaleStepsHalveThenHitTarget() {
        assertEquals(listOf(500 to 500, 250 to 250, 240 to 240), ArtMath.downscaleSteps(1000, 1000, 240, 240))
        assertEquals(listOf(240 to 240), ArtMath.downscaleSteps(480, 480, 240, 240))
        assertEquals(listOf(240 to 240), ArtMath.downscaleSteps(300, 300, 240, 240))
        assertEquals(listOf(240 to 240), ArtMath.downscaleSteps(100, 100, 240, 240)) // upscale: one step
    }

    @Test
    fun jpegQualityLadder() {
        assertEquals(listOf(85, 80, 75, 70, 65, 60, 55, 50, 45, 40), ArtMath.jpegQualityLadder(0, 0))
        assertEquals(listOf(70), ArtMath.jpegQualityLadder(70, 92)) // device decides: no fallback
        assertEquals(92, ArtMath.jpegQualityLadder(0, 92).first())
        assertEquals(40, ArtMath.jpegQualityLadder(0, 92).last())
        assertEquals(listOf(60, 55, 50, 45, 40), ArtMath.jpegQualityLadder(0, 60))
        assertEquals(listOf(30), ArtMath.jpegQualityLadder(0, 30))
    }

    @Test
    fun rgb565LittleEndian() {
        val pixels = intArrayOf(
            0xFFFF0000.toInt(), // red   -> 0xF800 -> 00 f8
            0xFF00FF00.toInt(), // green -> 0x07E0 -> e0 07
            0xFF0000FF.toInt(), // blue  -> 0x001F -> 1f 00
            0xFFFFFFFF.toInt(), // white -> 0xFFFF
            0xFF000000.toInt(), // black -> 0x0000
        )
        assertEquals("00f8e0071f00ffff0000", hex(ArtMath.packRgb565(pixels)))
        assertArrayEquals(pixels, ArtMath.unpackRgb565(ArtMath.packRgb565(pixels)))
    }
}
