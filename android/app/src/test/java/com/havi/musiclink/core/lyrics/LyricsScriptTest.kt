package com.havi.musiclink.core.lyrics

import com.havi.musiclink.core.protocol.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsScriptTest {

    @Test
    fun scriptDetection() {
        assertEquals(Script.LATIN, Scripts.dominant("Tu meri aarzu hai, Café"))
        assertEquals(Script.DEVANAGARI, Scripts.dominant("तू मेरी आरज़ू है"))
        assertEquals(Script.ARABIC, Scripts.dominant("تو میری آرزو ہے"))
        assertEquals(Script.OTHER, Scripts.dominant("こんにちは世界"))
        assertEquals(Script.NONE, Scripts.dominant("123 ♪ ..."))
        // Mostly Latin with a few other letters is still Latin (≥ 70 %).
        assertEquals(Script.LATIN, Scripts.dominant(listOf("Oh baby baby", "love you", "दिल")))
        assertEquals(Script.DEVANAGARI, Scripts.dominant(listOf("oh", "तू मेरी आरज़ू है")))
    }

    private fun record(duration: Double, synced: String?, plain: String?) = LrcLib.Record(duration, false, synced, plain)

    @Test
    fun selectionPrefersLatinThenSyncedThenDuration() {
        val urduSynced = record(200.0, "[00:01.00]تو میری آرزو ہے", null)
        val hindiSynced = record(200.0, "[00:01.00]तू मेरी आरज़ू है", null)
        val latinPlain = record(202.0, null, "Tu meri aarzu hai")
        val latinSynced = record(204.0, "[00:01.00]Tu meri aarzu", null)
        assertEquals("Tu meri aarzu", LrcLib.pickBest(listOf(urduSynced, latinPlain, latinSynced, hindiSynced), 200).lines.single().text)
        assertEquals("Tu meri aarzu hai", LrcLib.pickBest(listOf(urduSynced, latinPlain), 200).lines.single().text)
        // No Latin version: the non-Latin one is still the best we have.
        assertTrue(LrcLib.pickBest(listOf(urduSynced), 200).found)
        assertNull(LrcLib.pickLatin(listOf(urduSynced, hindiSynced), 200))
        // A Latin version of another recording (outside the duration tolerance) doesn't count.
        assertNull(LrcLib.pickLatin(listOf(record(260.0, null, "Different song")), 200))
        assertEquals("Tu meri aarzu hai", LrcLib.pickLatin(listOf(urduSynced, latinPlain), 200)!!.lines.single().text)
    }

    @Test
    fun guardNeverProducesUndrawableText() {
        val cleaned = DeviceGlyphs.clean("Café ☕ ﬁne ǎ ā “quote” 日本 – ok 😀 Привет")
        assertEquals("Café fine a ā “quote” – ok Привет", cleaned.text) // ǎ (not in the font) → a; ā is drawable
        assertFalse(cleaned.text.contains('?'))
        var i = 0
        while (i < cleaned.text.length) {
            val cp = cleaned.text.codePointAt(i)
            assertTrue("U+%04X not drawable".format(cp), DeviceGlyphs.drawable(cp))
            i += Character.charCount(cp)
        }
        assertEquals(2, cleaned.droppedLetters) // 日, 本
    }

    @Test
    fun songsMostlyUndrawableBecomeNone() {
        val urdu = LyricsBody(true, listOf(LyricLine(1000, "تو میری آرزو ہے"), LyricLine(2000, "oh")))
        assertFalse(DeviceGlyphs.fit(urdu).found)
        val mostlyLatin = LyricsBody(true, listOf(LyricLine(1000, "Tu meri aarzu hai"), LyricLine(2000, "日本")))
        val fitted = DeviceGlyphs.fit(mostlyLatin)
        assertEquals(listOf("Tu meri aarzu hai", ""), fitted.lines.map { it.text })
        assertEquals(listOf(1000L, 2000L), fitted.lines.map { it.startMs })
    }

    @Test
    fun hinglishCleanup() {
        // Inputs as ICU "Devanagari-Latin" writes them.
        assertEquals("tu meri dil", Romanizer.hinglish("tū mērī dila"))
        assertEquals("pyaar", Romanizer.hinglish("pyāra")) // long vowels stay long inside a word
        assertEquals("main hoon", Romanizer.hinglish("maiṁ hūm̐"))
        assertEquals("nahin", Romanizer.hinglish("nahīṁ"))
        assertEquals("mera ka hai na", Romanizer.hinglish("mērā kā hai na")) // ...and short at its end
        assertEquals("ham, saath", Romanizer.hinglish("hama, sātha"))
        assertEquals("ji", Romanizer.hinglish("jii"))
        // ICU's real output for a few lines (icu4j 76, "Devanagari-Latin")
        assertEquals("sitaaron se aage chamakti ye raat", Romanizer.hinglish("sitārōṁ sē āgē camakatī yē rāta"))
        assertEquals("toota dil phir bhi muskuraaye", Romanizer.hinglish("ṭūṭā dila phira bhī muskurā'ē"))
        assertEquals("gham ke baadal chhaaye", Romanizer.hinglish("ġama kē bādala chā'ē"))
        assertEquals("teri aankhon mein kho gaya", Romanizer.hinglish("tērī ām̐khōṁ mēṁ khō gayā"))
        assertEquals("mera dil dhadakta hai", Romanizer.hinglish("mērā dila dhaṛakatā hai"))
        assertEquals("chhoti si baat", Romanizer.hinglish("chōṭī sī bāta"))
        assertEquals("door, paani, kahaani, aansu", Romanizer.hinglish("dūra, pānī, kahānī, ām̐sū"))
    }

    @Test
    fun hindiIsRomanizedLineByLineKeepingTimings() {
        val icuLike = mapOf("तू मेरी" to "tū mērī", "दिल है" to "dila hai")
        val fake = Transliteration { text, script -> if (script == Script.DEVANAGARI) icuLike[text] else null }
        val hindi = LyricsBody(
            true,
            listOf(LyricLine(1000, "तू मेरी"), LyricLine(2500, "Oh baby"), LyricLine(4000, "दिल है"), LyricLine(5000, "")),
        )
        val prepared = Romanizer.prepare(hindi, fake)
        assertTrue(prepared.converted)
        assertTrue(prepared.synced)
        assertEquals(listOf("tu meri", "Oh baby", "dil hai", ""), prepared.lines.map { it.text })
        assertEquals(listOf(1000L, 2500L, 4000L, 5000L), prepared.lines.map { it.startMs })

        // No transliterator (Android 8–9): nothing drawable is left, so "no lyrics".
        assertFalse(Romanizer.prepare(hindi, Transliteration { _, _ -> null }).found)
        // Latin lyrics pass through untouched.
        val latin = LyricsBody(false, listOf(LyricLine(LyricLine.UNSYNCED, "Café")))
        assertEquals(latin, Romanizer.prepare(latin, fake))
    }

    @Test
    fun eachLineUsesItsOwnScript() {
        // A mostly Hindi song with an Urdu line: the Urdu line goes through UrduRoman (not ICU).
        val icuLike = mapOf(
            Script.DEVANAGARI to mapOf("तू मेरी" to "tū mērī", "दिल है" to "dila hai"),
            Script.ARABIC to mapOf("دل ہے" to "dil hai"),
        )
        val fake = Transliteration { text, script -> icuLike[script]?.get(text) }
        val mixed = LyricsBody(
            true,
            listOf(LyricLine(1000, "तू मेरी"), LyricLine(2000, "दिल है"), LyricLine(3000, "دل ہے")),
        )
        val prepared = Romanizer.prepare(mixed, fake)
        assertTrue(prepared.found)
        assertEquals(listOf("tu meri", "dil hai", "dil hai"), prepared.lines.map { it.text })
    }
}
