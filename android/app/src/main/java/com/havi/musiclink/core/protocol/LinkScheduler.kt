package com.havi.musiclink.core.protocol

/**
 * Decides which frame goes out next on the link (§5–6). Not thread-safe: owned by one
 * coroutine context.
 *
 * Instead of a FIFO it keeps one slot per kind of message, which gives the spec's rules for free:
 * - **priority**: HELLO, UPDATE_MODE, POWER_OFF, SESSION_CLEAR, TRACK, PLAYBACK, SET_DISPLAY, show settings
 *   (SHOW_DELETE, SET_SCREENSAVER), ART_CLEAR, then lyrics and artwork: a transfer that hasn't started goes first
 *   (§9.3 "TRACK, PLAYBACK, artwork, then lyrics"), but once its ART_BEGIN is out, lyrics frames overtake its
 *   chunks (control > lyrics > art); drawn lyric lines (§14) go after the lyrics and before any artwork, since a
 *   line is due when it starts; a show transfer (§11) only gets the link when nothing else wants it;
 * - **coalescing**: only the newest pending TRACK, PLAYBACK and SET_DISPLAY exist, and only one
 *   track's lyrics;
 * - **supersession**: a new artwork job drops the unsent remainder of the old one.
 *
 * A frame is the scheduling unit; the transport sends all packets of a frame back-to-back.
 *
 * **Bulk** (lyrics, drawn lines and artwork) can be held back with `next(allowBulk = false)`:
 * the small control frames still go out, the big ones wait (so the link can stay quiet while the
 * phone's headphones change songs). A show transfer the user started is not held.
 */
