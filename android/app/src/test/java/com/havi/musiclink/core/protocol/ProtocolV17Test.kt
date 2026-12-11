package com.havi.musiclink.core.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** §15 (v1.7 song energy) against docs/protocol-vectors.json; hex copied verbatim. */
class ProtocolV17Test {
    private object V {
        const val SONG_ENERGY = "1466943151030500008f7b002dc801ad09026420032d"
        const val SONG_ENERGY_EMPTY = "14669431510000"
        const val INFO_V17 = "0101dc00dc0000600000ff00104d757369634c696e6b20433320312e3700201b6e6f77706c6179696e672d633340312e372e302b33663261316230070040f0004001"
        const val TRACK_ID = 0x51319466L
    }

    @Test
    fun frames() {
        val map = EnergyMap(
            V.TRACK_ID,
            listOf(
                EnergySection(0, 15, ramp = true),
                EnergySection(12_300, 45),
                EnergySection(45_600, 45, ramp = true),
                EnergySection(52_100, 100),
                EnergySection(80_000, 45),
            ),
            fromLyrics = true,
            fromAi = true,
        )
        assertEquals(V.SONG_ENERGY, hex(EnergyFrames.songEnergy(map)))
        assertEquals(V.SONG_ENERGY_EMPTY, hex(EnergyFrames.songEnergy(EnergyMap(V.TRACK_ID, emptyList(), false, false))))
    }

    @Test
    fun clampsAndCaps() {
        val many = (0 until 60).map { EnergySection(it * 1_000L, 250) }
        val f = EnergyFrames.songEnergy(EnergyMap(1, many, false, false))
        assertEquals(EnergyFrames.MAX_SECTIONS, f[6].toInt() and 0xFF)
        assertEquals(7 + 3 * EnergyFrames.MAX_SECTIONS, f.size)
        assertEquals(100, f[9].toInt() and 0xFF) // level capped, no ramp bit
        // a start past 109 minutes is held at the largest
        val late = EnergyFrames.songEnergy(EnergyMap(1, listOf(EnergySection(9_000_000, 10)), false, false))
        assertEquals("ffff0a", hex(late).substring(14))
    }

    @Test
    fun infoWithEnergy() {
        val info = DeviceInfoCodec.decode(bytes(V.INFO_V17))!!
        assertTrue(info.supportsEnergy)
        assertTrue(info.supportsPowerOff)
        assertTrue(info.supportsDrawnLyrics)
        assertEquals(V.INFO_V17, hex(DeviceInfoCodec.encode(info)))
        assertFalse(DeviceInfoCodec.decode(bytes(V.INFO_V17.replace("070040f0004001", "030040f0004001")))!!.supportsEnergy)
    }
}
