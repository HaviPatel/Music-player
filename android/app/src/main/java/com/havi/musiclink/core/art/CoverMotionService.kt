package com.havi.musiclink.core.art

import android.content.Context
import com.havi.musiclink.core.CoreLog
import com.havi.musiclink.core.art.CoverMotionAi.Service
import com.havi.musiclink.core.lyrics.LyricsAiClient
import com.havi.musiclink.core.model.CoverMotionStatus
import com.havi.musiclink.core.protocol.CoverMotionFrames
import com.havi.musiclink.core.protocol.MotionRegion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Living covers (PROTOCOL §18), phone side: which parts of a cover move and how. A vision model
 * names the parts: Nemotron 3.5 Super VL with the user's AI lyrics key, or Gemini Flash with their
 * Google key when that one is busy, unset or has used today's allowance ([CoverMotionBudget]). The
 * phone then traces each part's pixels on the cover ([CoverMotion.regions]) and packs them into a
 * COVER_MOTION frame. With no AI to ask, the phone's own careful guess ([CoverMotion.fallback]).
 *
 * Nothing is drawn or generated: the display moves the cover's own pixels. Each AI answer is saved
 * for good per cover (by the CRC of the image the display shows), so a cover is only ever sent
 * once; only the cover now playing is asked about. Keys never go in the log.
 */
