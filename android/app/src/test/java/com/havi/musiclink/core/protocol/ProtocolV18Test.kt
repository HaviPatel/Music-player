package com.havi.musiclink.core.protocol

import com.havi.musiclink.core.model.DisplayMemory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** §16 (v1.8 memory report) against docs/protocol-vectors.json; hex copied verbatim. */
class ProtocolV18Test {
    private object V {
        const val MEMORY = "8700b8000000980000007c000003"
    }

    @Test
    fun memoryDecodesAndEncodes() {
        val expected = DisplayMemory(47_104, 38_912, 31_744, DisplayMemory.FLAG_LYRICS_STRIP or DisplayMemory.FLAG_COVER_COPY)
        val message = DeviceMessage.decode(bytes(V.MEMORY)) as DeviceMessage.Memory
        assertEquals(expected, message.memory)
        assertEquals(V.MEMORY, hex(message.encode()))
        assertTrue(message.memory.lyricsStripReady)
        assertTrue(message.memory.coverCopyKept)
        assertFalse(message.memory.recovered)
    }

    @Test
    fun shortFrameIgnoredAndTrailingBytesAllowed() {
        assertNull(DeviceMessage.decode(bytes(V.MEMORY.dropLast(2))))
        val longer = DeviceMessage.decode(bytes(V.MEMORY + "ff")) as DeviceMessage.Memory
        assertEquals(47_104L, longer.memory.freeBytes)
    }
}
