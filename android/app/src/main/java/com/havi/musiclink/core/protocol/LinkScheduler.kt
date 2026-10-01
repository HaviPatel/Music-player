package com.havi.musiclink.core.protocol

/**
 * Decides which frame goes out next on the link (§5–6). Not thread-safe: owned by one
 * coroutine context.
 *
 * Instead of a FIFO it keeps one slot per kind of message, which gives the spec's rules for free:
 * - **priority**: HELLO, SESSION_CLEAR, TRACK, PLAYBACK, then artwork (ART_CLEAR or the next frame
 *   of the current transfer), so control frames overtake art chunks;
 * - **coalescing**: only the newest pending TRACK and PLAYBACK exist;
 * - **supersession**: a new artwork job drops the unsent remainder of the old one.
 *
 * A frame is the scheduling unit; the transport sends all packets of a frame back-to-back.
 */
class LinkScheduler(
    /** Builds the PLAYBACK frame when it is actually sent (live position); null skips it. */
    private val playbackFrame: () -> ByteArray?,
) {
    enum class Kind { HELLO, SESSION_CLEAR, TRACK, PLAYBACK, ART_CLEAR, ART_BEGIN, ART_CHUNK, ART_END }

    class Outgoing(val kind: Kind, val frame: ByteArray, val transfer: ArtTransfer? = null)

    private var hello: ByteArray? = null
    private var sessionClear: ByteArray? = null
    private var track: ByteArray? = null
    private var playbackPending = false
    private var artClear: ByteArray? = null
    private var transfer: ArtTransfer? = null

    /** The artwork transfer that still has frames to send, if any. */
    val activeTransfer: ArtTransfer? get() = transfer

    val isIdle: Boolean
        get() = hello == null && sessionClear == null && track == null && !playbackPending &&
            artClear == null && transfer == null

    fun queueHello(frame: ByteArray) {
        hello = frame
    }

    /** Replaces any pending TRACK; a pending SESSION_CLEAR is obsolete once a track exists. */
    fun queueTrack(frame: ByteArray) {
        track = frame
        sessionClear = null
    }

    fun queuePlayback() {
        playbackPending = true
    }

    /** No player session: everything else pending about the old session is moot. */
    fun queueSessionClear(frame: ByteArray) {
        sessionClear = frame
        track = null
        playbackPending = false
        cancelArt()
    }

    fun queueArtClear(frame: ByteArray) {
        transfer = null
        artClear = frame
    }

    fun queueArtTransfer(newTransfer: ArtTransfer) {
        artClear = null
        transfer = newTransfer
    }

    /** Drops pending artwork work (an ART_CLEAR or the rest of a transfer); returns the dropped transfer. */
    fun cancelArt(): ArtTransfer? {
        val dropped = transfer
        transfer = null
        artClear = null
        return dropped
    }

    fun clear() {
        hello = null
        sessionClear = null
        track = null
        playbackPending = false
        artClear = null
        transfer = null
    }

    fun next(): Outgoing? {
        hello?.let {
            hello = null
            return Outgoing(Kind.HELLO, it)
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
        artClear?.let {
            artClear = null
            return Outgoing(Kind.ART_CLEAR, it)
        }
        transfer?.let { current ->
            val outgoing = current.nextFrame()
            if (current.isComplete) transfer = null
            return outgoing
        }
        return null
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
