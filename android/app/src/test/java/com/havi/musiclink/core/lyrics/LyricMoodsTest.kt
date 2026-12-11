package com.havi.musiclink.core.lyrics

import com.havi.musiclink.core.protocol.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Test

class LyricMoodsTest {
    private fun m(line: String) = LyricMoods.name(LyricMoods.of(line))

    @Test
    fun englishHinglishHindiUrdu() {
        assertEquals("party", m("Dancing all night under the city lights"))
        assertEquals("sad", m("I keep the tears inside when you walk away"))
        assertEquals("love", m("Pyaaar ki baarish mein bheeg jaayein hum")) // (a stretched spelling)
        assertEquals("shine", m("सितारों से आगे चमकती ये रात")) // (an ending: सितार*)
        assertEquals("sad", m("تیری جدائی میں دل روئے"))
        assertEquals("love", m("عشق میں ڈوبا یہ دیوانہ"))
        assertEquals("dizzy", m("Pagal sa dil yeh mera"))
        assertEquals("sleepy", m("Neend na aaye saari raat")) // (a known miss: it means "can't sleep")
    }

    @Test
    fun phrasesWeakWordsAndTies() {
        assertEquals("sad", m("टूटा दिल फिर भी मुस्कुराए")) // heartbreak beats the smile
        assertEquals("none", m("Dil mein hai tu")) // "dil" alone is weak
        assertEquals("none", m("मेरे दिल में बस तू"))
        assertEquals("love", m("Baby tu meri jaan, I love you so much"))
        assertEquals("sad", m("Mohabbat mein tanha hoon")) // a tie: sad first
        assertEquals("none", m("Walking down the road with my friends"))
        assertEquals("none", m(""))
    }

    @Test
    fun spellingsBoilDownTogether() {
        assertEquals(LyricMoods.skeleton("pyaar"), LyricMoods.skeleton("pyaaar"))
        assertEquals(LyricMoods.skeleton("ishq"), LyricMoods.skeleton("ishk"))
        assertEquals(LyricMoods.skeleton("mohabbat"), LyricMoods.skeleton("mohabat"))
        assertEquals(LyricMoods.skeleton("ग़म"), LyricMoods.skeleton("गम"))
        assertEquals(LyricMoods.skeleton("دِل"), LyricMoods.skeleton("دل"))
    }

    @Test
    fun prepareTagsTheOriginalWordsThenRomanizes() {
        val urdu = LyricsBody(true, listOf(LyricLine(1000, "تیری جدائی میں دل روئے"), LyricLine(4000, "تم ہی ہو")))
        val prepared = Romanizer.prepare(urdu, Transliteration { _, _ -> null })
        assertEquals(listOf("teri judai mein dil roye", "tum hi ho"), prepared.lines.map { it.text })
        assertEquals(listOf(LyricMoods.SAD, LyricMoods.NONE), prepared.lines.map { it.mood })
        assertEquals(listOf(1000L, 4000L), prepared.lines.map { it.startMs })
    }
}
