package com.havi.musiclink.core.watch

import android.app.Application
import android.database.ContentObserver
import android.graphics.Bitmap
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.havi.musiclink.core.CoreLog
import com.havi.musiclink.core.media.PlayerAction
import com.havi.musiclink.core.media.PlayerQueue
import com.havi.musiclink.core.media.UpNext
import com.havi.musiclink.core.model.DisplayMode
import com.havi.musiclink.core.model.MediaCommand
import com.havi.musiclink.core.model.NowPlaying
import com.havi.musiclink.core.model.PlaybackStatus
import com.havi.musiclink.core.protocol.TrackLyrics
import com.havi.musiclink.core.protocol.TrackTempo
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/** What the watch's Display page shows (null [modes] = no display connected). */
internal data class WatchDisplay(val connected: Boolean, val mode: DisplayMode?, val modes: List<DisplayMode>, val canTurnOff: Boolean) {
    companion object {
        val NONE = WatchDisplay(connected = false, mode = null, modes = emptyList(), canTurnOff = false)
    }
}

/**
 * Sends what's playing to the Music Link app on a Pixel Watch, and runs the watch's buttons
 * (docs/WATCH-APP.md). Google's Wearable Data Layer carries it: small data items the watch keeps
 * even while its app is closed (so the app and its tile open with the song already there), and
 * messages for the buttons.
 *
 * - Nothing is sent until a watch with the Music Link watch app shows up (its capability).
 * - The watch shares the phone's Bluetooth with the headphones, so the bulky items (cover and
 *   lyrics) wait [BULKY_WAIT_MS] after a song change while Bluetooth audio plays, like the
 *   display's pacing. The cover is a small JPEG ([WatchCodec.COVER_PX]); lyrics are text.
 * - Phones without Google Play services: the bridge logs once and stays off.
 */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
