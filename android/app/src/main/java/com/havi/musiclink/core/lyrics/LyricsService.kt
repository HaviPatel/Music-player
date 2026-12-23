package com.havi.musiclink.core.lyrics

import android.content.Context
import com.havi.musiclink.core.CoreLog
import com.havi.musiclink.core.media.UpNextTrack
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
 *
 * While a song plays, the next one in the player's queue ([upNext]) is looked up and improved
 * ahead of time, so when it starts its finished lyrics go out once, from the first second.
 *
 * Lyrics timed for another version of the song are kept and fitted to the one playing
 * ([LyricsFit]); [nudgeLyrics] moves the current song's lyrics earlier or later and remembers it
 * for that song ([nudge], docs/LYRICS-SYNC.md).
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
    private val upNext: StateFlow<UpNextTrack?> = MutableStateFlow(null),
) {
    private data class Request(val trackId: Long, val query: LyricsQuery)

    /**
     * Lyrics of an upcoming song, found (and maybe improved) before it plays. Kept as LRCLIB timed
     * them: they're fitted to the song's length when it starts ([fitAhead]).
     */
    private class Ahead(val found: FoundLyrics, val prepared: LyricsBody) {
        val recordSec: Double get() = found.recordSec
        val raw: LyricsBody get() = found.body

        @Volatile
        var improved: LyricsBody? = null
    }

    private data class AheadInput(val current: Request?, val next: LyricsQuery?, val on: Boolean, val withAi: Boolean)

    private val _current = MutableStateFlow<TrackLyrics?>(null)

    /** Lyrics of the current track once known (empty lines = none); null while unknown or off. */
    val current: StateFlow<TrackLyrics?> = _current.asStateFlow()

    private val _status = MutableStateFlow(LyricsStatus.UNKNOWN)
    val status: StateFlow<LyricsStatus> = _status.asStateFlow()

    private val _nudge = MutableStateFlow<Int?>(null)

    /**
     * The current song's lyrics nudge in ms (positive = later), or null while it has no synced
     * lyrics to nudge.
     */
    val nudge: StateFlow<Int?> = _nudge.asStateFlow()

    /** The lyrics last published, before the nudge: what a nudge re-publishes. */
    @Volatile
    private var shown: Pair<Request, LyricsBody>? = null
    private var nudgeJob: Job? = null
    private val nudges = context.applicationContext.getSharedPreferences(NUDGE_PREFS, Context.MODE_PRIVATE)

    private val memory = object : LinkedHashMap<String, LyricsBody>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LyricsBody>?): Boolean = size > MEMORY_ENTRIES
    }
    // "lyrics2": entries are stored after romanization / the glyph guard (v1 stored raw text).
    // lyrics3 (v1.5): better Hindi / Urdu romanization and each line's feeling, so older copies
    // (lyrics2) are fetched again rather than read.
    // lyrics4: lyrics of another version are kept and fitted (lyrics3 said "none" for those songs)
    private val diskDir = File(context.applicationContext.filesDir, "lyrics4")

    // (declared before init: its collector can start right away on Main.immediate)
    /** The song being looked up (AI answers for any other are saved but not published). */
    @Volatile
    private var currentRequest: Request? = null
    private var aiJob: Job? = null

    /** Upcoming songs by [LyricsQuery.songKey] (a queue entry often has no length). */
    private val ahead = object : LinkedHashMap<String, Ahead>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Ahead>?): Boolean = size > AHEAD_ENTRIES
    }

    /** The upcoming song being fetched ahead ([LyricsQuery.songKey]), and its job. */
    @Volatile
    private var aheadWanted: String? = null
    private var aheadJob: Job? = null
    private var aheadJobKey: String? = null

    init {
        scope.launch(Dispatchers.IO) {
            for (old in listOf("lyrics2", "lyrics3")) File(context.applicationContext.filesDir, old).deleteRecursively() // (old caches)
        }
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
        val nextQueries = upNext.map { t ->
            t?.let { LyricsQuery(it.title, it.artist, it.album, LrcLib.durationSec(it.durationMs)) }
        }.distinctUntilChanged()
        scope.launch {
            combine(requests, nextQueries, enabled, aiReady, ::AheadInput).collect { planAhead(it) }
        }
    }

    /**
     * Starts fetching the next song's lyrics once the current one has stayed on for a while
     * (skipping through songs costs nothing). A fetch already running for the song that just
     * started is left to finish: its answer is still wanted.
     */
    private fun planAhead(input: AheadInput) {
        val next = input.next?.takeIf {
            input.on && input.current != null && it.title.isNotBlank() && it.songKey != input.current.query.songKey
        }
        aheadWanted = next?.songKey
        val running = aheadJobKey
        if (aheadJob?.isActive == true && running != null && (running == next?.songKey || running == input.current?.query?.songKey)) return
        aheadJob?.cancel()
        aheadJob = null
        aheadJobKey = null
        if (next == null) return
        val key = next.songKey
        aheadJobKey = key
        aheadJob = scope.launch(Dispatchers.IO) {
            delay(AHEAD_SETTLE_MS)
            fetchAhead(next, input.withAi) { aheadWanted == key || currentRequest?.query?.songKey == key }
        }
    }

    /** Looks [query] up and has the AI improve it (if on), keeping the result in [ahead]. Blocking. */
    private fun fetchAhead(query: LyricsQuery, withAi: Boolean, wanted: () -> Boolean) {
        val key = query.songKey
        val existing = synchronized(ahead) { ahead[key] }
        if (existing != null && (!withAi || existing.improved != null)) return
        val entry = existing ?: run {
            val found = fetchFound(query)?.takeIf { it.body.found } ?: return
            if (!wanted()) return
            Ahead(found, Romanizer.prepare(found.body, transliteration)).also {
                synchronized(ahead) { ahead[key] = it }
                log.i(TAG, "Lyrics ready ahead for “${query.title}” (${found.body.lines.size} lines)")
            }
        }
        val service = ai ?: return
        if (!withAi) return
        entry.improved = service.improve(
            key = AHEAD_KEY_PREFIX + key,
            original = entry.raw,
            prepared = entry.prepared,
            title = query.title,
            artist = query.artist,
            apiKey = aiKey.value,
            free = settings.value.aiFree,
            stillWanted = wanted,
        )?.takeIf { it.found }
    }

    /** Lyrics fetched ahead for [request]'s song, if they belong to the same recording. */
    private fun aheadFor(request: Request): Ahead? {
        val entry = synchronized(ahead) { ahead[request.query.songKey] } ?: return null
        return entry.takeIf { LrcLib.sameRecording(it.recordSec, request.query.durationSec) }
    }

    /** [body] (from [entry]) fitted to [request]'s song length ([LyricsFit]). */
    private fun fitAhead(entry: Ahead, request: Request, body: LyricsBody): LyricsBody =
        LyricsFit.fit(body, entry.recordSec, request.query.durationSec.toDouble(), listOf(request.query.title, entry.found.recordTitle))

    private suspend fun lookUp(request: Request, withAi: Boolean) {
        val key = request.query.key
        if (withAi && ai != null) {
            withContext(Dispatchers.IO) { ai.cached(key) }?.let {
                publish(request, it)
                return
            }
        }
        aheadFor(request)?.let { entry ->
            val improved = entry.improved?.takeIf { withAi }?.let { fitAhead(entry, request, it) }
            val prepared = fitAhead(entry, request, entry.prepared)
            withContext(Dispatchers.IO) {
                if (improved != null) ai?.adopt(key, improved)
                if (prepared.found) writeDisk(key, prepared)
            }
            if (prepared.found) synchronized(memory) { memory[key] = prepared }
            log.i(TAG, "Lyrics for “${request.query.title}”: fetched ahead${if (improved != null) ", AI improved" else ""}")
            publish(request, improved ?: prepared)
            if (withAi && improved == null) startAi(request, fitAhead(entry, request, entry.raw), prepared)
            return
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
                // (fetched ahead and answered while this song waited: no second request)
                reuse = { aheadFor(request)?.let { entry -> entry.improved?.let { fitAhead(entry, request, it) } } },
            ) { currentRequest == request } ?: return@launch
            // Published on the main thread, where songs change: checked and shown in one step, so an
            // answer for the song just skipped can't land on top of the next song's lyrics.
            withContext(Dispatchers.Main) {
                if (currentRequest == request && improved.found) publish(request, improved)
            }
        }
    }

    private fun publish(request: Request?, body: LyricsBody) {
        shown = request?.let { it to body }
        val nudgeMs = if (request != null && body.found && body.synced) nudgeFor(request.query) else null
        nudgeJob?.cancel()
        _nudge.value = nudgeMs
        _current.value = request?.let { TrackLyrics(it.trackId, body.synced, LyricsNudge.shift(body.lines, nudgeMs ?: 0)) }
        _status.value = when {
            !body.found -> LyricsStatus.NONE
            body.converted -> LyricsStatus.CONVERTED
            body.synced -> LyricsStatus.SYNCED
            else -> LyricsStatus.UNSYNCED
        }
    }

    private fun setState(lyrics: TrackLyrics?, status: LyricsStatus) {
        shown = null
        nudgeJob?.cancel()
        _nudge.value = null
        _current.value = lyrics
        _status.value = status
    }

    // ---- the per-song nudge ------------------------------------------------------------------

    /**
     * Moves the current song's synced lyrics [deltaMs] later (negative: earlier) and remembers it
     * for this song. The screen shows the new value at once; the display gets the moved lyrics
     * once the taps stop for a moment (one resend, not one per tap).
     */
    fun nudgeLyrics(deltaMs: Int) {
        val (request, body) = shown ?: return
        if (!body.found || !body.synced) return
        setNudge(request, body, LyricsNudge.clamp((_nudge.value ?: 0) + deltaMs))
    }

    /** Back to the lyrics' own timing for the current song. */
    fun resetLyricsNudge() {
        val (request, body) = shown ?: return
        if (!body.found || !body.synced) return
        setNudge(request, body, 0)
    }

    private fun setNudge(request: Request, body: LyricsBody, ms: Int) {
        if (_nudge.value == ms) return
        _nudge.value = ms
        saveNudge(request.query, ms)
        log.i(TAG, "Lyrics of “${request.query.title}” moved ${LyricsNudge.label(ms)}")
        nudgeJob?.cancel()
        nudgeJob = scope.launch {
            delay(NUDGE_SEND_DELAY_MS)
            if (shown?.first == request) {
                _current.value = TrackLyrics(request.trackId, body.synced, LyricsNudge.shift(body.lines, ms))
            }
        }
    }

    private fun nudgeKey(query: LyricsQuery): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(query.key.toByteArray(Charsets.UTF_8))
        return digest.take(10).joinToString("") { "%02x".format(it) }
    }

    /** Saved as "ms:lastUsed" per song (its length included: another version has its own). */
    private fun nudgeFor(query: LyricsQuery): Int =
        nudges.getString(nudgeKey(query), null)?.substringBefore(':')?.toIntOrNull()?.let(LyricsNudge::clamp) ?: 0

    private fun saveNudge(query: LyricsQuery, ms: Int) {
        val editor = nudges.edit()
        if (ms == 0) {
            editor.remove(nudgeKey(query))
        } else {
            editor.putString(nudgeKey(query), "$ms:${System.currentTimeMillis()}")
            val all = nudges.all
            if (all.size >= NUDGE_ENTRIES) {
                // keep the songs nudged most recently
                all.entries.sortedBy { (it.value as? String)?.substringAfter(':')?.toLongOrNull() ?: 0L }
                    .take(all.size - NUDGE_ENTRIES + 1)
                    .forEach { editor.remove(it.key) }
            }
        }
        editor.apply()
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
    private fun fetch(query: LyricsQuery): LyricsBody? = fetchFound(query)?.fittedTo(query.durationSec, query.title)

    /**
     * [fetch] as LRCLIB timed it, with the length and title of the recording the lyrics came
     * from (not yet fitted to the song: [FoundLyrics.fittedTo]).
     */
    private fun fetchFound(query: LyricsQuery): FoundLyrics? {
        var exact: FoundLyrics? = null
        LrcLib.getUrl(query)?.let { url ->
            when (val response = get(url)) {
                is Http.Ok -> {
                    val record = parseOrNull { LrcLib.parseRecord(response.body) }
                    if (record != null && record.instrumental) return FoundLyrics(LyricsBody.NONE, record.duration, record.trackName)
                    val body = record?.body
                    if (record != null && body != null && body.found) {
                        val found = FoundLyrics(body, record.duration, record.trackName)
                        // (the same recording, synced and drawable: nothing better to look for)
                        if (body.isLatin && body.synced) return found
                        exact = found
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
                when {
                    found == null -> LrcLib.pickBestFound(results, query.durationSec, query.title) ?: FoundLyrics(LyricsBody.NONE, 0.0)
                    !found.body.isLatin -> LrcLib.pickLatinFound(results, query.durationSec, query.title) ?: found
                    // the exact match has no times: a synced copy of the same recording beats it
                    else -> LrcLib.pickLatinFound(results, query.durationSec, query.title)?.takeIf { it.body.synced } ?: found
                }
            } ?: found
            Http.NotFound -> found ?: FoundLyrics(LyricsBody.NONE, 0.0)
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

        /** The current song must stay on this long before the next one is fetched ahead. */
        const val AHEAD_SETTLE_MS = 10_000L
        const val AHEAD_ENTRIES = 4

        /** AI answers fetched ahead are saved under the song without its length (a queue entry has none). */
        const val AHEAD_KEY_PREFIX = "ahead\u0001"
        const val TIMEOUT_MS = 8_000
        const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024

        /** "No lyrics" is re-checked after a few days (LRCLIB grows). */
        const val NONE_TTL_MS = 3L * 24 * 60 * 60 * 1000

        const val NUDGE_PREFS = "lyrics_nudge"
        const val NUDGE_ENTRIES = 500

        /** Taps on the nudge are gathered this long before the moved lyrics go to the display. */
        const val NUDGE_SEND_DELAY_MS = 700L
    }
}
