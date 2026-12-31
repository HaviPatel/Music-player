package com.havi.musiclink.core.web

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import com.havi.musiclink.core.CoreLog
import com.havi.musiclink.core.art.coverColorsOf
import com.havi.musiclink.core.lyrics.WordTiming
import com.havi.musiclink.core.media.PlayerQueue
import com.havi.musiclink.core.media.QueueArt
import com.havi.musiclink.core.media.UpNext
import com.havi.musiclink.core.model.AppSettings
import com.havi.musiclink.core.model.LyricsStatus
import com.havi.musiclink.core.model.MediaCommand
import com.havi.musiclink.core.model.NowPlaying
import com.havi.musiclink.core.protocol.TrackLyrics
import com.havi.musiclink.core.protocol.TrackTempo
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Inet4Address
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Settings ▸ This Phone ▸ Web Player, as the screen shows it. */
data class WebPlayerStatus(
    val on: Boolean = false,
    val running: Boolean = false,
    val port: Int = 0,
    /** Other devices on the Wi-Fi may connect (with the code). */
    val lan: Boolean = false,
    /** The address to type on a computer, e.g. "http://192.168.1.23:8765", or null without Wi-Fi. */
    val wifiAddress: String? = null,
    val code: String = "",
    val paired: Int = 0,
    val error: String? = null,
) {
    val phoneAddress: String get() = "http://127.0.0.1:$port"
}

/**
 * The Web Player (docs/WEB-PLAYER.md): while it's on, [WebPlayerServer] serves the web player page
 * and what the phone is playing (song, cover, lyrics with word times) to a browser on this phone or
 * on the same Wi-Fi, and takes its play / pause / skip / seek / lyrics timing back to the phone.
 * The page's files come from the app's assets ("web/", copied from the repo's web/ at build time).
 */
