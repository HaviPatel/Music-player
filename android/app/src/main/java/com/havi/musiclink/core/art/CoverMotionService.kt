package com.havi.musiclink.core.art

import android.os.SystemClock
import com.havi.musiclink.core.CoreLog
import com.havi.musiclink.core.lyrics.LyricsAiClient
import com.havi.musiclink.core.protocol.CoverMotionFrames
import com.havi.musiclink.core.protocol.MotionRegion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Living covers (PROTOCOL §18), phone side: which parts of a cover move and how. Nemotron's vision
 * model ([CoverMotionAi]) names the parts with the user's own key; the phone then traces each part's
 * pixels on the cover ([CoverMotion.regions]) and packs them into a COVER_MOTION frame. Without a key,
 * or when the model can't be reached, the phone's own guess ([CoverMotion.fallback]) is used.
 *
 * Nothing is drawn or generated: the display moves the cover's own pixels. Answers are kept per
 * cover (by CRC) so a cover is only asked about once. The key never goes in the log.
 */
internal class CoverMotionService(
    private val log: CoreLog,
    private val aiKey: StateFlow<String>,
    private val aiFree: () -> Boolean,
    private val transport: LyricsAiClient.Transport = LyricsAiClient.UrlTransport(),
) {
    private val oneAtATime = Mutex()
    private val cache = object : LinkedHashMap<Long, List<MotionRegion>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, List<MotionRegion>>?): Boolean =
            size > CACHE_ENTRIES
    }

    /** After a refusal or no answer, the AI is left alone until then (the phone guesses meanwhile). */
    @Volatile
    private var aiPausedUntil = 0L

    /** The COVER_MOTION frame for [art] (shown for [trackId]), or null when nothing should move. */
    suspend fun frameFor(trackId: Long, art: EncodedArt): ByteArray? = withContext(Dispatchers.IO) {
        val regions = oneAtATime.withLock { synchronized(cache) { cache[art.crc32] } ?: work(art) }
        if (regions.isEmpty()) null else CoverMotionFrames.encode(trackId, art.crc32, art.width, regions)
    }

    private fun work(art: EncodedArt): List<MotionRegion> {
        val n = art.width
        if (n != art.height || n <= 0) return emptyList()
        val pixels = IntArray(n * n)
        art.preview.getPixels(pixels, 0, n, 0, 0, n, n)

        val parts = askAi(art, n) ?: CoverMotion.fallback(pixels, n).also {
            if (it.isNotEmpty()) log.i(TAG, "Phone's guess: ${it.joinToString { p -> p.rule.word }}")
        }
        val regions = CoverMotion.regions(pixels, n, parts)
        synchronized(cache) { cache[art.crc32] = regions }
        return regions
    }

    /** The model's parts, or null to let the phone guess (no key, paused, or it failed). */
    private fun askAi(art: EncodedArt, n: Int): List<CoverMotion.Part>? {
        val key = aiKey.value
        if (key.isBlank()) return null
        if (SystemClock.elapsedRealtime() < aiPausedUntil) return null
        return when (val outcome = CoverMotionAi.ask(transport, key, aiFree(), art.bytes, n)) {
            is CoverMotionAi.Outcome.Done -> {
                val what = outcome.parts.joinToString { "${it.rule.word} ${it.what}".trim() }.ifEmpty { "nothing" }
                log.i(TAG, "${outcome.model} in ${outcome.millis} ms: $what")
                outcome.parts
            }
            is CoverMotionAi.Outcome.Failed -> {
                log.w(TAG, "Nemotron couldn't pick the moving parts (${outcome.why}); the phone guesses")
                aiPausedUntil = SystemClock.elapsedRealtime() + if (outcome.retryLater) SHORT_PAUSE_MS else LONG_PAUSE_MS
                null
            }
        }
    }

    private companion object {
        const val TAG = "CoverMotion"
        const val CACHE_ENTRIES = 64
        const val SHORT_PAUSE_MS = 2 * 60_000L
        const val LONG_PAUSE_MS = 30 * 60_000L
    }
}
