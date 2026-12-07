package com.havi.musiclink.ui.screens.onboarding

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.havi.musiclink.ui.navigation.IOSNavigationStack

private enum class OnboardingStep { Welcome, Permissions }

/** Welcome → Permissions, with iOS push/pop (and back gesture) between the two pages. */
@Composable
fun OnboardingFlow(onFinished: () -> Unit, modifier: Modifier = Modifier) {
    var showPermissions by rememberSaveable { mutableStateOf(false) }
    val steps = if (showPermissions) {
        listOf(OnboardingStep.Welcome, OnboardingStep.Permissions)
    } else {
        listOf(OnboardingStep.Welcome)
    }
    IOSNavigationStack(
        backStack = steps,
        onPop = { showPermissions = false },
        stateKey = { "onboarding/${it.name}" },
        modifier = modifier,
    ) { step ->
        when (step) {
            OnboardingStep.Welcome -> WelcomeScreen(onContinue = { showPermissions = true })
            OnboardingStep.Permissions -> PermissionsScreen(onDone = onFinished, onSetUpLater = onFinished)
        }
    }
}
