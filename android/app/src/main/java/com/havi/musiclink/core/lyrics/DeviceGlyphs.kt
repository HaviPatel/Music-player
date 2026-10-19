package com.havi.musiclink.core.lyrics

import com.havi.musiclink.core.protocol.LyricLine
import java.text.Normalizer

// Pure Kotlin (no android.*): unit-tested on the JVM.

/**
 * What the ESP32 can draw in lyrics: the glyphs of the firmware's InterSemiBold20 / InterRegular16
 * fonts (firmware/MusicLink/src/ui/InterFonts.h; the poster's big bold sizes fall back to
 * SemiBold20 for rows they can't show). The firmware draws anything else as '?', so the phone
 * maps such characters to ASCII when it can (é stays, ﬁ → fi, ā → a) and drops the rest.
 */
object DeviceGlyphs {
    /** If more than this share of a song's letters can't be drawn, it's sent as "no lyrics". */
    const val MAX_DROPPED_LETTERS = 0.30

    // Code point ranges of InterSemiBold20 (generated from the VLW header), inclusive.
    private val RANGES = intArrayOf(
        0x0021, 0x007E, 0x00A1, 0x00AC, 0x00AE, 0x0148, 0x014A, 0x017F, 0x0218, 0x021B,
        0x0386, 0x0386, 0x0388, 0x038A, 0x038C, 0x038C, 0x038E, 0x03A1, 0x03A3, 0x03CE,
        0x0400, 0x045F, 0x0490, 0x0491, 0x2013, 0x2014, 0x2018, 0x201A, 0x201C, 0x201E,
        0x2020, 0x2020, 0x2022, 0x2022, 0x2026, 0x2026, 0x2030, 0x2030, 0x2039, 0x203A,
        0x20AC, 0x20AC, 0x2122, 0x2122, 0x2212, 0x2212, 0x266A, 0x266A,
    )

    /** Characters the firmware itself maps to a space or '-' before drawing. */
    private val FIRMWARE_MAPPED = setOf(0x20, 0xA0, 0x2007, 0x2008, 0x2009, 0x202F, 0x2010, 0x2011, 0x2012, 0x2015)

    fun drawable(cp: Int): Boolean {
        if (cp in FIRMWARE_MAPPED) return true
        var i = 0
        while (i < RANGES.size) {
            if (cp < RANGES[i]) return false
            if (cp <= RANGES[i + 1]) return true
            i += 2
        }
        return false
    }

    class Cleaned(val text: String, val letters: Int, val droppedLetters: Int)

    /** [text] with every character drawable: kept, folded to ASCII-ish, or dropped. */
    fun clean(text: String): Cleaned {
        val out = StringBuilder(text.length)
        var letters = 0
        var dropped = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            val letter = Character.isLetter(cp)
            if (letter) letters++
            when {
                drawable(cp) -> out.appendCodePoint(cp)
                Character.isWhitespace(cp) -> out.append(' ')
                else -> {
                    val folded = fold(cp)
                    if (folded != null) {
                        out.append(folded)
                    } else if (letter) {
                        dropped++
                    }
                }
            }
        }
        val tidy = out.toString().replace(MULTI_SPACE, " ").trim()
        return Cleaned(tidy, letters, dropped)
    }

    /**
     * Every line made drawable; [LyricsBody.NONE] when more than [MAX_DROPPED_LETTERS] of the
     * letters would be lost (e.g. Urdu that couldn't be romanized): better "No lyrics" than holes.
     */
    fun fit(body: LyricsBody): LyricsBody {
        if (!body.found) return body
        var letters = 0
        var dropped = 0
        val lines = body.lines.map { line ->
            val cleaned = clean(line.text)
            letters += cleaned.letters
            dropped += cleaned.droppedLetters
            LyricLine(line.startMs, cleaned.text)
        }
        if (letters > 0 && dropped > MAX_DROPPED_LETTERS * letters) return LyricsBody.NONE
        return body.copy(lines = lines)
    }

    /** ASCII-ish replacement for one character (compatibility decomposition minus accents), or null. */
    internal fun fold(cp: Int): String? {
        val decomposed = Normalizer.normalize(String(Character.toChars(cp)), Normalizer.Form.NFKD)
        val sb = StringBuilder()
        var i = 0
        while (i < decomposed.length) {
            val c = decomposed.codePointAt(i)
            i += Character.charCount(c)
            val type = Character.getType(c)
            if (type == Character.NON_SPACING_MARK.toInt() || type == Character.COMBINING_SPACING_MARK.toInt() ||
                type == Character.ENCLOSING_MARK.toInt()
            ) {
                continue
            }
            if (!drawable(c)) return null
            sb.appendCodePoint(c)
        }
        return sb.toString().ifEmpty { null }
    }

    private val MULTI_SPACE = Regex(" {2,}")
}
