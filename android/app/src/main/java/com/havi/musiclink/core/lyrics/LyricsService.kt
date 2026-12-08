package com.havi.musiclink.core.lyrics

import android.content.Context
import com.havi.musiclink.core.CoreLog
import com.havi.musiclink.core.model.AppSettings
import com.havi.musiclink.core.model.LyricsStatus
import com.havi.musiclink.core.model.NowPlaying
import com.havi.musiclink.core.protocol.LyricLine
import com.havi.musiclink.core.protocol.TrackIds
import com.havi.musiclink.core.protocol.TrackLyrics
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
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Looks up lyrics for the current track on LRCLIB (exact `/api/get`, then `/api/search` by
 * duration) and publishes them as [current] (for the link engine) and [status] (for the UI).
 * Results, including "no lyrics", are cached in memory and on disk.
 */
internal class LyricsService(
    context: Context,
    scope: CoroutineScope,
    private val log: CoreLog,
    nowPlaying: StateFlow<NowPlaying?>,
    settings: StateFlow<AppSettings>,
    private val transliteration: Transliteration = IcuTransliteration(),
) {
    private data class Request(val trackId: Long, val query: LyricsQuery)

    private val _current = MutableStateFlow<TrackLyrics?>(null)

    /** Lyrics of the current track once known (empty lines = none); null while unknown or off. */
    val current: StateFlow<TrackLyrics?> = _current.asStateFlow()

    private val _status = MutableStateFlow(LyricsStatus.UNKNOWN)
    val status: StateFlow<LyricsStatus> = _status.asStateFlow()

    private val memory = object : LinkedHashMap<String, LyricsBody>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LyricsBody>?): Boolean = size > MEMORY_ENTRIES
    }
    // "lyrics2": entries are stored after romanization / the glyph guard (v1 stored raw text).
    // lyrics3 (v1.5): better Hindi / Urdu romanization and each line's feeling, so older copies
    // (lyrics2) are fetched again rather than read
    private val diskDir = File(context.applicationContext.filesDir, "lyrics3")

    init {
        scope.launch(Dispatchers.IO) { File(context.applicationContext.filesDir, "lyrics2").deleteRecursively() } // (the old cache)
        val requests = nowPlaying.map { np ->
            np?.let {
                Request(
                    TrackIds.of(it.title, it.artist, it.album),
                    LyricsQuery(it.title, it.artist, it.album, LrcLib.durationSec(it.durationMs)),
                )
            }
        }.distinctUntilChanged()
        val enabled = settings.map { it.sendLyrics }.distinctUntilChanged()
        scope.launch {
            combine(requests, enabled, ::Pair).collectLatest { (request, on) ->
                when {
                    !on -> setState(null, LyricsStatus.OFF)
                    request == null || request.query.title.isBlank() -> setState(null, LyricsStatus.UNKNOWN)
                    else -> lookUp(request)
                }
            }
        }
    }

    private suspend fun lookUp(request: Request) {
        val key = request.query.key
        synchronized(memory) { memory[key] }?.let {
            publish(request, it)
            return
        }
        setState(null, LyricsStatus.LOADING)
        delay(LOOKUP_DEBOUNCE_MS) // skipping through tracks: only look up the one that stays
        val body = withContext(Dispatchers.IO) {
            readDisk(key) ?: fetch(request.query)?.let { Romanizer.prepare(it, transliteration) }?.also { writeDisk(key, it) }
        }
        if (body == null) {
            // Offline or LRCLIB trouble: tell the device "none" for now, but don't remember it.
            publish(request, LyricsBody.NONE)
            return
        }
        // Only found lyrics stay in memory: "no lyrics" expires after NONE_TTL_MS, which the disk
        // copy checks (a memory entry would keep saying "none" until the app restarts).
        if (body.found) synchronized(memory) { memory[key] = body }
        val kind = (if (!body.found) "none" else if (body.synced) "synced" else "unsynced") +
            if (body.converted) ", romanized" else ""
        log.i(TAG, "Lyrics for “${request.query.title}”: $kind (${body.lines.size} lines)")
        publish(request, body)
    }

    private fun publish(request: Request?, body: LyricsBody) {
        _current.value = request?.let { TrackLyrics(it.trackId, body.synced, body.lines) }
        _status.value = when {
            !body.found -> LyricsStatus.NONE
            body.converted -> LyricsStatus.CONVERTED
            body.synced -> LyricsStatus.SYNCED
            else -> LyricsStatus.UNSYNCED
        }
    }

    private fun setState(lyrics: TrackLyrics?, status: LyricsStatus) {
        _current.value = lyrics
        _status.value = status
    }

    // ---- LRCLIB -----------------------------------------------------------------------------

    private sealed interface Http {
        class Ok(val body: String) : Http
        data object NotFound : Http
        data object Failed : Http
    }

    /**
     * The lyrics as LRCLIB has them, [LyricsBody.NONE] if it has none, or null when the lookup
     * failed. An exact match in another script (Hindi/Urdu) is kept only if search has no
     * Latin-script version of the same recording.
     */
    private fun fetch(query: LyricsQuery): LyricsBody? {
        var exact: LyricsBody? = null
        LrcLib.getUrl(query)?.let { url ->
            when (val response = get(url)) {
                is Http.Ok -> {
                    val record = parseOrNull { LrcLib.parseRecord(response.body) }
                    if (record != null && record.instrumental) return LyricsBody.NONE
                    val body = record?.body
                    if (body != null && body.found) {
                        if (body.isLatin) return body
                        exact = body
                    }
                }
                Http.NotFound -> Unit
                Http.Failed -> return null
            }
        }
        val found = exact
        return when (val response = get(LrcLib.searchUrl(query))) {
            is Http.Ok -> parseOrNull {
                val results = LrcLib.parseSearch(response.body)
                if (found != null) {
                    LrcLib.pickLatin(results, query.durationSec, query.title) ?: found
                } else {
                    LrcLib.pickBest(results, query.durationSec, query.title)
                }
            } ?: found
            Http.NotFound -> found ?: LyricsBody.NONE
            Http.Failed -> found
        }
    }

    private fun get(url: String): Http {
        val connection = try {
            URL(url).openConnection() as HttpURLConnection
        } catch (e: IOException) {
            return Http.Failed
        }
        return try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("User-Agent", LrcLib.USER_AGENT)
            connection.setRequestProperty("Accept", "application/json")
            when (val code = connection.responseCode) {
                200 -> connection.inputStream.use { input ->
                    // read at most one byte past the limit, so a huge answer can't fill the memory first
                    val out = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8 * 1024)
                    while (out.size() <= MAX_RESPONSE_BYTES) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                    }
                    if (out.size() > MAX_RESPONSE_BYTES) Http.Failed else Http.Ok(out.toString(Charsets.UTF_8.name()))
                }
                404 -> Http.NotFound
                else -> {
                    log.w(TAG, "LRCLIB answered HTTP $code")
                    Http.Failed
                }
            }
        } catch (e: IOException) {
            log.w(TAG, "Lyrics lookup failed: ${e.message ?: e.javaClass.simpleName}")
            Http.Failed
        } finally {
            connection.disconnect()
        }
    }

    private inline fun <T> parseOrNull(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: RuntimeException) {
        log.w(TAG, "Unreadable LRCLIB response: ${e.message}")
        null
    }

    // ---- disk cache: one small text file per track -------------------------------------------
    // Line 1: "SYNCED|PLAIN|NONE <savedAtMillis> [R]" (R = romanized); then "startMs<TAB>mood<TAB>text"
    // per line (mood: LyricMoods, found on the original words).

    private fun fileFor(key: String): File {
        val digest = MessageDigest.getInstance("SHA-1").digest(key.toByteArray(Charsets.UTF_8))
        return File(diskDir, digest.joinToString("") { "%02x".format(it) })
    }

    private fun readDisk(key: String): LyricsBody? = try {
        val file = fileFor(key)
        if (!file.isFile) {
            null
        } else {
            val lines = file.readLines(Charsets.UTF_8)
            val header = lines.firstOrNull()?.split(' ').orEmpty()
            val savedAt = header.getOrNull(1)?.toLongOrNull() ?: 0L
            val converted = header.getOrNull(2) == "R"
            when (header.firstOrNull()) {
                "NONE" -> if (System.currentTimeMillis() - savedAt < NONE_TTL_MS) LyricsBody.NONE else null
                "SYNCED", "PLAIN" -> LyricsBody(
                    synced = header[0] == "SYNCED",
                    converted = converted,
                    lines = lines.drop(1).map { line ->
                        val tab = line.indexOf('\t')
                        val tab2 = line.indexOf('\t', tab + 1)
                        LyricLine(line.substring(0, tab).toLong(), line.substring(tab2 + 1), line.substring(tab + 1, tab2).toInt())
                    },
                ).takeIf { it.found }
                else -> null
            }
        }
    } catch (e: IOException) {
        null
    } catch (e: RuntimeException) {
        null // corrupt entry: refetch
    }

    private fun writeDisk(key: String, body: LyricsBody) {
        try {
            diskDir.mkdirs()
            val kind = if (!body.found) "NONE" else if (body.synced) "SYNCED" else "PLAIN"
            val text = buildString {
                append(kind).append(' ').append(System.currentTimeMillis())
                if (body.converted) append(" R")
                append('\n')
                for (line in body.lines) {
                    append(line.startMs).append('\t').append(line.mood).append('\t')
                    append(line.text.replace('\n', ' ').replace('\r', ' ')).append('\n')
                }
            }
            fileFor(key).writeText(text, Charsets.UTF_8)
            val files = diskDir.listFiles().orEmpty()
            if (files.size > DISK_ENTRIES) {
                files.sortedBy { it.lastModified() }.take(files.size - DISK_ENTRIES).forEach { it.delete() }
            }
        } catch (e: IOException) {
            log.w(TAG, "Couldn't cache lyrics: ${e.message}")
        }
    }

    private companion object {
        const val TAG = "Lyrics"
        const val MEMORY_ENTRIES = 64
        const val DISK_ENTRIES = 300
        const val LOOKUP_DEBOUNCE_MS = 400L
        const val TIMEOUT_MS = 8_000
        const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024

        /** "No lyrics" is re-checked after a few days (LRCLIB grows). */
        const val NONE_TTL_MS = 3L * 24 * 60 * 60 * 1000
    }
}
