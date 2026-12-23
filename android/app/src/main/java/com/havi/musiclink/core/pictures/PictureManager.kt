package com.havi.musiclink.core.pictures

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.OpenableColumns
import com.havi.musiclink.core.CoreLog
import com.havi.musiclink.core.link.LinkEngine
import com.havi.musiclink.core.lyrics.LyricsAi
import com.havi.musiclink.core.lyrics.LyricsAiClient
import com.havi.musiclink.core.model.ConnectionState
import com.havi.musiclink.core.model.DeviceShows
import com.havi.musiclink.core.model.DisplayMode
import com.havi.musiclink.core.model.NowPlaying
import com.havi.musiclink.core.model.PictureAddResult
import com.havi.musiclink.core.model.PictureAdding
import com.havi.musiclink.core.model.PictureState
import com.havi.musiclink.core.model.SongArtNow
import com.havi.musiclink.core.pictures.PixelScenes.Look
import com.havi.musiclink.core.protocol.LyricLine
import com.havi.musiclink.core.protocol.TrackIds
import com.havi.musiclink.core.protocol.TrackLyrics
import com.havi.musiclink.core.protocol.TrackTempo
import java.io.ByteArrayInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * v1.9 picture mode, the phone's half (docs/PICTURE-MODE.md):
 *
 * - **Your pictures**: a photo or GIF is cut to the screen as it's turned, made into a show
 *   ([PictureShowMaker]) and sent with the same paced transfer as Library shows, then picked
 *   with SET_PICTURE.
 * - **Song art**: while the display is in Picture mode, the lyrics AI picks a scene for each part
 *   of the song ([SongArt.plan], never shown its words); the phone draws it ([SongArt.PIXELS])
 *   and sends it into one of two slots while the other shows, then switches at the part's start.
 *   The device fades through dark on the switch. Sends wait until a song change has settled.
 *
 * Only one show transfer runs at a time ([sendLock]); song art also waits for a Library install.
 */
