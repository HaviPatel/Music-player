package com.havi.musiclink.core.lyrics

import com.havi.musiclink.core.protocol.LyricLine

// Pure Kotlin (no android.*): unit-tested on the JVM.

/** Parses LRC (`[mm:ss.xx]text`) and plain lyrics into [LyricLine]s. */
object Lrc {
    private val TIME_TAG = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val OFFSET_TAG = Regex("""\[offset:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)
    private val WORD_TIME = Regex("""<\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?>""")

    /**
     * Synced lyrics, sorted by time. A line may carry several timestamps (a repeated chorus);
     * `[offset:±ms]` shifts everything (positive = earlier, as in the LRC convention). Metadata
     * tags (`[ar:…]`) and enhanced word timings (`<mm:ss.xx>`) are dropped.
     */
    fun parseSynced(text: String): List<LyricLine> {
        val offsetMs = OFFSET_TAG.find(text)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val timed = ArrayList<Pair<Long, String>>()
        for (raw in text.lineSequence()) {
            var rest = raw.trim()
            val times = ArrayList<Long>()
            while (true) {
                val match = TIME_TAG.matchAt(rest, 0) ?: break
                val (min, sec, frac) = match.destructured
                val fracMs = when (frac.length) {
                    0 -> 0L
                    1 -> frac.toLong() * 100
                    2 -> frac.toLong() * 10
                    else -> frac.toLong()
                }
                times += min.toLong() * 60_000 + sec.toLong() * 1000 + fracMs
                rest = rest.substring(match.range.last + 1).trimStart()
            }
            if (times.isEmpty()) continue
            val lineText = rest.replace(WORD_TIME, "").trim()
            for (t in times) timed += (t - offsetMs).coerceAtLeast(0) to lineText
        }
        return timed.sortedBy { it.first }.map { LyricLine(it.first, it.second) }
    }

    /** Unsynced lyrics: one line per text line, runs of blank lines collapsed into one gap. */
    fun parsePlain(text: String): List<LyricLine> {
        val out = ArrayList<LyricLine>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() && (out.isEmpty() || out.last().text.isEmpty())) continue
            out += LyricLine(LyricLine.UNSYNCED, line)
        }
        while (out.isNotEmpty() && out.last().text.isEmpty()) out.removeAt(out.lastIndex)
        return out
    }
}