class LinkScheduler(
    /** Builds the PLAYBACK frame when it is actually sent (live position); null skips it. */
    private val playbackFrame: () -> ByteArray?,
) {
    enum class Kind {
        HELLO, UPDATE_MODE, POWER_OFF, SESSION_CLEAR, TRACK, PLAYBACK, TEMPO, COLORS, SET_DISPLAY, SHOW_CONTROL,
        ART_CLEAR, ART_BEGIN, ART_CHUNK, ART_END, MOTION, LYRICS, LINE_ART, SHOW_BEGIN, SHOW_CHUNK, SHOW_END,
    }

    class Outgoing(val kind: Kind, val frame: ByteArray, val transfer: ArtTransfer? = null, val show: ShowTransfer? = null)

    private var hello: ByteArray? = null
    private var updateMode: ByteArray? = null
    private var powerOff: ByteArray? = null
    private var sessionClear: ByteArray? = null
    private var track: ByteArray? = null
    private var playbackPending = false
    private var tempo: ByteArray? = null
    private var colors: ByteArray? = null
    private var artClear: ByteArray? = null
    private var transfer: ArtTransfer? = null
    private var motion: ByteArray? = null
    private var setDisplay: ByteArray? = null
    private val lyrics = ArrayDeque<ByteArray>()
    private val lineArt = ArrayDeque<ByteArray>()
    private val showControl = ArrayDeque<ByteArray>()
    private var show: ShowTransfer? = null

    /** The artwork transfer that still has frames to send, if any. */
    val activeTransfer: ArtTransfer? get() = transfer

    /** The show transfer that still has frames to send (maybe waiting for the device), if any. */
    val activeShow: ShowTransfer? get() = show

    /** Lyrics, drawn lines, artwork or a show still to send (what `next(allowBulk = false)` holds back). */
    val hasBulk: Boolean
        get() = lyrics.isNotEmpty() || lineArt.isNotEmpty() || transfer != null || motion != null || show != null

    /** Lyrics frames queued and not sent yet. */
    val hasPendingLyrics: Boolean get() = lyrics.isNotEmpty()

    val isIdle: Boolean
        get() = hello == null && updateMode == null && powerOff == null && sessionClear == null && track == null &&
            !playbackPending && tempo == null && colors == null &&
            artClear == null && transfer == null && motion == null && setDisplay == null && lyrics.isEmpty() && lineArt.isEmpty() &&
            showControl.isEmpty() && show == null

    /** SHOW_DELETE / SET_SCREENSAVER, in order (small; they are never coalesced). */
    fun queueShowControl(frame: ByteArray) {
        showControl.addLast(frame)
    }

    /** A new show transfer replaces one that hasn't finished sending (the device aborts that one). */
    fun queueShowTransfer(newShow: ShowTransfer) {
        show = newShow
    }

    fun cancelShow(): ShowTransfer? {
        val dropped = show
        show = null
        return dropped
    }

    fun queueHello(frame: ByteArray) {
        hello = frame
    }

    /** §10: UPDATE_MODE goes out right after any HELLO (the newest one if asked twice). */
    fun queueUpdateMode(frame: ByteArray) {
        updateMode = frame
    }

    /** §14.2: POWER_OFF, right after any HELLO / UPDATE_MODE. */
    fun queuePowerOff(frame: ByteArray) {
        powerOff = frame
    }

    /** §14.3: one drawn line (LINE_ART_BEGIN + its LINE_ART_DATA), after the lines already queued. */
    fun queueLineArt(frames: List<ByteArray>) {
        lineArt.addAll(frames)
    }

    /** Drops the drawn lines not sent yet (the device's slots are being reset). */
    fun cancelLineArt() {
        lineArt.clear()
    }

    /** Replaces any pending TRACK; a pending SESSION_CLEAR is obsolete once a track exists. */
    fun queueTrack(frame: ByteArray) {
        track = frame
        sessionClear = null
    }

    fun queuePlayback() {
        playbackPending = true
    }

    /** §12: the newest TEMPO (right after TRACK/PLAYBACK; a new one replaces an unsent one). */
    fun queueTempo(frame: ByteArray) {
        tempo = frame
    }

    /** §13: the newest COVER_COLORS (right after TEMPO; a new one replaces an unsent one). */
    fun queueColors(frame: ByteArray) {
        colors = frame
    }

    /** No player session: everything else pending about the old session is moot. */
    fun queueSessionClear(frame: ByteArray) {
        sessionClear = frame
        track = null
        playbackPending = false
        tempo = null
        colors = null
        cancelArt()
        cancelLyrics()
        cancelLineArt()
    }

    /** Replaces any pending SET_DISPLAY (only the newest settings matter). */
    fun queueSetDisplay(frame: ByteArray) {
        setDisplay = frame
    }

    /** Replaces any unsent lyrics frames (LYRICS_BEGIN + LYRICS_LINES…, or LYRICS_NONE). */
    fun queueLyrics(frames: List<ByteArray>) {
        lyrics.clear()
        lyrics.addAll(frames)
    }

    fun cancelLyrics() {
        lyrics.clear()
    }

    fun queueArtClear(frame: ByteArray) {
        transfer = null
        motion = null
        artClear = frame
    }

    /**
     * §18: the newest COVER_MOTION (a new one replaces an unsent one). It goes after the cover it
     * belongs to has finished sending, since the display can only use it on that cover.
     */
    fun queueMotion(frame: ByteArray) {
        motion = frame
    }

    fun cancelMotion() {
        motion = null
    }

    fun queueArtTransfer(newTransfer: ArtTransfer) {
        artClear = null
        motion = null
        transfer = newTransfer
    }

    /** Drops pending artwork work (an ART_CLEAR or the rest of a transfer); returns the dropped transfer. */
    fun cancelArt(): ArtTransfer? {
        val dropped = transfer
        transfer = null
        artClear = null
        motion = null
        return dropped
    }

    fun clear() {
        hello = null
        updateMode = null
        powerOff = null
        sessionClear = null
        track = null
        playbackPending = false
        tempo = null
        colors = null
        artClear = null
        transfer = null
        motion = null
        setDisplay = null
        lyrics.clear()
        lineArt.clear()
        showControl.clear()
        show = null
    }

    fun next(allowBulk: Boolean = true): Outgoing? {
        hello?.let {
            hello = null
            return Outgoing(Kind.HELLO, it)
        }
        updateMode?.let {
            updateMode = null
            return Outgoing(Kind.UPDATE_MODE, it)
        }
        powerOff?.let {
            powerOff = null
            return Outgoing(Kind.POWER_OFF, it)
        }
        sessionClear?.let {
            sessionClear = null
            return Outgoing(Kind.SESSION_CLEAR, it)
        }
        track?.let {
            track = null
            return Outgoing(Kind.TRACK, it)
        }
        if (playbackPending) {
            playbackPending = false
            playbackFrame()?.let { return Outgoing(Kind.PLAYBACK, it) }
        }
        tempo?.let {
            tempo = null
            return Outgoing(Kind.TEMPO, it)
        }
        colors?.let {
            colors = null
            return Outgoing(Kind.COLORS, it)
        }
        setDisplay?.let {
            setDisplay = null
            return Outgoing(Kind.SET_DISPLAY, it)
        }
        showControl.removeFirstOrNull()?.let { return Outgoing(Kind.SHOW_CONTROL, it) }
        artClear?.let {
            artClear = null
            return Outgoing(Kind.ART_CLEAR, it)
        }
        // A show the user is installing isn't held after a song change (it still comes after the
        // other bulk): held, it could miss the display's answer time ("No answer" in the Library).
        if (!allowBulk) return show?.let { showFrame(it) }
        val pendingTransfer = transfer
        if (lyrics.isNotEmpty() && (pendingTransfer == null || pendingTransfer.isStarted)) {
            return Outgoing(Kind.LYRICS, lyrics.removeFirst())
        }
        lineArt.removeFirstOrNull()?.let { return Outgoing(Kind.LINE_ART, it) }
        transfer?.let { current ->
            val outgoing = current.nextFrame()
            if (current.isComplete) transfer = null
            return outgoing
        }
        motion?.let {
            motion = null
            return Outgoing(Kind.MOTION, it)
        }
        return show?.let { showFrame(it) }
    }

    /** The show's next frame; null while it waits for the display's READY / PROGRESS. */
    private fun showFrame(current: ShowTransfer): Outgoing? {
        val outgoing = current.nextFrame() ?: return null
        if (current.isComplete) show = null
        return outgoing
    }
}

