package com.havi.musiclink.core.lyrics

import com.havi.musiclink.core.protocol.LineArt
import java.text.Normalizer
import kotlin.math.roundToInt

// Pure Kotlin (no android.*): unit-tested on the JVM.

/**
 * When each word of a drawn lyric line is sung (docs/WORD-TIMING.md, step 1): an estimate from
 * syllables, the song's tempo and the line's slot, sent as LINE_ART_BEGIN's `at` (§14.3), so the
 * display lights the words one by one on its own clock with nothing more sent over Bluetooth.
 */
object WordTiming {
    /** Time per syllable when the tempo is unknown. */
    const val DEFAULT_SYLLABLE_MS = 300.0
    private const val MIN_SYLLABLE_MS = 200.0
    private const val MAX_SYLLABLE_MS = 420.0
    private const val MAX_WEIGHT = 8.0

    /** The display's slot for its last line, and for a line whose next one starts at the same time (NowPlayingUI kLayout). */
    private const val LAST_LINE_MS = 4000L
    private const val SAME_TIME_MS = 1500L

    /** The words as [LineArtLayout] splits a line: spaces, tabs and no-break spaces; past 24 the rest joins the last. */
    fun words(text: String): List<String> {
        val spans = ArrayList<IntArray>()
        var i = 0
        while (i < text.length) {
            while (i < text.length && isSpace(text[i])) i++
            if (i >= text.length) break
            var j = i
            while (j < text.length && !isSpace(text[j])) j++
            if (spans.size == LineArtLayout.MAX_WORDS) spans.last()[1] = j else spans += intArrayOf(i, j)
            i = j
        }
        return spans.map { text.substring(it[0], it[1]) }
    }

    /** Rough sung syllables in [word] (at least 1, letterless words 0.5). */
    fun syllables(word: String): Double {
        val latin = StringBuilder()
        var other = 0.0
        var digits = 0
        var accentedEnd = false // "café": a final e with an accent is sung
        val plain = Normalizer.normalize(word, Normalizer.Form.NFD)
        var i = 0
        while (i < plain.length) {
            val cp = plain.codePointAt(i)
            i += Character.charCount(cp)
            when {
                Character.getType(cp) == Character.NON_SPACING_MARK.toInt() ||
                    Character.getType(cp) == Character.COMBINING_SPACING_MARK.toInt() -> accentedEnd = latin.isNotEmpty()
                cp < 0x250 && Character.isLetter(cp) -> {
                    latin.append(Character.toLowerCase(cp.toChar()))
                    accentedEnd = false
                }
                Character.isDigit(cp) -> digits++
                isCjk(cp) -> other += 1.0
                Character.isLetter(cp) -> other += 0.7
                cp == '\''.code || cp == '’'.code -> latin.append('\'')
            }
        }
        val total = latinSyllables(latin.toString(), accentedEnd) + other + digits
        return when {
            total <= 0.0 -> 0.5
            else -> total.coerceIn(1.0, MAX_WEIGHT)
        }
    }

    private fun latinSyllables(raw: String, accentedEnd: Boolean): Double {
        val w = raw.replace("'", "")
        if (w.isEmpty()) return 0.0
        fun vowel(k: Int) = w[k] in "aeiou" || (w[k] == 'y' && k > 0)
        var groups = 0
        var k = 0
        while (k < w.length) {
            if (vowel(k)) {
                groups++
                while (k < w.length && vowel(k)) k++
            } else {
                k++
            }
        }
        if (groups > 1) {
            val n = w.length
            val silentE = !accentedEnd && w.endsWith("e") && !w.endsWith("le") && !w.endsWith("ee") && n >= 3 && !vowel(n - 2)
            val silentLe = w.endsWith("le") && n >= 3 && vowel(n - 3) // "smile", "whole"
            val silentEd = w.endsWith("ed") && n >= 4 && w[n - 3] !in "td" && !vowel(n - 3)
            val silentEs = w.endsWith("es") && n >= 4 && !vowel(n - 3) &&
                w[n - 3] !in "sxz" && !w.endsWith("ches") && !w.endsWith("shes") && !w.endsWith("ges") && !w.endsWith("ces")
            if (silentE || silentLe || silentEd || silentEs) groups--
        }
        return groups.coerceAtLeast(1).toDouble()
    }

