package com.havi.musiclink.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback

/**
 * UIFeedbackGenerator-style haptics that honour the user's in-app "Haptics" switch.
 * (The platform additionally honours the system-wide touch-feedback setting.)
 */
@Stable
class AppHaptics internal constructor(
    private val feedback: HapticFeedback?,
    private val enabled: Boolean,
) {
    /** UIImpactFeedbackGenerator(.light) — buttons, transport controls. */
    fun tap() = perform(HapticFeedbackType.ContextClick)

    /** UISelectionFeedbackGenerator — picking an option from a list. */
    fun selection() = perform(HapticFeedbackType.SegmentTick)

    /** UISwitch toggles. */
    fun toggle(on: Boolean) = perform(if (on) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)

    /** UINotificationFeedbackGenerator(.success). */
    fun success() = perform(HapticFeedbackType.Confirm)

    /** UINotificationFeedbackGenerator(.warning) — destructive confirmations. */
    fun warning() = perform(HapticFeedbackType.Reject)

    /** Scrubbing a slider past a boundary. */
    fun tick() = perform(HapticFeedbackType.SegmentFrequentTick)

    private fun perform(type: HapticFeedbackType) {
        if (enabled) feedback?.performHapticFeedback(type)
    }
}

val LocalAppHaptics = staticCompositionLocalOf { AppHaptics(feedback = null, enabled = false) }

@Composable
fun ProvideAppHaptics(enabled: Boolean, content: @Composable () -> Unit) {
    val feedback = LocalHapticFeedback.current
    val haptics = remember(feedback, enabled) { AppHaptics(feedback, enabled) }
    CompositionLocalProvider(LocalAppHaptics provides haptics, content = content)
}