internal class CoverMotionService(
    context: Context,
    private val log: CoreLog,
    private val aiKey: StateFlow<String>,
    private val geminiKey: StateFlow<String>,
    private val aiFree: () -> Boolean,
    /** Ask Gemini before the AI lyrics key's service (when a Google key is saved). */
    private val geminiFirst: () -> Boolean = { false },
    private val transport: LyricsAiClient.Transport = LyricsAiClient.UrlTransport(),
) {
    private val dir = File(context.applicationContext.filesDir, "cover-motion")
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val budget = CoverMotionBudget({ prefs.getString(it, null) }, { k, v -> prefs.edit().putString(k, v).apply() })
    private val oneAtATime = Mutex()

    /** Covers worked out in this run (AI answers and phone guesses alike), by CRC. */
    private val memory = object : LinkedHashMap<Long, Worked>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Worked>?): Boolean = size > MEMORY_ENTRIES
    }

    private class Worked(val parts: List<CoverMotion.Part>, val regions: List<MotionRegion>, val status: CoverMotionStatus)

    /** What the AI (or the phone) picked on a cover: its [parts] (the boxes) and the moving pixels. */
    class Picked(val parts: List<CoverMotion.Part>, val regions: List<MotionRegion>)

    /** The covers last worked out for the display and for the phone (Ask Again forgets them). */
    @Volatile private var lastDisplayCrc: Long? = null

    private val _status = MutableStateFlow(CoverMotionStatus())
    val status: StateFlow<CoverMotionStatus> = _status.asStateFlow()

    /** The COVER_MOTION frame for [art] (shown for [trackId]), or null when nothing should move. */
    suspend fun frameFor(trackId: Long, art: EncodedArt): ByteArray? = withContext(Dispatchers.IO) {
        val worked = oneAtATime.withLock { synchronized(memory) { memory[art.crc32] } ?: work(art) }
        _status.value = worked.status
        lastDisplayCrc = art.crc32
        if (worked.regions.isEmpty()) null else CoverMotionFrames.encode(trackId, art.crc32, art.width, worked.regions)
    }

    /** The moving parts of [art] for the phone's own cover (no display needed); empty: it stays still. */
    suspend fun pickedFor(art: EncodedArt): Picked = withContext(Dispatchers.IO) {
        val worked = oneAtATime.withLock { synchronized(memory) { memory[art.crc32] } ?: work(art) }
        _status.value = worked.status
        Picked(worked.parts, worked.regions)
    }

    /**
     * Ask Again: drops the saved answers for the phone's cover [phoneCrc] and the display's last
     * cover, so the next look asks the AI afresh (in the order the user picked).
     */
    suspend fun forget(phoneCrc: Long?) = withContext(Dispatchers.IO) {
        oneAtATime.withLock {
            for (crc in listOfNotNull(phoneCrc, lastDisplayCrc)) {
                synchronized(memory) { memory.remove(crc) }
                fileFor(crc).delete()
            }
        }
        log.i(TAG, "Moving parts forgotten for the cover now playing: asking again")
    }

    private fun work(art: EncodedArt): Worked {
        val n = art.width
        if (n != art.height || n <= 0) return Worked(emptyList(), emptyList(), CoverMotionStatus(CoverMotionStatus.Source.PHONE))
        val pixels = IntArray(n * n)
        art.preview.getPixels(pixels, 0, n, 0, 0, n, n)

        val saved = load(art.crc32)?.takeIf { it.n == n }
        val (parts, status) = when {
            saved != null -> saved.parts to CoverMotionStatus(CoverMotionStatus.Source.SAVED, service = saved.source)
            else -> askAi(art, n)?.let { answer ->
                save(art.crc32, answer)
                answer.parts to CoverMotionStatus(CoverMotionStatus.Source.AI, service = answer.source)
            } ?: (CoverMotion.fallback(pixels, n) to CoverMotionStatus(CoverMotionStatus.Source.PHONE))
        }
        val regions = CoverMotion.regions(pixels, n, parts)
        val worked = Worked(parts, regions, status.copy(parts = regions.size))
        // A phone guess is kept for this run only, so an AI can be asked about the cover another day.
        synchronized(memory) { memory[art.crc32] = worked }
        return worked
    }

    /** The first AI answer (the AI lyrics key's service and Gemini, in the order the user picked); null to let the phone guess. */
    private fun askAi(art: EncodedArt, n: Int): CoverMotionFile.Saved? {
        val free = aiFree()
        val lyricsTry = Service.forLyricsKey(aiKey.value)?.let { it to aiKey.value }
        val geminiTry = geminiKey.value.takeIf(CoverMotionAi::looksLikeGeminiKey)?.let { Service.GEMINI to it }
        val tries = if (geminiFirst()) listOfNotNull(geminiTry, lyricsTry) else listOfNotNull(lyricsTry, geminiTry)
        for ((service, key) in tries) {
            val limits = CoverMotionBudget.limitsFor(service, free)
            if (!budget.canAsk(service, limits)) {
                log.d(TAG, "${service.label} not asked (today: ${budget.usedToday(service, limits)} of ${limits.perDay}, or resting)")
                continue
            }
            budget.spend(service, limits)
            when (val outcome = CoverMotionAi.ask(transport, service, key, free, art.bytes, n)) {
                is CoverMotionAi.Outcome.Done -> {
                    // Where each part is (its box on the $n px cover), so a part that lands in the wrong place shows in the log.
                    val what = outcome.parts.joinToString { "${if (it.still) "still" else it.rule.word} ${it.what} at ${it.x0},${it.y0}-${it.x1},${it.y1}".trim() }.ifEmpty { "nothing" }
                    log.i(TAG, "${outcome.model} in ${outcome.millis} ms: $what")
                    return CoverMotionFile.Saved(n, service.label, outcome.parts)
                }
                is CoverMotionAi.Outcome.Failed -> {
                    log.w(TAG, "${service.label} couldn't pick the moving parts (${outcome.why})")
                    budget.pause(service, limits, if (outcome.busy) BUSY_PAUSE_MS else REFUSED_PAUSE_MS)
                }
            }
        }
        return null
    }

    private fun fileFor(crc: Long) = File(dir, "%08x.txt".format(crc))

    private fun load(crc: Long): CoverMotionFile.Saved? = try {
        fileFor(crc).takeIf { it.isFile }?.readLines(Charsets.UTF_8)?.let(CoverMotionFile::decode)
    } catch (e: IOException) {
        null
    }

    private fun save(crc: Long, saved: CoverMotionFile.Saved) {
        try {
            dir.mkdirs()
            fileFor(crc).writeText(CoverMotionFile.encode(saved).joinToString("\n"), Charsets.UTF_8)
        } catch (e: IOException) {
            log.w(TAG, "Couldn't save the cover's moving parts", e)
        }
    }

    private companion object {
        const val TAG = "CoverMotion"
        const val PREFS = "cover_motion"
        const val MEMORY_ENTRIES = 64
        const val BUSY_PAUSE_MS = 5 * 60_000L
        const val REFUSED_PAUSE_MS = 60 * 60_000L
    }
}
