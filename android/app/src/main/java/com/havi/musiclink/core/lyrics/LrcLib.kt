package com.havi.musiclink.core.lyrics

import com.havi.musiclink.core.protocol.LyricLine
import java.net.URLEncoder
import kotlin.math.abs
import kotlin.math.roundToLong

// Pure Kotlin (no android.*): unit-tested on the JVM.

/** What we look lyrics up by (the strings the player reports; duration in whole seconds, 0 = unknown). */
data class LyricsQuery(val title: String, val artist: String, val album: String, val durationSec: Long) {
    /** Stable cache key (case-insensitive, trimmed). */
    val key: String
        get() = songKey + "\u0001$durationSec"

    /** The song without its length (a queue entry often has none): what lyrics fetched ahead are kept by. */
    val songKey: String
        get() = listOf(artist, title, album).joinToString("\u0001") { it.trim().lowercase() }
}

/**
 * Lyrics as found, with the length of the LRCLIB recording they belong to (0 = unknown) and its
 * title (spots sped-up / slowed versions, [LyricsFit]).
 */
data class FoundLyrics(val body: LyricsBody, val recordSec: Double, val recordTitle: String? = null) {
    /** [body] fitted to a song that plays for [trackSec] seconds titled [title] ([LyricsFit]). */
    fun fittedTo(trackSec: Long, title: String?): LyricsBody =
        LyricsFit.fit(body, recordSec, trackSec.toDouble(), listOf(title, recordTitle))
}

/** Lyrics as found (or not): empty [lines] = no lyrics for this track. [converted] = romanized by us. */
data class LyricsBody(val synced: Boolean, val lines: List<LyricLine>, val converted: Boolean = false) {
    val found: Boolean get() = lines.isNotEmpty()

    /** Mostly Latin letters (what the ESP32 fonts can draw); true for lyrics without letters. */
    val isLatin: Boolean get() = Scripts.dominant(lines.map { it.text }).let { it == Script.LATIN || it == Script.NONE }

    companion object {
        val NONE = LyricsBody(synced = false, lines = emptyList())

        /** Prefers synced (LRC) lyrics; falls back to plain text. */
        fun from(syncedLyrics: String?, plainLyrics: String?): LyricsBody {
            if (!syncedLyrics.isNullOrBlank()) {
                val lines = Lrc.parseSynced(syncedLyrics)
                if (lines.isNotEmpty()) return LyricsBody(true, lines)
            }
            if (!plainLyrics.isNullOrBlank()) {
                val lines = Lrc.parsePlain(plainLyrics)
                if (lines.isNotEmpty()) return LyricsBody(false, lines)
            }
            return NONE
        }
    }
}

/** LRCLIB (https://lrclib.net) request building and response interpretation. */
object LrcLib {
    const val BASE = "https://lrclib.net/api"
    const val USER_AGENT = "MusicLink/1.1 (github.com/HaviPatel/Music-player)"

    /** Search results further than this from the player's duration are other versions. */
    const val DURATION_TOLERANCE_SEC = 5.0

    data class Record(
        val duration: Double,
        val instrumental: Boolean,
        val syncedLyrics: String?,
        val plainLyrics: String?,
        val trackName: String? = null,
    ) {
        val body: LyricsBody get() = if (instrumental) LyricsBody.NONE else LyricsBody.from(syncedLyrics, plainLyrics)
    }

    /** `/api/get` (exact match, needs the duration), or null when the duration is unknown. */
    fun getUrl(q: LyricsQuery): String? {
        if (q.durationSec <= 0) return null
        return "$BASE/get?track_name=${enc(q.title)}&artist_name=${enc(q.artist)}" +
            "&album_name=${enc(q.album)}&duration=${q.durationSec}"
    }

    fun searchUrl(q: LyricsQuery): String = "$BASE/search?track_name=${enc(q.title)}&artist_name=${enc(q.artist)}"

    fun parseRecord(json: String): Record? = (MiniJson.parse(json) as? Map<*, *>)?.let(::record)

    fun parseSearch(json: String): List<Record> =
        (MiniJson.parse(json) as? List<*>)?.mapNotNull { (it as? Map<*, *>)?.let(::record) }.orEmpty()

