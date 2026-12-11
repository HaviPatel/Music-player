package com.havi.musiclink.core.protocol

import com.havi.musiclink.core.model.DeviceInfo
import com.havi.musiclink.core.model.DeviceShows
import com.havi.musiclink.core.model.DisplayMode
import com.havi.musiclink.core.model.ShowEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** §17 (v1.9 picture mode): SET_PICTURE, the picture after the SHOWS list, INFO features2 bits 2 and 3. */
class ProtocolV19Test {
    @Test
    fun setPicture() {
        assertEquals("7505706963" + "2d61", hex(ShowFrames.setPicture("pic-a")))
        assertEquals("7500", hex(ShowFrames.setPicture("")))
    }

    @Test
    fun showsCarryThePicture() {
        val shows = DeviceShows(
            1000, 2000, "xm5", 60,
            listOf(ShowEntry("xm5", "b", 10), ShowEntry("pic-sea", "", 20), ShowEntry("pic-art-a", "", 30)),
            picture = "pic-sea",
        )
        val wire = DeviceMessage.Shows(shows).encode()
        assertTrue(hex(wire).endsWith("07" + hex("pic-sea".toByteArray())))
        val back = (DeviceMessage.decode(wire) as DeviceMessage.Shows).shows
        assertEquals(shows, back)
        assertEquals(listOf("pic-sea"), back.pictures.map { it.id })
        assertEquals(listOf("xm5"), back.animations.map { it.id })
        // an older device ends after the list: no picture
        val old = (DeviceMessage.decode(DeviceMessage.Shows(shows.copy(picture = "")).encode()) as DeviceMessage.Shows).shows
        assertEquals("", old.picture)
    }

    @Test
    fun infoFeatures() {
        val base = DeviceInfo(
            protocolVersion = 1, artFormat = com.havi.musiclink.core.model.ArtFormat.JPEG, artWidth = 220, artHeight = 220,
            maxArtBytes = 24000, hasDisplay = true, hasControls = true, jpegQuality = 0, firmwareName = "x",
            supportsDisplaySettings = true, supportsShows = true, supportsEyes = true, supportsPowerOff = true,
            screenWidth = 240, screenHeight = 320,
        )
        val both = base.copy(supportsPictures = true, twoModes = true)
        val back = DeviceInfoCodec.decode(DeviceInfoCodec.encode(both))!!
        assertTrue(back.supportsPictures)
        assertTrue(back.twoModes)
        assertEquals(listOf(DisplayMode.NOW_PLAYING, DisplayMode.PICTURE), back.displayModes)
        val plain = DeviceInfoCodec.decode(DeviceInfoCodec.encode(base))!!
        assertFalse(plain.supportsPictures)
        assertEquals(listOf(DisplayMode.NOW_PLAYING, DisplayMode.LYRICS, DisplayMode.EYES), plain.displayModes)
        assertEquals(DisplayMode.PICTURE, DisplayMode.fromWire(3))
    }
}
