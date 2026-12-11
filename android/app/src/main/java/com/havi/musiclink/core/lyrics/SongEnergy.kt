package com.havi.musiclink.core.lyrics

import com.havi.musiclink.core.protocol.EnergyFrames
import com.havi.musiclink.core.protocol.EnergyMap
import com.havi.musiclink.core.protocol.EnergySection
import com.havi.musiclink.core.protocol.LyricLine
import com.havi.musiclink.core.protocol.TrackLyrics

// Pure Kotlin (no android.*): unit-tested on the JVM.

/**
 * A song's energy map (v1.7 §15, docs/SONG-ENERGY.md): which parts are calm, steady, building or a
 * peak, so the display's eyes and lyric transitions soften, ramp up or pulse with the song.
 *
 * Best source first:
 *  1. the AI's score per lyric line ([LyricLine.energy], from [LyricsAi]),
 *  2. a guess from the synced lyrics: lines sung 2+ times are the chorus (peak), the lines just
 *     before a chorus are building, the first lines are calm, the rest steady,
 *  3. no usable lyrics: a soft default from the tempo (calm start and end, steady in between).
 */
object SongEnergy {
    // per-line scores (the AI's answer, LyricLine.energy)
    const val CALM = 0
    const val STEADY = 1
    const val BUILDING = 2
    const val PEAK = 3

    /** The level each score is sent as (§15: 0–100); building ramps from STEADY's to the next part's. */
    private val LEVEL = intArrayOf(15, 45, 45, 100)
    private const val DEFAULT_SLOW = 45
    private const val DEFAULT_FAST = 58
    private const val FAST_BPM = 118.0
    private const val EDGE_MS = 10_000L

    /** At least this many timed lines, else the lyrics say too little and the default is used. */
    private const val MIN_LINES = 4

    /** The AI's scores are used when it scored at least this share of the sung lines. */
    private const val AI_SHARE = 0.6

    /** A gap between lines this long is an instrumental break (it keeps the feel of what came before). */
    private const val GAP_MS = 8_000L

    /** Parts shorter than this melt into the one before (building parts stay: they lead into a peak). */
    private const val MIN_PART_MS = 2_000L

    /**
     * The map for a track: from [lyrics] if they are synced, else the default from [durationMs]
     * (0 = unknown) and [bpm] (0 or less = unknown).
     */
    fun build(trackId: Long, lyrics: TrackLyrics?, durationMs: Long, bpm: Double): EnergyMap {
        val lines = lyrics?.takeIf { it.trackId == trackId }?.lines.orEmpty()
        val timed = when {
            lines.isEmpty() -> emptyList()
            lyrics!!.synced -> lines.filter { it.startMs != LyricLine.UNSYNCED }
            durationMs > 0 -> spread(lines, durationMs) // the device shows plain lyrics evenly over the song, too
            else -> emptyList()
        }
        val sung = timed.count { it.text.isNotBlank() }
        if (sung < MIN_LINES) return EnergyMap(trackId, fallback(durationMs, bpm), fromLyrics = false, fromAi = false)

        val guess = guess(timed)
        val scored = timed.count { it.text.isNotBlank() && it.energy in CALM..PEAK }
        val useAi = scored >= sung * AI_SHARE
        val kinds = IntArray(timed.size) { i ->
            val e = timed[i].energy
            if (useAi && e in CALM..PEAK) e else guess[i]
        }
        return EnergyMap(trackId, sections(timed, kinds, durationMs), fromLyrics = true, fromAi = useAi)
    }

    /** Plain lyrics laid evenly over the song (as the display scrolls them). */
    private fun spread(lines: List<LyricLine>, durationMs: Long): List<LyricLine> =
        lines.mapIndexed { i, l -> l.copy(startMs = durationMs * i / lines.size) }

    /** The guess from the words alone, per line (blank lines get -1). */
    fun guess(lines: List<LyricLine>): IntArray {
        val keys = lines.map { key(it.text) }
        val counts = HashMap<String, Int>()
        for (k in keys) if (k.isNotEmpty()) counts[k] = (counts[k] ?: 0) + 1
        val sung = keys.count { it.isNotEmpty() }
        // A chorus is what comes back; in a song that repeats nearly everything, only the most repeated.
        var threshold = 2
        while (threshold < 6 && keys.count { it.isNotEmpty() && counts.getValue(it) >= threshold } > sung * 0.6) threshold++
        val chorus = BooleanArray(lines.size) { keys[it].isNotEmpty() && counts.getValue(keys[it]) >= threshold }
        if (chorus.count { it } > sung * 0.6) chorus.fill(false)

        val out = IntArray(lines.size) { if (keys[it].isEmpty()) -1 else STEADY }
        var seen = 0
        for (i in lines.indices) {
            if (keys[i].isEmpty()) continue
            if (chorus[i]) {
                out[i] = PEAK
                continue
            }
            val mood = lines[i].mood
            if (seen < 4) out[i] = CALM // the song finding its feet
            if (mood == LyricMoods.PARTY || mood == LyricMoods.ANGRY) out[i] = maxOf(out[i], STEADY)
            if ((mood == LyricMoods.SLEEPY || mood == LyricMoods.SAD) && out[i] == STEADY) out[i] = CALM
            seen++
        }
        // the 1–2 sung lines before each chorus start rise into it
        for (i in lines.indices) {
            if (!chorus[i] || (prevSung(keys, i)?.let { chorus[it] } == true)) continue
            var j = prevSung(keys, i)
            var n = 0
            while (j != null && n < 2 && !chorus[j]) {
                out[j] = BUILDING
                j = prevSung(keys, j)
                n++
            }
        }
        return out
    }

