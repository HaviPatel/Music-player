package com.havi.musiclink.core.protocol

import com.havi.musiclink.core.protocol.LinkScheduler.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkSchedulerTest {

    private var playbackBuilds = 0
    private var playbackPosition = 0L
    private val scheduler = LinkScheduler {
        playbackBuilds++
        PhoneFrames.playback(PlayState.PLAYING, playbackPosition, 1000, 0)
    }

    private fun track(id: Long) = PhoneFrames.track(id, 1000, "t$id", "a", "b", "Apple Music")

    private fun transfer(artId: Long, size: Int = 100, chunk: Int = 10) =
        ArtTransfer(artId, 1, 1, 240, 240, ByteArray(size) { it.toByte() }, 0, chunk)

    private fun drain(): List<LinkScheduler.Outgoing> = generateSequence { scheduler.next() }.toList()

    @Test
    fun fullSyncOrder() {
        scheduler.queueArtTransfer(transfer(1, size = 25))
        scheduler.queuePlayback()
        scheduler.queueTrack(track(1))
        scheduler.queueHello(PhoneFrames.hello())
        val kinds = drain().map { it.kind }
        assertEquals(
            listOf(Kind.HELLO, Kind.TRACK, Kind.PLAYBACK, Kind.ART_BEGIN, Kind.ART_CHUNK, Kind.ART_CHUNK, Kind.ART_CHUNK, Kind.ART_END),
            kinds,
        )
        assertTrue(scheduler.isIdle)
    }

    @Test
    fun heldBulkLetsControlFramesThrough() {
        scheduler.queueArtTransfer(transfer(1, size = 25))
        scheduler.queueLyrics(listOf(LyricsFrames.none(1)))
        scheduler.queueLineArt(listOf(byteArrayOf(0x54)))
        scheduler.queueTrack(track(1))
        scheduler.queuePlayback()
        // a song just changed: only the title and the play state go now
        assertEquals(Kind.TRACK, scheduler.next(allowBulk = false)?.kind)
        assertEquals(Kind.PLAYBACK, scheduler.next(allowBulk = false)?.kind)
        assertNull(scheduler.next(allowBulk = false))
        assertTrue(scheduler.hasBulk)
        assertTrue(scheduler.hasPendingLyrics)
        // then the rest, in the usual order (lyrics wait for the cover to have started)
        assertEquals(Kind.LINE_ART, scheduler.next()?.kind)
        assertEquals(Kind.ART_BEGIN, scheduler.next()?.kind)
        assertEquals(Kind.LYRICS, scheduler.next()?.kind)
        assertFalse(scheduler.hasPendingLyrics)
        assertEquals(listOf(Kind.ART_CHUNK, Kind.ART_CHUNK, Kind.ART_CHUNK, Kind.ART_END), drain().map { it.kind })
        assertFalse(scheduler.hasBulk)
    }

    @Test
    fun aShowBeingInstalledIsNotHeldAfterASongChange() {
        val data = ByteArray(1_000) { it.toByte() }
        scheduler.queueShowTransfer(ShowTransfer("xm5", "b", data, Crc32.of(data), chunkSize = 400))
        scheduler.queueArtTransfer(transfer(1, size = 25))
        scheduler.queueTrack(track(1))
        assertEquals(Kind.TRACK, scheduler.next(allowBulk = false)?.kind)
        // the cover waits; the show the user is installing doesn't
        assertEquals(Kind.SHOW_BEGIN, scheduler.next(allowBulk = false)?.kind)
        assertNull(scheduler.next(allowBulk = false)) // (it waits for the display's READY)
        assertEquals(Kind.ART_BEGIN, scheduler.next()?.kind)
    }

    @Test
    fun coalescesTrackAndPlayback() {
        scheduler.queueTrack(track(1))
        scheduler.queuePlayback()
        scheduler.queueTrack(track(2))
        scheduler.queuePlayback()
        scheduler.queuePlayback()
        val out = drain()
        assertEquals(listOf(Kind.TRACK, Kind.PLAYBACK), out.map { it.kind })
        assertEquals(hex(track(2)), hex(out[0].frame))
        assertEquals(1, playbackBuilds)
    }

    @Test
    fun playbackIsBuiltAtSendTime() {
        scheduler.queuePlayback()
        playbackPosition = 42_000
        val frame = scheduler.next()!!.frame
        assertEquals(hex(PhoneFrames.playback(PlayState.PLAYING, 42_000, 1000, 0)), hex(frame))
    }

    @Test
    fun controlFramesOvertakeArtChunks() {
        scheduler.queueArtTransfer(transfer(5, size = 50))
        assertEquals(Kind.ART_BEGIN, scheduler.next()!!.kind)
        assertEquals(Kind.ART_CHUNK, scheduler.next()!!.kind)
        scheduler.queuePlayback()
        assertEquals(Kind.PLAYBACK, scheduler.next()!!.kind)
        val chunk = scheduler.next()!!
        assertEquals(Kind.ART_CHUNK, chunk.kind)
        // Offsets stay strictly sequential across the interruption: second chunk starts at 10.
        assertEquals("21050000000a000000", hex(chunk.frame.copyOf(9)))
        val rest = drain().map { it.kind }
        assertEquals(listOf(Kind.ART_CHUNK, Kind.ART_CHUNK, Kind.ART_CHUNK, Kind.ART_END), rest)
    }

    @Test
    fun newArtworkDropsQueuedChunksOfOldOne() {
        val old = transfer(1, size = 100)
        scheduler.queueArtTransfer(old)
        scheduler.next() // ART_BEGIN(1)
        scheduler.next() // first chunk
        val replacement = transfer(2, size = 20)
        scheduler.queueArtTransfer(replacement)
        val out = drain()
        assertTrue(out.all { it.transfer === replacement })
        assertEquals(listOf(Kind.ART_BEGIN, Kind.ART_CHUNK, Kind.ART_CHUNK, Kind.ART_END), out.map { it.kind })
        assertFalse(old.isComplete)
    }

    @Test
    fun artClearReplacesTransferAndViceVersa() {
        scheduler.queueArtTransfer(transfer(1))
        scheduler.queueArtClear(PhoneFrames.artClear(1))
        assertEquals(listOf(Kind.ART_CLEAR), drain().map { it.kind })

        scheduler.queueArtClear(PhoneFrames.artClear(1))
        scheduler.queueArtTransfer(transfer(2, size = 5))
        assertEquals(listOf(Kind.ART_BEGIN, Kind.ART_CHUNK, Kind.ART_END), drain().map { it.kind })
    }

    @Test
    fun sessionClearDropsEverythingAboutTheOldSession() {
        scheduler.queueTrack(track(1))
        scheduler.queuePlayback()
        scheduler.queueArtTransfer(transfer(1))
        scheduler.queueSessionClear(PhoneFrames.sessionClear())
        assertEquals(listOf(Kind.SESSION_CLEAR), drain().map { it.kind })
        assertEquals(0, playbackBuilds)
    }

    @Test
    fun trackSupersedesPendingSessionClear() {
        scheduler.queueSessionClear(PhoneFrames.sessionClear())
        scheduler.queueTrack(track(3))
        scheduler.queuePlayback()
        assertEquals(listOf(Kind.TRACK, Kind.PLAYBACK), drain().map { it.kind })
    }

    @Test
    fun cancelArtReturnsDroppedTransfer() {
        val t = transfer(9)
        scheduler.queueArtTransfer(t)
        scheduler.next()
        assertSame(t, scheduler.activeTransfer)
        assertSame(t, scheduler.cancelArt())
        assertNull(scheduler.activeTransfer)
        assertNull(scheduler.next())
    }

    @Test
    fun transferProgressAndCompletion() {
        val t = transfer(4, size = 25, chunk = 10)
        assertEquals(3, t.chunkCount)
        scheduler.queueArtTransfer(t)
        scheduler.next()
        assertEquals(0f, t.progress, 0f)
        scheduler.next()
        assertEquals(0.4f, t.progress, 1e-6f)
        scheduler.next()
        scheduler.next()
        assertEquals(1f, t.progress, 0f)
        assertFalse(t.isComplete)
        assertEquals(Kind.ART_END, scheduler.next()!!.kind)
        assertTrue(t.isComplete)
        assertNull(scheduler.activeTransfer)
    }

    @Test
    fun playbackProviderMayDeclineAndFallsThroughToArt() {
        val declining = LinkScheduler { null }
        declining.queuePlayback()
        declining.queueArtClear(PhoneFrames.artClear(1))
        assertEquals(Kind.ART_CLEAR, declining.next()!!.kind)
        assertNull(declining.next())
    }

    @Test
    fun setDisplayCoalescesAndRanksBelowPlayback() {
        scheduler.queueSetDisplay(byteArrayOf(0x40, 1))
        scheduler.queueSetDisplay(byteArrayOf(0x40, 2))
        scheduler.queuePlayback()
        val out = drain()
        assertEquals(listOf(Kind.PLAYBACK, Kind.SET_DISPLAY), out.map { it.kind })
        assertEquals(2, out[1].frame[1].toInt())
    }

    @Test
    fun lyricsAfterAnUnstartedTransferButBeforeItsChunks() {
        val lyrics = listOf(byteArrayOf(0x50), byteArrayOf(0x51))
        // Fresh track: TRACK, PLAYBACK, ART_BEGIN, then lyrics, then the chunks (§9.3).
        scheduler.queueTrack(track(1))
        scheduler.queuePlayback()
        scheduler.queueArtTransfer(transfer(1, size = 30))
        scheduler.queueLyrics(lyrics)
        assertEquals(
            listOf(Kind.TRACK, Kind.PLAYBACK, Kind.ART_BEGIN, Kind.LYRICS, Kind.LYRICS, Kind.ART_CHUNK, Kind.ART_CHUNK, Kind.ART_CHUNK, Kind.ART_END),
            drain().map { it.kind },
        )
        // No art pending: lyrics go right after control frames.
        scheduler.queueLyrics(lyrics)
        scheduler.queueArtClear(PhoneFrames.artClear(1))
        assertEquals(listOf(Kind.ART_CLEAR, Kind.LYRICS, Kind.LYRICS), drain().map { it.kind })
    }

    @Test
    fun newLyricsReplaceUnsentOnesAndSessionClearDropsThem() {
        scheduler.queueLyrics(listOf(byteArrayOf(0x50), byteArrayOf(0x51)))
        scheduler.queueLyrics(listOf(byteArrayOf(0x52)))
        assertEquals(listOf(0x52), drain().map { it.frame[0].toInt() })
        scheduler.queueLyrics(listOf(byteArrayOf(0x50)))
        scheduler.queueSessionClear(PhoneFrames.sessionClear())
        assertEquals(listOf(Kind.SESSION_CLEAR), drain().map { it.kind })
    }
}
