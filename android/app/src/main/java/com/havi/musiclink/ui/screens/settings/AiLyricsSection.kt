package com.havi.musiclink.ui.screens.settings

import android.content.ClipboardManager
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.havi.musiclink.R
import com.havi.musiclink.core.MusicLinkFacade
import com.havi.musiclink.core.model.AiLyricsFailure
import com.havi.musiclink.core.model.AiLyricsState
import com.havi.musiclink.core.model.AiLyricsStatus
import com.havi.musiclink.core.model.AppSettings
import com.havi.musiclink.ui.components.ActionRow
import com.havi.musiclink.ui.components.GroupedRow
import com.havi.musiclink.ui.components.GroupedSection
import com.havi.musiclink.ui.components.IOSActivityIndicator
import com.havi.musiclink.ui.components.SwitchRow
import com.havi.musiclink.ui.components.tileIcon
import com.havi.musiclink.ui.icons.Symbols
import com.havi.musiclink.ui.theme.AppleTheme
import com.havi.musiclink.ui.theme.LocalAppHaptics

/**
 * Settings ▸ AI Lyrics: Nemotron improves each song's feelings and romanization with the user's own
 * OpenRouter / NVIDIA key. The key goes in from the clipboard (copy it on the website, tap Paste),
 * so the app needs no text field; only a masked form of it is ever shown.
 */
@Composable
internal fun AiLyricsSection(settings: AppSettings, state: AiLyricsState, musicLink: MusicLinkFacade) {
    val colors = AppleTheme.colors
    val context = LocalContext.current
    val haptics = LocalAppHaptics.current
    val hasKey = state.maskedKey != null
    val working = state.status is AiLyricsStatus.Working
    GroupedSection(
        header = stringResource(R.string.ai_lyrics_header),
        footer = stringResource(R.string.ai_lyrics_footer),
    ) {
        SwitchRow(
            title = stringResource(R.string.ai_lyrics_switch),
            checked = settings.aiLyrics,
            onCheckedChange = { on -> musicLink.updateSettings { it.copy(aiLyrics = on) } },
            icon = tileIcon(Symbols.Cpu, colors.systemIndigo),
        )
        if (!settings.aiLyrics) return@GroupedSection
        GroupedRow(
            title = stringResource(R.string.ai_lyrics_key),
            subtitle = state.provider,
            value = state.maskedKey ?: stringResource(R.string.ai_lyrics_key_none),
        )
        ActionRow(
            title = stringResource(if (hasKey) R.string.ai_lyrics_paste_replace else R.string.ai_lyrics_paste),
            onClick = {
                val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
                val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                if (musicLink.setAiKey(text.trim())) haptics.success() else haptics.warning()
            },
        )
        if (state.provider == "OpenRouter") {
            SwitchRow(
                title = stringResource(R.string.ai_lyrics_free),
                subtitle = stringResource(if (settings.aiFree) R.string.ai_lyrics_free_on else R.string.ai_lyrics_free_off),
                checked = settings.aiFree,
                onCheckedChange = { free -> musicLink.updateSettings { it.copy(aiFree = free) } },
            )
        }
        statusText(state.status)?.let { text ->
            GroupedRow(
                title = text,
                titleColor = if (state.status is AiLyricsStatus.Failed) colors.systemRed else colors.label,
                trailing = if (working) {
                    { IOSActivityIndicator(size = 16.dp) }
                } else {
                    null
                },
            )
        }
        if (hasKey) {
            ActionRow(
                title = stringResource(R.string.ai_lyrics_test),
                enabled = !working,
                onClick = musicLink::testAiLyrics,
            )
            ActionRow(
                title = stringResource(R.string.ai_lyrics_remove),
                color = colors.systemRed,
                onClick = { musicLink.setAiKey(null) },
            )
        }
    }
}

@Composable
private fun statusText(status: AiLyricsStatus): String? = when (status) {
    AiLyricsStatus.Idle -> null
    is AiLyricsStatus.Working -> stringResource(R.string.ai_lyrics_working, status.title)
    is AiLyricsStatus.Done -> if (status.test) {
        stringResource(R.string.ai_lyrics_test_ok, status.title, "%.1f".format(status.seconds))
    } else {
        stringResource(R.string.ai_lyrics_done, status.title, "%.1f".format(status.seconds))
    }
    is AiLyricsStatus.Failed -> failureText(status)
}

/** Why it failed, plus the service's own words when it gave any (they say what to fix). */
@Composable
private fun failureText(status: AiLyricsStatus.Failed): String {
    val text = stringResource(
        when (status.reason) {
            AiLyricsFailure.NO_KEY -> R.string.ai_lyrics_fail_no_key
            AiLyricsFailure.NOT_A_KEY -> R.string.ai_lyrics_fail_not_a_key
            AiLyricsFailure.GOOGLE_KEY -> R.string.ai_lyrics_fail_google_key
            AiLyricsFailure.BAD_KEY -> R.string.ai_lyrics_fail_bad_key
            AiLyricsFailure.NO_CREDIT -> R.string.ai_lyrics_fail_no_credit
            AiLyricsFailure.RATE_LIMITED -> R.string.ai_lyrics_fail_rate_limited
            AiLyricsFailure.UNREACHABLE -> R.string.ai_lyrics_fail_unreachable
            AiLyricsFailure.BAD_ANSWER -> R.string.ai_lyrics_fail_bad_answer
        },
    )
    val said = status.detail?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_DETAIL_CHARS) ?: return text
    return text + "\n" + stringResource(R.string.ai_lyrics_fail_said, said)
}

private const val MAX_DETAIL_CHARS = 140
