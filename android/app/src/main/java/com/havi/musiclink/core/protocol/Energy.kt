package com.havi.musiclink.core.protocol

/**
 * v1.7 §15: one part of a song's energy map. From [startMs] the song is at [level] (0 calm … 100
 * peak); [ramp]: the level rises (or falls) evenly to the next section's level by its start.
 */
data class EnergySection(val startMs: Long, val level: Int, val ramp: Boolean = false)

/**
 * v1.7 §15: how intense each part of a song is (made by [com.havi.musiclink.core.lyrics.SongEnergy]).
 * [fromLyrics]: worked out from the song's synced lyrics; [fromAi]: with the AI's scores.
 */
data class EnergyMap(
    val trackId: Long,
    val sections: List<EnergySection>,
    val fromLyrics: Boolean,
    val fromAi: Boolean,
)

/** SONG_ENERGY encoder (§15). */
object EnergyFrames {
    const val MAX_SECTIONS = 48
    const val MAX_LEVEL = 100
    private const val FLAG_LYRICS = 0x01
    private const val FLAG_AI = 0x02
    private const val RAMP = 0x80
    private const val MAX_START_DS = 0xFFFFL

    /** `trackId u32, flags u8, count u8, count × (startDs u16, level u8: bits 0–6 level, bit7 ramp)`. */
    fun songEnergy(map: EnergyMap): ByteArray {
        val sections = map.sections.take(MAX_SECTIONS)
        val flags = (if (map.fromLyrics) FLAG_LYRICS else 0) or (if (map.fromAi) FLAG_AI else 0)
        val b = FrameBuilder(FrameType.SONG_ENERGY, capacity = 8 + sections.size * 3).u32(map.trackId).u8(flags).u8(sections.size)
        for (s in sections) {
            val ds = (s.startMs.coerceAtLeast(0) / 100).coerceAtMost(MAX_START_DS).toInt()
            b.u16(ds).u8(s.level.coerceIn(0, MAX_LEVEL) or (if (s.ramp) RAMP else 0))
        }
        return b.build()
    }
}
