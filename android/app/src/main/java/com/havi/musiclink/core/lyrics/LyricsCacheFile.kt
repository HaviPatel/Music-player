package com.havi.musiclink.core.lyrics

import com.havi.musiclink.core.protocol.LyricLine

// Pure Kotlin (no android.*): unit-tested on the JVM.

/**
 * The lyrics caches' text format (LyricsService's "lyrics3", LyricsAiService's "lyrics-ai"):
 * line 1 "SYNCED|PLAIN|NONE <savedAtMillis> [R]" (R = romanized), then "startMs<TAB>mood<TAB>text"
 * per line (mood: LyricMoods).
 */
object LyricsCacheFile {
    fun encode(body: LyricsBody, savedAt: Long): String = buildString {
        append(if (!body.found) "NONE" else if (body.synced) "SYNCED" else "PLAIN").append(' ').append(savedAt)
        if (body.converted) append(" R")
        append('\n')
        for (line in body.lines) {
            append(line.startMs).append('\t').append(line.mood).append('\t')
            append(line.text.replace('\n', ' ').replace('\r', ' ')).append('\n')
        }
    }

    /** The lyrics; [LyricsBody.NONE] for a "NONE" younger than [noneTtlMs]; null if expired or unreadable. */
    fun decode(lines: List<String>, now: Long, noneTtlMs: Long): LyricsBody? = try {
        val header = lines.firstOrNull()?.split(' ').orEmpty()
        val savedAt = header.getOrNull(1)?.toLongOrNull() ?: 0L
        when (header.firstOrNull()) {
            "NONE" -> if (now - savedAt < noneTtlMs) LyricsBody.NONE else null
            "SYNCED", "PLAIN" -> LyricsBody(
                synced = header[0] == "SYNCED",
                converted = header.getOrNull(2) == "R",
                lines = lines.drop(1).filter { it.isNotEmpty() }.map { line ->
                    val tab = line.indexOf('\t')
                    val tab2 = line.indexOf('\t', tab + 1)
                    LyricLine(line.substring(0, tab).toLong(), line.substring(tab2 + 1), line.substring(tab + 1, tab2).toInt())
                },
            ).takeIf { it.found }
            else -> null
        }
    } catch (e: RuntimeException) {
        null // a corrupt entry: fetched again
    }
}
