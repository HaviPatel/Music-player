package com.havi.musiclink.wear

import android.content.Context
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import androidx.wear.tiles.TileService
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import com.havi.musiclink.wear.tile.MusicTileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/**
 * The watch's side of the link to the Music Link phone app: keeps [state] in step with what the
 * phone sends (Wearable data items, kept by the watch even while this app is closed) and sends
 * the buttons to the phone as messages. One per process, shared by the app and its tile.
 */
class WatchLink private constructor(context: Context) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val dataClient = Wearable.getDataClient(app)
    private val messageClient = Wearable.getMessageClient(app)
    private val capabilityClient = Wearable.getCapabilityClient(app)

    private val _state = MutableStateFlow(WatchState())
    val state: StateFlow<WatchState> = _state.asStateFlow()

    /** True once the first look at the saved items is done (before that, "no phone" isn't known). */
    private val nodeClient = Wearable.getNodeClient(app)

    /** What the last hello to the phone found, shown on the waiting screen. */
    private val _linkHint = MutableStateFlow<String?>(null)
    val linkHint: StateFlow<String?> = _linkHint.asStateFlow()

    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    private var phoneNode: String? = null

    /** Optimistic play/pause: the phone's answer replaces it. */
    private var pendingPlaying: Boolean? = null

    /** Paths the listener has brought news for: the startup snapshot must not put older items back over them. */
    private val liveSeen: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** The newest cover asked for: a slower, older decode that finishes later is dropped. */
    private val coverRequest = java.util.concurrent.atomic.AtomicInteger()

    private val listener = DataClient.OnDataChangedListener { events ->
        // (The buffer is released once this returns: keep frozen copies.)
        events.filter { it.type == DataEvent.TYPE_CHANGED }.map { it.dataItem.freeze() }.forEach { item ->
            item.uri.path?.let(liveSeen::add)
            apply(item)
        }
    }

    init {
        dataClient.addListener(listener)
        scope.launch {
            try {
                val buffer = dataClient.dataItems.await()
                val items = buffer.map { it.freeze() }
                buffer.release()
                items.filter { (it.uri.path ?: "") !in liveSeen }.forEach(::apply)
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't read what the phone sent", e)
            }
            _loaded.value = true
        }
    }

    private fun apply(item: DataItem) {
        val path = item.uri.path ?: return
        val map = try {
            DataMapItem.fromDataItem(item).dataMap
        } catch (e: Exception) {
            return
        }
        when (path) {
            WatchPaths.NOW -> applyNow(map)
            WatchPaths.COVER -> applyCover(map)
            WatchPaths.LYRICS -> applyLyrics(map)
            WatchPaths.QUEUE -> applyQueue(map)
            WatchPaths.DISPLAY -> applyDisplay(map)
        }
    }

    private fun applyNow(map: DataMap) {
        val volume = map.getInt("volume", 0)
        if (!map.getBoolean("has", false)) {
            _state.update { it.copy(phoneSeen = true, song = null, volume = volume) }
            requestTile()
            return
        }
        // The phone's clock and the watch's agree closely (the watch takes its time from the phone);
        // the transfer delay is added, at most 2 s, so a stale item doesn't jump ahead.
        val delay = (System.currentTimeMillis() - map.getLong("sentAt", System.currentTimeMillis())).coerceIn(0, 2000)
        val playing = map.getBoolean("playing", false)
        val speed = map.getFloat("speed", 1f)
        val ids = map.getStringArray("actionIds").orEmpty()
        val names = map.getStringArray("actionNames").orEmpty()
        val nudge = map.getInt("nudge", Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE && it != 0 }
        val song = Song(
            key = map.getString("key", ""),
            title = map.getString("title", ""),
            artist = map.getString("artist", ""),
            album = map.getString("album", ""),
            app = map.getString("app", ""),
            durationMs = map.getLong("duration", 0),
            positionMs = map.getLong("position", 0) + if (playing) (delay * speed).toLong() else 0,
            atElapsed = SystemClock.elapsedRealtime(),
            playing = playing,
            speed = if (speed > 0f) speed else 1f,
            canSeek = map.getBoolean("canSeek", false),
            canNext = map.getBoolean("canNext", true),
            canPrev = map.getBoolean("canPrev", true),
            buttons = ids.indices.map { PlayerButton(ids[it], names.getOrElse(it) { "" }) },
            nudgeMs = nudge,
        )
        pendingPlaying = null
        val old = _state.value.song
        _state.update { it.copy(phoneSeen = true, song = song, volume = volume) }
        if (old?.key != song.key || old.playing != song.playing) requestTile()
    }

    private fun applyCover(map: DataMap) {
        val key = map.getString("key") ?: return
        val asset: Asset = map.getAsset("art") ?: return
        val request = coverRequest.incrementAndGet()
        scope.launch {
            val bitmap = try {
                val fd = dataClient.getFdForAsset(asset).await()
                withContext(Dispatchers.IO) { fd.inputStream.use(BitmapFactory::decodeStream) }
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't read the cover", e)
                null
            } ?: return@launch
            if (request != coverRequest.get()) return@launch // (a newer cover came while this one loaded)
            _state.update { it.copy(phoneSeen = true, coverKey = key, cover = bitmap) }
        }
    }

    private fun applyLyrics(map: DataMap) {
        val starts = map.getLongArray("starts") ?: LongArray(0)
        val texts = map.getStringArray("lines").orEmpty()
        val words = map.getStringArray("words").orEmpty()
        val chars = map.getStringArray("chars").orEmpty()
        val lines = texts.indices.map { i ->
            Line(
                startMs = starts.getOrElse(i) { 0L },
                text = texts[i],
                wordMs = splitInts(words.getOrElse(i) { "" }),
                wordChars = splitInts(chars.getOrElse(i) { "" }),
            )
        }
        val lyrics = Lyrics(map.getString("key", ""), map.getBoolean("synced", false), lines)
        _state.update { it.copy(phoneSeen = true, lyrics = lyrics) }
    }

    private fun applyQueue(map: DataMap) {
        val ids = map.getLongArray("ids") ?: LongArray(0)
        val titles = map.getStringArray("titles").orEmpty()
        val artists = map.getStringArray("artists").orEmpty()
        val queue = ids.indices.map { QueueSong(ids[it], titles.getOrElse(it) { "" }, artists.getOrElse(it) { "" }) }
        _state.update { it.copy(phoneSeen = true, queue = queue) }
    }

    private fun applyDisplay(map: DataMap) {
        val display = DisplayState(
            connected = map.getBoolean("connected", false),
            mode = map.getString("mode", ""),
            modes = map.getStringArray("modes").orEmpty().toList(),
            canTurnOff = map.getBoolean("canTurnOff", false),
        )
        _state.update { it.copy(phoneSeen = true, display = display) }
    }

    private fun requestTile() {
        try {
            TileService.getUpdater(app).requestUpdate(MusicTileService::class.java)
        } catch (e: Exception) {
            // The tile isn't added: nothing to refresh.
        }
    }

    // ---- buttons -----------------------------------------------------------------------------

    fun toggle() {
        flipPlaying()
        send("toggle")
    }

    /** Shows the new play/pause at once; the phone's next update confirms it. */
    fun flipPlaying() {
        _state.value.song?.let { song ->
            val playing = !(pendingPlaying ?: song.playing)
            pendingPlaying = playing
            val now = SystemClock.elapsedRealtime()
            _state.update { it.copy(song = song.copy(positionMs = song.livePositionMs(now), atElapsed = now, playing = playing)) }
        }
    }

    fun next() = send("next")

    fun previous() = send("prev")

    fun seekTo(positionMs: Long) {
        _state.value.song?.let { song ->
            _state.update { it.copy(song = song.copy(positionMs = positionMs, atElapsed = SystemClock.elapsedRealtime())) }
        }
        send("seek", positionMs.coerceAtLeast(0).toString())
    }

    /** Crown turns, in the phone's volume steps (+ louder, - quieter). */
    fun volume(steps: Int) {
        if (steps == 0) return
        _state.update { it.copy(volume = (it.volume + steps * VOLUME_GUESS_PER_STEP).coerceIn(0, 100)) }
        send("vol", steps.toString())
    }

    fun playQueueItem(id: Long) = send("queue", id.toString())

    fun playerButton(id: String) = send("action", id)

    fun selectMode(mode: String) {
        _state.update { it.copy(display = it.display.copy(mode = mode)) }
        send("mode", mode)
    }

    fun nudgeLyrics(deltaMs: Int) = send("nudge", deltaMs.toString())

    fun turnOffDisplay() = send("poweroff")

    /** The app opened: the phone sends everything again (and finds this watch if it hadn't). */
    fun sync() {
        scope.launch {
            val sent = sendNow("sync")
            _linkHint.value = if (sent) {
                "Your phone got the hello. If nothing shows, open Music Link on the phone once."
            } else {
                "Your watch can't see your phone right now. Check Bluetooth on both."
            }
        }
    }

    /** Sends a button to the phone; suspends until sent so the tile can wait for it. */
    suspend fun sendNow(verb: String, arg: String = ""): Boolean {
        val node = phoneNode ?: findPhone() ?: return false
        return try {
            messageClient.sendMessage(node, WatchPaths.COMMAND_PREFIX + verb, arg.toByteArray(Charsets.UTF_8)).await()
            true
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't reach the phone", e)
            phoneNode = null
            false
        }
    }

    private fun send(verb: String, arg: String = "") {
        scope.launch { sendNow(verb, arg) }
    }

    private suspend fun findPhone(): String? {
        try {
            val info = capabilityClient.getCapability(WatchPaths.PHONE_CAPABILITY, CapabilityClient.FILTER_REACHABLE).await()
            val node = info.nodes.firstOrNull { it.isNearby } ?: info.nodes.firstOrNull()
            if (node != null) return node.id.also { phoneNode = it }
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't look for the phone app", e)
        }
        // Fallback: the paired phone itself, even if it hasn't said it has Music Link yet.
        return try {
            val nodes = nodeClient.connectedNodes.await()
            (nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull())?.id
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't look for the phone", e)
            null
        }
    }

    companion object {
        private const val TAG = "MusicLinkWatch"

        /** Shown on the crown bar before the phone reports the real volume (phones have 15-25 steps). */
        private const val VOLUME_GUESS_PER_STEP = 5

        @Volatile
        private var instance: WatchLink? = null

        fun get(context: Context): WatchLink =
            instance ?: synchronized(this) { instance ?: WatchLink(context).also { instance = it } }
    }
}
