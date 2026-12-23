package com.havi.musiclink.wear.tile

import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import com.havi.musiclink.wear.MainActivity
import com.havi.musiclink.wear.R
import com.havi.musiclink.wear.WatchLink
import com.havi.musiclink.wear.WatchState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A tile beside the watch face: the song, and previous / play-pause / next. Tapping the song
 * opens the app. Taps come back as a new tile request carrying the button's id.
 */
class MusicTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> =
        CallbackToFutureAdapter.getFuture { completer ->
            val job = scope.launch {
                val link = WatchLink.get(this@MusicTileService)
                withTimeoutOrNull(LOAD_WAIT_MS) { link.loaded.first { it } }
                when (takeClick(requestParams.currentState.lastClickableId)) {
                    ID_TOGGLE -> {
                        link.flipPlaying()
                        link.sendNow("toggle")
                    }
                    ID_NEXT -> link.sendNow("next")
                    ID_PREVIOUS -> link.sendNow("prev")
                }
                completer.set(tile(link.state.value))
            }
            completer.addCancellationListener({ job.cancel() }, Runnable::run)
            "MusicLinkTile"
        }

    // A tap comes back as the next request's lastClickableId, and a refresh may carry the same id
    // again: each built tile's buttons carry a new number, and a number is acted on only once
    // (kept across restarts), so a refresh can't press play/pause or Next a second time.
    private val clicks by lazy { getSharedPreferences("tile_clicks", MODE_PRIVATE) }

    private fun clickId(name: String): String = "$name:${clicks.getLong(KEY_HANDLED, 0) + 1}"

    /** The button [id] stands for, if it's a tap not handled yet; else null. */
    private fun takeClick(id: String): String? {
        val n = id.substringAfter(':', "").toLongOrNull() ?: return null
        if (n <= clicks.getLong(KEY_HANDLED, 0)) return null
        clicks.edit().putLong(KEY_HANDLED, n).apply()
        return id.substringBefore(':')
    }

    override fun onTileResourcesRequest(requestParams: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> =
        CallbackToFutureAdapter.getFuture { completer ->
            val resources = ResourceBuilders.Resources.Builder().setVersion(RESOURCES_VERSION)
            listOf(
                IMG_PLAY to R.drawable.ic_play,
                IMG_PAUSE to R.drawable.ic_pause,
                IMG_NEXT to R.drawable.ic_next,
                IMG_PREVIOUS to R.drawable.ic_previous,
            ).forEach { (id, res) ->
                resources.addIdToImageMapping(
                    id,
                    ResourceBuilders.ImageResource.Builder()
                        .setAndroidResourceByResId(ResourceBuilders.AndroidImageResourceByResId.Builder().setResourceId(res).build())
                        .build(),
                )
            }
            completer.set(resources.build())
            "MusicLinkTileResources"
        }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    private fun tile(state: WatchState): TileBuilders.Tile = TileBuilders.Tile.Builder()
        .setResourcesVersion(RESOURCES_VERSION)
        .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(layout(state)))
        .build()

    private fun layout(state: WatchState): LayoutElementBuilders.LayoutElement {
        val song = state.song
        val openApp = ModifiersBuilders.Clickable.Builder()
            .setId(ID_OPEN)
            .setOnClick(
                ActionBuilders.LaunchAction.Builder()
                    .setAndroidActivity(
                        ActionBuilders.AndroidActivity.Builder()
                            .setPackageName(packageName)
                            .setClassName(MainActivity::class.java.name)
                            .build(),
                    )
                    .build(),
            )
            .build()
        val info = LayoutElementBuilders.Column.Builder()
            .setWidth(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setClickable(openApp)
                    .setPadding(ModifiersBuilders.Padding.Builder().setStart(dp(28f)).setEnd(dp(28f)).build())
                    .build(),
            )
            .addContent(text(song?.app?.ifEmpty { null } ?: "Music Link", 12f, RED, bold = false))
            .addContent(spacer(2f))
            .addContent(text(song?.title?.ifEmpty { null } ?: "Nothing playing", 16f, WHITE, bold = true))
            .addContent(text(song?.artist ?: "Open Music Link on your phone", 13f, DIM, bold = false))
            .build()
        val playing = song?.playing == true
        val controls = LayoutElementBuilders.Row.Builder()
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(button(clickId(ID_PREVIOUS), IMG_PREVIOUS, 44f, GLASS))
            .addContent(LayoutElementBuilders.Spacer.Builder().setWidth(dp(8f)).build())
            .addContent(button(clickId(ID_TOGGLE), if (playing) IMG_PAUSE else IMG_PLAY, 58f, RED))
            .addContent(LayoutElementBuilders.Spacer.Builder().setWidth(dp(8f)).build())
            .addContent(button(clickId(ID_NEXT), IMG_NEXT, 44f, GLASS))
            .build()
        return LayoutElementBuilders.Box.Builder()
            .setWidth(expand())
            .setHeight(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(
                LayoutElementBuilders.Column.Builder()
                    .setWidth(expand())
                    .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                    .addContent(info)
                    .addContent(spacer(12f))
                    .addContent(controls)
                    .build(),
            )
            .build()
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean): LayoutElementBuilders.LayoutElement =
        LayoutElementBuilders.Text.Builder()
            .setText(value)
            .setMaxLines(1)
            .setFontStyle(
                LayoutElementBuilders.FontStyle.Builder()
                    .setSize(sp(size))
                    .setColor(argb(color))
                    .setWeight(if (bold) LayoutElementBuilders.FONT_WEIGHT_BOLD else LayoutElementBuilders.FONT_WEIGHT_NORMAL)
                    .build(),
            )
            .build()

    private fun spacer(height: Float): LayoutElementBuilders.LayoutElement =
        LayoutElementBuilders.Spacer.Builder().setHeight(dp(height)).build()

    private fun button(id: String, image: String, size: Float, background: Int): LayoutElementBuilders.LayoutElement =
        LayoutElementBuilders.Box.Builder()
            .setWidth(dp(size))
            .setHeight(dp(size))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setClickable(
                        ModifiersBuilders.Clickable.Builder()
                            .setId(id)
                            .setOnClick(ActionBuilders.LoadAction.Builder().build())
                            .build(),
                    )
                    .setBackground(
                        ModifiersBuilders.Background.Builder()
                            .setColor(argb(background))
                            .setCorner(ModifiersBuilders.Corner.Builder().setRadius(dp(size / 2)).build())
                            .build(),
                    )
                    .build(),
            )
            .addContent(
                LayoutElementBuilders.Image.Builder()
                    .setResourceId(image)
                    .setWidth(dp(size * 0.45f))
                    .setHeight(dp(size * 0.45f))
                    .build(),
            )
            .build()

    private companion object {
        const val RESOURCES_VERSION = "1"
        const val LOAD_WAIT_MS = 1500L

        const val KEY_HANDLED = "handled"
        const val ID_OPEN = "open"
        const val ID_TOGGLE = "toggle"
        const val ID_NEXT = "next"
        const val ID_PREVIOUS = "previous"

        const val IMG_PLAY = "play"
        const val IMG_PAUSE = "pause"
        const val IMG_NEXT = "next"
        const val IMG_PREVIOUS = "previous"

        const val RED = 0xFFFA2D48.toInt()
        const val WHITE = 0xFFFFFFFF.toInt()
        const val DIM = 0x99FFFFFF.toInt()
        const val GLASS = 0x33FFFFFF
    }
}