/**
 * One artwork transfer: ART_BEGIN, ART_CHUNKs with strictly sequential offsets, ART_END.
 * [chunkSize] should come from [ArtMath.chunkDataSize] so every chunk fits one packet.
 */
class ArtTransfer(
    val artId: Long,
    val trackId: Long,
    val format: Int,
    val width: Int,
    val height: Int,
    val data: ByteArray,
    val crc32: Long,
    val chunkSize: Int,
) {
    init {
        require(chunkSize > 0) { "chunkSize must be positive" }
    }

    private var began = false
    private var ended = false

    /** Image bytes already handed out in ART_CHUNK frames. */
    var bytesQueued: Int = 0
        private set

    val isStarted: Boolean get() = began
    val isComplete: Boolean get() = ended
    val size: Int get() = data.size
    val chunkCount: Int get() = (data.size + chunkSize - 1) / chunkSize
    val progress: Float get() = if (data.isEmpty()) 1f else bytesQueued.toFloat() / data.size

    internal fun nextFrame(): LinkScheduler.Outgoing {
        check(!ended) { "transfer $artId already complete" }
        if (!began) {
            began = true
            val frame = PhoneFrames.artBegin(artId, trackId, format, width, height, data.size, crc32)
            return LinkScheduler.Outgoing(LinkScheduler.Kind.ART_BEGIN, frame, this)
        }
        if (bytesQueued < data.size) {
            val offset = bytesQueued
            val length = minOf(chunkSize, data.size - offset)
            bytesQueued += length
            val frame = PhoneFrames.artChunk(artId, offset, data, offset, length)
            return LinkScheduler.Outgoing(LinkScheduler.Kind.ART_CHUNK, frame, this)
        }
        ended = true
        return LinkScheduler.Outgoing(LinkScheduler.Kind.ART_END, PhoneFrames.artEnd(artId), this)
    }
}