internal class PictureManager(
    private val app: Context,
    private val scope: CoroutineScope,
    private val log: CoreLog,
    private val engine: LinkEngine,
    private val connection: StateFlow<ConnectionState>,
    private val nowPlaying: StateFlow<NowPlaying?>,
    private val lyrics: StateFlow<TrackLyrics?>,
    private val tempo: StateFlow<TrackTempo?>,
    private val aiKey: StateFlow<String>,
    private val aiFree: () -> Boolean,
    private val libraryBusy: () -> Boolean,
    private val renderer: SongArt.Renderer = SongArt.PIXELS,
    private val transport: LyricsAiClient.Transport = LyricsAiClient.UrlTransport(),
) {
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(PictureState(songArt = prefs.getBoolean(KEY_SONG_ART, false)))
    val state: StateFlow<PictureState> = _state.asStateFlow()

    private val sendLock = Mutex()

    init {
        scope.launch { directSongArt() }
    }

    // ---- your pictures ---------------------------------------------------------------------------

    fun addPicture(uri: Uri) {
        if (_state.value.adding != null) return
        scope.launch {
            val name = displayName(uri)
            _state.update { it.copy(adding = PictureAdding(name, sending = false, progress = 0f), lastAdd = null) }
            var result: PictureAddResult = PictureAddResult.CantRead
            try {
                result = try {
                    add(uri)
                } catch (e: OutOfMemoryError) {
                    log.w(TAG, "Picture too big to open", e)
                    PictureAddResult.TooBig
                } catch (e: CancellationException) {
                    throw e
                } catch (e: RuntimeException) {
                    log.w(TAG, "Picture couldn't be read", e) // (Add Picture must keep working after any file)
                    PictureAddResult.CantRead
                }
            } finally {
                log.i(TAG, "Add $name: $result")
                _state.update { it.copy(adding = null, lastAdd = result) }
            }
        }
    }

    /** Shows [id] (one of [DeviceShows.pictures]) in Picture mode; turns song art off. */
    fun choosePicture(id: String) {
        if (_state.value.songArt) setSongArt(false, pickInstead = false)
        engine.setPicture(id)
    }

    fun deletePicture(id: String) = engine.deleteShow(id)

    fun setSongArt(on: Boolean, pickInstead: Boolean = true) {
        prefs.edit().putBoolean(KEY_SONG_ART, on).apply()
        _state.update { it.copy(songArt = on, songArtNow = if (on) it.songArtNow else null) }
        if (!on && pickInstead) {
            // Song art was showing: go back to the newest picture of yours (or none).
            val shows = engine.shows.value ?: return
            if (SongArt.isSongArt(shows.picture)) engine.setPicture(shows.pictures.lastOrNull()?.id ?: "")
        }
    }

    private suspend fun add(uri: Uri): PictureAddResult {
        val info = (connection.value as? ConnectionState.Connected)?.info ?: return PictureAddResult.NotConnected
        if (!info.canShowPictures) return PictureAddResult.NotSupported
        val (w, h) = screenNow() ?: return PictureAddResult.NotSupported
        val shows = engine.shows.value ?: return PictureAddResult.NotConnected
        if (shows.items.size >= MAX_SHOWS) return PictureAddResult.NoRoom
        val id = newId(shows)
        val made = withContext(Dispatchers.Default) {
            val bytes = readBytes(uri) ?: return@withContext null
            val source = sourceOf(bytes, w, h) ?: return@withContext null
            source to PictureShowMaker.make(source, w, h, PixelScale.Fit.FILL, shows.freeBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        } ?: return PictureAddResult.CantRead
        val result = made.second ?: return PictureAddResult.TooBig
        log.i(TAG, "Picture $id: ${result.width}x${result.height}, ${result.frameCount} frames, ${result.file.size} B, quality ${result.quality}")
        _state.update { it.copy(adding = it.adding?.copy(sending = true)) }
        val sent = sendLock.withLock {
            engine.installShow(id, BUILD_PHOTO, result.file) { p -> _state.update { s -> s.copy(adding = s.adding?.copy(progress = p)) } }
        }
        return when (sent) {
            LinkEngine.ShowResult.Done -> {
                choosePicture(id)
                PictureAddResult.Added(id, result.qualityLowered, result.slowed, result.shortened)
            }
            is LinkEngine.ShowResult.Refused -> PictureAddResult.Refused(sent.code)
            LinkEngine.ShowResult.NotSupported -> PictureAddResult.NotSupported
            LinkEngine.ShowResult.NoAnswer, LinkEngine.ShowResult.LinkLost -> PictureAddResult.NotConnected
        }
    }

    private fun readBytes(uri: Uri): ByteArray? = runCatching {
        app.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > MAX_INPUT_BYTES) return@use null
            }
            out.toByteArray()
        }
    }.getOrNull()

    /** A GIF keeps its frames and timing; anything else is a still, turned the way the camera saw it. */
    private fun sourceOf(bytes: ByteArray, w: Int, h: Int): PictureShowMaker.Source? {
        if (bytes.size >= 4 && bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte()) {
            // frames made the screen's size as they're read (not all kept at the GIF's own size)
            val shrink = GifDecoder.Shrink(w, h) { px, sw, sh -> PixelScale.resize(px, sw, sh, w, h, PixelScale.Fit.FILL) }
            val gif = GifDecoder.decode(bytes, shrink = shrink) ?: return null
            return if (gif.frames.size > 1) {
                PictureShowMaker.Source.of(gif)
            } else {
                PictureShowMaker.Source.still(gif.width, gif.height, gif.frames[0].argb)
            }
        }
        val bitmap = decodeStill(bytes, maxOf(w, h) * 2) ?: return null
        val px = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(px, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return PictureShowMaker.Source.still(bitmap.width, bitmap.height, px).also { bitmap.recycle() }
    }

    /** Decoded at least [minSide] on its short side where the picture has it (no huge bitmaps). */
    private fun decodeStill(bytes: ByteArray, minSide: Int): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetSampleSize(sampleSize(info.size.width, info.size.height, minSide))
                }
            }.getOrNull()
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, minSide)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        val degrees = runCatching {
            when (ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        }.getOrDefault(0f)
        if (degrees == 0f) return raw
        return Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(degrees) }, true)
            .also { if (it !== raw) raw.recycle() }
    }

    private fun sampleSize(w: Int, h: Int, minSide: Int): Int {
        var s = 1
        while (minOf(w, h) / (s * 2) >= minSide) s *= 2
        return s
    }

    private fun displayName(uri: Uri): String = runCatching {
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: "Picture"

    private fun newId(shows: DeviceShows): String {
        var n = System.currentTimeMillis()
        while (true) {
            val id = DeviceShows.PICTURE_PREFIX + java.lang.Long.toString(n % 2_176_782_336L, 36) // 6 chars
            if (shows.entry(id) == null && !SongArt.isSongArt(id)) return id
            n++
        }
    }

    /** The screen as it's turned now, or null without a display that says its size. */
    private fun screenNow(): Pair<Int, Int>? {
        val info = (connection.value as? ConnectionState.Connected)?.info ?: return null
        val rotation = engine.display.value?.rotation ?: return null
        if (info.screenWidth <= 0 || info.screenHeight <= 0) return null
        return if (rotation % 2 == 1) info.screenHeight to info.screenWidth else info.screenWidth to info.screenHeight
    }

    // ---- song art --------------------------------------------------------------------------------

    /** When song art runs: on, a picture display in Picture mode, a song playing. */
    private data class ArtKey(val trackId: Long, val screenW: Int, val screenH: Int)

    private suspend fun directSongArt() {
        combine(_state, connection, engine.display, nowPlaying) { s, conn, display, np ->
            val info = (conn as? ConnectionState.Connected)?.info
            val screen = screenNow()
            if (!s.songArt || info?.canShowPictures != true || display?.mode != DisplayMode.PICTURE || np == null || screen == null) {
                null
            } else {
                ArtKey(TrackIds.of(np.title, np.artist, np.album), screen.first, screen.second)
            }
        }.distinctUntilChanged().collectLatest { key ->
            if (key == null) {
                _state.update { it.copy(songArtNow = null) }
            } else {
                runSongArt(key)
            }
        }
    }

    private class Prepared(val part: Int, val slot: String)

    private val plans = object : LinkedHashMap<Long, SongArt.Plan>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, SongArt.Plan>?) = size > 8
    }
    private val drawn = object : LinkedHashMap<Triple<Look, Int, Int>, ByteArray>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Triple<Look, Int, Int>, ByteArray>?) = size > 6
    }

    private suspend fun runSongArt(key: ArtKey) {
        // Leave the song change to the cover and the player: nothing is sent while it settles.
        delay(SETTLE_MS)
        val found = withTimeoutOrNull(LYRICS_WAIT_MS) { lyrics.first { it?.trackId == key.trackId } }
        val lines = found?.lines.orEmpty()
        val plan = plans[key.trackId] ?: withContext(Dispatchers.IO) { planFor(key.trackId, lines) }.also { plans[key.trackId] = it }
        log.i(TAG, "Song art: ${plan.parts.size} parts (${if (plan.fromAi) "AI" else "from the mood"})")
        _state.update { it.copy(songArtNow = SongArtNow(key.trackId, plan.parts.size, -1, plan.fromAi)) }

        var showing = -1
        var prepared: Prepared? = null
        var earlyRetryAt = 0L // (a failed early send waits RETRY_MS too: not the whole show again every tick)
        while (true) {
            val np = nowPlaying.value ?: return
            val pos = np.livePositionMs()
            val cur = plan.partAt(pos)
            if (cur != showing) {
                val same = showing >= 0 && plan.parts[cur].look == plan.parts[showing].look
                val ready = prepared?.takeIf { it.part == cur }
                when {
                    same -> Unit // the scene on screen already is this one
                    ready != null -> engine.setPicture(ready.slot)
                    else -> {
                        val slot = freeSlot()
                        if (!send(slot, plan.parts[cur].look, key)) {
                            delay(RETRY_MS)
                            continue
                        }
                        engine.setPicture(slot)
                    }
                }
                prepared = null
                showing = cur
                _state.update { it.copy(songArtNow = SongArtNow(key.trackId, plan.parts.size, cur, plan.fromAi)) }
            }
            // Send the next part's scene into the other slot well before it starts.
            val next = showing + 1
            if (next < plan.parts.size && prepared == null && plan.parts[next].look != plan.parts[showing].look &&
                plan.parts[next].startMs - pos in 0..PREPARE_AHEAD_MS && SystemClock.elapsedRealtime() >= earlyRetryAt
            ) {
                val slot = freeSlot()
                if (send(slot, plan.parts[next].look, key)) {
                    prepared = Prepared(next, slot)
                } else {
                    earlyRetryAt = SystemClock.elapsedRealtime() + RETRY_MS
                }
            }
            delay(TICK_MS)
        }
    }

    private fun planFor(trackId: Long, lines: List<LyricLine>): SongArt.Plan {
        val np = nowPlaying.value
        val bpm = tempo.value?.takeIf { it.trackId == trackId }?.bpm?.toFloat() ?: 0f
        val key = aiKey.value
        if (np == null || !LyricsAi.looksLikeKey(key)) return SongArt.fallback(lines, bpm, title = np?.title.orEmpty())
        return SongArt.plan(transport, key, aiFree(), np.title, np.artist, lines, np.durationMs, bpm) { why ->
            log.w(TAG, "Song art AI: $why (using the song's mood instead)")
        }
    }

    /** The slot that isn't on screen (the device won't replace the picture that's showing). */
    private fun freeSlot(): String {
        val showing = engine.shows.value?.picture
        return SongArt.SLOTS.first { it != showing }
    }

    private suspend fun send(slot: String, look: Look, key: ArtKey): Boolean {
        while (libraryBusy() || _state.value.adding != null) delay(1_000)
        val file = drawn[Triple(look, key.screenW, key.screenH)] ?: withContext(Dispatchers.Default) {
            renderer.render(look, key.screenW, key.screenH)
        }.also { drawn[Triple(look, key.screenW, key.screenH)] = it }
        val result = sendLock.withLock { engine.installShow(slot, BUILD_ART, file) {} }
        if (result != LinkEngine.ShowResult.Done) log.w(TAG, "Song art $slot not sent: $result")
        return result == LinkEngine.ShowResult.Done
    }

    private companion object {
        const val TAG = "Pictures"
        const val PREFS = "pictures"
        const val KEY_SONG_ART = "song_art"
        const val BUILD_PHOTO = "photo"
        const val BUILD_ART = "art"

        /** The display keeps 8 shows (PROTOCOL §11). */
        const val MAX_SHOWS = 8
        const val MAX_INPUT_BYTES = 40 * 1024 * 1024

        const val SETTLE_MS = 4_000L
        const val LYRICS_WAIT_MS = 8_000L
        const val PREPARE_AHEAD_MS = 25_000L
        const val TICK_MS = 500L
        const val RETRY_MS = 15_000L
    }
}
