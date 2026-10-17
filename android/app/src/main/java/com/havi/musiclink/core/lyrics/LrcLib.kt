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
        get() = listOf(artist, title, album).joinToString("\u0001") { it.trim().lowercase() } + "\u0001$durationSec"
}

/** Lyrics as found (or not): empty [lines] = no lyrics for this track. */
data class LyricsBody(val synced: Boolean, val lines: List<LyricLine>) {
    val found: Boolean get() = lines.isNotEmpty()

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
     * [DURATION_TOLERANCE_SEC] when the duration is known), synced first, then closest duration.
     */
    fun pickBest(results: List<Record>, durationSec: Long): LyricsBody {
        val candidates = results
            .filter { it.body.found }
            .filter { durationSec <= 0 || abs(it.duration - durationSec) <= DURATION_TOLERANCE_SEC }
        val best = candidates.minWithOrNull(
            compareBy<Record> { if (it.body.synced) 0 else 1 }
                .thenBy { if (durationSec > 0) abs(it.duration - durationSec) else 0.0 },
        )
        return best?.body ?: LyricsBody.NONE
    }

    /** Whole seconds for LRCLIB's `duration` parameter. */
    fun durationSec(durationMs: Long): Long = if (durationMs <= 0) 0 else (durationMs / 1000.0).roundToLong()

    private fun record(map: Map<*, *>): Record = Record(
        duration = (map["duration"] as? Double) ?: 0.0,
        instrumental = map["instrumental"] == true,
        syncedLyrics = map["syncedLyrics"] as? String,
        plainLyrics = map["plainLyrics"] as? String,
    )

    private fun enc(s: String): String = URLEncoder.encode(s.trim(), "UTF-8").replace("+", "%20")
}
