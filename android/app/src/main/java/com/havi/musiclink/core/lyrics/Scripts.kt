package com.havi.musiclink.core.lyrics

// Pure Kotlin (no android.*): unit-tested on the JVM.

/** Writing systems we tell apart for lyrics (the ESP32 fonts only draw Latin, Greek and Cyrillic). */
enum class Script { LATIN, DEVANAGARI, ARABIC, OTHER, NONE }

object Scripts {
    /** Share of letters that must be Latin for text to count as Latin. */
    const val MOSTLY_LATIN = 0.7

    fun of(cp: Int): Script? {
        val letterLike = Character.isLetter(cp) || isMark(cp)
        if (!letterLike) return null
        return when {
            cp <= 0x024F || cp in 0x1E00..0x1EFF -> if (isMark(cp)) null else Script.LATIN
            cp in 0x0900..0x097F -> Script.DEVANAGARI
            cp in 0x0600..0x06FF || cp in 0x0750..0x077F || cp in 0xFB50..0xFDFF || cp in 0xFE70..0xFEFF -> Script.ARABIC
            isMark(cp) -> null
            else -> Script.OTHER
        }
    }

    /** LATIN when ≥ 70 % of the letters are Latin; otherwise the most frequent other script; NONE without letters. */
    fun dominant(texts: Iterable<String>): Script {
        val counts = IntArray(Script.entries.size)
        for (text in texts) {
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                of(cp)?.let { counts[it.ordinal]++ }
                i += Character.charCount(cp)
            }
        }
        val total = counts.sum()
        if (total == 0) return Script.NONE
        if (counts[Script.LATIN.ordinal] >= MOSTLY_LATIN * total) return Script.LATIN
        return listOf(Script.DEVANAGARI, Script.ARABIC, Script.OTHER).maxBy { counts[it.ordinal] }
    }

    fun dominant(text: String): Script = dominant(listOf(text))

    private fun isMark(cp: Int): Boolean {
        val type = Character.getType(cp)
        return type == Character.NON_SPACING_MARK.toInt() || type == Character.COMBINING_SPACING_MARK.toInt()
    }
}
