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
class PhoneCoverMotion(val source: Bitmap, val n: Int, val pixels: IntArray, val player: CoverMotionPlayer)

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

    init {
        scope.launch {
            combine(nowPlaying, settings) { np, s -> np?.artwork?.takeIf { s.movingCovers } }
                .distinctUntilChanged { a, b -> a === b }
                .collectLatest { art ->
                    if (art == null || art.isRecycled) {
                        _current.value = null
                        return@collectLatest
                    }
                    if (_current.value?.source === art) return@collectLatest
                    _current.value = null
                    _current.value = try {
                        work(art)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        log.w(TAG, "Couldn't work out the moving parts of the cover", e)
                        null
                    }
                }
        }
    }

    private suspend fun work(art: Bitmap): PhoneCoverMotion? {
        val encoded = withContext(Dispatchers.Default) { square(art) } ?: return null
        val regions = service.regionsFor(encoded)
        if (regions.isEmpty()) return null
        val n = encoded.width
        val pixels = IntArray(n * n)
        encoded.preview.getPixels(pixels, 0, n, 0, 0, n, n)
        val player = CoverMotionPlayer(pixels, n, regions)
        if (player.patches == 0) return null
        log.i(TAG, "Phone cover: ${regions.size} parts move (${player.patches} patches)")
        return PhoneCoverMotion(art, n, pixels, player)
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
        const val QUALITY = 88
        const val PHONE_SALT = 0x5A5A5A5AL
    }
}