internal class WebBridge(
    private val app: Application,
    private val scope: CoroutineScope,
    private val log: CoreLog,
    private val settings: StateFlow<AppSettings>,
    private val nowPlaying: StateFlow<NowPlaying?>,
    private val lyrics: StateFlow<TrackLyrics?>,
    private val lyricsStatus: StateFlow<LyricsStatus>,
    private val nudge: StateFlow<Int?>,
    private val tempo: StateFlow<TrackTempo?>,
    private val queue: StateFlow<PlayerQueue>,
    private val queueArt: StateFlow<Map<Long, QueueArt>>,
    /** Set while a browser is watching (the repository looks up the song's tempo then, for the beat). */
    private val watching: MutableStateFlow<Boolean>,
    private val controls: Controls,
) {
    interface Controls {
        fun media(command: MediaCommand)
        fun seekTo(positionMs: Long)
        fun nudgeLyrics(deltaMs: Int)
        fun playQueueItem(id: Long)
    }

    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val auth = WebPlayerAuth(
        initialKeys = prefs.getStringSet(KEY_KEYS, emptySet()).orEmpty(),
        onChanged = { keys ->
            prefs.edit().putStringSet(KEY_KEYS, keys).apply()
            refreshStatus()
        },
    )
    private val fileCache = HashMap<String, ByteArray?>()
    private val server = WebPlayerServer(auth, Source(), ::file, { log.i(TAG, it) })

    private val _status = MutableStateFlow(WebPlayerStatus())
    val status: StateFlow<WebPlayerStatus> = _status.asStateFlow()

    // What the server threads read (written on the main thread).
    @Volatile private var np: NowPlaying? = null
    @Volatile private var lyricsJson: String = WebPlayerJson.lyrics("", false, emptyList())
    @Volatile private var lyricsId: String = ""
    @Volatile private var coverId: String = ""
    @Volatile private var coverBytes: ByteArray? = null
    @Volatile private var bpm: Double = 0.0
    @Volatile private var colors: IntArray? = null
    @Volatile private var queueJson: String = WebPlayerJson.queue("", emptyList())
    @Volatile private var queueId: String = ""
    @Volatile private var queueCovers: Map<Long, ByteArray> = emptyMap()

    private var wifi: String? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    fun start() {
        server.onWatchers = { n -> watching.value = n > 0 }
        scope.launch {
            settings.map { it.webPlayer to it.webPlayerLan }.distinctUntilChanged().collectLatest { (on, lan) -> apply(on, lan) }
        }
        scope.launch {
            nowPlaying.collect {
                np = it
                server.changed()
            }
        }
        scope.launch {
            nowPlaying.map { it?.artwork to (it?.let { n -> "${n.title}\u001F${n.artist}" } ?: "") }.distinctUntilChanged().collectLatest { (art, key) ->
                if (art == null) {
                    coverId = ""
                    coverBytes = null
                    colors = null
                } else {
                    val id = Integer.toHexString("$key|${System.identityHashCode(art)}|${art.generationId}".hashCode())
                    if (id != coverId) {
                        val (bytes, cc) = withContext(Dispatchers.Default) { jpeg(art, COVER_PX) to coverColorsOf(art) }
                        coverBytes = bytes
                        coverId = if (bytes != null) id else ""
                        colors = cc?.takeIf { it.hasColors }?.let { intArrayOf(it.main, it.second) }
                    }
                }
                server.changed()
            }
        }
        scope.launch {
            combine(lyrics, tempo, nowPlaying.map { it?.durationMs ?: 0L }.distinctUntilChanged()) { ly, tp, dur -> Triple(ly, tp, dur) }
                .collectLatest { (ly, tp, dur) ->
                    val b = tp?.takeIf { ly == null || it.trackId == ly.trackId }?.bpm ?: 0.0
                    bpm = b
                    val (id, json) = withContext(Dispatchers.Default) { lyricsJsonOf(ly, dur, b) }
                    lyricsJson = json
                    lyricsId = id
                    server.changed()
                }
        }
        scope.launch { combine(lyricsStatus, nudge) { s, n -> s to n }.collect { server.changed() } }
        scope.launch {
            combine(queue, queueArt, nowPlaying.map { (it?.title ?: "") to (it?.artist ?: "") }.distinctUntilChanged()) { q, art, ta -> Triple(q, art, ta) }
                .collectLatest { (q, art, ta) ->
                    val upcoming = UpNext.upcoming(q.entries, q.activeId, ta.first, ta.second, QUEUE_MAX)
                    val covers = withContext(Dispatchers.Default) {
                        upcoming.mapNotNull { e -> art[e.id]?.bitmap?.let { bmp -> jpeg(bmp, QUEUE_COVER_PX)?.let { e.id to it } } }.toMap()
                    }
                    val items = upcoming.map { e ->
                        val a = art[e.id]
                        WebQueueItem(e.id, e.track.title, e.track.artist, e.track.durationMs, if (covers.containsKey(e.id)) "q" else a?.url.orEmpty())
                    }
                    val id = Integer.toHexString(items.hashCode())
                    queueCovers = covers
                    queueJson = WebPlayerJson.queue(id, items)
                    queueId = id
                    server.changed()
                }
        }
    }

    /**
     * The website (the one on the home screen) with a one-time link: it pairs with this phone's app
     * by itself, no code (valid 2 minutes). Null when off. If that browser won't let the website
     * reach the app, the page opens the app's own copy of the player with the same link.
     */
    fun phoneLink(): String? {
        val s = _status.value
        if (!s.running) return null
        return "$SITE_URL#link=${auth.newLink()}&port=${s.port}"
    }

    fun newCode() = auth.newCode()

    fun forgetBrowsers() = auth.forgetAll()

    private fun apply(on: Boolean, lan: Boolean) {
        server.stop()
        watchNetwork(on)
        var error: String? = null
        if (on) {
            try {
                server.start(WebPlayerServer.DEFAULT_PORT, lan)
            } catch (e: IOException) {
                error = e.message ?: "couldn't start"
                log.w(TAG, "Web Player couldn't start", e)
            }
        }
        refreshStatus(error)
    }

    private fun refreshStatus(error: String? = _status.value.error) {
        val s = settings.value
        val port = server.port
        _status.value = WebPlayerStatus(
            on = s.webPlayer,
            running = server.running,
            port = port,
            lan = s.webPlayerLan,
            wifiAddress = wifi?.takeIf { s.webPlayerLan && port > 0 }?.let { "http://$it:$port" },
            code = auth.code,
            paired = auth.pairedCount,
            error = if (s.webPlayer) error else null,
        )
    }

    // ---- Wi-Fi address ------------------------------------------------------------------------

    private fun watchNetwork(on: Boolean) {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        networkCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        networkCallback = null
        wifi = null
        if (!on) return
        wifi = ipv4(cm.getLinkProperties(cm.activeNetwork))
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = update(linkProperties)
            override fun onLost(network: Network) = update(null)
            private fun update(lp: LinkProperties?) {
                scope.launch {
                    wifi = ipv4(lp ?: cm.getLinkProperties(cm.activeNetwork))
                    refreshStatus()
                }
            }
        }
        networkCallback = callback
        runCatching { cm.registerDefaultNetworkCallback(callback) }
    }

    private fun ipv4(lp: LinkProperties?): String? =
        lp?.linkAddresses?.map { it.address }?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress && !it.isLinkLocalAddress }?.hostAddress

    // ---- what the server hands out ------------------------------------------------------------

    private inner class Source : WebPlayerServer.Source {
        override fun state(): String {
            val n = np
            val track = n?.let {
                WebTrack(
                    title = it.title, artist = it.artist, album = it.album, app = it.appLabel,
                    durationMs = it.durationMs, positionMs = it.livePositionMs(), playing = it.isPlaying,
                    speed = it.playbackSpeed, coverId = coverId,
                    canSeek = it.actions.seek, canPrevious = it.actions.previous, canNext = it.actions.next,
                )
            }
            return WebPlayerJson.state(track, lyricsId, statusName(lyricsStatus.value), nudge.value, bpm, queueId, colors)
        }

        override fun lyrics(): String = lyricsJson

        override fun queue(): String = queueJson

        override fun queueCover(id: Long): ByteArray? = queueCovers[id]

        override fun cover(id: String): ByteArray? = coverBytes?.takeIf { id.isNotEmpty() && id == coverId }

        override fun command(name: String, value: Long): Boolean {
            if (np == null) return false
            log.i(TAG, "From the browser: $name${if (name == "seek" || name == "nudge") " $value" else ""}")
            scope.launch(Dispatchers.Main) {
                when (name) {
                    "play" -> controls.media(MediaCommand.PLAY)
                    "pause" -> controls.media(MediaCommand.PAUSE)
                    "toggle" -> controls.media(MediaCommand.TOGGLE)
                    "next" -> controls.media(MediaCommand.NEXT)
                    "previous" -> controls.media(MediaCommand.PREVIOUS)
                    "seek" -> controls.seekTo(value.coerceAtLeast(0))
                    "nudge" -> controls.nudgeLyrics(value.coerceIn(-5_000L, 5_000L).toInt())
                    "queue" -> controls.playQueueItem(value)
                }
            }
            return true
        }
    }

    private fun statusName(s: LyricsStatus) = when (s) {
        LyricsStatus.LOADING -> "loading"
        LyricsStatus.SYNCED, LyricsStatus.CONVERTED -> "synced"
        LyricsStatus.UNSYNCED -> "unsynced"
        LyricsStatus.NONE -> "none"
        LyricsStatus.OFF -> "off"
        LyricsStatus.UNKNOWN -> "unknown"
    }

    /** The lyrics JSON with each word's time worked out the way the display and the watch do it. */
    private fun lyricsJsonOf(ly: TrackLyrics?, durationMs: Long, bpm: Double): Pair<String, String> {
        val lines = ly?.lines.orEmpty()
        if (ly == null || lines.isEmpty()) return "" to WebPlayerJson.lyrics("", false, emptyList())
        val starts = lines.map { it.startMs }
        val web = lines.mapIndexed { i, line ->
            val words = WordTiming.words(line.text)
            val ms = if (ly.synced) {
                val slot = WordTiming.slotMs(starts, i, synced = true, durationMs = durationMs)
                WordTiming.at(words, slot, bpm, synced = true).map { (it.toLong() * slot / 1000).toInt() }.toIntArray()
            } else {
                null
            }
            WebLine(if (ly.synced) line.startMs else 0, words, ms, line.mood)
        }
        val id = Integer.toHexString("${ly.trackId}|${ly.synced}|${lines.hashCode()}|$bpm".hashCode())
        return id to WebPlayerJson.lyrics(id, ly.synced, web)
    }

    private fun jpeg(art: Bitmap, px: Int): ByteArray? = if (art.isRecycled) null else try {
        val scale = px.toFloat() / maxOf(art.width, art.height)
        val small = if (scale < 1f) {
            Bitmap.createScaledBitmap(art, (art.width * scale).roundToInt().coerceAtLeast(1), (art.height * scale).roundToInt().coerceAtLeast(1), true)
        } else {
            art
        }
        ByteArrayOutputStream().use { out ->
            small.compress(Bitmap.CompressFormat.JPEG, COVER_QUALITY, out)
            out.toByteArray()
        }
    } catch (e: Exception) {
        log.w(TAG, "Couldn't make the cover for the Web Player", e)
        null
    }

    /** The page's files from the app's assets (read once). */
    private fun file(name: String): ByteArray? = synchronized(fileCache) {
        fileCache.getOrPut(name) {
            try {
                app.assets.open("web/$name").use { it.readBytes() }
            } catch (_: IOException) {
                if (name == "index.html") MISSING_PAGE.toByteArray() else null
            }
        }
    }

    companion object {
        private const val TAG = "WebPlayer"
        private const val SITE_URL = WebPlayerServer.PAGES_ORIGIN + "/Music-player/"
        private const val PREFS = "web_player"
        private const val KEY_KEYS = "keys"
        private const val COVER_PX = 640
        private const val COVER_QUALITY = 88
        private const val QUEUE_MAX = 25
        private const val QUEUE_COVER_PX = 160
        private const val MISSING_PAGE =
            "<!doctype html><meta charset=utf-8><title>Music Link</title><p style=\"font:18px system-ui;padding:24px\">" +
                "This build of the app has no web player page. Open https://havipatel.github.io/Music-player/ instead.</p>"
    }
}