    /**
     * Best search result for [durationSec]: among results with lyrics (within
     * [DURATION_TOLERANCE_SEC] when the duration is known), the same title first (the search
     * matches keywords, so "Love" also finds "Love Again"), then Latin script (the ESP32 fonts
     * can't draw Devanagari or Urdu), then synced, then closest duration.
     *
     * When nothing is that close but a result with the same [title] has lyrics (another version:
     * a single edit, a sped-up cut, an extended mix), that one is taken instead of nothing:
     * synced first, then the closest length. Its times are fitted later ([FoundLyrics.fittedTo]).
     */
    fun pickBest(results: List<Record>, durationSec: Long, title: String? = null): LyricsBody =
        pickBestFound(results, durationSec, title)?.body ?: LyricsBody.NONE

    /** [pickBest] with the chosen recording's length and title, or null when nothing fits. */
    fun pickBestFound(results: List<Record>, durationSec: Long, title: String? = null): FoundLyrics? {
        val wanted = title?.let(::titleKey)?.takeIf { it.isNotEmpty() }
        val withLyrics = results.map { it to it.body }.filter { (_, body) -> body.found }
        val distance = { record: Record -> if (durationSec > 0) abs(record.duration - durationSec) else 0.0 }
        val sameTitle = { record: Record -> wanted != null && record.trackName?.let(::titleKey) == wanted }
        val close = withLyrics.filter { (record, _) -> durationSec <= 0 || distance(record) <= DURATION_TOLERANCE_SEC }
        val best = close.minWithOrNull(
            compareBy<Pair<Record, LyricsBody>> { (record, _) -> if (wanted == null || sameTitle(record)) 0 else 1 }
                .thenBy { (_, body) -> if (body.isLatin) 0 else 1 }
                .thenBy { (_, body) -> if (body.synced) 0 else 1 }
                .thenBy { (record, _) -> distance(record) },
        ) ?: withLyrics.filter { (record, _) -> sameTitle(record) }.minWithOrNull(
            // another version of the same song: better than no lyrics at all
            compareBy<Pair<Record, LyricsBody>> { (_, body) -> if (body.isLatin) 0 else 1 }
                .thenBy { (_, body) -> if (body.synced) 0 else 1 }
                .thenBy { (record, _) -> distance(record) },
        )
        return best?.let { (record, body) -> FoundLyrics(body, record.duration, record.trackName) }
    }

    /**
     * Whether lyrics fetched ahead for a recording of [recordSec] fit the song the player now
     * reports as [durationSec] long (either unknown: yes, the title already matched).
     */
    fun sameRecording(recordSec: Double, durationSec: Long): Boolean =
        recordSec <= 0 || durationSec <= 0 || abs(recordSec - durationSec) <= DURATION_TOLERANCE_SEC

    /** A Latin-script search result within the duration tolerance, if any (used when the exact match isn't Latin). */
    fun pickLatin(results: List<Record>, durationSec: Long, title: String? = null): LyricsBody? =
        pickLatinFound(results, durationSec, title)?.body

    fun pickLatinFound(results: List<Record>, durationSec: Long, title: String? = null): FoundLyrics? =
        pickBestFound(results, durationSec, title)
            ?.takeIf { it.body.found && it.body.isLatin && (durationSec <= 0 || abs(it.recordSec - durationSec) <= DURATION_TOLERANCE_SEC) }

    /** A title for comparing: lower case, without "(...)"/"[...]" parts or a " - Remastered"-style tail, letters and digits only. */
    internal fun titleKey(title: String): String =
        title.lowercase()
            .replace(BRACKETS, " ")
            .substringBefore(" - ")
            .filter { it.isLetterOrDigit() }

    private val BRACKETS = Regex("\\([^)]*\\)|\\[[^\\]]*\\]")

    /** Whole seconds for LRCLIB's `duration` parameter. */
    fun durationSec(durationMs: Long): Long = if (durationMs <= 0) 0 else (durationMs / 1000.0).roundToLong()

    private fun record(map: Map<*, *>): Record = Record(
        duration = (map["duration"] as? Double) ?: 0.0,
        instrumental = map["instrumental"] == true,
        syncedLyrics = map["syncedLyrics"] as? String,
        plainLyrics = map["plainLyrics"] as? String,
        trackName = map["trackName"] as? String,
    )

    private fun enc(s: String): String = URLEncoder.encode(s.trim(), "UTF-8").replace("+", "%20")
}
