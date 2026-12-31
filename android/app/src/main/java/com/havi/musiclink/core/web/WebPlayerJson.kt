package com.havi.musiclink.core.web

/** What's playing, as the Web Player page reads it (docs/WEB-PLAYER.md). */
data class WebTrack(
    val title: String,
    val artist: String,
    val album: String,
    /** The player app, e.g. "Apple Music". */
    val app: String,
    val durationMs: Long,
    /** The live position when the state is written (the page carries it on from there). */
    val positionMs: Long,
    val playing: Boolean,
    val speed: Float,
    /** Changes with the picture; "" = no cover. */
    val coverId: String,
    val canSeek: Boolean,
    val canPrevious: Boolean,
    val canNext: Boolean,
)

/**
 * One lyric line: when it starts, its words, when each word is sung (ms after the line starts) and
 * its feeling ([com.havi.musiclink.core.lyrics.LyricMoods], 0 = none), as the display tints it.
 */
data class WebLine(val startMs: Long, val words: List<String>, val wordMs: IntArray?, val mood: Int = 0)

/**
 * A song in the phone's Up Next. [art]: "" none, "q" = /api/qcover?id=…, else a web address the
 * browser loads itself.
 */
data class WebQueueItem(val id: Long, val title: String, val artist: String, val durationMs: Long, val art: String)

/** The JSON the Web Player server hands out. Pure: no Android, no JSON library. */
object WebPlayerJson {
    fun state(
        track: WebTrack?,
        lyricsId: String,
        lyricsStatus: String,
        nudgeMs: Int?,
        bpm: Double,
        queueId: String = "",
        /** The cover's main and second colour (0xRRGGBB), as the display's lyrics use them; null = none. */
        colors: IntArray? = null,
    ): String {
        val b = StringBuilder(512).append('{')
        b.append("\"api\":").append(API)
        if (track == null) {
            b.append(",\"track\":null")
        } else {
            b.append(",\"track\":{")
            b.append("\"title\":").str(track.title)
            b.append(",\"artist\":").str(track.artist)
            b.append(",\"album\":").str(track.album)
            b.append(",\"app\":").str(track.app)
            b.append(",\"dur\":").append(track.durationMs.coerceAtLeast(0))
            b.append(",\"pos\":").append(track.positionMs.coerceAtLeast(0))
            b.append(",\"playing\":").append(track.playing)
            b.append(",\"speed\":").append(num(track.speed.toDouble()))
            b.append(",\"cover\":").str(track.coverId)
            b.append(",\"canSeek\":").append(track.canSeek)
            b.append(",\"canPrev\":").append(track.canPrevious)
            b.append(",\"canNext\":").append(track.canNext)
            b.append('}')
        }
        b.append(",\"lyrics\":").str(lyricsId)
        b.append(",\"lyricsStatus\":").str(lyricsStatus)
        b.append(",\"nudge\":").append(nudgeMs?.toString() ?: "null")
        b.append(",\"bpm\":").append(num(if (bpm.isFinite() && bpm > 0) bpm else 0.0))
        b.append(",\"queue\":").str(queueId)
        if (colors != null && colors.size == 2) {
            b.append(",\"colors\":[").str(hex(colors[0])).append(',').str(hex(colors[1])).append(']')
        } else {
            b.append(",\"colors\":null")
        }
        return b.append('}').toString()
    }

    fun queue(id: String, items: List<WebQueueItem>): String {
        val b = StringBuilder(32 + items.size * 96).append('{')
        b.append("\"id\":").str(id).append(",\"items\":[")
        items.forEachIndexed { i, it ->
            if (i > 0) b.append(',')
            b.append("{\"id\":").append(it.id)
            b.append(",\"t\":").str(it.title)
            b.append(",\"a\":").str(it.artist)
            b.append(",\"d\":").append(it.durationMs.coerceAtLeast(0))
            b.append(",\"art\":").str(it.art)
            b.append('}')
        }
        return b.append("]}").toString()
    }

    private fun hex(rgb: Int): String = "#%06x".format(rgb and 0xFFFFFF)

    fun lyrics(id: String, synced: Boolean, lines: List<WebLine>): String {
        val b = StringBuilder(64 + lines.size * 80).append('{')
        b.append("\"id\":").str(id)
        b.append(",\"synced\":").append(synced)
        b.append(",\"lines\":[")
        lines.forEachIndexed { i, line ->
            if (i > 0) b.append(',')
            b.append("{\"t\":").append(line.startMs.coerceAtLeast(0))
            b.append(",\"w\":[")
            line.words.forEachIndexed { k, w -> if (k > 0) b.append(','); b.str(w) }
            b.append(']')
            val ms = line.wordMs
            if (ms != null && ms.size == line.words.size) {
                b.append(",\"a\":[")
                ms.forEachIndexed { k, v -> if (k > 0) b.append(','); b.append(v.coerceAtLeast(0)) }
                b.append(']')
            }
            if (line.mood != 0) b.append(",\"m\":").append(line.mood)
            b.append('}')
        }
        return b.append("]}").toString()
    }

    fun error(code: String): String = StringBuilder().append("{\"error\":").str(code).append('}').toString()

    private fun num(v: Double): String = if (v == Math.floor(v) && kotlin.math.abs(v) < 1e15) v.toLong().toString() else "%.3f".format(java.util.Locale.ROOT, v)

    internal fun StringBuilder.str(s: String): StringBuilder {
        append('"')
        for (c in s) {
            when {
                c == '"' -> append("\\\"")
                c == '\\' -> append("\\\\")
                c == '\n' -> append("\\n")
                c == '\r' -> append("\\r")
                c == '\t' -> append("\\t")
                c < ' ' || c == '\u2028' || c == '\u2029' -> append("\\u").append("%04x".format(c.code))
                else -> append(c)
            }
        }
        return append('"')
    }

    /** The version of these fields; the page refuses an app that speaks a newer one. */
    const val API = 1
}
