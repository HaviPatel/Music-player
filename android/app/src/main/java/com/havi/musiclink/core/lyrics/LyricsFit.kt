package com.havi.musiclink.core.lyrics

import com.havi.musiclink.core.protocol.LyricLine
import kotlin.math.abs
import kotlin.math.roundToLong

// Pure Kotlin (no android.*): unit-tested on the JVM.

/**
 * Fits synced lyrics timed for one recording to the song that actually plays (docs/LYRICS-SYNC.md).
 *
 * LRCLIB often only has lyrics for another version of a song (the single instead of the album
 * cut, a sped-up edit, a version with a longer ending). Those lyrics are kept, never dropped, and
 * their line times are fitted to the playing song's length:
 *
 * - within [CLOSE_SEC]: as they are (the same recording);
 * - a sped-up or slowed version ([isSpeedEdit] on either title): every time scaled by the length
 *   ratio, which is exact for a speed change;
 * - a playing song that's shorter, where the last lines would land after its end: scaled to fit
 *   (the other version stretches the whole song, or the lines would never show);
 * - otherwise as they are: the extra time is usually an intro or ending that the other version
 *   doesn't have, and the per-song nudge ([LyricsNudge]) moves everything by the rest.
 *
 * Unsynced lyrics have no times and are never touched.
 */
object LyricsFit {
    /** Versions this close (seconds) are the same recording. */
    const val CLOSE_SEC = 2.0

    /** The last line should start at least this long before the song ends, or the lyrics get scaled. */
    const val END_ROOM_MS = 3_000L

    /** How lyrics are moved onto the playing song. */
    sealed interface Plan {
        data object AsIs : Plan

        /** Every time multiplied by [factor] (playing length / lyrics' length). */
        data class Scale(val factor: Double, val why: String) : Plan
    }

    /**
     * What to do with [body] timed for a recording of [recordSec] when the song playing is
     * [trackSec] long. [titles]: the playing song's title and the lyrics' own title, for spotting
     * sped-up / slowed versions.
     */
    fun plan(body: LyricsBody, recordSec: Double, trackSec: Double, titles: List<String?> = emptyList()): Plan {
        if (!body.synced || !body.found || recordSec <= 0 || trackSec <= 0) return Plan.AsIs
        if (abs(trackSec - recordSec) <= CLOSE_SEC) return Plan.AsIs
        val factor = trackSec / recordSec
        if (titles.any { it != null && isSpeedEdit(it) }) return Plan.Scale(factor, "speed")
        if (trackSec < recordSec) {
            val last = body.lines.lastOrNull { it.text.isNotBlank() && it.startMs != LyricLine.UNSYNCED }?.startMs ?: return Plan.AsIs
            if (last > (trackSec * 1000).roundToLong() - END_ROOM_MS) return Plan.Scale(factor, "overrun")
        }
        return Plan.AsIs
    }

    /** [body] with [plan] applied to its line times (unsynced lines and order kept). */
    fun apply(body: LyricsBody, plan: Plan): LyricsBody = when (plan) {
        Plan.AsIs -> body
        is Plan.Scale -> body.copy(
            lines = body.lines.map { line ->
                if (line.startMs == LyricLine.UNSYNCED) line else line.copy(startMs = (line.startMs * plan.factor).roundToLong().coerceAtLeast(0))
            },
        )
    }

    /** [plan] + [apply]. */
    fun fit(body: LyricsBody, recordSec: Double, trackSec: Double, titles: List<String?> = emptyList()): LyricsBody =
        apply(body, plan(body, recordSec, trackSec, titles))

    /** A title marking a sped-up / slowed / nightcore edit (these change speed, so scaling is exact). */
    fun isSpeedEdit(title: String): Boolean = SPEED_EDIT.containsMatchIn(title)

    private val SPEED_EDIT = Regex(
        """\b(sped[\s-]*up|speed[\s-]*up|slowed|nightcore|daycore|super[\s-]*slowed)\b""",
        RegexOption.IGNORE_CASE,
    )
}

/**
 * The per-song nudge: positive moves the lyrics later (they were early), negative earlier.
 * Pure helpers; the values are kept by [LyricsService].
 */
object LyricsNudge {
    const val STEP_MS = 500
    const val MAX_MS = 15_000

    fun clamp(ms: Int): Int = ms.coerceIn(-MAX_MS, MAX_MS)

    /** [lines] moved by [nudgeMs] (unsynced lines kept; nothing before 0). */
    fun shift(lines: List<LyricLine>, nudgeMs: Int): List<LyricLine> =
        if (nudgeMs == 0) {
            lines
        } else {
            lines.map { if (it.startMs == LyricLine.UNSYNCED) it else it.copy(startMs = (it.startMs + nudgeMs).coerceAtLeast(0)) }
        }

    /** "+1.5 s", "−0.5 s", "0.0 s". */
    fun label(ms: Int): String {
        val sign = when {
            ms > 0 -> "+"
            ms < 0 -> "−"
            else -> ""
        }
        val tenths = abs(ms) / 100
        return "$sign${tenths / 10}.${tenths % 10} s"
    }
}
