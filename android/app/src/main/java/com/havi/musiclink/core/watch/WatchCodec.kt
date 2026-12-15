package com.havi.musiclink.core.watch

import com.havi.musiclink.core.lyrics.WordTiming
import com.havi.musiclink.core.protocol.LyricLine

// Pure Kotlin (no android.*): unit-tested on the JVM.

/**
 * The Pixel Watch link (docs/WATCH-APP.md): the paths and keys both apps use over Google's
 * Wearable Data Layer. The watch app (android/wear) keeps its own copy of these names in
 * `WatchPaths.kt`; change both together.
 */
object WatchPaths {
    /** The phone app's capability (res/values/wear.xml); the watch looks it up to find the phone. */
    const val PHONE_CAPABILITY = "musiclink_phone"

    /** The watch app's capability: nothing is sent to the watch until a watch with it shows up. */
    const val WATCH_CAPABILITY = "musiclink_watch"

    const val NOW = "/musiclink/now"
    const val COVER = "/musiclink/cover"
    const val LYRICS = "/musiclink/lyrics"
    const val QUEUE = "/musiclink/queue"
    const val DISPLAY = "/musiclink/display"

    /** Watch → phone messages: [COMMAND_PREFIX] + a verb, the payload is the verb's argument as UTF-8. */
    const val COMMAND_PREFIX = "/musiclink/cmd/"
}

/** What the watch asks the phone to do (`/musiclink/cmd/<verb>`). */
sealed interface WatchCommand {
    data object Toggle : WatchCommand
    data object Next : WatchCommand
    data object Previous : WatchCommand
    data class Seek(val positionMs: Long) : WatchCommand

    /** Crown turns: +n louder, -n quieter, in the phone's own volume steps. */
    data class Volume(val steps: Int) : WatchCommand
    data class PlayQueueItem(val id: Long) : WatchCommand
    data class PlayerAction(val action: String) : WatchCommand

    /** A display mode by its [com.havi.musiclink.core.model.DisplayMode] name. */
    data class DisplayMode(val name: String) : WatchCommand

    /** Lyrics timing: +/- milliseconds, 0 = back to the lyrics' own timing. */
    data class Nudge(val deltaMs: Int) : WatchCommand
    data object TurnOffDisplay : WatchCommand

    /** The watch app opened: send everything again. */
    data object Sync : WatchCommand

    companion object {
        /** Null for paths that aren't ours or arguments that don't parse. */
        fun parse(path: String, payload: String): WatchCommand? {
            if (!path.startsWith(WatchPaths.COMMAND_PREFIX)) return null
            val arg = payload.trim()
            return when (path.removePrefix(WatchPaths.COMMAND_PREFIX)) {
                "toggle" -> Toggle
                "next" -> Next
                "prev" -> Previous
                "seek" -> arg.toLongOrNull()?.takeIf { it >= 0 }?.let(::Seek)
                "vol" -> arg.removePrefix("+").toIntOrNull()?.takeIf { it != 0 }?.let { Volume(it.coerceIn(-MAX_VOLUME_STEPS, MAX_VOLUME_STEPS)) }
                "queue" -> arg.toLongOrNull()?.let(::PlayQueueItem)
                "action" -> arg.takeIf { it.isNotEmpty() }?.let(::PlayerAction)
                "mode" -> arg.takeIf { it.isNotEmpty() }?.let(::DisplayMode)
                "nudge" -> arg.removePrefix("+").toIntOrNull()?.let { Nudge(it.coerceIn(-MAX_NUDGE_MS, MAX_NUDGE_MS)) }
                "poweroff" -> TurnOffDisplay
                "sync" -> Sync
                else -> null
            }
        }

        /** One message moves the volume at most this many steps (a fast spin of the crown). */
        const val MAX_VOLUME_STEPS = 5
        const val MAX_NUDGE_MS = 5000
    }
}

object WatchCodec {
    /** The cover goes to the watch at most this wide (the Pixel Watch 2 screen is 384 px). */
    const val COVER_PX = 320
    const val COVER_QUALITY = 82

    /** Up Next shows at most this many songs. */
    const val QUEUE_MAX = 12

    /**
     * When each word of each line is sung, in ms after the line's start, from the same estimate
     * the display uses ([WordTiming]: syllables, the song's tempo, the line's slot).
     * Unsynced lyrics have no times: an empty list.
     */
    fun wordTimes(lines: List<LyricLine>, synced: Boolean, durationMs: Long, bpm: Double): List<IntArray> {
        if (!synced) return emptyList()
        val starts = lines.map { it.startMs }
        return lines.mapIndexed { i, line ->
            val words = WordTiming.words(line.text)
            val slot = WordTiming.slotMs(starts, i, synced = true, durationMs = durationMs)
            WordTiming.at(words, slot, bpm, synced = true).map { (it.toLong() * slot / 1000).toInt() }.toIntArray()
        }
    }

    /**
     * Where each word of [text] starts (a char index), the same words [wordTimes] times, so the
     * watch's sweep reaches each word as it's sung.
     */
    fun wordChars(text: String): IntArray {
        var from = 0
        return WordTiming.words(text).map { word ->
            val at = text.indexOf(word, from).coerceAtLeast(from)
            from = at + word.length
            at
        }.toIntArray()
    }

    /** "0,320,700": a line's word times as the watch reads them. */
    fun joinInts(values: IntArray): String = values.joinToString(",")

    fun splitInts(text: String): IntArray =
        if (text.isBlank()) IntArray(0) else text.split(',').mapNotNull { it.trim().toIntOrNull() }.toIntArray()

    /** Picks out the song on the watch (covers and lyrics are matched to it). */
    fun trackKey(title: String, artist: String, album: String, durationMs: Long): String =
        listOf(title.trim(), artist.trim(), album.trim(), (durationMs / 1000).toString()).joinToString("\u001F")

    /** Volume 0..100 for the watch's crown bar. */
    fun volumePercent(current: Int, max: Int): Int = if (max <= 0) 0 else (current * 100 / max).coerceIn(0, 100)
}