internal class WatchBridge(
    private val app: Application,
    private val scope: CoroutineScope,
    private val log: CoreLog,
    private val nowPlaying: StateFlow<NowPlaying?>,
    private val lyrics: StateFlow<TrackLyrics?>,
    private val nudge: StateFlow<Int?>,
    private val tempo: StateFlow<TrackTempo?>,
    private val queue: StateFlow<PlayerQueue>,
    private val playerActions: StateFlow<List<PlayerAction>>,
    private val display: StateFlow<WatchDisplay>,
    private val bluetoothAudio: () -> Boolean,
    private val controls: Controls,
) {
    /** What the watch's buttons do on the phone (the repository's own functions). */
    interface Controls {
        fun media(command: MediaCommand)
        fun seekTo(positionMs: Long)
        fun playQueueItem(id: Long)
        fun runPlayerAction(action: String)
        fun selectDisplayMode(mode: DisplayMode)
        fun nudgeLyrics(deltaMs: Int)
        fun resetLyricsNudge()
        fun turnOffDisplay()
    }

    private val dataClient by lazy { Wearable.getDataClient(app) }
    private val capabilityClient by lazy { Wearable.getCapabilityClient(app) }
    private val audio: AudioManager? = app.getSystemService(AudioManager::class.java)

    /** A watch with the Music Link watch app is paired and reachable. */
    private val watchPresent = MutableStateFlow(false)

    /** Bumped when the phone's volume changes (the crown bar follows it). */
    private val volumeTick = MutableStateFlow(0)

    /** Bumped by the watch's Sync (its app opened): everything is sent again. */
    private val syncTick = MutableStateFlow(0)

    private var lastCover: String? = null
    private var lastLyrics: String? = null
    private var lastTrackKey: String? = null
    private var trackChangedAt = 0L

    private val capabilityListener = CapabilityClient.OnCapabilityChangedListener { info -> onCapability(info) }

    fun start() {
        scope.launch {
            try {
                capabilityClient.addListener(capabilityListener, WatchPaths.WATCH_CAPABILITY)
            } catch (e: Exception) {
                // No Play services / no Wear OS app on this phone: no watch to talk to.
                // Keep going: a message from the watch still switches sending on.
                log.i(TAG, "Couldn't watch for the Pixel Watch app (${e.javaClass.simpleName}: ${e.message})")
            }
            lookForWatch()
            watchVolume()
            launch { watchPresent.flatMapLatest { if (it) nowItems() else emptyFlow() }.collectLatest { putNow(it) } }
            launch { watchPresent.flatMapLatest { if (it) coverItems() else emptyFlow() }.collectLatest { putCover(it) } }
            launch { watchPresent.flatMapLatest { if (it) lyricsItems() else emptyFlow() }.collectLatest { putLyrics(it) } }
            launch { watchPresent.flatMapLatest { if (it) queueItems() else emptyFlow() }.collectLatest { putQueue(it) } }
            launch { watchPresent.flatMapLatest { if (it) displayItems() else emptyFlow() }.collectLatest { putDisplay(it) } }
        }
    }

    /** Asks Play services which watches have the Music Link watch app. */
    private suspend fun lookForWatch() {
        try {
            onCapability(capabilityClient.getCapability(WatchPaths.WATCH_CAPABILITY, CapabilityClient.FILTER_REACHABLE).await())
        } catch (e: Exception) {
            log.w(TAG, "Couldn't look for the watch (${e.javaClass.simpleName}: ${e.message})")
        }
    }

    private fun onCapability(info: CapabilityInfo) {
        val present = info.nodes.isNotEmpty()
        if (present != watchPresent.value) log.i(TAG, if (present) "Pixel Watch app found" else "No watch app reachable")
        watchPresent.value = present
    }

    // ---- what's sent -------------------------------------------------------------------------

    private data class NowItem(val np: NowPlaying?, val actions: List<PlayerAction>, val nudge: Int?, val volume: Int, val sync: Int)

    private fun nowItems() = combine(nowPlaying, playerActions, nudge, volumeTick, syncTick) { np, actions, nudge, _, sync ->
        NowItem(np, actions, nudge, currentVolume(), sync)
    }.debounce(NOW_SETTLE_MS)

    private data class CoverItem(val key: String, val art: Bitmap?, val sync: Int)

    private fun coverItems() = combine(nowPlaying, syncTick) { np, sync ->
        np?.let { CoverItem(keyOf(it), it.artwork, sync) }
    }.distinctUntilChanged()

    private data class LyricsItem(val key: String, val durationMs: Long, val lyrics: TrackLyrics?, val bpm: Double, val sync: Int)

    private fun lyricsItems() = combine(nowPlaying, lyrics, tempo, syncTick) { np, ly, tp, sync ->
        np?.let { LyricsItem(keyOf(it), it.durationMs, ly, tp?.takeIf { t -> t.trackId == ly?.trackId }?.bpm ?: 0.0, sync) }
    }.distinctUntilChanged().debounce(NOW_SETTLE_MS)

    private data class QueueItem(val queue: PlayerQueue, val title: String, val artist: String, val sync: Int)

    private fun queueItems() = combine(queue, nowPlaying.map { (it?.title ?: "") to (it?.artist ?: "") }.distinctUntilChanged(), syncTick) { q, ta, sync ->
        QueueItem(q, ta.first, ta.second, sync)
    }.distinctUntilChanged().debounce(NOW_SETTLE_MS)

    private fun displayItems() = combine(display, syncTick) { d, sync -> d to sync }.distinctUntilChanged()

    private suspend fun putNow(item: NowItem) {
        val np = item.np
        val req = PutDataMapRequest.create(WatchPaths.NOW)
        val map = req.dataMap
        map.putLong("sentAt", System.currentTimeMillis())
        map.putInt("volume", item.volume)
        map.putInt("sync", item.sync)
        if (np == null) {
            map.putBoolean("has", false)
        } else {
            val key = keyOf(np)
            if (key != lastTrackKey) {
                lastTrackKey = key
                trackChangedAt = System.currentTimeMillis()
            }
            map.putBoolean("has", true)
            map.putString("key", key)
            map.putString("title", np.title)
            map.putString("artist", np.artist)
            map.putString("album", np.album)
            map.putString("app", np.appLabel)
            map.putLong("duration", np.durationMs)
            map.putLong("position", np.livePositionMs())
            map.putBoolean("playing", np.status == PlaybackStatus.PLAYING || np.status == PlaybackStatus.BUFFERING)
            map.putFloat("speed", if (np.status == PlaybackStatus.PLAYING) np.playbackSpeed.takeIf { it > 0f } ?: 1f else 0f)
            map.putBoolean("canSeek", np.actions.seek)
            map.putBoolean("canNext", np.actions.next)
            map.putBoolean("canPrev", np.actions.previous)
            map.putStringArray("actionIds", item.actions.map { it.action }.toTypedArray())
            map.putStringArray("actionNames", item.actions.map { it.name }.toTypedArray())
            map.putInt("nudge", item.nudge ?: NO_NUDGE)
        }
        put(req, "song")
    }

    private suspend fun putCover(item: CoverItem?) {
        if (item == null) return
        val art = item.art ?: return
        // (the picture itself is part of it: the player's own art that replaces a same-sized
        // notification icon for the same song must still go out)
        val id = "${item.key}|${art.width}x${art.height}|${System.identityHashCode(art)}.${art.generationId}|${item.sync}"
        if (id == lastCover) return
        waitForBluetooth()
        val bytes = withContext(Dispatchers.Default) { jpeg(art) } ?: return
        val req = PutDataMapRequest.create(WatchPaths.COVER)
        req.dataMap.putString("key", item.key)
        req.dataMap.putAsset("art", Asset.createFromBytes(bytes))
        if (put(req, "cover (${bytes.size / 1024} KB)")) lastCover = id
    }

    private suspend fun putLyrics(item: LyricsItem?) {
        if (item == null) return
        val ly = item.lyrics
        val lines = ly?.lines.orEmpty()
        val id = "${item.key}|${ly?.trackId}|${lines.hashCode()}|${item.bpm}|${item.sync}"
        if (id == lastLyrics) return
        if (lines.isNotEmpty()) waitForBluetooth()
        val times = withContext(Dispatchers.Default) { WatchCodec.wordTimes(lines, ly?.synced == true, item.durationMs, item.bpm) }
        val req = PutDataMapRequest.create(WatchPaths.LYRICS)
        val map = req.dataMap
        map.putString("key", item.key)
        map.putBoolean("synced", ly?.synced == true)
        map.putLongArray("starts", lines.map { it.startMs }.toLongArray())
        map.putStringArray("lines", lines.map { it.text }.toTypedArray())
        map.putStringArray("words", times.map(WatchCodec::joinInts).toTypedArray())
        map.putStringArray("chars", if (times.isEmpty()) emptyArray() else lines.map { WatchCodec.joinInts(WatchCodec.wordChars(it.text)) }.toTypedArray())
        if (put(req, if (lines.isEmpty()) "no lyrics" else "lyrics (${lines.size} lines)")) lastLyrics = id
    }

    private suspend fun putQueue(item: QueueItem) {
        val upcoming = UpNext.upcoming(item.queue.entries, item.queue.activeId, item.title, item.artist, WatchCodec.QUEUE_MAX)
        val req = PutDataMapRequest.create(WatchPaths.QUEUE)
        val map = req.dataMap
        map.putLongArray("ids", upcoming.map { it.id }.toLongArray())
        map.putStringArray("titles", upcoming.map { it.track.title }.toTypedArray())
        map.putStringArray("artists", upcoming.map { it.track.artist }.toTypedArray())
        map.putInt("sync", item.sync)
        put(req, "up next (${upcoming.size})")
    }

    private suspend fun putDisplay(item: Pair<WatchDisplay, Int>) {
        val d = item.first
        val req = PutDataMapRequest.create(WatchPaths.DISPLAY)
        val map = req.dataMap
        map.putBoolean("connected", d.connected)
        map.putString("mode", d.mode?.name ?: "")
        map.putStringArray("modes", d.modes.map { it.name }.toTypedArray())
        map.putBoolean("canTurnOff", d.canTurnOff)
        map.putInt("sync", item.second)
        put(req, "display")
    }

    /** While Bluetooth audio plays, bulky items wait until the song change has settled. */
    private suspend fun waitForBluetooth() {
        if (!bluetoothAudio()) return
        val wait = BULKY_WAIT_MS - (System.currentTimeMillis() - trackChangedAt)
        if (wait > 0) delay(wait)
    }

    private suspend fun put(req: PutDataMapRequest, what: String): Boolean = try {
        dataClient.putDataItem(req.asPutDataRequest().setUrgent()).await()
        log.d(TAG, "Sent $what to the watch")
        true
    } catch (e: Exception) {
        log.w(TAG, "Couldn't send $what to the watch", e)
        false
    }

    private fun jpeg(art: Bitmap): ByteArray? = try {
        val scale = WatchCodec.COVER_PX.toFloat() / maxOf(art.width, art.height)
        val small = if (scale < 1f) {
            Bitmap.createScaledBitmap(art, (art.width * scale).roundToInt().coerceAtLeast(1), (art.height * scale).roundToInt().coerceAtLeast(1), true)
        } else {
            art
        }
        ByteArrayOutputStream().use { out ->
            small.compress(Bitmap.CompressFormat.JPEG, WatchCodec.COVER_QUALITY, out)
            out.toByteArray()
        }
    } catch (e: Exception) {
        log.w(TAG, "Couldn't shrink the cover for the watch", e)
        null
    }

    private fun keyOf(np: NowPlaying) = WatchCodec.trackKey(np.title, np.artist, np.album, np.durationMs)

    // ---- volume ------------------------------------------------------------------------------

    private fun currentVolume(): Int {
        val a = audio ?: return 0
        return WatchCodec.volumePercent(a.getStreamVolume(AudioManager.STREAM_MUSIC), a.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
    }

    private fun watchVolume() {
        var last = currentVolume()
        // Volume changes land in Settings.System (from any source: buttons, headphones, the crown).
        app.contentResolver.registerContentObserver(
            Settings.System.CONTENT_URI,
            true,
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    val now = currentVolume()
                    if (now != last) {
                        last = now
                        volumeTick.value++
                    }
                }
            },
        )
    }

    private fun changeVolume(steps: Int) {
        val a = audio ?: return
        val direction = if (steps > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        repeat(abs(steps)) { a.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0) }
        volumeTick.value++
    }

    // ---- the watch's buttons -----------------------------------------------------------------

    /** A message from the watch (WatchListenerService). Runs on the main thread. */
    fun onMessage(path: String, payload: ByteArray) {
        val command = WatchCommand.parse(path, payload.toString(Charsets.UTF_8)) ?: run {
            log.w(TAG, "Unknown watch message $path")
            return
        }
        log.d(TAG, "Watch: $command")
        // A message is proof that a watch with the app is there, whatever the capability lookup said.
        if (!watchPresent.value) {
            log.i(TAG, "Pixel Watch app said hello")
            watchPresent.value = true
        }
        when (command) {
            WatchCommand.Toggle -> controls.media(MediaCommand.TOGGLE)
            WatchCommand.Next -> controls.media(MediaCommand.NEXT)
            WatchCommand.Previous -> controls.media(MediaCommand.PREVIOUS)
            is WatchCommand.Seek -> controls.seekTo(command.positionMs)
            is WatchCommand.Volume -> changeVolume(command.steps)
            is WatchCommand.PlayQueueItem -> controls.playQueueItem(command.id)
            is WatchCommand.PlayerAction -> controls.runPlayerAction(command.action)
            is WatchCommand.DisplayMode ->
                DisplayMode.entries.firstOrNull { it.name == command.name }?.let(controls::selectDisplayMode)
            is WatchCommand.Nudge -> if (command.deltaMs == 0) controls.resetLyricsNudge() else controls.nudgeLyrics(command.deltaMs)
            WatchCommand.TurnOffDisplay -> controls.turnOffDisplay()
            WatchCommand.Sync -> {
                lastCover = null
                lastLyrics = null
                syncTick.value++
            }
        }
    }

    private companion object {
        const val TAG = "Watch"
        const val NOW_SETTLE_MS = 250L
        const val BULKY_WAIT_MS = 2500L
        const val NO_NUDGE = Int.MIN_VALUE
    }
}
