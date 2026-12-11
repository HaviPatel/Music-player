package com.havi.musiclink.core.lyrics

import com.havi.musiclink.core.protocol.LyricLine
import java.text.Normalizer

// Pure Kotlin (no android.*): unit-tested on the JVM with a fake [Transliteration].

/** Converts text in [Script] to Latin letters (diacritics allowed); null when not possible here. */
fun interface Transliteration {
    fun toLatin(text: String, script: Script): String?
}

/**
 * Makes lyrics the ESP32 can draw: each line's feeling is found first, on the original words
 * ([LyricMoods]); then Devanagari (Hindi) lines are romanized with ICU + [hinglish] and Urdu lines
 * with [UrduRoman], line by line with their timings; then [DeviceGlyphs.fit] guarantees nothing
 * undrawable is sent.
 */
object Romanizer {
    fun prepare(body: LyricsBody, transliteration: Transliteration): LyricsBody {
        if (!body.found) return body
        val tagged = body.copy(lines = body.lines.map { it.copy(mood = LyricMoods.of(it.text)) })
        return DeviceGlyphs.fit(romanizeAll(tagged, transliteration))
    }

    private fun romanizeAll(body: LyricsBody, transliteration: Transliteration): LyricsBody {
        val script = Scripts.dominant(body.lines.map { it.text })
        return if (script == Script.DEVANAGARI || script == Script.ARABIC) {
            romanize(body, script, transliteration) ?: body
        } else {
            body
        }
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
                val text = if (from == Script.ARABIC) {
                    UrduRoman.romanize(line.text) // (ICU can't: Urdu doesn't write its short vowels)
                } else {
                    hinglish(transliteration.toLatin(line.text, from) ?: return null)
                }
                line.copy(text = text)
            }
        }
        return body.copy(lines = lines, converted = true)
    }

    /**
     * Romanized Hindi (ICU "Devanagari-Latin", e.g. "tū mērī dila rāta camakatī") → everyday Hinglish
     * ("tu meri dil raat chamakti"), the way people type it:
     *  * long vowels kept: ā → "aa", ū → "oo" inside a word ("raat", "toota"), "a"/"u" at its end
     *    ("tera", "aansu"); ī ē ō → i e o;
     *  * च → "ch", छ → "chh"; ग़ → "gh", ख़ → "kh", ड़ → "d", ट ड → t d, श ष → sh;
     *  * silent a's dropped the way Hindi speakers do: the last one of a word ("dila" → "dil") and,
     *    right to left, any between a vowel+consonant and consonant+vowel ("camakatī" → "chamakti");
     *  * nasal marks → n, and the commonest words in their usual spelling (mein, main, hain, hoon).
     */
    fun hinglish(latin: String): String =
        WORD.replace(Normalizer.normalize(latin, Normalizer.Form.NFC)) { hinglishWord(it.value) }

    private fun hinglishWord(word: String): String {
        COMMON[word]?.let { return it }
        var u = units(word)
        if (u.none { !it.vowel }) return ascii(word)
        // the last silent a: consonant + a ending a word of 3+ letters
        if (u.size >= 3 && u.last().let { it.vowel && it.s == "a" } && !u[u.size - 2].vowel && u[u.size - 2].s !in NASALS) {
            u = u.dropLast(1)
        }
        // silent a's inside, right to left: V C [a] C V -> V C C V
        val m = u.toMutableList()
        var i = m.size - 3
        while (i >= 2) {
            if (m[i].vowel && m[i].s == "a" && !m[i - 1].vowel && m[i - 2].vowel && !m[i + 1].vowel && m[i + 2].vowel) {
                m.removeAt(i)
                i -= 2
            } else {
                i--
            }
        }
        val out = StringBuilder()
        for ((k, unit) in m.withIndex()) {
            val last = k == m.size - 1
            out.append(
                if (unit.vowel) {
                    when (unit.s) {
                        "ā" -> if (last) "a" else "aa"
                        "ū" -> if (last) "u" else "oo"
                        "ī" -> "i"
                        "ē" -> "e"
                        "ō" -> "o"
                        "r\u0325" -> "ri"
                        else -> unit.s
                    }
                } else {
                    CONSONANTS[unit.s] ?: unit.s
                },
            )
        }
        var w = out.toString().replace("'", "")
        w = VOWEL_E_END.replace(w) { it.groupValues[1] + "ye" } // muskurāē -> muskuraaye
        w = DOUBLED_IU.replace(w) { it.value.substring(0, 1) }
        return ascii(w)
    }

    private class Unit(val s: String, val vowel: Boolean)

    /** The word as letters: vowels and consonants, aspirates ("kh", "bh"...) kept together. */
    private fun units(word: String): List<Unit> {
        val out = ArrayList<Unit>()
        var i = 0
        while (i < word.length) {
            val v = VOWELS.firstOrNull { word.startsWith(it, i) }
            if (v != null) {
                out += Unit(v, true)
                i += v.length
                continue
            }
            val a = ASPIRATES.firstOrNull { word.startsWith(it, i) }
            if (a != null) {
                out += Unit(a, false)
                i += a.length
                continue
            }
            var end = i + Character.charCount(word.codePointAt(i))
            while (end < word.length && Character.getType(word[end]) == Character.NON_SPACING_MARK.toInt()) end++
            out += Unit(word.substring(i, end), false)
            i = end
        }
        return out
    }

    private fun ascii(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFD).replace(MARKS, "")

    private val WORD = Regex("""[^\s.,!?;:()"\-]+""")
    private val VOWELS = listOf("ai", "au", "ā", "ī", "ū", "ē", "ō", "r\u0325", "a", "i", "u", "e", "o")
    private val ASPIRATES = listOf("kh", "gh", "ch", "jh", "ṭh", "ḍh", "th", "dh", "ph", "bh", "ṛh")
    private val NASALS = setOf("'", "ṁ", "m\u0310")
    private val CONSONANTS = mapOf(
        "c" to "ch", "ch" to "chh", "ṭ" to "t", "ṭh" to "th", "ḍ" to "d", "ḍh" to "dh", "ṛ" to "d", "ṛh" to "dh",
        "ṇ" to "n", "ś" to "sh", "ṣ" to "sh", "ñ" to "n", "ṅ" to "n", "ġ" to "gh", "k\u035Fh" to "kh", "x" to "kh",
        "ṁ" to "n", "m\u0310" to "n", "ḥ" to "h", "ẏ" to "y",
    )
    private val COMMON = mapOf(
        "mēṁ" to "mein", "maiṁ" to "main", "haiṁ" to "hain", "nahīṁ" to "nahin", "hūm\u0310" to "hoon", "hūṁ" to "hoon",
        "kyōṁ" to "kyun", "yūṁ" to "yun", "tō" to "toh", "aura" to "aur", "ēka" to "ek",
    )
    private val VOWEL_E_END = Regex("""(aa|a|e|i|o|u)e$""")
    private val DOUBLED_IU = Regex("""(i)\1+|(u)\2+""")
    private val MARKS = Regex("""\p{M}+""")
}
