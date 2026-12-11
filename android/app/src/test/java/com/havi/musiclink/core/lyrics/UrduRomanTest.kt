package com.havi.musiclink.core.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UrduRomanTest {
    @Test
    fun commonSongWordsReadNaturally() {
        assertEquals("teri judai mein dil roye", UrduRoman.romanize("تیری جدائی میں دل روئے"))
        assertEquals("ishq mein dooba yeh deewana", UrduRoman.romanize("عشق میں ڈوبا یہ دیوانہ"))
        assertEquals("tum hi ho meri zindagi", UrduRoman.romanize("تم ہی ہو میری زندگی"))
        assertEquals("aankhon mein aansu hain", UrduRoman.romanize("آنکھوں میں آنسو ہیں"))
    }

    @Test
    fun mainAtTheStartMeinElsewhere() {
        assertEquals("main tera hoon", UrduRoman.romanize("میں تیرا ہوں"))
        assertEquals("dil mein tu", UrduRoman.romanize("دل میں تو"))
    }

    @Test
    fun spellingVariantsAndPunctuation() {
        // Arabic yeh/kaf and vowel marks: the same word
        assertEquals("dil", UrduRoman.romanize("دِل"))
        assertEquals("kya, kyun?", UrduRoman.romanize("كيا، كيوں؟"))
        // English words in an Urdu line stay as they are
        assertEquals("baby, teri yaad", UrduRoman.romanize("baby، تیری یاد"))
    }

    @Test
    fun unknownWordsGetARoughReading() {
        val guess = UrduRoman.romanize("کھلونا")  // (not in the list)
        assertTrue(guess, guess.all { it in 'a'..'z' })
        assertTrue(guess, guess.startsWith("kh"))
    }
}
