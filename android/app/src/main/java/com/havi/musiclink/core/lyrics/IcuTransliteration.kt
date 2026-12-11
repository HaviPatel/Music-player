package com.havi.musiclink.core.lyrics

import android.icu.text.Transliterator
import android.os.Build
import androidx.annotation.RequiresApi

/**
 * Android's ICU transliterators (API 29+): Hindi → "Devanagari-Latin" (cleaned up into Hinglish
 * by [Romanizer.hinglish]), Urdu → "Arabic-Latin; Latin-ASCII" (best effort). Returns null on
 * API 26–28, where android.icu.text.Transliterator doesn't exist.
 */
internal class IcuTransliteration : Transliteration {
    private val instances = HashMap<String, Transliterator?>()

    override fun toLatin(text: String, script: Script): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val id = when (script) {
            Script.DEVANAGARI -> "Devanagari-Latin"
            Script.ARABIC -> "Arabic-Latin; Latin-ASCII"
            else -> return null
        }
        return transliterate(id, text)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun transliterate(id: String, text: String): String? = synchronized(instances) {
        val transliterator = instances.getOrPut(id) {
            try {
                Transliterator.getInstance(id)
            } catch (e: IllegalArgumentException) {
                null // transform not available on this device
            }
        }
        transliterator?.transliterate(text)
    }
}
