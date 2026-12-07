package com.havi.musiclink.ui.screens.onboarding

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.havi.musiclink.R
import com.havi.musiclink.ui.LocalMusicLink
import com.havi.musiclink.ui.components.ActionRow
import com.havi.musiclink.ui.components.AppleText
import com.havi.musiclink.ui.components.FilledCapsuleButton
import com.havi.musiclink.ui.components.FrostedGlass
import com.havi.musiclink.ui.components.GroupedRow
import com.havi.musiclink.ui.components.GroupedSection
import com.havi.musiclink.ui.components.IconTile
import com.havi.musiclink.ui.components.PlainTextButton
import com.havi.musiclink.ui.components.SymbolIcon
import com.havi.musiclink.ui.components.backdropSource
import com.havi.musiclink.ui.components.interceptTouches
import com.havi.musiclink.ui.components.rememberBackdropState
import com.havi.musiclink.ui.components.tileIcon
import com.havi.musiclink.ui.icons.Symbols
import com.havi.musiclink.ui.system.EnableBluetoothNeedsConnectPermission
import com.havi.musiclink.ui.system.LocationServicesRequiredForScan
import com.havi.musiclink.ui.system.RestrictedSettingsMayApply
import com.havi.musiclink.ui.system.rememberSystemActions
import com.havi.musiclink.ui.theme.AppleShapes
import com.havi.musiclink.ui.theme.AppleTheme
import com.havi.musiclink.ui.theme.LocalAppHaptics

/**
 * Onboarding step 2: Settings-style rows for every permission, each with a live status check.
 * "Done" unlocks once everything required is granted; "Set Up Later" skips ahead.
 */
