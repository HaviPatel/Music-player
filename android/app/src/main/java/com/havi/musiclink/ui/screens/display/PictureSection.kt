package com.havi.musiclink.ui.screens.display

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.havi.musiclink.R
import com.havi.musiclink.core.model.DeviceShows
import com.havi.musiclink.core.model.PictureAddResult
import com.havi.musiclink.core.model.PictureState
import com.havi.musiclink.ui.components.ActionRow
import com.havi.musiclink.ui.components.AlertAction
import com.havi.musiclink.ui.components.AlertActionStyle
import com.havi.musiclink.ui.components.CheckmarkRow
import com.havi.musiclink.ui.components.GroupedRow
import com.havi.musiclink.ui.components.GroupedSection
import com.havi.musiclink.ui.components.IOSAlertDialog
import com.havi.musiclink.ui.components.SwitchRow
import com.havi.musiclink.ui.theme.AppleTheme
import java.util.Locale

/**
 * v1.9 Picture mode on the Display tab: song art on or off, your pictures (pick one, delete it)
 * and Add Photo or GIF. Shown only while the display is in Picture mode.
 */
@Composable
internal fun PictureSection(
    state: PictureState,
    shows: DeviceShows?,
    enabled: Boolean,
    onAdd: () -> Unit,
    onChoose: (String) -> Unit,
    onDelete: (String) -> Unit,
    onSongArt: (Boolean) -> Unit,
) {
    val colors = AppleTheme.colors
    val mine = shows?.pictures.orEmpty()
    var confirmDelete by remember { mutableStateOf<String?>(null) }

    Column {
        GroupedSection(
            header = stringResource(R.string.picture_header),
            footer = songArtFooter(state),
        ) {
            SwitchRow(
                title = stringResource(R.string.picture_song_art),
                checked = state.songArt,
                enabled = enabled,
                onCheckedChange = onSongArt,
            )
        }

        GroupedSection(
            header = stringResource(R.string.picture_mine_header),
            footer = addFooter(state, shows),
        ) {
            mine.forEachIndexed { i, entry ->
                CheckmarkRow(
                    title = stringResource(R.string.picture_item, i + 1),
                    subtitle = kb(entry.size),
                    selected = !state.songArt && shows?.picture == entry.id,
                    enabled = enabled,
                    onClick = { onChoose(entry.id) },
                )
            }
            val adding = state.adding
            if (adding != null) {
                GroupedRow(
                    title = adding.name,
                    value = if (adding.sending) {
                        stringResource(R.string.picture_sending, (adding.progress * 100).toInt())
                    } else {
                        stringResource(R.string.picture_preparing)
                    },
                )
            } else {
                ActionRow(
                    title = stringResource(R.string.picture_add),
                    enabled = enabled && (shows?.items?.size ?: 0) < MAX_SHOWS,
                    onClick = onAdd,
                )
            }
            val selected = shows?.picture?.takeIf { id -> !state.songArt && mine.any { it.id == id } }
            if (selected != null && adding == null) {
                ActionRow(
                    title = stringResource(R.string.picture_delete),
                    color = colors.systemRed,
                    enabled = enabled,
                    onClick = { confirmDelete = selected },
                )
            }
        }

        IOSAlertDialog(
            visible = confirmDelete != null,
            title = stringResource(R.string.picture_delete_title),
            message = stringResource(R.string.picture_delete_message),
            onDismissRequest = { confirmDelete = null },
            actions = listOf(
                AlertAction(stringResource(R.string.common_cancel), AlertActionStyle.Cancel) { confirmDelete = null },
                AlertAction(stringResource(R.string.picture_delete_confirm), AlertActionStyle.Destructive) {
                    confirmDelete?.let(onDelete)
                    confirmDelete = null
                },
            ),
        )
    }
}

@Composable
private fun songArtFooter(state: PictureState): String {
    val now = state.songArtNow
    return when {
        !state.songArt -> stringResource(R.string.picture_song_art_footer)
        now == null -> stringResource(R.string.picture_song_art_waiting)
        now.showing < 0 -> stringResource(R.string.picture_song_art_drawing, now.parts)
        now.fromAi -> stringResource(R.string.picture_song_art_now_ai, now.showing + 1, now.parts)
        else -> stringResource(R.string.picture_song_art_now_mood, now.showing + 1, now.parts)
    }
}

@Composable
private fun addFooter(state: PictureState, shows: DeviceShows?): String = when (val last = state.lastAdd) {
    is PictureAddResult.Added -> when {
        last.shortened -> stringResource(R.string.picture_added_shortened)
        last.slowed -> stringResource(R.string.picture_added_slowed)
        last.qualityLowered -> stringResource(R.string.picture_added_quality)
        else -> stringResource(R.string.picture_added)
    }
    PictureAddResult.TooBig -> stringResource(R.string.picture_too_big)
    PictureAddResult.CantRead -> stringResource(R.string.picture_cant_read)
    PictureAddResult.NoRoom -> stringResource(R.string.picture_no_room)
    PictureAddResult.NotConnected -> stringResource(R.string.picture_not_connected)
    PictureAddResult.NotSupported -> stringResource(R.string.picture_not_supported)
    is PictureAddResult.Refused -> stringResource(R.string.picture_refused)
    null -> if ((shows?.items?.size ?: 0) >= MAX_SHOWS) {
        stringResource(R.string.picture_no_room)
    } else {
        stringResource(R.string.picture_mine_footer)
    }
}

private fun kb(bytes: Long): String = String.format(Locale.US, "%.0f KB", bytes / 1024.0)

/** The display keeps 8 shows, pictures and animations together (PROTOCOL §11). */
private const val MAX_SHOWS = 8
