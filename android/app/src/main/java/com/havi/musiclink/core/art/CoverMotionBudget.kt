package com.havi.musiclink.core.art

import com.havi.musiclink.core.art.CoverMotionAi.Service
import com.havi.musiclink.core.protocol.MotionRule
import java.time.Instant
import java.time.ZoneId

// Plain JVM (no android.*): tests keep the counts in a map and pass their own clock.

/**
 * How often covers may be sent to each AI service, so the free daily allowances aren't used up
 * (OpenRouter's free models share one allowance with AI lyrics) and a refusal isn't asked again
 * straight away. Counts are kept per service per day, in the service's own day: Google's resets at
 * midnight Pacific time, the others at midnight UTC.
 */
class CoverMotionBudget(
    private val read: (String) -> String?,
    private val write: (String, String) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) {
    class Limits(val perDay: Int, val minGapMs: Long, val zone: ZoneId)

    /** Whether [service] may be asked now. */
    fun canAsk(service: Service, limits: Limits): Boolean {
        val s = state(service, limits)
        val t = now()
        return s.count < limits.perDay && t >= s.pausedUntil && t - s.lastAt >= limits.minGapMs
    }

    /** Requests [service] already took today, against its [Limits.perDay]. */
    fun usedToday(service: Service, limits: Limits): Int = state(service, limits).count

    /** Counts one request to [service]. */
    fun spend(service: Service, limits: Limits) {
        val s = state(service, limits)
        save(service, s.copy(count = s.count + 1, lastAt = now()))
    }

    /** Leaves [service] alone for [ms] (it refused or was unreachable). */
    fun pause(service: Service, limits: Limits, ms: Long) {
        val s = state(service, limits)
        save(service, s.copy(pausedUntil = maxOf(s.pausedUntil, now() + ms)))
    }

    private data class State(val day: String, val count: Int, val lastAt: Long, val pausedUntil: Long)

    private fun dayOf(zone: ZoneId): String = Instant.ofEpochMilli(now()).atZone(zone).toLocalDate().toString()

    private fun state(service: Service, limits: Limits): State {
        val today = dayOf(limits.zone)
        val f = read(service.name)?.split('|')
        val s = if (f != null && f.size == 4) {
            State(f[0], f[1].toIntOrNull() ?: 0, f[2].toLongOrNull() ?: 0, f[3].toLongOrNull() ?: 0)
        } else {
            State(today, 0, 0, 0)
        }
        return if (s.day == today) s else s.copy(day = today, count = 0)
    }

    private fun save(service: Service, s: State) {
        write(service.name, "${s.day}|${s.count}|${s.lastAt}|${s.pausedUntil}")
    }

    companion object {
        private val UTC = ZoneId.of("UTC")
        private val PACIFIC = ZoneId.of("America/Los_Angeles")

        /**
         * OpenRouter's free models allow 50 requests a day in all (more with credit) and AI lyrics
         * use the same allowance, so covers take at most half. The paid models and NVIDIA have no
         * daily allowance; the cap only stops a runaway. Gemini's free tier has a per-model daily
         * and per-minute limit (Google AI Studio shows the numbers): this stays well under it.
         */
        fun limitsFor(service: Service, free: Boolean): Limits = when (service) {
            Service.OPENROUTER -> if (free) Limits(25, 4_000, UTC) else Limits(500, 2_000, UTC)
            Service.NVIDIA -> Limits(500, 2_000, UTC)
            Service.GEMINI -> Limits(100, 7_000, PACIFIC)
        }
    }
}

/**
 * The saved answer for one cover: which parts move (as the model gave them, tightened again from
 * the cover each time, which is quick). One small text file per cover, named by its CRC.
 */
object CoverMotionFile {
    private const val HEADER = "cover-motion"
    private const val STILL_WORD = "still"

    /** [source]: which service answered ("Super VL 3.5", "Gemini"), for Settings. */
    class Saved(val n: Int, val source: String, val parts: List<CoverMotion.Part>)

    fun encode(saved: Saved): List<String> = buildList {
        add("$HEADER ${CoverMotionAi.PROMPT_VERSION} ${saved.n} ${saved.source.replace('\n', ' ')}")
        for (p in saved.parts) {
            add("${if (p.still) STILL_WORD else p.rule.word} ${p.x0} ${p.y0} ${p.x1} ${p.y1} ${p.speed} ${p.amount} ${p.what.replace('\n', ' ')}")
        }
    }

    /** Null: not a saved answer, or one from an older prompt (ask again). */
    fun decode(lines: List<String>): Saved? {
        val head = lines.firstOrNull()?.split(' ', limit = 4) ?: return null
        if (head.size < 3 || head[0] != HEADER || head[1].toIntOrNull() != CoverMotionAi.PROMPT_VERSION) return null
        val n = head[2].toIntOrNull() ?: return null
        val parts = lines.drop(1).filter { it.isNotBlank() }.map { line ->
            val f = line.split(' ', limit = 8)
            if (f.size < 7) return null
            val still = f[0] == STILL_WORD
            val rule = if (still) MotionRule.PULSE else MotionRule.ofWord(f[0]) ?: return null
            val v = f.subList(1, 7).map { it.toIntOrNull() ?: return null }
            CoverMotion.Part(rule, v[0], v[1], v[2], v[3], v[4], v[5], f.getOrElse(7) { "" }, still)
        }
        return Saved(n, head.getOrElse(3) { "" }, parts)
    }
}
