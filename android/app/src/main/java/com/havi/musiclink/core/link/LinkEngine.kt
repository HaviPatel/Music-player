package com.havi.musiclink.core.link

import android.graphics.Bitmap
import android.os.SystemClock
import com.havi.musiclink.core.CoreLog
import com.havi.musiclink.core.art.ArtworkEncoder
import com.havi.musiclink.core.art.EncodedArt
import com.havi.musiclink.core.ble.LinkSetup
import com.havi.musiclink.core.ble.LinkTransport
import com.havi.musiclink.core.lyrics.WordTiming
import com.havi.musiclink.core.model.AppSettings
import com.havi.musiclink.core.model.DisplayMode
import com.havi.musiclink.core.model.DisplaySettings
import com.havi.musiclink.core.model.ArtFormat
import com.havi.musiclink.core.model.DeviceShows
import com.havi.musiclink.core.model.DisplayMemory
import com.havi.musiclink.core.model.LinkStats
import com.havi.musiclink.core.model.NowPlaying
import com.havi.musiclink.core.model.PlaybackStatus
import com.havi.musiclink.core.protocol.ActionBits
import com.havi.musiclink.core.protocol.ArtMath
import com.havi.musiclink.core.protocol.ArtStatusCode
import com.havi.musiclink.core.protocol.ArtTransfer
import com.havi.musiclink.core.protocol.DeviceCommand
import com.havi.musiclink.core.protocol.DeviceMessage
import com.havi.musiclink.core.protocol.DisplayCodec
import com.havi.musiclink.core.protocol.LineArtFrames
import com.havi.musiclink.core.protocol.LineArtPainter
import com.havi.musiclink.core.protocol.LinkScheduler
import com.havi.musiclink.core.protocol.LyricsFrames
import com.havi.musiclink.core.protocol.PacketReader
import com.havi.musiclink.core.protocol.PacketWriter
import com.havi.musiclink.core.protocol.PhoneFrames
import com.havi.musiclink.core.protocol.PlayState
import com.havi.musiclink.core.protocol.PlaybackSync
import com.havi.musiclink.core.protocol.PlaybackWire
import com.havi.musiclink.core.protocol.Protocol
import com.havi.musiclink.core.protocol.ShowFrames
import com.havi.musiclink.core.protocol.ShowStatusCode
import com.havi.musiclink.core.protocol.ShowTransfer
import com.havi.musiclink.core.protocol.TrackIds
import com.havi.musiclink.core.protocol.TrackLyrics
import com.havi.musiclink.core.protocol.TrackTempo
import com.havi.musiclink.core.protocol.CoverColors
import com.havi.musiclink.core.protocol.UpdateStatusCode
import com.havi.musiclink.core.protocol.Crc32
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong

/**
 * Speaks the MusicLink protocol over a connected link (PROTOCOL.md §5–6): HELLO + full sync,
 * incremental TRACK / PLAYBACK / artwork updates, the 5 s PLAYBACK heartbeat, device commands,
 * ART_STATUS handling and SYNC_REQUEST.
 *
 * [runSession] must be called from a single-threaded context: all session state lives there.
 */
