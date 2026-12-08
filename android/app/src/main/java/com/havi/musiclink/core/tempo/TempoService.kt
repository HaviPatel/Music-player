package com.havi.musiclink.core.tempo

import android.content.Context
import com.havi.musiclink.core.CoreLog
import com.havi.musiclink.core.lyrics.LrcLib
import com.havi.musiclink.core.model.NowPlaying
import com.havi.musiclink.core.protocol.TrackIds
import com.havi.musiclink.core.protocol.TrackTempo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * The current song's tempo (PROTOCOL.md §12), for the display's eyes to bob on the beat. Looked up
 * on Deezer by title and artist only while a display with eyes is connected; remembered on disk
 * (unknown tempos for a week, then asked again).
 */
internal class TempoService(
    context: Context,
    scope: CoroutineScope,
    private val log: CoreLog,
    nowPlaying: StateFlow<NowPlaying?>,
    /** True while a display that wants tempos (INFO bit6) is connected. */
    wanted: StateFlow<Boolean>,
) {
    private data class Request(val trackId: Long, val title: String, val artist: String, val durationSec: Long) {
        val key: String get() = listOf(artist, title).joinToString("\u0001") { it.trim().lowercase() } + "\u0001$durationSec"
    }

    private val _current = MutableStateFlow<TrackTempo?>(null)

    /** The current track's tempo once looked up (bpm 0 = none known); null while unknown. */
    val current: StateFlow<TrackTempo?> = _current.asStateFlow()

    private val memory = object : LinkedHashMap<String, Double>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Double>?): Boolean = size > MEMORY_ENTRIES
    }
    private val diskDir = File(context.applicationContext.filesDir, "tempo")

    init {
        val requests = nowPlaying.map { np ->
            np?.takeIf { it.title.isNotBlank() }?.let {
                Request(TrackIds.of(it.title, it.artist, it.album), it.title, it.artist, LrcLib.durationSec(it.durationMs))
            }
        }.distinctUntilChanged()
        scope.launch {
            combine(requests, wanted, ::Pair).collectLatest { (request, on) ->
                if (!on || request == null) {
                    _current.value = null
                    return@collectLatest
                }
                lookUp(request)
            }
        }
    }

    private suspend fun lookUp(request: Request) {
        synchronized(memory) { memory[request.key] }?.let {
            _current.value = TrackTempo(request.trackId, it)
            return
        }
        _current.value = null
        delay(LOOKUP_DEBOUNCE_MS) // skipping through songs: only look up the one that stays
        val bpm = withContext(Dispatchers.IO) { readDisk(request.key) ?: fetch(request)?.also { writeDisk(request.key, it) } }
        if (bpm == null) {
            // offline or Deezer trouble: "unknown" for now, but don't remember it
            _current.value = TrackTempo(request.trackId, 0.0)
            return
        }
        if (bpm > 0) synchronized(memory) { memory[request.key] = bpm }
        log.i(TAG, if (bpm > 0) "Tempo of “${request.title}”: ${"%.1f".format(bpm)} BPM" else "No tempo known for “${request.title}”")
        _current.value = TrackTempo(request.trackId, bpm)
    }

    /** The tempo (0.0 = Deezer has none for this song), or null when the lookup failed. */
    private fun fetch(r: Request): Double? {
        for (url in listOf(Deezer.searchUrl(r.title, r.artist), Deezer.looseSearchUrl(r.title, r.artist))) {
            val json = get(url)?.takeUnless(Deezer::isError) ?: return null
            val hits = Deezer.rank(Deezer.parseSearch(json), r.title, r.artist, r.durationSec)
            if (hits.isEmpty()) continue
            for (hit in hits.take(3)) { // the same song is often listed several times, not all with a tempo
                val track = get(Deezer.trackUrl(hit.id))?.takeUnless(Deezer::isError) ?: return null
                Deezer.parseBpm(track)?.let { return it }
            }
            return 0.0
        }
        return 0.0
    }

    private fun get(url: String): String? {
        val connection = try {
            URL(url).openConnection() as HttpURLConnection
        } catch (e: IOException) {
            return null
        }
        return try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("User-Agent", LrcLib.USER_AGENT)
            connection.setRequestProperty("Accept", "application/json")
            if (connection.responseCode != 200) {
                log.w(TAG, "Deezer answered HTTP ${connection.responseCode}")
                return null
            }
            connection.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8 * 1024)
                while (out.size() <= MAX_RESPONSE_BYTES) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                }
                if (out.size() > MAX_RESPONSE_BYTES) null else out.toString(Charsets.UTF_8.name())
            }
        } catch (e: IOException) {
            log.w(TAG, "Tempo lookup failed: ${e.message ?: e.javaClass.simpleName}")
            null
        } finally {
            connection.disconnect()
        }
    }

    // ---- disk: "<bpm> <savedAtMillis>" per song ----------------------------------------------

    private fun file(key: String): File {
        val hash = MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(diskDir, "$hash.txt")
    }

    private fun readDisk(key: String): Double? {
        val f = file(key)
        if (!f.isFile) return null
        val parts = runCatching { f.readText().trim().split(' ') }.getOrNull() ?: return null
        val bpm = parts.getOrNull(0)?.toDoubleOrNull() ?: return null
        val at = parts.getOrNull(1)?.toLongOrNull() ?: 0L
        if (bpm <= 0 && System.currentTimeMillis() - at > NONE_TTL_MS) return null // ask again
        return bpm
    }

    private fun writeDisk(key: String, bpm: Double) {
        runCatching {
            diskDir.mkdirs()
            file(key).writeText("$bpm ${System.currentTimeMillis()}")
        }
    }

    private companion object {
        const val TAG = "Tempo"
        const val MEMORY_ENTRIES = 200
        const val LOOKUP_DEBOUNCE_MS = 1_200L
        const val TIMEOUT_MS = 10_000
        const val MAX_RESPONSE_BYTES = 512 * 1024
        const val NONE_TTL_MS = 7L * 24 * 60 * 60 * 1000
    }
}
