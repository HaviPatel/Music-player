package com.havi.musiclink.wear

import android.graphics.Bitmap
import android.os.SystemClock

/** A button the phone's player offers besides play and skip (Love, Shuffle, Repeat...). */
data class PlayerButton(val id: String, val name: String)

/** What's playing on the phone, as the phone last said. */
data class Song(
    val key: String,
    val title: String,
    val artist: String,
    val album: String,
    val app: String,
    val durationMs: Long,
    /** Position at [atElapsed] (the watch's [SystemClock.elapsedRealtime]). */
    val positionMs: Long,
    val atElapsed: Long,
    val playing: Boolean,
    val speed: Float,
    val canSeek: Boolean,
    val canNext: Boolean,
    val canPrev: Boolean,
    val buttons: List<PlayerButton>,
    /** Lyrics timing moved by this many ms for this song (null = none). */
    val nudgeMs: Int?,
) {
    fun livePositionMs(now: Long = SystemClock.elapsedRealtime()): Long {
        val pos = if (playing) positionMs + ((now - atElapsed) * speed).toLong() else positionMs
        return if (durationMs > 0) pos.coerceIn(0, durationMs) else pos.coerceAtLeast(0)
    }

    val progress: Float get() = if (durationMs > 0) livePositionMs().toFloat() / durationMs else 0f
}

/** One lyrics line; [wordMs] is when each word is sung after [startMs], [wordChars] where it starts. */
data class Line(val startMs: Long, val text: String, val wordMs: IntArray, val wordChars: IntArray) {
    override fun equals(other: Any?) = other is Line && other.startMs == startMs && other.text == text &&
        other.wordMs.contentEquals(wordMs) && other.wordChars.contentEquals(wordChars)

    override fun hashCode() = 31 * (31 * startMs.hashCode() + text.hashCode()) + wordMs.contentHashCode()
}

data class Lyrics(val key: String, val synced: Boolean, val lines: List<Line>)

data class QueueSong(val id: Long, val title: String, val artist: String)

/** The ESP32 display, when one is connected to the phone. */
data class DisplayState(val connected: Boolean, val mode: String, val modes: List<String>, val canTurnOff: Boolean) {
    companion object {
        val NONE = DisplayState(connected = false, mode = "", modes = emptyList(), canTurnOff = false)
    }
}

data class WatchState(
    /** Anything ever arrived from the phone app. */
    val phoneSeen: Boolean = false,
    val song: Song? = null,
    val coverKey: String? = null,
    val cover: Bitmap? = null,
    val lyrics: Lyrics? = null,
    val queue: List<QueueSong> = emptyList(),
    val display: DisplayState = DisplayState.NONE,
    /** Phone volume 0..100. */
    val volume: Int = 0,
) {
    /** The cover, only when it belongs to the song playing. */
    val songCover: Bitmap? get() = cover?.takeIf { coverKey != null && coverKey == song?.key }

    /** The lyrics, only when they belong to the song playing. */
    val songLyrics: Lyrics? get() = lyrics?.takeIf { it.key == song?.key }
}

/** Display mode names (the phone's DisplayMode) as the app and widget call them. */
fun modeLabel(mode: String): String = when (mode) {
    "NOW_PLAYING" -> "Album"
    "LYRICS" -> "Lyrics"
    "EYES" -> "Eyes"
    "PICTURE" -> "Picture"
    else -> mode.lowercase().replaceFirstChar { it.uppercase() }
}

fun splitInts(text: String): IntArray =
    if (text.isBlank()) IntArray(0) else text.split(',').mapNotNull { it.trim().toIntOrNull() }.toIntArray()

fun formatTime(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}
