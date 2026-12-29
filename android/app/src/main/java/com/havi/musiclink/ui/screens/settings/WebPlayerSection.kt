package com.havi.musiclink.ui.screens.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.havi.musiclink.R
import com.havi.musiclink.core.MusicLinkFacade
import com.havi.musiclink.core.model.AppSettings
import com.havi.musiclink.core.web.WebPlayerStatus
import com.havi.musiclink.ui.components.ActionRow
import com.havi.musiclink.ui.components.GroupedRow
import com.havi.musiclink.ui.components.GroupedSection
import com.havi.musiclink.ui.components.SwitchRow
import com.havi.musiclink.ui.components.tileIcon
import com.havi.musiclink.ui.icons.Symbols
import com.havi.musiclink.ui.theme.AppleTheme
import com.havi.musiclink.ui.theme.LocalAppHaptics

/**
 * Settings ▸ This Phone ▸ Web Player (docs/WEB-PLAYER.md): the Music Link website in this phone's
 * browser shows what's playing, with the lyrics, and its buttons control the phone. "Open on This
 * Phone" opens the website, which connects by itself; the code is for typing it in instead.
 * Other devices on the same Wi-Fi only when switched on (they type the address and the code).
 */
@Composable
internal fun WebPlayerSection(settings: AppSettings, state: WebPlayerStatus, musicLink: MusicLinkFacade) {
    val colors = AppleTheme.colors
    val context = LocalContext.current
    val haptics = LocalAppHaptics.current
    GroupedSection(
        footer = stringResource(if (settings.webPlayerLan) R.string.web_player_footer_lan else R.string.web_player_footer),
    ) {
        SwitchRow(
            title = stringResource(R.string.web_player_switch),
            checked = settings.webPlayer,
            onCheckedChange = { on -> musicLink.updateSettings { it.copy(webPlayer = on) } },
            icon = tileIcon(Symbols.Display, colors.systemBlue),
        )
        if (!settings.webPlayer) return@GroupedSection
        state.error?.let { error ->
            GroupedRow(title = stringResource(R.string.web_player_error, error), titleColor = colors.systemRed)
        }
        if (!state.running) return@GroupedSection
        ActionRow(
            title = stringResource(R.string.web_player_open),
            onClick = {
                val link = musicLink.webPlayerPhoneLink() ?: return@ActionRow
                val opened = runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }.isSuccess
                if (!opened) haptics.warning()
            },
        )
        GroupedRow(
            title = stringResource(R.string.web_player_code),
            value = state.code.chunked(3).joinToString(" "),
            valueColor = colors.label,
        )
        ActionRow(title = stringResource(R.string.web_player_new_code), onClick = musicLink::webPlayerNewCode)
        SwitchRow(
            title = stringResource(R.string.web_player_lan),
            checked = settings.webPlayerLan,
            onCheckedChange = { on -> musicLink.updateSettings { it.copy(webPlayerLan = on) } },
        )
        if (settings.webPlayerLan) {
            GroupedRow(
                title = stringResource(R.string.web_player_address),
                value = state.wifiAddress?.removePrefix("http://") ?: stringResource(R.string.web_player_no_wifi),
            )
        }
        GroupedRow(
            title = stringResource(R.string.web_player_paired),
            value = state.paired.toString(),
        )
        if (state.paired > 0) {
            ActionRow(
                title = stringResource(R.string.web_player_forget),
                color = colors.systemRed,
                onClick = musicLink::webPlayerForgetBrowsers,
            )
        }
    }
}