@Composable
fun PermissionsScreen(onDone: () -> Unit, onSetUpLater: () -> Unit, modifier: Modifier = Modifier) {
    val musicLink = LocalMusicLink.current
    val permissions by musicLink.permissions.collectAsStateWithLifecycle()
    val actions = rememberSystemActions()
    val haptics = LocalAppHaptics.current
    val colors = AppleTheme.colors
    val typography = AppleTheme.typography
    val density = LocalDensity.current
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navigationBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val backdrop = rememberBackdropState()
    var footerHeight by remember { mutableIntStateOf(0) }

    // Celebrate each newly granted permission with a success tap, like iOS.
    val grantedCount = listOf(
        permissions.notificationAccess,
        permissions.bluetoothPermissions,
        permissions.bluetoothEnabled,
        permissions.postNotifications,
        permissions.batteryOptimizationIgnored,
    ).count { it }
    var lastGrantedCount by remember { mutableIntStateOf(grantedCount) }
    LaunchedEffect(grantedCount) {
        if (grantedCount > lastGrantedCount) haptics.success()
        lastGrantedCount = grantedCount
    }

    val bluetoothOnEnabled = !EnableBluetoothNeedsConnectPermission || permissions.bluetoothPermissions

    Box(modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .backdropSource(backdrop)
                .background(colors.systemGroupedBackground),
        ) {
            LazyColumn(
                contentPadding = PaddingValues(
                    top = statusBarTop + 32.dp,
                    bottom = with(density) { footerHeight.toDp() } + 16.dp,
                ),
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                item(key = "header") {
                    Column(
                        Modifier
                            .widthIn(max = 520.dp)
                            .padding(horizontal = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        IconTile(
                            symbol = Symbols.Bluetooth,
                            background = colors.systemBlue,
                            size = 64.dp,
                            glyphSize = 38.dp,
                        )
                        Spacer(Modifier.height(18.dp))
                        AppleText(
                            text = stringResource(R.string.permissions_title),
                            style = typography.title1,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.semantics { heading() },
                        )
                        AppleText(
                            text = stringResource(R.string.permissions_subtitle),
                            style = typography.body,
                            color = colors.secondaryLabel,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                }
                item(key = "required") {
                    val restrictedHint = RestrictedSettingsMayApply && !permissions.notificationAccess
                    GroupedSection(
                        header = stringResource(R.string.permissions_required),
                        footer = if (restrictedHint) stringResource(R.string.permissions_restricted_hint) else null,
                        modifier = Modifier.widthIn(max = 560.dp),
                    ) {
                        PermissionRow(
                            title = stringResource(R.string.permission_notification_access),
                            detail = stringResource(R.string.permission_notification_access_detail),
                            icon = tileIcon(Symbols.MusicNote, colors.accent),
                            granted = permissions.notificationAccess,
                            actionLabel = stringResource(R.string.permission_action_allow),
                            onClick = actions::openNotificationAccessSettings,
                        )
                        if (restrictedHint) {
                            ActionRow(
                                title = stringResource(R.string.permissions_open_app_info),
                                onClick = actions::openAppDetails,
                            )
                        }
                        PermissionRow(
                            title = stringResource(R.string.permission_bluetooth),
                            detail = stringResource(
                                if (LocationServicesRequiredForScan) {
                                    R.string.permission_bluetooth_detail_location
                                } else {
                                    R.string.permission_bluetooth_detail
                                },
                            ),
                            icon = tileIcon(Symbols.Bluetooth, colors.systemBlue),
                            granted = permissions.bluetoothPermissions,
                            actionLabel = stringResource(R.string.permission_action_allow),
                            onClick = actions::requestBluetoothPermissions,
                        )
                        PermissionRow(
                            title = stringResource(R.string.permission_bluetooth_on),
                            detail = stringResource(
                                if (bluetoothOnEnabled) {
                                    R.string.permission_bluetooth_on_detail
                                } else {
                                    R.string.permission_bluetooth_on_needs_access
                                },
                            ),
                            icon = tileIcon(Symbols.AntennaRadiowaves, colors.systemBlue),
                            granted = permissions.bluetoothEnabled,
                            enabled = bluetoothOnEnabled,
                            actionLabel = stringResource(R.string.permission_action_turn_on),
                            onClick = actions::requestEnableBluetooth,
                        )
                    }
                }
                item(key = "recommended") {
                    GroupedSection(
                        header = stringResource(R.string.permissions_recommended),
                        modifier = Modifier.widthIn(max = 560.dp),
                    ) {
                        PermissionRow(
                            title = stringResource(R.string.permission_notifications),
                            detail = stringResource(R.string.permission_notifications_detail),
                            icon = tileIcon(Symbols.BellFill, colors.systemRed),
                            granted = permissions.postNotifications,
                            actionLabel = stringResource(R.string.permission_action_allow),
                            onClick = actions::requestPostNotifications,
                        )
                        PermissionRow(
                            title = stringResource(R.string.permission_battery),
                            detail = stringResource(R.string.permission_battery_detail),
                            icon = tileIcon(Symbols.Battery100, colors.systemGreen),
                            granted = permissions.batteryOptimizationIgnored,
                            actionLabel = stringResource(R.string.permission_action_allow),
                            onClick = { actions.requestIgnoreBatteryOptimizations(alreadyIgnored = false) },
                        )
                    }
                }
            }
        }

        // Pinned footer on frosted glass, like iOS onboarding sheets.
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .onSizeChanged { footerHeight = it.height }
                .interceptTouches(),
        ) {
            FrostedGlass(
                state = backdrop,
                tint = colors.barMaterial,
                fallback = colors.barMaterialOpaque,
                modifier = Modifier.matchParentSize(),
            )
            Column(
                Modifier
                    .align(Alignment.Center)
                    .widthIn(max = 520.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .padding(top = 16.dp, bottom = navigationBarBottom + 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                FilledCapsuleButton(
                    text = stringResource(R.string.permissions_done),
                    onClick = onDone,
                    enabled = permissions.allRequired,
                    shape = AppleShapes.largeButton,
                    modifier = Modifier.fillMaxWidth(),
                )
                PlainTextButton(
                    text = stringResource(R.string.permissions_later),
                    onClick = onSetUpLater,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

/** A permission row: tile, title, explanation, and either a green check or the action label. */
@Composable
private fun PermissionRow(
    title: String,
    detail: String,
    icon: @Composable () -> Unit,
    granted: Boolean,
    actionLabel: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    val colors = AppleTheme.colors
    GroupedRow(
        title = title,
        subtitle = detail,
        icon = icon,
        enabled = enabled || granted,
        onClick = if (granted || !enabled) null else onClick,
        trailing = {
            AnimatedContent(
                targetState = granted,
                transitionSpec = {
                    (fadeIn(tween(durationMillis = 150)) + scaleIn(spring(dampingRatio = 0.5f, stiffness = 500f), initialScale = 0.3f))
                        .togetherWith(fadeOut(tween(durationMillis = 100)))
                },
                contentAlignment = Alignment.Center,
                label = "permissionStatus",
            ) { isGranted ->
                if (isGranted) {
                    Box(
                        Modifier
                            .size(24.dp)
                            .background(colors.systemGreen, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        SymbolIcon(
                            symbol = Symbols.Checkmark,
                            contentDescription = stringResource(R.string.permission_granted),
                            tint = Color.White,
                            size = 15.dp,
                        )
                    }
                } else {
                    AppleText(
                        text = actionLabel,
                        color = if (enabled) colors.tint else colors.tertiaryLabel,
                        maxLines = 1,
                    )
                }
            }
        },
    )
}
