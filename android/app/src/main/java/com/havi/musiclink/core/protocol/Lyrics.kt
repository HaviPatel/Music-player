package com.havi.musiclink.core.protocol

/** One lyric line; [startMs] is the line's start in the track, or [LyricLine.UNSYNCED]. */
/**
 * One lyric line. [mood] (v1.5 §13): the feeling in its words ([LyricMoods], found on the phone
 * from the original text before romanizing), 0 = none.
 */
data class LyricLine(val startMs: Long, val text: String, val mood: Int = 0) {
    companion object {
        const val UNSYNCED = 0xFFFF_FFFFL
    }
}

/** Lyrics for one track. Empty [lines] means "no lyrics" (sent as LYRICS_NONE). */
data class TrackLyrics(val trackId: Long, val synced: Boolean, val lines: List<LyricLine>) {
    val found: Boolean get() = lines.isNotEmpty()
}

/** LYRICS_BEGIN / LYRICS_LINES / LYRICS_NONE encoders (§9.3). */
object LyricsFrames {
    const val MAX_LINE_BYTES = 120
    const val MAX_LINES = 400
    private const val FLAG_SYNCED = 0x01
    private const val LINES_HEADER_BYTES = 1 + 4 + 2 + 1
    private const val MAX_LINES_PER_FRAME = 255
    const val MAX_MOODS_PER_FRAME = 200

    fun begin(trackId: Long, lineCount: Int, synced: Boolean): ByteArray =
        FrameBuilder(FrameType.LYRICS_BEGIN).u32(trackId).u16(lineCount).u8(if (synced) FLAG_SYNCED else 0).build()

    fun lines(trackId: Long, firstIndex: Int, lines: List<LyricLine>): ByteArray {
        require(lines.size <= MAX_LINES_PER_FRAME)
        val builder = FrameBuilder(FrameType.LYRICS_LINES, capacity = 64).u32(trackId).u16(firstIndex).u8(lines.size)
        for (line in lines) builder.u32(line.startMs.clampU32()).str(line.text, MAX_LINE_BYTES)
        return builder.build()
    }

    fun none(trackId: Long): ByteArray = FrameBuilder(FrameType.LYRICS_NONE).u32(trackId).build()

    /** §13: LYRICS_MOODS for lines [first]…, one byte each ([com.havi.musiclink.core.lyrics.LyricMoods]). */
    fun moods(trackId: Long, first: Int, moods: List<Int>): ByteArray {
        require(moods.size <= MAX_MOODS_PER_FRAME)
        val b = FrameBuilder(FrameType.LYRICS_MOODS).u32(trackId).u16(first).u8(moods.size)
        for (m in moods) b.u8(m.coerceIn(0, 255))
        return b.build()
    }

    /**
     * Every frame for [lyrics] on a device with [maxLyricsBytes]: LYRICS_BEGIN, then LYRICS_LINES
     * frames each ≤ the 2048-byte frame limit; or a single LYRICS_NONE. Lines are truncated to
     * 120 bytes (code-point boundary), at most 400 are sent, and lines are dropped from the end
     * until the total text fits [maxLyricsBytes].
     */
    fun build(lyrics: TrackLyrics, maxLyricsBytes: Int, withMoods: Boolean = false): List<ByteArray> {
        val fitted = fit(lyrics.lines, maxLyricsBytes)
        if (fitted.isEmpty()) return listOf(none(lyrics.trackId))
        val frames = ArrayList<ByteArray>()
        frames += begin(lyrics.trackId, fitted.size, lyrics.synced)
        var first = 0
        while (first < fitted.size) {
            var size = LINES_HEADER_BYTES
            var end = first
            while (end < fitted.size && end - first < MAX_LINES_PER_FRAME) {
                val lineBytes = 4 + 1 + fitted[end].second
                if (size + lineBytes > Protocol.MAX_FRAME_BYTES) break
                size += lineBytes
                end++
            }
            frames += lines(lyrics.trackId, first, fitted.subList(first, end).map { it.first })
            first = end
        }
        // §13: the feelings of the lines sent (only when there are some), after the lines
        if (withMoods && fitted.any { it.first.mood != 0 }) {
            val moods = fitted.map { it.first.mood }
            for (from in moods.indices step MAX_MOODS_PER_FRAME) {
                frames += moods(lyrics.trackId, from, moods.subList(from, minOf(moods.size, from + MAX_MOODS_PER_FRAME)))
            }
        }
        return frames
    }

    /** Only the LYRICS_MOODS frames for the lines [build] sends (all of them, zeros included, so old feelings are replaced). */
    fun moodsOnly(lyrics: TrackLyrics, maxLyricsBytes: Int): List<ByteArray> {
        val moods = fit(lyrics.lines, maxLyricsBytes).map { it.first.mood }
        return (moods.indices step MAX_MOODS_PER_FRAME).map { from ->
            moods(lyrics.trackId, from, moods.subList(from, minOf(moods.size, from + MAX_MOODS_PER_FRAME)))
        }
    }

    /** True if [a] and [b] send the same frames apart from the feelings (same track, timing and texts). */
    fun sameLines(a: TrackLyrics, b: TrackLyrics): Boolean =
        a.trackId == b.trackId && a.synced == b.synced && a.lines.size == b.lines.size &&
            a.lines.indices.all { a.lines[it].startMs == b.lines[it].startMs && a.lines[it].text == b.lines[it].text }

    /** The texts of the lines [build] sends, as the device keeps them (cut to 120 bytes, the ones that fit). */
    fun sentLines(lyrics: TrackLyrics, maxLyricsBytes: Int): List<String> =
        fit(lyrics.lines, maxLyricsBytes).map { LineArtFrames.sentText(it.first.text) }

    /** Lines to send with their encoded text sizes. */
    private fun fit(lines: List<LyricLine>, maxLyricsBytes: Int): List<Pair<LyricLine, Int>> {
        val out = ArrayList<Pair<LyricLine, Int>>()
        var total = 0
        for (line in lines.take(MAX_LINES)) {
            val bytes = Utf8.truncate(Utf8.withoutNul(line.text), MAX_LINE_BYTES).size
            if (total + bytes > maxLyricsBytes) break
            total += bytes
            out += line to bytes
        }
        return out
    }
}

/** §12: the tempo of one track in beats per minute; 0 = looked up, none known. */
data class TrackTempo(val trackId: Long, val bpm: Double)

/**
 * v1.5 §13: the colours picked from a cover: [main], its most vibrant colour brightened to glow on
 * black, and [second], another of its hues (both 0xRRGGBB). [hasColors] false: black and white.
 */
data class CoverColors(val main: Int, val second: Int, val hasColors: Boolean) {
    companion object {
        val NONE = CoverColors(0, 0, false)
    }
}
