package com.havi.musiclink.core.tempo

import com.havi.musiclink.core.lyrics.MiniJson
import java.net.URLEncoder
import kotlin.math.abs

// Pure Kotlin (no android.*): unit-tested on the JVM.

/**
 * Song tempos from Deezer's public API (no key, no login): search by title and artist, then the
 * track's `bpm` (beats per minute; 0 when Deezer doesn't know it).
 */
object Deezer {
    const val BASE = "https://api.deezer.com"

    /** Results whose length differs from the player's by more than this are other versions. */
    const val DURATION_TOLERANCE_SEC = 4

    /** Plausible tempos; anything else is treated as unknown. */
    val BPM_RANGE = 40.0..250.0

    data class Hit(val id: Long, val title: String, val artist: String, val durationSec: Int)

    fun searchUrl(title: String, artist: String): String =
        "$BASE/search?limit=15&q=" + enc("artist:\"${quoteSafe(artist)}\" track:\"${quoteSafe(title)}\"")

    /** A looser search (plain words) for when the exact one finds nothing. */
    fun looseSearchUrl(title: String, artist: String): String = "$BASE/search?limit=15&q=" + enc("${clean(title)} $artist")

    fun trackUrl(id: Long): String = "$BASE/track/$id"

    fun parseSearch(json: String): List<Hit> {
        val root = parse(json) as? Map<*, *> ?: return emptyList()
        val data = root["data"] as? List<*> ?: return emptyList()
        return data.mapNotNull { item ->
            val m = item as? Map<*, *> ?: return@mapNotNull null
            val id = (m["id"] as? Double)?.toLong() ?: return@mapNotNull null
            val title = m["title"] as? String ?: return@mapNotNull null
            val artist = (m["artist"] as? Map<*, *>)?.get("name") as? String ?: ""
            val duration = (m["duration"] as? Double)?.toInt() ?: 0
            Hit(id, title, artist, duration)
        }
    }

    /**
     * True for Deezer's error answers (HTTP 200 with `{"error": …}`, e.g. code 4 "quota exceeded"):
     * the lookup failed, which is not the same as "no tempo" and mustn't be remembered as one.
     */
    fun isError(json: String): Boolean = (parse(json) as? Map<*, *>)?.containsKey("error") ?: true

    /** The track's tempo, or null when Deezer has none (0, missing, an error answer, implausible). */
    fun parseBpm(json: String): Double? {
        val root = parse(json) as? Map<*, *> ?: return null
        val bpm = root["bpm"] as? Double ?: return null
        return bpm.takeIf { it in BPM_RANGE }
    }

    /**
     * The hits worth asking for a tempo, best first: the same title (ignoring "feat."/"remaster"
     * extras, case and punctuation), the same artist, a length within [DURATION_TOLERANCE_SEC]
     * (when known). Hits with another title are dropped.
     */
    fun rank(hits: List<Hit>, title: String, artist: String, durationSec: Long): List<Hit> {
        val wantTitle = clean(title)
        val wantArtist = clean(artist)
        return hits
            .filter { clean(it.title) == wantTitle }
            .filter { durationSec <= 0 || it.durationSec <= 0 || abs(it.durationSec - durationSec) <= DURATION_TOLERANCE_SEC }
            .sortedWith(
                compareByDescending<Hit> { artistMatches(it.artist, wantArtist) }
                    .thenBy { if (durationSec > 0 && it.durationSec > 0) abs(it.durationSec - durationSec) else 99 },
            )
    }

    private fun artistMatches(found: String, wanted: String): Boolean {
        val f = clean(found)
        return f.isNotEmpty() && wanted.isNotEmpty() && (f == wanted || wanted.contains(f) || f.contains(wanted))
    }

    /** Lower case, without "(feat. …)", "[…]", " - Remastered …" and punctuation. */
    fun clean(text: String): String {
        var s = text.lowercase()
        s = s.replace(Regex("""\s*[(\[][^)\]]*[)\]]"""), " ")
        s = s.replace(Regex("""\s+-\s+.*(remaster|version|edit|mix|live|mono|stereo).*$"""), " ")
        s = s.replace(Regex("""\b(feat|ft)\.?\s.*$"""), " ")
        s = s.replace(Regex("""[^\p{L}\p{N}]+"""), " ")
        return s.trim()
    }

    /** Null for anything that isn't JSON (an error page, a cut-off answer). */
    private fun parse(json: String): Any? = try {
        MiniJson.parse(json)
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IndexOutOfBoundsException) {
        null
    }

    private fun quoteSafe(s: String): String = s.replace("\"", " ")

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
}
