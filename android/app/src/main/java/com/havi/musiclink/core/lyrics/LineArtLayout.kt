package com.havi.musiclink.core.lyrics

// Pure Kotlin (no android.*): unit-tested on the JVM.

/** Text measuring for [LineArtLayout]: the poster's four sizes (0 Bold 48, 1 Bold 36, 2 Bold 28, 3 SemiBold 20). */
interface LineArtFonts {
    /** Line height of size [font] in pixels (ascent + descent), the height of each word's picture. */
    fun height(font: Int): Int

    fun width(font: Int, text: String): Int
}

/** A word placed on the screen: its picture is drawn in size [font] at ([x], [y]). */
data class PlacedWord(val text: String, val font: Int, val x: Int, val y: Int, val w: Int, val h: Int, val at: Int)

/**
 * Where the words of a full-screen lyric line go (v1.6 drawn lyrics). The same "poster" layout the
 * display uses when it draws a line itself (firmware NowPlayingUI kLayout), so a line looks the
 * same whichever side drew it: rows that each take the biggest size that fits the width, in one
 * of three styles by line number (left stack, centred, one oversized key word), the block centred
 * a little above the middle, and each word's sing time from its length.
 */
object LineArtLayout {
    const val FONTS = 4
    const val MAX_WORDS = 24
    private const val MAX_ROWS = 8

    fun layout(text: String, index: Int, width: Int, height: Int, fonts: LineArtFonts): List<PlacedWord> {
        // words (more than 24: the rest joins the last one, as on the display)
        val spans = ArrayList<IntArray>()
        var i = 0
        while (i < text.length) {
            while (i < text.length && isSpace(text[i])) i++
            if (i >= text.length) break
            var j = i
            while (j < text.length && !isSpace(text[j])) j++
            if (spans.size == MAX_WORDS) spans.last()[1] = j else spans += intArrayOf(i, j)
            i = j
        }
        val n = spans.size
        if (n == 0) return emptyList()
        val words = spans.map { text.substring(it[0], it[1]) }
        // sing times: the line's time split by word length in bytes (the last 10% for the final word)
        val lens = words.map { it.toByteArray(Charsets.UTF_8).size }
        val total = lens.sumOf { it + 1 }
        val at = IntArray(n)
        var acc = 0
        for (k in 0 until n) {
            at[k] = acc * 900 / total
            acc += lens[k] + 1
        }
        fun rowText(first: Int, end: Int) = text.substring(spans[first][0], spans[end - 1][1])
        fun rowH(f: Int) = fonts.height(f) * (if (f == 3) 100 else 84) / 100

        val boxW = width - 28
        val style = ((index % 3) + 3) % 3 // 0 left stack, 1 centred, 2 key word
        var key = -1
        if (style == 2 && n >= 3) {
            var best = 0
            for (k in 0 until n) if (lens[k] > best) {
                best = lens[k]
                key = k
            }
            if (best < 4) key = -1
        }
        val rowFirst = IntArray(MAX_WORDS + 1)
        val rowFont = IntArray(MAX_WORDS)
        var rows = 0
        fun packRows(from: Int, to: Int, maxFont: Int) {
            if (from >= to) return
            var chars = 0
            for (k in from until to) chars += lens[k] + 1
            val perRow = if (boxW / 19 > 6) boxW / 19 else 6
            val want0 = ((chars + perRow - 1) / perRow).coerceAtMost(MAX_ROWS)
            var want = want0
            while (want <= MAX_ROWS) {
                val r0 = rows
                val target = (chars + want - 1) / want
                var rowChars = 0
                rowFirst[rows++] = from
                for (k in from until to) {
                    val c = lens[k] + 1
                    if (rowChars > 0 && rowChars + c > target + target / 5 && rows - r0 < want) {
                        rowFirst[rows++] = k
                        rowChars = 0
                    }
                    rowChars += c
                }
                rowFirst[rows] = to
                var fits = true
                for (r in r0 until rows) {
                    val rt = rowText(rowFirst[r], rowFirst[r + 1])
                    var f = maxFont
                    while (f < FONTS - 1 && fonts.width(f, rt) > boxW) f++
                    rowFont[r] = f
                    if (fonts.width(f, rt) > boxW) fits = false
                }
                if (fits || want == MAX_ROWS || rows - r0 >= MAX_WORDS) return
                rows = r0
                want++
            }
        }
        var blockH = 0
        for (base in 0 until FONTS) { // smaller sizes until the block fits the screen
            rows = 0
            val m0 = base
            val m1 = if (base > 1) base else 1
            if (key >= 0) {
                packRows(0, key, m1)
                packRows(key, key + 1, m0)
                packRows(key + 1, n, m1)
            } else {
                packRows(0, n, m0)
            }
            rowFirst[rows] = n
            blockH = 0
            for (r in 0 until rows) blockH += rowH(rowFont[r])
            if (blockH <= height - 24) break
        }
        // positions
        val cy = height * 46 / 100
        var y = (cy - blockH / 2).coerceAtLeast(10)
        if (y + blockH > height - 6) y = height - 6 - blockH
        val out = ArrayList<PlacedWord>(n)
        for (r in 0 until rows) {
            val f = rowFont[r]
            val space = fonts.width(f, "a a") - fonts.width(f, "aa")
            val ws = IntArray(rowFirst[r + 1] - rowFirst[r]) { fonts.width(f, words[rowFirst[r] + it]) }
            val rowW = ws.sum() + space * (ws.size - 1)
            var x = (if (style == 0) 14 else (width - rowW) / 2).coerceAtLeast(2)
            val fh = fonts.height(f)
            val yOff = if (f < 3) -(fh - rowH(f)) / 2 else 0
            for (k in rowFirst[r] until rowFirst[r + 1]) {
                val w = ws[k - rowFirst[r]]
                out += PlacedWord(words[k], f, x, y + yOff, w, fh, at[k])
                x += w + space
            }
            y += rowH(f)
        }
        return out
    }

    private fun isSpace(c: Char) = c == ' ' || c == ' ' || c == '\t'
}