    private fun isCjk(cp: Int) = cp in 0x3040..0x30FF || cp in 0x3400..0x9FFF || cp in 0xAC00..0xD7AF || cp in 0xF900..0xFAFF

    private fun isSpace(c: Char) = c == ' ' || c == '\u00A0' || c == '\t'

    /** Half a beat at [bpm] (folded into 70–160 BPM), clamped to 200–420 ms; [DEFAULT_SYLLABLE_MS] when unknown. */
    fun syllableMs(bpm: Double): Double {
        if (!(bpm > 0) || bpm.isInfinite()) return DEFAULT_SYLLABLE_MS
        var b = bpm
        while (b > 160.0) b /= 2
        while (b < 70.0) b *= 2
        return (60_000.0 / b / 2).coerceIn(MIN_SYLLABLE_MS, MAX_SYLLABLE_MS)
    }

    /**
     * Each word's sing time in 1/1000 of [slotMs] (the line's start to the next line's start), the
     * first at 0, in order, never past 900. [synced] false (no real line times): spread over 90% of
     * the slot by syllables.
     */
    fun at(words: List<String>, slotMs: Long, bpm: Double, synced: Boolean = true): IntArray {
        val n = words.size
        if (n == 0) return IntArray(0)
        val weights = DoubleArray(n) { syllables(words[it]) }
        weights[n - 1] += 1.0 // the last word is held
        val total = weights.sum()
        val slot = slotMs.coerceAtLeast(1).toDouble()
        val sungMs = if (synced) minOf(0.9 * slot, 1.3 * total * syllableMs(bpm)) else 0.9 * slot
        val out = IntArray(n)
        var acc = 0.0
        for (k in 0 until n) {
            out[k] = (sungMs * acc / total / slot * 1000).roundToInt().coerceIn(0, 900)
            acc += weights[k]
        }
        for (k in 1 until n) if (out[k] < out[k - 1]) out[k] = out[k - 1]
        return out
    }

    /**
     * Line [index]'s slot as the display works it out (NowPlayingUI kStart/kLayout): from its start
     * to the next line's ([LAST_LINE_MS] after the last; [SAME_TIME_MS] when both start together).
     * Unsynced lines split the song (or 4 s a line) evenly. [startMs] is every sent line's start.
     */
    fun slotMs(startMs: List<Long>, index: Int, synced: Boolean, durationMs: Long): Long {
        val count = startMs.size
        if (index !in 0 until count) return LAST_LINE_MS
        fun start(i: Int): Long {
            if (synced) return startMs[i]
            val dur = if (durationMs > 0) durationMs else count * 4000L
            return dur * i / count
        }
        val t0 = start(index)
        var t1 = if (index + 1 < count) start(index + 1) else t0 + LAST_LINE_MS
        if (t1 <= t0) t1 = t0 + SAME_TIME_MS
        return t1 - t0
    }

    /**
     * [art] with each word's `at` from [at], when the painter split [text] into the same words;
     * otherwise [art] as it was (its own byte-length times).
     */
    fun retime(art: LineArt, text: String, slotMs: Long, bpm: Double, synced: Boolean): LineArt {
        val ws = words(text)
        if (ws.size != art.words.size) return art
        val times = at(ws, slotMs, bpm, synced)
        val words = art.words.mapIndexed { k, w -> w.copy(at = times[k]) }
        return LineArt(art.trackId, art.index, art.textCrc, art.width, art.height, art.bpp, words, art.pixels)
    }
}
