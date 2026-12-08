package com.havi.musiclink.core.lyrics

import android.content.Context
import com.havi.musiclink.core.CoreLog
import com.havi.musiclink.core.model.AppSettings
import com.havi.musiclink.core.model.LyricsStatus
import com.havi.musiclink.core.model.NowPlaying
import com.havi.musiclink.core.protocol.TrackIds
import com.havi.musiclink.core.protocol.TrackLyrics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
 *
 * With AI lyrics on and a key ([AppSettings.aiLyrics], [aiKey]) the word-list version goes out
 * first, then [ai] asks Nemotron about the song once, and the improved version replaces it (the
 * device gets the lyrics again); next time the saved answer goes out straight away.
 */
internal class LyricsService(
    context: Context,
    private val scope: CoroutineScope,
    private val log: CoreLog,
    nowPlaying: StateFlow<NowPlaying?>,
    private val settings: StateFlow<AppSettings>,
    private val ai: LyricsAiService? = null,
    private val aiKey: StateFlow<String> = MutableStateFlow(""),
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

    // (declared before init: its collector can start right away on Main.immediate)
    /** The song being looked up (AI answers for any other are saved but not published). */
    @Volatile
    private var currentRequest: Request? = null
    private var aiJob: Job? = null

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
        // (turning AI on or saving a key looks the current song up again, so it's improved right away)
        val aiReady = combine(settings.map { it.aiLyrics }, aiKey.map { LyricsAi.looksLikeKey(it) }) { on, key -> on && key && ai != null }
            .distinctUntilChanged()
        scope.launch {
            combine(requests, enabled, aiReady, ::Triple).collectLatest { (request, on, withAi) ->
                aiJob?.cancel()
                currentRequest = request.takeIf { on }
                when {
                    !on -> setState(null, LyricsStatus.OFF)
                    request == null || request.query.title.isBlank() -> setState(null, LyricsStatus.UNKNOWN)
                    else -> lookUp(request, withAi)
                }
            }
        }
    }

    private suspend fun lookUp(request: Request, withAi: Boolean) {
        val key = request.query.key
        if (withAi && ai != null) {
            withContext(Dispatchers.IO) { ai.cached(key) }?.let {
                publish(request, it)
                return
            }
        }
        synchronized(memory) { memory[key] }?.let {
            publish(request, it)
            if (withAi) startAi(request, null, it)
            return
        }
        setState(null, LyricsStatus.LOADING)
        delay(LOOKUP_DEBOUNCE_MS) // skipping through tracks: only look up the one that stays
        var raw: LyricsBody? = null
        val body = withContext(Dispatchers.IO) {
            readDisk(key) ?: fetch(request.query)?.also { raw = it }?.let { Romanizer.prepare(it, transliteration) }?.also { writeDisk(key, it) }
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
        // (found lyrics the device can't draw, e.g. Punjabi: the AI may romanize them)
        if (withAi && (body.found || raw?.found == true)) startAi(request, raw, body)
    }

    /**
     * Asks the AI about [request]'s song in the background, once it has stayed on for a moment.
     * Not tied to the lookup: a skipped song's answer is still saved for next time. [raw]: the
     * lyrics as found (fetched again if only the word-list version is at hand).
     */
    private fun startAi(request: Request, raw: LyricsBody?, prepared: LyricsBody) {
        val service = ai ?: return
        aiJob = scope.launch(Dispatchers.IO) {
            delay(AI_SETTLE_MS)
            if (currentRequest != request) return@launch
            val original = raw ?: fetch(request.query)?.takeIf { it.found } ?: return@launch
            val improved = service.improve(
                key = request.query.key,
                original = original,
                prepared = prepared,
                title = request.query.title,
                artist = request.query.artist,
                apiKey = aiKey.value,
                free = settings.value.aiFree,
            ) { currentRequest == request } ?: return@launch
            if (currentRequest == request && improved.found) publish(request, improved)
        }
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

    // ---- disk cache: one small text file per track (LyricsCacheFile) -------------------------

    private fun fileFor(key: String): File {
        val digest = MessageDigest.getInstance("SHA-1").digest(key.toByteArray(Charsets.UTF_8))
        return File(diskDir, digest.joinToString("") { "%02x".format(it) })
    }

    private fun readDisk(key: String): LyricsBody? = try {
        val file = fileFor(key)
        if (!file.isFile) null else LyricsCacheFile.decode(file.readLines(Charsets.UTF_8), System.currentTimeMillis(), NONE_TTL_MS)
    } catch (e: IOException) {
        null
    }

    private fun writeDisk(key: String, body: LyricsBody) {
        try {
            diskDir.mkdirs()
            fileFor(key).writeText(LyricsCacheFile.encode(body, System.currentTimeMillis()), Charsets.UTF_8)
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

        /** A song must stay on this long before the AI is asked (free plans count requests). */
        const val AI_SETTLE_MS = 2_500L
        const val TIMEOUT_MS = 8_000
        const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024

        /** "No lyrics" is re-checked after a few days (LRCLIB grows). */
        const val NONE_TTL_MS = 3L * 24 * 60 * 60 * 1000
    }
}
