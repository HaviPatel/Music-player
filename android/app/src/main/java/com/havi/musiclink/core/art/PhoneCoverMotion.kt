package com.havi.musiclink.core.art

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import com.havi.musiclink.core.CoreLog
import com.havi.musiclink.core.model.AppSettings
import com.havi.musiclink.core.model.ArtFormat
import com.havi.musiclink.core.model.NowPlaying
import com.havi.musiclink.core.protocol.Crc32
import com.havi.musiclink.core.protocol.MotionRegion
import com.havi.musiclink.core.protocol.MotionRule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/**
 * The moving parts of the cover now playing, for the phone's own Now Playing cover. [source] is the
 * player's artwork it was worked out from (the screen only moves that exact image); [pixels] is that
 * cover at [n] × [n], and the parts are in those pixels.
 */
class PhoneCoverMotion(
    val source: Bitmap,
    /** The song it belongs to ([trackIdOf]): the screen shows it for that song even if the player swaps the image. */
    val trackId: String,
    /** The cover's CRC, for Ask Again. */
    val crc: Long,
    val n: Int,
    val pixels: IntArray,
    val player: CoverMotionPlayer,
    /** Where the AI said each part is, in the same [n] px (for Show Moving Parts). */
    val parts: List<CoverMotion.Part>,
) {
    companion object {
        fun trackIdOf(packageName: String, title: String, artist: String, album: String) =
            "$packageName\u0000$title\u0000$artist\u0000$album"
    }
}

/**
 * Moving covers on the phone, so they can be tried without the display. Same AI and the same rules
 * as the display (it asks the same services and shares their daily allowance); only while Moving
 * Covers is on.
 */
internal class PhoneCoverMotionSource(
    scope: CoroutineScope,
    private val log: CoreLog,
    nowPlaying: StateFlow<NowPlaying?>,
    settings: StateFlow<AppSettings>,
    private val service: CoverMotionService,
) {
    private val _current = MutableStateFlow<PhoneCoverMotion?>(null)
    val current: StateFlow<PhoneCoverMotion?> = _current.asStateFlow()

    /** Bumped by Ask Again so the cover now playing is looked at afresh. */
    private val again = MutableStateFlow(0)

    private class Look(val art: Bitmap, val trackId: String, val again: Int)

    init {
        scope.launch {
            combine(nowPlaying, settings, again) { np, s, a ->
                val art = np?.artwork?.takeIf { s.movingCovers } ?: return@combine null
                Look(art, PhoneCoverMotion.trackIdOf(np.packageName, np.title, np.artist, np.album), a)
            }
                .distinctUntilChanged { a, b -> a?.art === b?.art && a?.trackId == b?.trackId && a?.again == b?.again }
                .collectLatest { look ->
                    if (look == null || look.art.isRecycled) {
                        _current.value = null
                        return@collectLatest
                    }
                    val now = _current.value
                    if (now != null && now.source === look.art && now.trackId == look.trackId && look.again == 0) return@collectLatest
                    // A new image for the same song keeps the old motion on screen until the new one is ready.
                    if (now?.trackId != look.trackId) _current.value = null
                    _current.value = try {
                        work(look.art, look.trackId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        log.w(TAG, "Couldn't work out the moving parts of the cover", e)
                        null
                    }
                }
        }
    }

    /** Ask Again: forgets what was picked on the cover now playing and asks the AI afresh. */
    suspend fun askAgain() {
        service.forget(_current.value?.crc ?: lastCrc)
        again.value++
    }

    @Volatile private var lastCrc: Long? = null

    private suspend fun work(art: Bitmap, trackId: String): PhoneCoverMotion? {
        val encoded = withContext(Dispatchers.Default) { square(art) } ?: return null
        lastCrc = encoded.crc32
        val picked = service.pickedFor(encoded)
        if (picked.regions.isEmpty()) {
            log.i(TAG, "Phone cover: nothing moves on this cover")
            return null
        }
        val n = encoded.width
        val pixels = IntArray(n * n)
        encoded.preview.getPixels(pixels, 0, n, 0, 0, n, n)
        val player = CoverMotionPlayer(pixels, n, picked.regions.map(::forPhone))
        if (player.patches == 0) {
            log.w(TAG, "Phone cover: ${picked.regions.size} parts picked but no pixels to move")
            return null
        }
        log.i(TAG, "Phone cover: ${picked.regions.size} parts move (${player.patches} patches), now moving on Now Playing")
        return PhoneCoverMotion(art, trackId, encoded.crc32, n, pixels, player, picked.parts)
    }

    /**
     * Distances are in display pixels (a 240 px cover); the phone's cover is [SIZE] px, so the same
     * move covers the same share of the cover here.
     */
    private fun forPhone(r: MotionRegion): MotionRegion = when (r.rule) {
        MotionRule.DRIFT, MotionRule.SWAY, MotionRule.RIPPLE, MotionRule.FLICKER ->
            MotionRegion(r.rule, r.speed, r.amount * SIZE / DISPLAY_SIZE, r.patches)
        MotionRule.SCROLL -> MotionRegion(r.rule, r.speed * SIZE / DISPLAY_SIZE, r.amount, r.patches)
        else -> r
    }

    /** The cover cropped square at [SIZE] px and as a JPEG (what the AI sees). */
    private fun square(src: Bitmap): EncodedArt? {
        if (src.width <= 0 || src.height <= 0) return null
        val side = minOf(src.width, src.height)
        val from = Rect((src.width - side) / 2, (src.height - side) / 2, (src.width + side) / 2, (src.height + side) / 2)
        val out = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val soft = if (src.config == Bitmap.Config.HARDWARE) src.copy(Bitmap.Config.ARGB_8888, false) else src
        Canvas(out).drawBitmap(soft, from, Rect(0, 0, SIZE, SIZE), Paint(Paint.FILTER_BITMAP_FLAG))
        val jpeg = ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }.toByteArray()
        // The CRC tells covers apart for the saved answers; "phone" keeps it apart from display covers.
        val crc = Crc32.of(jpeg) xor PHONE_SALT
        return EncodedArt(ArtFormat.JPEG, SIZE, SIZE, jpeg, crc, QUALITY, out)
    }

    private companion object {
        const val TAG = "CoverMotion"
        const val SIZE = 360
        const val DISPLAY_SIZE = 240
        const val QUALITY = 88
        const val PHONE_SALT = 0x5A5A5A5AL
    }
}
