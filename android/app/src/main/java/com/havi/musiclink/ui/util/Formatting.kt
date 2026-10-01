package com.havi.musiclink.ui.util

import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** "3:07", "1:02:03" — playback times. Negative values are clamped to 0. */
fun formatPlaybackTime(millis: Long): String {
    val totalSeconds = TimeUnit.MILLISECONDS.toSeconds(millis.coerceAtLeast(0))
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        String.format(Locale.getDefault(), "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.getDefault(), "%d:%02d", minutes, seconds)
    }
}

/** "512 B", "18.2 KB", "1.4 MB" (binary multiples, as firmware developers count them). */
fun formatByteCount(bytes: Long): String {
    val value = abs(bytes)
    return when {
        value < 1024 -> String.format(Locale.getDefault(), "%d B", bytes)
        value < 1024 * 1024 -> String.format(Locale.getDefault(), "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.getDefault(), "%.1f MB", bytes / (1024.0 * 1024.0))
    }
}

/** "12,345" with grouping separators. */
fun formatCount(count: Long): String = String.format(Locale.getDefault(), "%,d", count)

/** "1 h 05 min", "12 min", "45 s" — how long a connection has been up. */
fun formatUptime(millis: Long): String {
    val totalSeconds = TimeUnit.MILLISECONDS.toSeconds(millis.coerceAtLeast(0))
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    return when {
        hours > 0 -> String.format(Locale.getDefault(), "%d h %02d min", hours, minutes)
        minutes > 0 -> String.format(Locale.getDefault(), "%d min", minutes)
        else -> String.format(Locale.getDefault(), "%d s", totalSeconds)
    }
}
