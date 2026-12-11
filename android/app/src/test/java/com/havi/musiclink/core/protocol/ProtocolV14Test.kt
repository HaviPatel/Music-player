package com.havi.musiclink.core.protocol

import com.havi.musiclink.core.model.DisplayMode
import com.havi.musiclink.core.model.DisplaySettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** §12 (v1.4 eyes and tempo) against docs/protocol-vectors.json; hex copied verbatim from that file. */
class ProtocolV14Test {
    private object V {
        const val TEMPO = "1266943151182e"
        const val TEMPO_UNKNOWN = "12669431510000"
        const val SET_DISPLAY_EYES = "40aa4c041e001a044c04000202"
        const val INFO_V14 = "0101dc00dc00006000007f00104d757369634c696e6b20433320312e3400201b6e6f77706c6179696e672d633340312e342e302b33663261316230"
        const val TRACK_ID = 0x51319466L
    }

    @Test
    fun tempoFrames() {
        assertEquals(V.TEMPO, hex(PhoneFrames.tempo(V.TRACK_ID, 118.0)))
        assertEquals(V.TEMPO_UNKNOWN, hex(PhoneFrames.tempo(V.TRACK_ID, 0.0)))
        // rounded to 1/100 BPM; nonsense is "unknown"; too fast is capped at the u16
        assertEquals(V.TEMPO, hex(PhoneFrames.tempo(V.TRACK_ID, 117.996)))
        assertEquals(V.TEMPO_UNKNOWN, hex(PhoneFrames.tempo(V.TRACK_ID, Double.NaN)))
        assertEquals(V.TEMPO_UNKNOWN, hex(PhoneFrames.tempo(V.TRACK_ID, -5.0)))
        assertEquals("1266943151ffff", hex(PhoneFrames.tempo(V.TRACK_ID, 1_000.0)))
        assertEquals(FrameType.TEMPO, PhoneFrames.tempo(1, 1.0)[0].toInt() and 0xFF)
    }

    @Test
    fun eyesDisplayMode() {
        val eyes = DisplaySettings(
            brightness = 170, contrast = 1.1f, blackLevel = 0.03f, gamma = 1.05f, saturation = 1.1f,
            rotation = 0, mode = DisplayMode.EYES, landscapeLyrics = false, showProgress = true,
        )
        assertEquals(V.SET_DISPLAY_EYES, hex(DisplayCodec.setDisplay(eyes)))
        assertEquals(DisplayMode.EYES, DisplayMode.fromWire(2))
        val state = bytes(V.SET_DISPLAY_EYES).also { it[0] = FrameType.DISPLAY_STATE.toByte() }
        assertEquals(DeviceMessage.DisplayState(eyes), DeviceMessage.decode(state))
    }

    @Test
    fun infoWithEyes() {
        val info = DeviceInfoCodec.decode(bytes(V.INFO_V14))!!
        assertTrue(info.supportsEyes)
        assertTrue(info.supportsShows)
        assertEquals("nowplaying-c3@1.4.0+3f2a1b0", info.buildId)
        assertEquals(V.INFO_V14, hex(DeviceInfoCodec.encode(info)))
        assertFalse(DeviceInfoCodec.decode(DeviceInfoCodec.encode(info.copy(supportsEyes = false)))!!.supportsEyes)
    }

    @Test
    fun schedulerSendsTempoAfterPlaybackAndDropsItOnClear() {
        val s = LinkScheduler { PhoneFrames.playback(1, 0, 1000, 0) }
        s.queueTempo(PhoneFrames.tempo(V.TRACK_ID, 118.0))
        s.queueTrack(PhoneFrames.track(V.TRACK_ID, 0, "t", "a", "b", "s"))
        s.queuePlayback()
        assertEquals(LinkScheduler.Kind.TRACK, s.next()!!.kind)
        assertEquals(LinkScheduler.Kind.PLAYBACK, s.next()!!.kind)
        val tempo = s.next()!!
        assertEquals(LinkScheduler.Kind.TEMPO, tempo.kind)
        assertEquals(V.TEMPO, hex(tempo.frame))
        assertTrue(s.isIdle)
        s.queueTempo(PhoneFrames.tempo(V.TRACK_ID, 118.0))
        s.queueSessionClear(PhoneFrames.sessionClear())
        assertEquals(LinkScheduler.Kind.SESSION_CLEAR, s.next()!!.kind)
        assertTrue("a clear drops the old track's tempo", s.isIdle)
    }
}