    private fun prevSung(keys: List<String>, i: Int): Int? {
        var j = i - 1
        while (j >= 0 && keys[j].isEmpty()) j--
        return if (j >= 0) j else null
    }

    /** A line boiled down for spotting repeats: letters and digits, lower case, single spaces. */
    private fun key(text: String): String =
        text.lowercase().map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("").trim().replace(SPACES, " ")

    /** The lines' scores ([kinds], -1 for blank lines) as sections. */
    private fun sections(lines: List<LyricLine>, kinds: IntArray, durationMs: Long): List<EnergySection> {
        data class Part(val start: Long, val kind: Int)
        val parts = ArrayList<Part>()
        val first = lines.indexOfFirst { it.text.isNotBlank() }
        if (lines[first].startMs > 3_000) parts += Part(0, CALM) // an intro
        var last = CALM
        for (i in first until lines.size) {
            val line = lines[i]
            if (line.text.isBlank()) {
                // an instrumental break only if it's long; it keeps the feel (at most steady after a peak's end)
                val next = (i + 1 until lines.size).firstOrNull { lines[it].text.isNotBlank() }
                val until = next?.let { lines[it].startMs } ?: (if (durationMs > 0) durationMs else line.startMs)
                if (until - line.startMs >= GAP_MS) parts += Part(line.startMs, if (last == BUILDING) STEADY else last)
                continue
            }
            last = kinds[i].coerceIn(CALM, PEAK)
            parts += Part(line.startMs, last)
        }
        // an outro: the music after the last line fades
        val lastStart = lines.last { it.text.isNotBlank() }.startMs
        if (durationMs > 0 && durationMs - lastStart > 14_000) parts += Part(lastStart + 6_000, CALM)

        // same kind in a row = one part; very short parts melt into the one before
        val merged = ArrayList<Part>()
        for ((k, p) in parts.withIndex()) {
            if (merged.isNotEmpty() && merged.last().kind == p.kind) continue
            val nextStart = parts.getOrNull(k + 1)?.start
            val short = nextStart != null && nextStart - p.start < MIN_PART_MS && p.kind != BUILDING
            if (short && merged.isNotEmpty()) continue
            merged += p
        }
        // (melting can leave equal neighbours)
        val tidy = ArrayList<Part>()
        for (p in merged) if (tidy.isEmpty() || tidy.last().kind != p.kind) tidy += p

        var out = tidy.map { EnergySection(it.start, LEVEL[it.kind], ramp = it.kind == BUILDING) }
        // a building part at the very end has nothing to rise to
        if (out.isNotEmpty() && out.last().ramp) out = out.dropLast(1) + out.last().copy(ramp = false)
        return fit(out)
    }

    /** At most [EnergyFrames.MAX_SECTIONS]: the shortest parts melt into the one before. */
    private fun fit(sections: List<EnergySection>): List<EnergySection> {
        val list = sections.toMutableList()
        while (list.size > EnergyFrames.MAX_SECTIONS) {
            var shortest = 1
            var len = Long.MAX_VALUE
            for (i in 1 until list.size) {
                val l = (list.getOrNull(i + 1)?.startMs ?: Long.MAX_VALUE) - list[i].startMs
                if (l < len) {
                    len = l
                    shortest = i
                }
            }
            list.removeAt(shortest)
        }
        return list
    }

    /** No usable lyrics: calm in, steady (a bit livelier for fast songs), calm out. No fake chorus. */
    fun fallback(durationMs: Long, bpm: Double): List<EnergySection> {
        val base = if (bpm >= FAST_BPM) DEFAULT_FAST else DEFAULT_SLOW
        val calm = LEVEL[CALM]
        val out = arrayListOf(EnergySection(0, calm, ramp = true), EnergySection(EDGE_MS, base))
        if (durationMs > 4 * EDGE_MS) {
            out += EnergySection(durationMs - EDGE_MS - 2_000, base, ramp = true)
            out += EnergySection(durationMs - 2_000, calm)
        }
        return out
    }

    private val SPACES = Regex("""\s+""")
}
