package com.havi.musiclink.ui.screens.settings

import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.havi.musiclink.BuildConfig
import com.havi.musiclink.R
import com.havi.musiclink.core.model.AppUpdateState
import com.havi.musiclink.ui.components.ActionRow
import com.havi.musiclink.ui.components.GroupedRow
import com.havi.musiclink.ui.components.GroupedSection
import com.havi.musiclink.ui.components.IOSActivityIndicator
import com.havi.musiclink.ui.components.tileIcon
import com.havi.musiclink.ui.icons.Symbols
import com.havi.musiclink.ui.theme.AppleShapes
import com.havi.musiclink.ui.theme.AppleTheme

/** True when the update deserves the card at the top of Settings. */
internal fun AppUpdateState.wantsAttention(): Boolean = when (this) {
    is AppUpdateState.Available, is AppUpdateState.Downloading, is AppUpdateState.NeedsPermission,
    is AppUpdateState.Installing,
    -> true
    is AppUpdateState.Failed -> release != null
    else -> false
}

/**
 * Settings ▸ App Update (top of the page, while a newer build is there): what it is, a progress bar
 * while it downloads, the one-time "Install unknown apps" permission, and the install button.
 */
@Composable
internal fun AppUpdateSection(state: AppUpdateState, onInstall: () -> Unit) {
    val colors = AppleTheme.colors
    val context = LocalContext.current
    val release = when (state) {
        is AppUpdateState.Available -> state.release
        is AppUpdateState.Downloading -> state.release
        is AppUpdateState.NeedsPermission -> state.release
        is AppUpdateState.Installing -> state.release
        is AppUpdateState.Failed -> state.release
        else -> null
    } ?: return
    val footer = when (state) {
        is AppUpdateState.NeedsPermission -> stringResource(R.string.app_update_permission_footer)
        is AppUpdateState.Failed -> stringResource(R.string.app_update_failed_footer, state.reason)
        is AppUpdateState.Installing -> stringResource(R.string.app_update_installing_footer)
        else -> stringResource(R.string.app_update_footer)
    }
    GroupedSection(header = stringResource(R.string.app_update_header), footer = footer) {
        GroupedRow(
            title = stringResource(R.string.app_update_title, release.versionName),
            subtitle = stringResource(R.string.app_update_installed, BuildConfig.VERSION_NAME),
            icon = tileIcon(Symbols.ArrowClockwise, colors.systemBlue),
            trailing = if (state is AppUpdateState.Downloading || state is AppUpdateState.Installing) {
                { IOSActivityIndicator(size = 16.dp) }
            } else {
                null
            },
        )
        if (state is AppUpdateState.Downloading) {
            Box(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(AppleShapes.capsule)
                        .background(colors.systemFill),
                ) {
                    Box(
                        Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(state.progress.coerceIn(0f, 1f))
                            .clip(AppleShapes.capsule)
                            .background(colors.tint),
                    )
                }
            }
        }
        if (state is AppUpdateState.NeedsPermission) {
            ActionRow(
                title = stringResource(R.string.app_update_allow),
                onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(
                                android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:${context.packageName}"),
                            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                },
            )
        }
        if (state is AppUpdateState.Available || state is AppUpdateState.NeedsPermission || state is AppUpdateState.Failed) {
            ActionRow(title = stringResource(R.string.app_update_install), onClick = onInstall)
        }
        if (state is AppUpdateState.Installing) {
            // Brings Android's question back if it was closed or blocked while the app was in the background.
            ActionRow(title = stringResource(R.string.app_update_continue), onClick = onInstall)
        }
    }
}

/** "Up to date · checked 5 minutes ago", "Checking…", or why the check failed. */
@Composable
internal fun appUpdateStatusText(state: AppUpdateState): String? = when (state) {
    is AppUpdateState.Checking -> stringResource(R.string.app_update_checking)
    is AppUpdateState.UpToDate -> stringResource(
        R.string.app_update_up_to_date,
        DateUtils.getRelativeTimeSpanString(state.checkedAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
            .toString().replaceFirstChar { it.lowercase() },
    )
    is AppUpdateState.Failed -> if (state.release == null) stringResource(R.string.app_update_check_failed, state.reason) else null
    is AppUpdateState.Available -> stringResource(R.string.app_update_available_short, state.release.versionName)
    else -> null
}
