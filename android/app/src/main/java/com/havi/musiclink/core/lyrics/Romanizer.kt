package com.havi.musiclink.core.lyrics

import com.havi.musiclink.core.protocol.LyricLine
import java.text.Normalizer

// Pure Kotlin (no android.*): unit-tested on the JVM with a fake [Transliteration].

/** Converts text in [Script] to Latin letters (diacritics allowed); null when not possible here. */
fun interface Transliteration {
    fun toLatin(text: String, script: Script): String?
}

/**
 * Makes lyrics the ESP32 can draw: Devanagari (Hindi) and Arabic-script (Urdu) lines are
 * romanized line by line with their timings; then [DeviceGlyphs.fit] guarantees nothing
 * undrawable is sent.
 */
object Romanizer {
    fun prepare(body: LyricsBody, transliteration: Transliteration): LyricsBody {
        if (!body.found) return body
        val script = Scripts.dominant(body.lines.map { it.text })
        val romanized = if (script == Script.DEVANAGARI || script == Script.ARABIC) {
            romanize(body, script, transliteration) ?: body
        } else {
            body
        }
        return DeviceGlyphs.fit(romanized)
    }

    /** Lines with non-Latin letters transliterated (others, e.g. English lines, kept); null if unavailable. */
    fun romanize(body: LyricsBody, script: Script, transliteration: Transliteration): LyricsBody? {
        val lines = body.lines.map { line ->
            val lineScript = Scripts.dominant(line.text)
            if (lineScript == Script.LATIN || lineScript == Script.NONE) {
                line
            } else {
                // Each line by its own script (a Hindi song can have Urdu lines, and the other way round).
                val from = if (lineScript == Script.DEVANAGARI || lineScript == Script.ARABIC) lineScript else script
                val latin = transliteration.toLatin(line.text, from) ?: return null
                LyricLine(line.startMs, if (from == Script.DEVANAGARI) hinglish(latin) else latin)
            }
        }
        return body.copy(lines = lines, converted = true)
    }

    /**
     * Romanized Hindi (ICU "Devanagari-Latin", e.g. "tū mērī dila") → everyday Hinglish
     * ("tu meri dil"): nasal marks become "n", the inherent final schwa is dropped, accents are
     * removed and doubled vowels collapsed.
     */
    fun hinglish(latin: String): String {
        // Nasal marks (anusvara ṁ, candrabindu m̐) read as "n" in Hinglish: maiṁ → main, haiṁ → hain.
        val nasal = latin.replace("m\u0310", "n").replace("\u1E41", "n").replace("\u1E40", "N")
        val noSchwa = FINAL_SCHWA.replace(nasal) { it.value.dropLast(1) }
        val ascii = Normalizer.normalize(noSchwa, Normalizer.Form.NFD).replace(MARKS, "")
        return DOUBLED_VOWEL.replace(ascii) { it.value.substring(0, 1) }
    }

    // A word of ≥ 3 letters ending in a plain "a" right after a consonant (not ā, which is a real vowel).
    private val FINAL_SCHWA = Regex("""(?<![\p{L}\p{M}])[\p{L}\p{M}]+[^aeiouāīūēōAEIOU\s\p{P}\p{M}]a(?![\p{L}\p{M}])""")
    private val MARKS = Regex("""\p{M}+""")
    private val DOUBLED_VOWEL = Regex("""([aiu])\1+""", RegexOption.IGNORE_CASE)
}
