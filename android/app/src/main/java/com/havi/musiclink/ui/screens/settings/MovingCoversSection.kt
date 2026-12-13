package com.havi.musiclink.ui.screens.settings

import android.content.ClipboardManager
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.havi.musiclink.R
import com.havi.musiclink.core.MusicLinkFacade
import com.havi.musiclink.core.model.CoverMotionStatus
import com.havi.musiclink.core.model.DeviceInfo
import com.havi.musiclink.ui.components.ActionRow
import com.havi.musiclink.ui.components.GroupedRow
import com.havi.musiclink.ui.components.GroupedSection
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
        GroupedRow(
            title = stringResource(R.string.moving_covers_gemini),
            value = gemini ?: stringResource(R.string.moving_covers_gemini_none),
        )
        ActionRow(
            title = stringResource(if (gemini != null) R.string.moving_covers_gemini_replace else R.string.moving_covers_gemini_paste),
            onClick = {
                val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
                val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                if (musicLink.setGeminiKey(text.trim())) haptics.success() else haptics.warning()
            },
        )
        if (gemini != null) {
            ActionRow(
                title = stringResource(R.string.moving_covers_gemini_remove),
                color = colors.systemRed,
                onClick = { musicLink.setGeminiKey(null) },
            )
        }
    }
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
