package com.havi.musiclink.ui.screens.settings

import android.content.ClipboardManager
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.havi.musiclink.R
import com.havi.musiclink.core.MusicLinkFacade
import com.havi.musiclink.core.model.CoverMotionStatus
import com.havi.musiclink.core.model.DeviceInfo
import com.havi.musiclink.core.model.GeminiPaste
import com.havi.musiclink.core.model.PlaybackStatus
import com.havi.musiclink.ui.components.ActionRow
import com.havi.musiclink.ui.components.GroupedRow
import com.havi.musiclink.ui.components.GroupedSection
import com.havi.musiclink.ui.components.SwitchRow
import com.havi.musiclink.ui.theme.AppleTheme
import com.havi.musiclink.ui.theme.LocalAppHaptics

/**
 * Settings ▸ Moving Covers: how the last cover's moving parts were picked, and the Google AI Studio
 * key used when Nemotron is busy or out of free requests. The key goes in from the clipboard, like
 * the AI Lyrics key; only a masked form is shown.
 */
@Composable
internal fun MovingCoversSection(musicLink: MusicLinkFacade, deviceInfo: DeviceInfo?) {
    val colors = AppleTheme.colors
    val context = LocalContext.current
    val haptics = LocalAppHaptics.current
    val status by musicLink.coverMotion.collectAsStateWithLifecycle()
    val gemini by musicLink.geminiKey.collectAsStateWithLifecycle()
    val settings by musicLink.settings.collectAsStateWithLifecycle()
    var pasted by remember { mutableStateOf<GeminiPaste?>(null) }
    GroupedSection(
        header = stringResource(R.string.moving_covers_header),
        footer = if (deviceInfo != null && !deviceInfo.supportsCoverMotion) {
            val version = programVersion(deviceInfo.buildId)
            if (version != null) stringResource(R.string.moving_covers_old_program, version)
            else stringResource(R.string.moving_covers_old_program_unknown)
        } else {
            stringResource(R.string.moving_covers_footer)
        },
    ) {
        GroupedRow(
            title = stringResource(R.string.moving_covers_last),
            subtitle = sourceText(status),
            value = when {
                status.source == CoverMotionStatus.Source.NONE -> stringResource(R.string.moving_covers_none_yet)
                status.parts == 0 -> stringResource(R.string.moving_covers_still)
                else -> pluralStringResource(R.plurals.moving_covers_parts, status.parts, status.parts)
            },
        )
        val phone by musicLink.phoneCoverMotion.collectAsStateWithLifecycle()
        val nowPlaying by musicLink.nowPlaying.collectAsStateWithLifecycle()
        val playing = nowPlaying?.status == PlaybackStatus.PLAYING || nowPlaying?.status == PlaybackStatus.BUFFERING
        GroupedRow(
            title = stringResource(R.string.moving_covers_phone),
            value = when {
                nowPlaying == null -> stringResource(R.string.moving_covers_phone_waiting)
                phone == null -> stringResource(R.string.moving_covers_phone_still)
                playing -> stringResource(R.string.moving_covers_phone_moving)
                else -> stringResource(R.string.moving_covers_phone_paused)
            },
        )
        SwitchRow(
            title = stringResource(R.string.moving_covers_show_parts),
            subtitle = stringResource(R.string.moving_covers_show_parts_subtitle),
            checked = settings.showMovingParts,
            onCheckedChange = { on -> musicLink.updateSettings { it.copy(showMovingParts = on) } },
        )
        var asking by remember { mutableStateOf(false) }
        LaunchedEffect(status, phone) { asking = false }
        LaunchedEffect(asking) {
            if (asking) {
                delay(20_000) // the AI may answer the same as before, or not at all
                asking = false
            }
        }
        ActionRow(
            title = stringResource(if (asking) R.string.moving_covers_asking_again else R.string.moving_covers_ask_again),
            enabled = nowPlaying != null && !asking,
            onClick = {
                asking = true
                musicLink.askCoverAgain()
            },
        )
        GroupedRow(
            title = stringResource(R.string.moving_covers_gemini),
            value = gemini ?: stringResource(R.string.moving_covers_gemini_none),
            subtitle = pasted?.let { stringResource(pasteText(it)) },
            subtitleColor = if (pasted == GeminiPaste.SAVED) colors.systemGreen else colors.systemRed,
        )
        ActionRow(
            title = stringResource(if (gemini != null) R.string.moving_covers_gemini_replace else R.string.moving_covers_gemini_paste),
            onClick = {
                val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
                val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                val result = musicLink.pasteGeminiKey(text)
                pasted = result
                if (result == GeminiPaste.SAVED) haptics.success() else haptics.warning()
            },
        )
        if (gemini != null) {
            SwitchRow(
                title = stringResource(R.string.moving_covers_gemini_first),
                subtitle = stringResource(R.string.moving_covers_gemini_first_subtitle),
                checked = settings.geminiFirst,
                onCheckedChange = { on -> musicLink.updateSettings { it.copy(geminiFirst = on) } },
            )
            ActionRow(
                title = stringResource(R.string.moving_covers_gemini_remove),
                color = colors.systemRed,
                onClick = {
                    pasted = null
                    musicLink.setGeminiKey(null)
                },
            )
        }
    }
}

private fun pasteText(result: GeminiPaste): Int = when (result) {
    GeminiPaste.SAVED -> R.string.moving_covers_paste_saved
    GeminiPaste.EMPTY -> R.string.moving_covers_paste_empty
    GeminiPaste.LYRICS_KEY -> R.string.moving_covers_paste_lyrics_key
    GeminiPaste.NOT_A_GOOGLE_KEY -> R.string.moving_covers_paste_not_key
}

@Composable
private fun sourceText(status: CoverMotionStatus): String? = when (status.source) {
    CoverMotionStatus.Source.NONE -> null
    CoverMotionStatus.Source.AI -> stringResource(R.string.moving_covers_by_ai, status.service.orEmpty())
    CoverMotionStatus.Source.SAVED -> stringResource(R.string.moving_covers_by_saved, status.service.orEmpty())
    CoverMotionStatus.Source.PHONE -> stringResource(R.string.moving_covers_by_phone)
}

/** "nowplaying-c3@1.6.5+bb45cdd" -> "1.6.5"; null when the display sent no build id. */
internal fun programVersion(buildId: String): String? =
    buildId.substringAfter('@', "").substringBefore('+').takeIf { it.isNotEmpty() && it.first().isDigit() }
