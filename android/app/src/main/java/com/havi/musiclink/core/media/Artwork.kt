package com.havi.musiclink.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import com.havi.musiclink.core.CoreLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

internal const val APPLE_MUSIC_PACKAGE = "com.apple.android.music"

/** Bitmap helpers for player artwork. */
internal object Bitmaps {
    /** Artwork kept in [com.havi.musiclink.core.model.NowPlaying] is at most this many px on its long side. */
    const val MAX_ARTWORK_PX = 1024

    /** A software bitmap of at most [MAX_ARTWORK_PX]; returns [bitmap] itself when it already qualifies. */
    fun normalize(bitmap: Bitmap): Bitmap? {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null
        // Hardware bitmaps can't be read back or drawn into a software Canvas.
        val software = if (bitmap.config == Bitmap.Config.HARDWARE) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        } else {
            bitmap
        }
        val longest = max(software.width, software.height)
        if (longest <= MAX_ARTWORK_PX) return software
        val scale = MAX_ARTWORK_PX.toFloat() / longest
        val scaled = Bitmap.createScaledBitmap(
            software,
            (software.width * scale).roundToInt().coerceAtLeast(1),
            (software.height * scale).roundToInt().coerceAtLeast(1),
            true,
        )
        if (software !== bitmap && scaled !== software) software.recycle()
        return scaled
    }

    fun fromDrawable(drawable: Drawable): Bitmap? {
        if (drawable is BitmapDrawable) {
            drawable.bitmap?.let { return normalize(it) }
        }
        val width = drawable.intrinsicWidth
        val height = drawable.intrinsicHeight
        if (width <= 0 || height <= 0) return null
        val scale = minOf(1f, MAX_ARTWORK_PX.toFloat() / max(width, height))
        val w = (width * scale).roundToInt().coerceAtLeast(1)
        val h = (height * scale).roundToInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, w, h)
        drawable.draw(Canvas(bitmap))
        return bitmap
    }

    /** Decodes encoded image bytes, subsampling large images on the way in. */
    fun decode(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_ARTWORK_PX) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        return normalize(decoded)
    }
}

/**
 * Large icons of media notifications, per package (latest post wins). Fed by
 * [com.havi.musiclink.core.service.MediaListenerService]; used as the last artwork fallback.
 */
internal class PlayerNotificationTracker {
    data class Entry(
        val packageName: String,
        val key: String,
        /** System.currentTimeMillis() of the post. */
        val postTime: Long,
        /** Notification title (usually the track title for media notifications). */
        val title: String?,
        val largeIcon: Bitmap,
    )

    private val _entries = MutableStateFlow<Map<String, Entry>>(emptyMap())
    val entries: StateFlow<Map<String, Entry>> = _entries.asStateFlow()

    /** Icons load concurrently; a post older than the one we hold must not replace it. */
    fun posted(entry: Entry) {
        _entries.update { entries ->
            val current = entries[entry.packageName]
            if (current != null && current.postTime > entry.postTime) {
                entries
            } else {
                entries + (entry.packageName to entry)
            }
        }
    }

    fun removed(packageName: String, key: String) {
        _entries.update { entries -> if (entries[packageName]?.key == key) entries - packageName else entries }
    }

    fun clear() {
        _entries.value = emptyMap()
    }
}

/** Loads artwork that players publish as a URI (content://, file://, android.resource://, http(s)://). */
internal class ArtworkLoader(private val context: Context, private val log: CoreLog) {

    suspend fun load(uriString: String): Bitmap? = withContext(Dispatchers.IO) {
        // Skipping tracks cancels the load: stop reading (blocking reads don't notice by themselves).
        val wanted = { isActive }
        try {
            val uri = Uri.parse(uriString)
            val bytes = when (uri.scheme?.lowercase(Locale.ROOT)) {
                "http", "https" -> download(uriString, wanted)
                "content", "file", "android.resource" ->
                    context.contentResolver.openInputStream(uri)?.use { it.readBounded(wanted) }
                else -> null
            }
            ensureActive()
            bytes?.let(Bitmaps::decode)
        } catch (e: IOException) {
            log.w(TAG, "Artwork URI unreadable: ${e.message}")
            null
        } catch (e: SecurityException) {
            log.w(TAG, "Artwork URI not accessible to this app")
            null
        } catch (e: IllegalArgumentException) {
            log.w(TAG, "Artwork URI invalid: $uriString")
            null
        }
    }

    private fun download(url: String, wanted: () -> Boolean): ByteArray? {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.instanceFollowRedirects = true
            if (connection.responseCode !in 200..299) return null
            return connection.inputStream.use { it.readBounded(wanted) }
        } finally {
            connection.disconnect()
        }
    }

    private fun InputStream.readBounded(wanted: () -> Boolean): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            if (!wanted()) throw CancellationException("artwork no longer needed")
            val n = read(buffer)
            if (n < 0) break
            total += n
            if (total > MAX_DOWNLOAD_BYTES) return null
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private companion object {
        const val TAG = "Media"
        const val TIMEOUT_MS = 10_000
        const val MAX_DOWNLOAD_BYTES = 8 * 1024 * 1024
    }
}