internal class LinkEngine(
    private val log: CoreLog,
    private val nowPlaying: StateFlow<NowPlaying?>,
    private val settings: StateFlow<AppSettings>,
    private val artEncoder: ArtworkEncoder,
    /** Lyrics for the current track once looked up (§9.3); matched to the track by trackId. */
    private val lyrics: StateFlow<TrackLyrics?> = MutableStateFlow(null),
    /** The current track's tempo once looked up (§12); sent to devices with eyes. */
    private val tempo: StateFlow<TrackTempo?> = MutableStateFlow(null),
    /** §13: the colours of a cover (the app: [com.havi.musiclink.core.art.coverColorsOf]); null = can't tell. */
    private val coverColors: (Bitmap) -> CoverColors? = { null },
    /** §14: draws full-screen lyric lines for devices that take them (null: the device draws them itself). */
    private val lineArtPainter: LineArtPainter? = null,
    /** How the bulky frames share the radio with headphones while music plays (null: as fast as the link goes). */
    private val pacing: BulkPacing? = null,
    /**
     * §18: works out a COVER_MOTION frame for a cover the device just showed (null: nothing moves,
     * or it couldn't). Slow (it may ask an AI service): it switches to its own dispatcher.
     */
    private val coverMotion: (suspend (trackId: Long, art: EncodedArt) -> ByteArray?)? = null,
    /** Whether the phone's sound goes to Bluetooth headphones or speakers right now ([pacing] only matters then). */
    private val bluetoothAudio: () -> Boolean = { true },
    /** The phone's own "music is playing" signal (AudioManager), on top of the player's state. */
    private val musicActive: () -> Boolean = { false },
    /** Device COMMAND frames, already decoded; `arg` is the SEEK_TO position. Called on the link thread. */
    private val onCommand: (command: DeviceCommand, arg: Int) -> Unit,
) {
    private val _stats = MutableStateFlow(LinkStats())
    val stats: StateFlow<LinkStats> = _stats.asStateFlow()

    private val _artProgress = MutableStateFlow<Float?>(null)

    /**
     * Just [LinkStats.artTransferProgress], for the player's progress ring: watching this (unlike
     * [stats]) doesn't start the 5 s signal-strength reads, so the player costs no radio time.
     */
    val artProgress: StateFlow<Float?> = _artProgress.asStateFlow()

    /** Every stats change goes through here, so [artProgress] stays in step. */
    private fun updateStats(transform: (LinkStats) -> LinkStats) {
        _stats.update(transform)
        _artProgress.value = _stats.value.artTransferProgress
    }

    private val resyncRequests = Channel<Unit>(Channel.CONFLATED)

    /** Re-send everything (track, playback, artwork) on the current link, if any. */
    fun requestResync() {
        resyncRequests.trySend(Unit)
    }

    private val _display = MutableStateFlow<DisplaySettings?>(null)

    /** The device's screen settings (DISPLAY_STATE, plus optimistic local edits); null without a session that supports them. */
    val display: StateFlow<DisplaySettings?> = _display.asStateFlow()

    /** Modes picked on the device itself (its button), not sent from this phone. */
    private val _devicePicks = MutableSharedFlow<DisplayMode>(extraBufferCapacity = 4)
    val devicePicks: SharedFlow<DisplayMode> = _devicePicks.asSharedFlow()

    private val displayEdits = Channel<Unit>(Channel.CONFLATED)
    private val powerOffRequests = Channel<Unit>(Channel.CONFLATED)

    /**
     * §14.2: switches the connected display off (as holding its BOOT button does; it comes back on
     * with that button). Thread-safe; ignored without a session whose device supports it.
     */
    fun powerOffDisplay() {
        powerOffRequests.trySend(Unit)
    }

    private val displayEditCount = AtomicLong()

    /**
     * Applies [transform] to the device's settings at once (optimistic UI) and schedules a
     * SET_DISPLAY. Thread-safe. No-op until the device has reported its settings.
     */
    fun updateDisplay(transform: (DisplaySettings) -> DisplaySettings) {
        if (_display.value == null) return
        // Compared with the current value here, not with what a screen last drew: a slider can
        // report 129 then 128 before it redraws, and the 128 must still go out.
        var changed = false
        _display.update { current ->
            current?.let {
                val next = DisplayCodec.clamp(transform(it))
                changed = next != it
                next
            }
        }
        if (!changed) return
        displayEditCount.incrementAndGet()
        displayEdits.trySend(Unit)
    }

    /** The device's answer to UPDATE_MODE (§10.2). */
    data class UpdateModeReply(val code: Int, val ssid: String) {
        /** Null for a status this app doesn't know. */
        val status: UpdateStatusCode? get() = UpdateStatusCode.fromWire(code)
    }

    private class UpdateRequest(val secret: String, val reply: CompletableDeferred<UpdateModeReply?>)

    private val updateRequests = Channel<UpdateRequest>(Channel.UNLIMITED)

    /**
     * Asks the connected device to hand over to its Wi-Fi updater (UPDATE_MODE, §10) and returns
     * its UPDATE_STATUS. Null when there is no session, the device doesn't support it, or no answer
     * comes within [timeoutMs]. Thread-safe.
     */
    suspend fun requestUpdateMode(secret: String, timeoutMs: Long = UPDATE_REPLY_TIMEOUT_MS): UpdateModeReply? {
        val request = UpdateRequest(secret, CompletableDeferred())
        updateRequests.trySend(request)
        try {
            return withTimeoutOrNull(timeoutMs) { request.reply.await() }
        } finally {
            // Timed out or cancelled: a frame still waiting for the writer is then dropped (pump),
            // so the display doesn't switch to its updater for an install that has stopped.
            request.reply.complete(null)
        }
    }

    // ---- v1.3 shows (§11) ----------------------------------------------------------------------

    private val _shows = MutableStateFlow<DeviceShows?>(null)

    /** The shows on the connected display (its last SHOWS); null without a session that supports them. */
    val shows: StateFlow<DeviceShows?> = _shows.asStateFlow()

    private val _memory = MutableStateFlow<DisplayMemory?>(null)

    /** The connected display's memory (its last MEMORY, §16); null until it sends one. */
    val memory: StateFlow<DisplayMemory?> = _memory.asStateFlow()

    /** How a show install ended. */
    sealed interface ShowResult {
        data object Done : ShowResult

        /** The display answered [code] (a [ShowStatusCode] other than DONE). */
        data class Refused(val code: Int) : ShowResult {
            val status: ShowStatusCode? get() = ShowStatusCode.fromWire(code)
        }

        data object NotSupported : ShowResult

        /** No READY / PROGRESS / DONE in time. */
        data object NoAnswer : ShowResult

        /** The connection dropped (or there was none). */
        data object LinkLost : ShowResult
    }

    private class ShowInstall(
        val showId: String,
        val build: String,
        val data: ByteArray,
        val onProgress: (Float) -> Unit,
    ) {
        val started = CompletableDeferred<Unit>()
        val result = CompletableDeferred<ShowResult>()
    }

    private sealed interface ShowCommand {
        class Install(val install: ShowInstall) : ShowCommand
        class Delete(val showId: String) : ShowCommand
        class Screensaver(val showId: String, val delaySec: Int) : ShowCommand
        class Picture(val showId: String) : ShowCommand
    }

    private val showCommands = Channel<ShowCommand>(Channel.UNLIMITED)

    /**
     * Sends a show to the connected display (SHOW_BEGIN … SHOW_END, §11.2). [onProgress] gets the
     * share the display has stored (0..1, from the link thread). Thread-safe; cancelling stops it
     * (the display drops the unfinished copy and keeps the old one).
     */
    suspend fun installShow(showId: String, build: String, data: ByteArray, onProgress: (Float) -> Unit): ShowResult {
        val install = ShowInstall(showId, build, data, onProgress)
        showCommands.trySend(ShowCommand.Install(install))
        try {
            // Picked up by a session at once, or there is none.
            withTimeoutOrNull(SHOW_START_TIMEOUT_MS) { install.started.await() } ?: return ShowResult.LinkLost
            return install.result.await()
        } finally {
            install.result.complete(ShowResult.LinkLost) // (a session still holding it then lets it go)
        }
    }

    /** SHOW_DELETE: the display answers with SHOWS (see [shows]). No-op without a session. */
    fun deleteShow(showId: String) {
        showCommands.trySend(ShowCommand.Delete(showId))
    }

    /** SET_SCREENSAVER ([showId] "" = none, [delaySec] 0 = keep). The display answers with SHOWS. */
    fun setScreensaver(showId: String, delaySec: Int = 0) {
        showCommands.trySend(ShowCommand.Screensaver(showId, delaySec))
    }

    /** v1.9 SET_PICTURE ([showId] "" = none): what Picture mode shows. The display answers with SHOWS. */
    fun setPicture(showId: String) {
        showCommands.trySend(ShowCommand.Picture(showId))
    }

    /** Runs the protocol on a freshly set-up link until it goes down; returns the reason. */
    suspend fun runSession(transport: LinkTransport, setup: LinkSetup): String {
        // A resync asked for while disconnected is covered by the full sync below: drain it.
        while (resyncRequests.tryReceive().isSuccess || displayEdits.tryReceive().isSuccess ||
            powerOffRequests.tryReceive().isSuccess
        ) {
            // drain
        }
        // Install requests from before this link belong to a link that is gone.
        while (true) {
            val stale = updateRequests.tryReceive().getOrNull() ?: break
            stale.reply.complete(null)
        }
        while (true) {
            val stale = showCommands.tryReceive().getOrNull() ?: break
            if (stale is ShowCommand.Install) stale.install.result.complete(ShowResult.LinkLost)
        }
        _artProgress.value = null
        _stats.value = LinkStats(
            mtu = setup.mtu,
            phy = transport.phy.value,
            connectedSince = SystemClock.elapsedRealtime(),
        )
        try {
            return coroutineScope {
                Session(transport, setup, this).start()
                val reason = transport.awaitDisconnect()
                coroutineContext.cancelChildren()
                reason
            }
        } finally {
            _display.value = null
            _shows.value = null
            _memory.value = null
            showInFlight?.result?.complete(ShowResult.LinkLost)
            showInFlight = null
            updateStats { it.copy(rssi = null, connectedSince = null, artTransferProgress = null) }
        }
    }

    /** The show install the current session is sending (link thread only). */
    private var showInFlight: ShowInstall? = null

    private data class ArtInput(val trackId: Long, val source: Bitmap?, val send: Boolean)

    private class InFlight(val transfer: ArtTransfer, val art: EncodedArt, val retried: Boolean) {
        /** When ART_BEGIN / ART_END were written (elapsedRealtime), 0 until then. */
        var beganAt = 0L
        var endedAt = 0L

        fun awaitingStatusTooLong(now: Long): Boolean = endedAt != 0L && now - endedAt > STATUS_TIMEOUT_MS
    }

    private inner class Session(
        private val transport: LinkTransport,
        setup: LinkSetup,
        private val scope: CoroutineScope,
    ) {
        private val info = setup.info
        private val mtu = setup.mtu

        /** False for devices that want no artwork, or whose INFO asks for implausible sizes. */
        private val artworkEnabled = ArtMath.artworkSupported(info)
        private val maxPacketSize = Protocol.maxPacketSize(setup.mtu)
        private val chunkSize = ArtMath.chunkDataSize(setup.mtu)
        private val writer = PacketWriter()
        private val reader = PacketReader()
        private val scheduler = LinkScheduler(::nextPlaybackFrame)
        private val wakeups = Channel<Unit>(Channel.CONFLATED)

        /** The phone state the device's picture is built from (last value applied). */
        private var current: NowPlaying? = null
        private var sessionCleared = false
        private var lastTrackFrame: ByteArray? = null
        private var lastTrackId: Long? = null
        private var lastPlayback: PlaybackWire? = null
        private var lastPlaybackAt = 0L

        private var nextArtId = 1L
        private var artInput: ArtInput? = null
        private var encodeJob: Job? = null
        private var inFlight: InFlight? = null

        /** trackId + CRC of the last image the device acknowledged OK on this connection. */
        private var lastOk: Pair<Long, Long>? = null
        private var clearedTrackId: Long? = null

        /** §18: the cover (trackId + CRC) whose motion was worked out or is being worked out. */
        private var motionFor: Pair<Long, Long>? = null
        private var motionJob: Job? = null

        /** What was queued as lyrics for [lastTrackId]: the [TrackLyrics] object, or [LYRICS_OFF]. */
        private var lyricsQueued: Any? = null

        /** [pacing]: no bulky frames until the quiet time after a song change is over. */
        private var bulkHeld = false
        private var quietJob: Job? = null

        /** [pacing]: has music been playing recently (it lingers a few seconds after a stop). */
        private val musicWatch = MusicWatch(pacing?.lingerMs ?: 0L)

        /** §14: the phone draws the full-screen lyric lines for this device. */
        private val drawsLyrics = info.canDrawLyrics && info.supportsDisplaySettings && lineArtPainter != null
        private val lineArtChunk = LineArtFrames.dataChunk(setup.mtu)

        /** What each of the device's three line slots holds (as far as we sent it), by [com.havi.musiclink.core.protocol.LineArt.key]. */
        private val artSlots = arrayOfNulls<String>(LineArtFrames.SLOTS)

        /** The lyrics, mode and screen the slots were filled for; a change empties them. */
        private var artContext: Any? = null

        /** No lines before this (elapsedRealtime): the device lends the memory once it has switched to lyrics. */
        private var artFrom = 0L
        private var linesFor: TrackLyrics? = null
        private var linesSent: List<String> = emptyList()

        /** The TEMPO queued for [lastTrackId] (§12). */
        private var tempoQueued: TrackTempo? = null
        private var colorsQueued: Pair<Long, CoverColors>? = null
        private var colorsFor: Bitmap? = null  // (the artwork the last pick was made from, and its result)
        private var colorsPicked: CoverColors? = null

        // SET_DISPLAY echo bookkeeping (each SET_DISPLAY is answered by one DISPLAY_STATE).
        private var displayEditsSent = displayEditCount.get()
        private var displayEchoesAwaited = 0
        private var displaySentAt = 0L

        /** UPDATE_MODE sent, UPDATE_STATUS not yet received (§10). */
        private var pendingUpdate: CompletableDeferred<UpdateModeReply?>? = null

        /** §11: the transfer of [showInFlight]; [showStatuses] counts the display's answers about it. */
        private var showTransfer: ShowTransfer? = null
        private var showStatuses = 0L
        private var showWatchdog: Job? = null

        private var unflushedBytes = 0L
        private var unflushedPackets = 0L
        private var lastStatsFlush = 0L

        fun start() {
            log.i(TAG, "Session started (MTU ${maxPacketSize + Protocol.ATT_HEADER_BYTES}, ${chunkSize} B art chunks)")
            if (info.wantsArtwork && !artworkEnabled) {
                log.w(
                    TAG,
                    "Device asks for ${info.artWidth}×${info.artHeight} artwork up to ${info.maxArtBytes} B, " +
                        "beyond ${ArtMath.MAX_ART_DIMENSION} px / ${ArtMath.MAX_ART_BYTES} B: sending no artwork",
                )
            }
            scheduler.queueHello(PhoneFrames.hello())
            val syncedSendLyrics = settings.value.sendLyrics
            fullSync(forgetDeliveredArt = true)

            scope.launch { pump() }
            scope.launch { receive() }
            scope.launch { heartbeat() }
            scope.launch { pollRssi() }
            scope.launch { transport.phy.collect { phy -> updateStats { it.copy(phy = phy) } } }
            scope.launch { nowPlaying.collect { apply(it) } }
            scope.launch { lyrics.collect { updateLyrics() } }
            if (info.supportsEyes) scope.launch { tempo.collect { updateTempo() } }
            scope.launch {
                // The value the full sync above used is handled; a change since then (even before
                // this collector started) is not.
                settings.map { it.sendLyrics }.distinctUntilChanged().dropWhile { it == syncedSendLyrics }.collect {
                    lyricsQueued = null
                    updateLyrics()
                }
            }
            if (info.supportsDisplaySettings) scope.launch { sendDisplayEdits() }
            scope.launch { sendPowerOff() }
            if (drawsLyrics) scope.launch { drawLines() }
            scope.launch { sendUpdateRequests() }
            scope.launch { handleShowCommands() }
            scope.launch {
                settings.map { it.sendArtwork }.distinctUntilChanged().collect { updateArt() }
            }
            scope.launch {
                while (true) {
                    resyncRequests.receive()
                    log.i(TAG, "Resync requested")
                    fullSync(forgetDeliveredArt = true)
                }
            }
        }

        // ---- what to send --------------------------------------------------------------------

        /** §6 full sync: TRACK → PLAYBACK → artwork, or SESSION_CLEAR. */
        private fun fullSync(forgetDeliveredArt: Boolean) {
            sessionCleared = false
            lastTrackFrame = null
            lastTrackId = null
            lastPlayback = null
            clearedTrackId = null
            if (forgetDeliveredArt) lastOk = null
            dropArt()
            dropLyrics()
            tempoQueued = null
            colorsQueued = null
            apply(nowPlaying.value)
        }

        private fun apply(np: NowPlaying?) {
            current = np
            musicWatch.onStatus(np?.status, SystemClock.elapsedRealtime())
            if (np == null) {
                if (!sessionCleared) {
                    sessionCleared = true
                    lastTrackFrame = null
                    lastTrackId = null
                    lastPlayback = null
                    // The device drops its artwork on SESSION_CLEAR (§3.1, §5): nothing is delivered anymore.
                    lastOk = null
                    clearedTrackId = null
                    dropArt()
                    dropLyrics()
                    tempoQueued = null
                    colorsQueued = null
                    scheduler.queueSessionClear(PhoneFrames.sessionClear())
                    wake()
                }
                return
            }
            sessionCleared = false
            val trackId = TrackIds.of(np.title, np.artist, np.album)
            if (trackId != lastTrackId) {
                // (also when the new song is still loading, or the player passed through pause/stop)
                if (lastTrackId != null && pacingNow() != null) quietAfterTrackChange()
                // The previous track's artwork must not finish arriving under the new title.
                dropArt()
                dropLyrics() // the device clears its lyrics on a new TRACK (§9.3)
                tempoQueued = null
                colorsQueued = null
                lastTrackId = trackId
            }
            val trackFrame = PhoneFrames.track(trackId, np.durationMs, np.title, np.artist, np.album, np.appLabel)
            val previous = lastTrackFrame
            val now = SystemClock.elapsedRealtime()
            if (previous == null || !previous.contentEquals(trackFrame)) {
                lastTrackFrame = trackFrame
                scheduler.queueTrack(trackFrame)
                scheduler.queuePlayback()
            } else if (PlaybackSync.needsUpdate(lastPlayback, lastPlaybackAt, wire(np, now), now, np.durationMs)) {
                scheduler.queuePlayback()
            }
            updateArt()
            updateLyrics()
            updateTempo()
            updateColors(np)
            wake()
        }

        /**
         * [pacing]: a song just changed, which is when the headphones need the radio most. The new
         * title and play state go out now; the cover, lyrics and drawn lines wait a moment.
         */
        private fun quietAfterTrackChange() {
            val p = pacing ?: return
            bulkHeld = true
            quietJob?.cancel()
            quietJob = scope.launch {
                delay(p.quietAfterTrackMs)
                bulkHeld = false
                wake()
            }
        }

        /**
         * Music playing (or loading, or stopped only seconds ago) through Bluetooth while [pacing] is
         * on: the bulky frames go slower, in small packets, and the link never asks for its fastest speed.
         */
        private fun pacingNow(): BulkPacing? {
            val p = pacing ?: return null
            val audible = musicWatch.active(SystemClock.elapsedRealtime()) || musicActive()
            return p.takeIf { audible && bluetoothAudio() }
        }

        /** §13: the cover's colours, once per track (and again after a full sync), when it has artwork. */
        private fun updateColors(np: NowPlaying) {
            if (!info.supportsColors || sessionCleared) return
            val trackId = lastTrackId ?: return
            val art = np.artwork ?: return
            if (art !== colorsFor) {
                colorsFor = art
                colorsPicked = try {
                    coverColors(art)
                } catch (e: RuntimeException) {
                    log.w(TAG, "Couldn't pick the cover's colours: ${e.message}")
                    null
                }
            }
            val picked = colorsPicked ?: return
            if (colorsQueued == trackId to picked) return
            colorsQueued = trackId to picked
            scheduler.queueColors(PhoneFrames.coverColors(trackId, picked))
            log.d(TAG, if (picked.hasColors) "Cover colours #%06X / #%06X".format(picked.main, picked.second) else "Cover without colour")
        }

        /** §12: the current track's TEMPO, once per track (and again after a full sync). */
        private fun updateTempo() {
            if (!info.supportsEyes || sessionCleared) return
            val trackId = lastTrackId ?: return
            val found = tempo.value?.takeIf { it.trackId == trackId } ?: return
            if (tempoQueued == found) return
            tempoQueued = found
            scheduler.queueTempo(PhoneFrames.tempo(found.trackId, found.bpm))
            log.d(TAG, if (found.bpm > 0) "Tempo ${"%.1f".format(found.bpm)} BPM" else "Tempo unknown")
            wake()
        }

        /** §9.3: queues the current track's lyrics (or LYRICS_NONE) once per track, after TRACK/PLAYBACK. */
        private fun updateLyrics() {
            if (!info.supportsLyrics) return
            val trackId = lastTrackId ?: return
            if (sessionCleared) return
            val frames: List<ByteArray>
            val queued: Any
            if (!settings.value.sendLyrics) {
                if (lyricsQueued === LYRICS_OFF) return
                frames = listOf(LyricsFrames.none(trackId))
                queued = LYRICS_OFF
            } else {
                val found = lyrics.value?.takeIf { it.trackId == trackId } ?: return
                if (lyricsQueued === found) return
                val before = lyricsQueued as? TrackLyrics
                frames = if (before != null && !scheduler.hasPendingLyrics && LyricsFrames.sameLines(before, found)) {
                    // A new version with the same lines (the AI only changed the feelings): the
                    // device keeps its lines, so only the feelings go again, not every line.
                    if (!info.supportsColors) {
                        lyricsQueued = found
                        return
                    }
                    LyricsFrames.moodsOnly(found, info.maxLyricsBytes)
                } else {
                    LyricsFrames.build(found, info.maxLyricsBytes, withMoods = info.supportsColors)
                }
                queued = found
            }
            lyricsQueued = queued
            scheduler.queueLyrics(frames)
            wake()
        }

        private fun dropLyrics() {
            lyricsQueued = null
            scheduler.cancelLyrics()
        }

        /** §14.2: POWER_OFF when asked (the device then goes away, as with its BOOT button). */
        private suspend fun sendPowerOff() {
            for (request in powerOffRequests) {
                if (!info.supportsPowerOff) {
                    log.w(TAG, "This display can't be switched off from the phone")
                    continue
                }
                log.i(TAG, "Switching the display off")
                scheduler.queuePowerOff(PhoneFrames.powerOff())
                wake()
            }
        }

        /**
         * §14: keeps the device's three line slots holding the current and the next lyric line, drawn
         * here, while it shows full-screen lyrics. Line i goes in slot i % 3, so the next line never
         * overwrites the one fading out.
         */
        private suspend fun drawLines() {
            while (true) {
                delay(LINE_ART_CHECK_MS)
                // Outside Lyrics (and with nothing left to tidy up) there's nothing to draw: sleep
                // until the display shows lyrics again instead of waking 5 times a second.
                if (artContext == null && _display.value?.mode != DisplayMode.LYRICS) {
                    _display.first { it?.mode == DisplayMode.LYRICS }
                    continue
                }
                try {
                    updateLines()
                } catch (e: RuntimeException) {
                    log.w(TAG, "Couldn't draw a lyric line: ${e.message}")
                }
            }
        }

        private fun updateLines() {
            val np = current
            val display = _display.value
            val sent = lyricsQueued as? TrackLyrics
            val now = SystemClock.elapsedRealtime()
            // (a display that ran short of memory gave up the room the pictures live in, §16: it
            // draws the lines itself from then on, so don't spend the radio on pictures it drops)
            val roomForLines = _memory.value?.recovered != true
            val showing = np != null && display != null && display.mode == DisplayMode.LYRICS && sent != null &&
                sent.trackId == lastTrackId && !sessionCleared && roomForLines
            if (showing && linesFor !== sent) {
                linesFor = sent
                linesSent = LyricsFrames.sentLines(sent!!, info.maxLyricsBytes)
            }
            // (by the lines' texts, not the lyrics object: a new version with the same lines keeps
            // the pictures already on the device)
            val context = if (showing) Triple(sent!!.trackId to linesSent, display!!.rotation, info.maxLyricsBytes) else null
            if (context != artContext) {
                if (artContext != null || context != null) scheduler.cancelLineArt()
                artSlots.fill(null)
                artContext = context
                artFrom = now + LINE_ART_SETTLE_MS
            }
            if (!showing || now < artFrom) return
            val lyrics = sent!!
            val lines = linesSent
            if (lines.isEmpty()) return
            val pos = np!!.livePositionMs(now)
            val at = lineAt(lyrics, lines.size, pos, np.durationMs)
            val portrait = display!!.rotation % 2 == 0
            val w = if (portrait) info.screenWidth else info.screenHeight
            val h = if (portrait) info.screenHeight else info.screenWidth
            for (index in intArrayOf(maxOf(at, 0), maxOf(at, 0) + 1)) {
                if (index >= lines.size) continue
                val text = lines[index]
                if (text.isBlank()) continue
                val slot = index % LineArtFrames.SLOTS
                // word by word: when each word is sung, from its syllables and the song's tempo (docs/WORD-TIMING.md)
                val lineMs = WordTiming.slotMs(lineStarts(lyrics, lines.size), index, lyrics.synced, np.durationMs)
                val bpm = tempoBpm(lyrics.trackId)
                val picture = "${lyrics.trackId}:$index:${LineArtFrames.textCrc(text)}:${w}x$h"
                // (the timing is part of the key, so a tempo that arrives late re-times the lines; but
                // never the line on screen now: resending it mid-line would restart its words)
                val key = "$picture:$lineMs:$bpm"
                val held = artSlots[slot]
                if (held == key || (index == at && held != null && held.startsWith("$picture:"))) continue
                artSlots[slot] = key // (also when it can't be drawn: the device then draws it itself)
                val drawn = lineArtPainter!!.paint(lyrics.trackId, index, text, w, h, info.lineArtBytes) ?: continue
                val art = WordTiming.retime(drawn, text, lineMs, bpm, lyrics.synced)
                scheduler.queueLineArt(LineArtFrames.frames(art, lineArtChunk))
                wake()
            }
        }

        /** The sent lines' start times (what the device times each line by). */
        private fun lineStarts(lyrics: TrackLyrics, count: Int): List<Long> = lyrics.lines.take(count).map { it.startMs }

        /** The song's tempo once looked up (0 = not yet / unknown): sets the word pace of drawn lines. */
        private fun tempoBpm(trackId: Long): Double = tempo.value?.takeIf { it.trackId == trackId }?.bpm ?: 0.0

        /** The line the device highlights at [pos]: as its lyrics view works it out (§9.3). */
        private fun lineAt(lyrics: TrackLyrics, count: Int, pos: Long, durationMs: Long): Int {
            if (lyrics.synced) {
                var at = -1
                for (i in 0 until count) if (lyrics.lines[i].startMs <= pos) at = i else break
                return at
            }
            val dur = if (durationMs > 0) durationMs else count * 4000L
            return (pos * count / dur).toInt().coerceIn(0, count - 1)
        }

        /** Sends the newest local display edit at most every [DISPLAY_SEND_INTERVAL_MS] (slider drags). */
        private suspend fun sendDisplayEdits() {
            while (true) {
                displayEdits.receive()
                delay(DISPLAY_SEND_INTERVAL_MS)
                val settingsNow = _display.value ?: continue
                displayEditsSent = displayEditCount.get()
                displayEchoesAwaited++
                displaySentAt = SystemClock.elapsedRealtime()
                scheduler.queueSetDisplay(DisplayCodec.setDisplay(settingsNow))
                wake()
            }
        }

        /** §10: one UPDATE_MODE per install request; the reply arrives as UPDATE_STATUS. */
        private suspend fun sendUpdateRequests() {
            for (request in updateRequests) {
                if (!info.supportsUpdateMode) {
                    log.w(TAG, "This device can't install programs from the phone")
                    request.reply.complete(null)
                    continue
                }
                pendingUpdate?.complete(null) // superseded
                pendingUpdate = request.reply
                log.i(TAG, "Asking the device to start its updater")
                scheduler.queueUpdateMode(PhoneFrames.updateMode(request.secret))
                wake()
            }
        }

        private fun handleUpdateStatus(message: DeviceMessage.UpdateStatus) {
            log.i(TAG, "Device answered ${message.status ?: "status ${message.code}"}${if (message.ssid.isEmpty()) "" else " (hotspot ${message.ssid})"}")
            pendingUpdate?.complete(UpdateModeReply(message.code, message.ssid))
            pendingUpdate = null
        }

        /** §11: show installs, deletes and the screensaver setting, as they are asked for. */
        private suspend fun handleShowCommands() {
            for (command in showCommands) {
                when (command) {
                    is ShowCommand.Install -> startShow(command.install)
                    is ShowCommand.Delete -> if (info.supportsShows) {
                        log.i(TAG, "Deleting show ${command.showId}")
                        scheduler.queueShowControl(ShowFrames.delete(command.showId))
                        wake()
                    }
                    is ShowCommand.Screensaver -> if (info.supportsShows) {
                        log.i(TAG, "Screensaver: ${command.showId.ifEmpty { "none" }}")
                        scheduler.queueShowControl(ShowFrames.setScreensaver(command.showId, command.delaySec))
                        wake()
                    }
                    is ShowCommand.Picture -> if (info.canShowPictures) {
                        log.i(TAG, "Picture: ${command.showId.ifEmpty { "none" }}")
                        scheduler.queueShowControl(ShowFrames.setPicture(command.showId))
                        wake()
                    }
                }
            }
        }

        private fun startShow(install: ShowInstall) {
            install.started.complete(Unit)
            if (!info.supportsShows) {
                log.w(TAG, "This device doesn't keep shows")
                install.result.complete(ShowResult.NotSupported)
                return
            }
            if (install.result.isCompleted) return // the caller stopped waiting
            showInFlight?.result?.complete(ShowResult.Refused(ShowStatusCode.ABORTED.wire)) // superseded
            val transfer = ShowTransfer(
                showId = install.showId,
                build = install.build,
                data = install.data,
                crc32 = Crc32.of(install.data),
                chunkSize = ShowFrames.chunkDataSize(mtu),
            )
            showInFlight = install
            showTransfer = transfer
            scheduler.queueShowTransfer(transfer)
            log.i(TAG, "Show ${install.showId}: ${install.data.size} B in ${transfer.chunkSize} B chunks")
            wake()
            // No READY / PROGRESS / DONE for SHOW_STATUS_TIMEOUT_MS: the transfer has stopped (§11.2).
            showWatchdog?.cancel()
            showWatchdog = scope.launch {
                while (showInFlight === install) {
                    val seen = showStatuses
                    delay(Protocol.SHOW_STATUS_TIMEOUT_MS)
                    if (showInFlight === install && showStatuses == seen) {
                        log.w(TAG, "No word from the display about show ${install.showId}")
                        endShow(ShowResult.NoAnswer)
                    }
                }
            }
        }

        private fun handleShowStatus(message: DeviceMessage.ShowStatus) {
            val install = showInFlight
            val transfer = showTransfer
            if (install == null || transfer == null || message.showId != install.showId) {
                log.d(TAG, "SHOW_STATUS ${ShowStatusCode.label(message.code)} for ${message.showId} (not ours)")
                return
            }
            if (install.result.isCompleted) { // the caller gave up (cancelled): stop sending
                endShow(null)
                return
            }
            showStatuses++
            when (message.status) {
                ShowStatusCode.READY -> {
                    transfer.onReady()
                    wake()
                }
                ShowStatusCode.PROGRESS -> {
                    transfer.onProgress(message.received)
                    install.onProgress(transfer.progress)
                    wake()
                }
                ShowStatusCode.DONE -> {
                    log.i(TAG, "Show ${install.showId} installed (${message.received} B)")
                    install.onProgress(1f)
                    endShow(ShowResult.Done)
                }
                else -> {
                    log.w(TAG, "Display stopped show ${install.showId}: ${ShowStatusCode.label(message.code)}")
                    endShow(ShowResult.Refused(message.code))
                }
            }
        }

        /**
         * The current show transfer is over: stop sending what's left and report [result] (null:
         * the caller stopped waiting). A transfer the display may still be in the middle of gets an
         * early SHOW_END, which it answers BAD_DATA and drops (it keeps its old copy).
         */
        private fun endShow(result: ShowResult?) {
            val transfer = showTransfer
            if (scheduler.activeShow === transfer) scheduler.cancelShow()
            val displayStillOnIt = result == null || result == ShowResult.NoAnswer
            if (transfer != null && transfer.isStarted && !transfer.isComplete && displayStillOnIt) {
                scheduler.queueShowControl(ShowFrames.end())
                wake()
            }
            result?.let { showInFlight?.result?.complete(it) }
            showInFlight = null
            showTransfer = null
        }

        /**
         * Mirrors DISPLAY_STATE, except while local edits are newer than what the device has
         * answered: an echo of an older SET_DISPLAY must not snap a dragged slider back.
         */
        private fun handleDisplayState(state: DisplaySettings) {
            if (!info.supportsDisplaySettings) return
            val now = SystemClock.elapsedRealtime()
            if (displayEchoesAwaited > 0 && now - displaySentAt > DISPLAY_ECHO_TIMEOUT_MS) displayEchoesAwaited = 0
            if (displayEchoesAwaited > 0) displayEchoesAwaited--
            val unsentEdits = displayEditCount.get() != displayEditsSent
            if (unsentEdits || displayEchoesAwaited > 0) return
            val before = _display.value
            _display.value = state
            // Nothing from this phone is waiting for an answer, so a new mode came from the device.
            if (before != null && before.mode != state.mode) _devicePicks.tryEmit(state.mode)
        }

        /** Decides what artwork the device should have for the current track. */
        private fun updateArt() {
            val np = current ?: return
            val trackId = lastTrackId ?: return
            // A device without a display (or that asked for no artwork) never gets ART_* frames.
            if (!artworkEnabled) return
            val s = settings.value
            val source = np.artwork
            val input = ArtInput(trackId, source, s.sendArtwork)
            if (input == artInput) return
            artInput = input
            encodeJob?.cancel()
            encodeJob = null

            if (!s.sendArtwork || source == null) {
                sendArtClear(trackId)
                return
            }
            encodeJob = scope.launch {
                val encoded = try {
                    artEncoder.encode(source, info)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    log.e(TAG, "Couldn't encode the artwork; sending placeholder", e)
                    if (artInput === input) sendArtClear(trackId)
                    return@launch
                }
                if (artInput !== input) return@launch // superseded while encoding
                when {
                    encoded == null -> {
                        log.w(TAG, "Artwork doesn't fit the device (${info.maxArtBytes} B max); sending placeholder")
                        sendArtClear(trackId)
                    }
                    lastOk == (trackId to encoded.crc32) -> {
                        log.d(TAG, "Device already shows this artwork")
                        startMotion(trackId, encoded)
                    }
                    isAlreadyOnItsWay(trackId, encoded) -> Unit
                    else -> startTransfer(trackId, encoded, retry = false)
                }
            }
        }

        private fun isAlreadyOnItsWay(trackId: Long, encoded: EncodedArt): Boolean {
            val flight = inFlight ?: return false
            return flight.transfer.trackId == trackId &&
                flight.transfer.crc32 == encoded.crc32 &&
                !flight.awaitingStatusTooLong(SystemClock.elapsedRealtime())
        }

        private fun startTransfer(trackId: Long, art: EncodedArt, retry: Boolean) {
            val artId = nextArtId
            nextArtId = if (nextArtId >= 0xFFFF_FFFFL) 1 else nextArtId + 1
            val transfer = ArtTransfer(
                artId = artId,
                trackId = trackId,
                format = art.format.wire,
                width = art.width,
                height = art.height,
                data = art.bytes,
                crc32 = art.crc32,
                chunkSize = chunkSize,
            )
            inFlight = InFlight(transfer, art, retried = retry)
            clearedTrackId = null
            scheduler.queueArtTransfer(transfer)
            val quality = if (art.format == ArtFormat.JPEG) " q${art.quality}" else ""
            log.i(
                TAG,
                "Artwork #$artId: ${art.format} ${art.width}×${art.height}$quality, ${art.bytes.size} B, " +
                    "${transfer.chunkCount} chunks" + if (retry) " (retry)" else "",
            )
            updateStats {
                it.copy(lastArtBytes = art.bytes.size, lastArtPreview = art.preview, artTransferProgress = 0f)
            }
            wake()
        }

        private fun sendArtClear(trackId: Long) {
            inFlight = null
            if (clearedTrackId == trackId && scheduler.activeTransfer == null) return
            clearedTrackId = trackId
            lastOk = null // the device now shows its placeholder
            scheduler.queueArtClear(PhoneFrames.artClear(trackId))
            updateStats { it.copy(lastArtPreview = null, artTransferProgress = null) }
            wake()
        }

        /**
         * §18: once the device shows [art] for [trackId], works out which parts of it move and
         * sends that (after the cover, never instead of it). Once per cover per connection.
         */
        private fun startMotion(trackId: Long, art: EncodedArt) {
            val make = coverMotion ?: return
            if (!info.supportsCoverMotion || art.format != ArtFormat.JPEG || !settings.value.movingCovers) return
            val key = trackId to art.crc32
            if (motionFor == key) return
            motionFor = key
            motionJob?.cancel()
            motionJob = scope.launch {
                val frame = try {
                    make(trackId, art)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    log.w(TAG, "Couldn't work out the moving parts of the cover", e)
                    null
                }
                // The song or cover may have changed while it was being worked out.
                if (frame == null || lastOk != key || motionFor != key) return@launch
                scheduler.queueMotion(frame)
                log.i(TAG, "Cover motion: ${frame.size} B")
                wake()
            }
        }

        private fun dropMotion() {
            motionJob?.cancel()
            motionJob = null
            motionFor = null
            scheduler.cancelMotion()
        }

        /** Drops queued/encoding artwork work (not a frame already partly written). */
        private fun dropArt() {
            dropMotion()
            encodeJob?.cancel()
            encodeJob = null
            artInput = null
            scheduler.cancelArt()
            inFlight = null
            updateStats { it.copy(artTransferProgress = null) }
        }

        private fun nextPlaybackFrame(): ByteArray? {
            val np = current ?: return null
            val now = SystemClock.elapsedRealtime()
            val playback = wire(np, now)
            lastPlayback = playback
            lastPlaybackAt = now
            return playback.toFrame()
        }

        private fun wire(np: NowPlaying, now: Long): PlaybackWire = PlaybackWire(
            state = when (np.status) {
                PlaybackStatus.STOPPED -> PlayState.STOPPED
                PlaybackStatus.PLAYING -> PlayState.PLAYING
                PlaybackStatus.PAUSED -> PlayState.PAUSED
                PlaybackStatus.BUFFERING -> PlayState.BUFFERING
            },
            // A little ahead while playing, for the trip to the display (PlaybackSync.LINK_LEAD_MS).
            positionMs = PlaybackSync.sendPosition(np.livePositionMs(now), np.status == PlaybackStatus.PLAYING),
            rate = PlaybackWire.rateFor(np.isPlaying, np.playbackSpeed),
            actions = ActionBits.of(
                play = np.actions.play,
                pause = np.actions.pause,
                next = np.actions.next,
                previous = np.actions.previous,
                seek = np.actions.seek,
            ),
        )

        private fun wake() {
            wakeups.trySend(Unit)
        }

        // ---- the wire ------------------------------------------------------------------------

        /** The only writer: frames go out whole (all their packets back-to-back), in scheduler order. */
        private suspend fun pump() {
            while (true) {
                val out = scheduler.next(allowBulk = !bulkHeld)
                if (out == null) {
                    if (scheduler.activeTransfer == null && scheduler.activeShow == null) transport.setHighThroughput(false)
                    flushStats(force = true)
                    wakeups.receive()
                    continue
                }
                if (out.kind == LinkScheduler.Kind.UPDATE_MODE && pendingUpdate?.isCompleted != false) {
                    log.i(TAG, "Install stopped waiting: not sending its update request")
                    continue
                }
                if (out.kind == LinkScheduler.Kind.SHOW_BEGIN && showInFlight?.result?.isCompleted != false) {
                    endShow(null) // cancelled before it went out
                    continue
                }
                val paced = pacingNow()?.takeIf { BulkPacing.isPaced(out.kind) }
                if (out.kind == LinkScheduler.Kind.ART_BEGIN || out.kind == LinkScheduler.Kind.SHOW_BEGIN) {
                    // (the fastest connection speed takes the most air time from the headphones)
                    transport.setHighThroughput(paced == null)
                    inFlight?.takeIf { it.transfer === out.transfer }?.beganAt = SystemClock.elapsedRealtime()
                }
                // Paced: one radio data packet at a time with a pause after each, so the headphones
                // never wait behind a burst (a whole frame back to back held the radio for ~4 ms+).
                val packetSize = if (paced != null) minOf(maxPacketSize, paced.maxPacketBytes) else maxPacketSize
                for (packet in writer.packetize(out.frame, packetSize)) {
                    transport.writePacket(packet)
                    unflushedBytes += packet.size
                    unflushedPackets++
                    if (paced != null) delay(paced.pauseAfterMs(packet.size))
                }
                if (out.kind == LinkScheduler.Kind.ART_END) {
                    inFlight?.takeIf { it.transfer === out.transfer }?.endedAt = SystemClock.elapsedRealtime()
                }
                flushStats(force = false)
            }
        }

        private fun flushStats(force: Boolean) {
            val now = SystemClock.elapsedRealtime()
            if (!force && now - lastStatsFlush < STATS_INTERVAL_MS) return
            lastStatsFlush = now
            val bytes = unflushedBytes
            val packets = unflushedPackets
            unflushedBytes = 0
            unflushedPackets = 0
            val progress = inFlight?.transfer?.progress
            updateStats {
                it.copy(
                    bytesSent = it.bytesSent + bytes,
                    packetsSent = it.packetsSent + packets,
                    artTransferProgress = progress,
                )
            }
        }

        private suspend fun receive() {
            for (packet in transport.incoming) {
                val frame = reader.feed(packet) ?: continue
                when (val message = DeviceMessage.decode(frame)) {
                    null -> log.d(TAG, "Ignored unknown or short frame (${frame.size} B)")
                    is DeviceMessage.Command -> handleCommand(message)
                    is DeviceMessage.ArtStatus -> handleArtStatus(message)
                    is DeviceMessage.DisplayState -> handleDisplayState(message.settings)
                    is DeviceMessage.UpdateStatus -> handleUpdateStatus(message)
                    is DeviceMessage.ShowStatus -> handleShowStatus(message)
                    is DeviceMessage.Shows -> if (info.supportsShows) _shows.value = message.shows
                    is DeviceMessage.Memory -> _memory.value = message.memory
                    DeviceMessage.SyncRequest -> {
                        log.i(TAG, "Device requested a full sync")
                        fullSync(forgetDeliveredArt = true)
                    }
                }
            }
        }

        private fun handleCommand(message: DeviceMessage.Command) {
            updateStats { it.copy(commandsReceived = it.commandsReceived + 1) }
            val command = message.command
            if (command == null) {
                log.w(TAG, "Unknown command ${message.code} from device")
                return
            }
            val what = if (command == DeviceCommand.SEEK_TO) "seek to ${message.arg} ms" else command.name
            log.i(TAG, "Device: $what")
            onCommand(command, message.arg)
        }

        private fun handleArtStatus(message: DeviceMessage.ArtStatus) {
            val label = ArtStatusCode.label(message.code)
            val flight = inFlight
            if (flight == null || flight.transfer.artId != message.artId) {
                log.d(TAG, "ART_STATUS $label for superseded artwork #${message.artId}")
                return
            }
            val now = SystemClock.elapsedRealtime()
            val millis = if (flight.beganAt > 0) now - flight.beganAt else 0L
            when (message.status) {
                ArtStatusCode.OK -> {
                    inFlight = null
                    lastOk = flight.transfer.trackId to flight.transfer.crc32
                    log.i(TAG, "Artwork #${message.artId} shown (${flight.transfer.size} B in $millis ms)")
                    updateStats { it.copy(lastArtStatus = label, lastArtMillis = millis, artTransferProgress = null) }
                    startMotion(flight.transfer.trackId, flight.art)
                }
                ArtStatusCode.CRC_MISMATCH -> {
                    updateStats { it.copy(lastArtStatus = label, artTransferProgress = null) }
                    if (!flight.retried && flight.transfer.trackId == lastTrackId) {
                        log.w(TAG, "Artwork #${message.artId} arrived corrupted; retrying once")
                        startTransfer(flight.transfer.trackId, flight.art, retry = true)
                    } else {
                        inFlight = null
                        log.w(TAG, "Artwork #${message.artId} corrupted again; giving up")
                    }
                }
                else -> {
                    inFlight = null
                    // §5: stop streaming an image the device refused (TOO_LARGE, NO_MEMORY, …).
                    if (scheduler.activeTransfer === flight.transfer) scheduler.cancelArt()
                    log.w(TAG, "Device refused artwork #${message.artId}: $label")
                    updateStats { it.copy(lastArtStatus = label, artTransferProgress = null) }
                }
            }
        }

        private suspend fun heartbeat() {
            while (true) {
                delay(HEARTBEAT_CHECK_MS)
                val now = SystemClock.elapsedRealtime()
                val np = current
                if (np != null && PlaybackSync.heartbeatDue(lastPlaybackAt, now, np.isPlaying)) {
                    scheduler.queuePlayback()
                    wake()
                }
                if (showInFlight?.result?.isCompleted == true) endShow(null) // the caller stopped waiting (cancelled)
                val flight = inFlight
                if (flight != null && flight.awaitingStatusTooLong(now)) {
                    inFlight = null
                    log.w(TAG, "No ART_STATUS for artwork #${flight.transfer.artId}")
                    updateStats { it.copy(lastArtStatus = "NO_REPLY", artTransferProgress = null) }
                }
            }
        }

        /** Reads RSSI every 5 s, but only while someone (the UI's diagnostics) observes [stats]. */
        private suspend fun pollRssi() {
            _stats.subscriptionCount.map { it > 0 }.distinctUntilChanged().collectLatest { observed ->
                if (!observed) return@collectLatest
                while (true) {
                    transport.readRssi()?.let { rssi -> updateStats { it.copy(rssi = rssi) } }
                    delay(RSSI_INTERVAL_MS)
                }
            }
        }
    }

    private companion object {
        const val TAG = "Sync"
        const val HEARTBEAT_CHECK_MS = 500L
        const val RSSI_INTERVAL_MS = 5_000L
        const val STATS_INTERVAL_MS = 200L
        const val STATUS_TIMEOUT_MS = 10_000L
        const val DISPLAY_SEND_INTERVAL_MS = 100L
        const val DISPLAY_ECHO_TIMEOUT_MS = 2_000L
        const val UPDATE_REPLY_TIMEOUT_MS = 8_000L
        const val SHOW_START_TIMEOUT_MS = 5_000L

        /** How often the drawn lyric lines are checked against the playback position. */
        const val LINE_ART_CHECK_MS = 200L

        /** After switching to lyrics (or new lyrics) before the first drawn line: the display switches first. */
        const val LINE_ART_SETTLE_MS = 600L

        /** Marker for "lyrics are off: LYRICS_NONE was queued". */
        val LYRICS_OFF = Any()
    }
}
