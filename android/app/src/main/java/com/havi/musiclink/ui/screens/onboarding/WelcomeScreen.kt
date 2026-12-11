package com.havi.musiclink.ui.screens.onboarding

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.havi.musiclink.R
import com.havi.musiclink.ui.components.AppIconImage
import com.havi.musiclink.ui.components.AppleText
import com.havi.musiclink.ui.components.FilledCapsuleButton
import com.havi.musiclink.ui.components.SymbolIcon
import com.havi.musiclink.ui.icons.Symbols
import com.havi.musiclink.ui.theme.AppleShapes
import com.havi.musiclink.ui.theme.AppleTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private data class Feature(val symbol: ImageVector, val titleRes: Int, val bodyRes: Int)

private val Features = listOf(
    Feature(Symbols.MusicNote, R.string.onboarding_feature_display_title, R.string.onboarding_feature_display_body),
    Feature(Symbols.PlayPauseFill, R.string.onboarding_feature_control_title, R.string.onboarding_feature_control_body),
    Feature(Symbols.MoonFill, R.string.onboarding_feature_background_title, R.string.onboarding_feature_background_body),
)

/**
 * iOS "Welcome" page: big app icon, large title, three feature rows with accent symbols and a
 * big "Continue" capsule. Elements rise in one after another on first appearance.
 */
@Composable
fun WelcomeScreen(onContinue: () -> Unit, modifier: Modifier = Modifier) {
    val colors = AppleTheme.colors
    val typography = AppleTheme.typography
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navigationBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val entrance = rememberStaggeredEntrance(count = Features.size + 3)

    Column(
        modifier
            .fillMaxSize()
            .background(colors.systemBackground)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(top = statusBarTop + 48.dp, bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AppIconImage(size = 100.dp, modifier = Modifier.entrance(entrance, 0, rise = 0f, scaleFrom = 0.7f))
            Spacer(Modifier.height(28.dp))
            val title = buildAnnotatedString {
                append(stringResource(R.string.onboarding_welcome_prefix))
                append("\n")
                withStyle(SpanStyle(color = colors.accent)) { append(stringResource(R.string.app_name)) }
            }
            AppleText(
                text = title,
                style = typography.largeTitle,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(horizontal = 32.dp)
                    .entrance(entrance, 1)
                    .semantics { heading() },
            )
            Spacer(Modifier.height(40.dp))
            Column(
                Modifier
                    .widthIn(max = 480.dp)
                    .padding(horizontal = 40.dp),
                verticalArrangement = Arrangement.spacedBy(26.dp),
            ) {
                Features.forEachIndexed { index, feature ->
                    FeatureRow(feature, Modifier.entrance(entrance, 2 + index))
                }
            }
        }
        Column(
            Modifier
                .widthIn(max = 480.dp)
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = navigationBarBottom + 20.dp)
                .entrance(entrance, Features.size + 2, rise = 0f),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AppleText(
                text = stringResource(R.string.onboarding_privacy),
                style = typography.footnote,
                color = colors.secondaryLabel,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
            FilledCapsuleButton(
                text = stringResource(R.string.onboarding_continue),
                onClick = onContinue,
                shape = AppleShapes.largeButton,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun FeatureRow(feature: Feature, modifier: Modifier = Modifier) {
    val colors = AppleTheme.colors
    val typography = AppleTheme.typography
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(52.dp), contentAlignment = Alignment.Center) {
            SymbolIcon(symbol = feature.symbol, contentDescription = null, tint = colors.accent, size = 36.dp)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            AppleText(text = stringResource(feature.titleRes), style = typography.headline)
            AppleText(
                text = stringResource(feature.bodyRes),
                style = typography.subheadline,
                color = colors.secondaryLabel,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Staggered entrance
// ---------------------------------------------------------------------------------------------

/**
 * One progress value (0 → 1) per element, started 70 ms apart. Plays once; after a configuration
 * change the page appears fully formed.
 */
@Composable
private fun rememberStaggeredEntrance(count: Int): List<Animatable<Float, AnimationVector1D>> {
    var played by rememberSaveable { mutableStateOf(false) }
    val progress = remember(count) { List(count) { Animatable(if (played) 1f else 0f) } }
    LaunchedEffect(progress) {
        if (played) return@LaunchedEffect
        progress.forEachIndexed { index, animatable ->
            delay(if (index == 0) 120L else 70L)
            launch { animatable.animateTo(1f, spring(dampingRatio = 0.86f, stiffness = 140f)) }
        }
        played = true
    }
    return progress
}

/** Fades, rises and optionally scales an element in with its entrance progress. */
private fun Modifier.entrance(
    entrance: List<Animatable<Float, AnimationVector1D>>,
    index: Int,
    rise: Float = 18f,
    scaleFrom: Float = 1f,
): Modifier = graphicsLayer {
    val p = entrance[index].value
    alpha = p.coerceIn(0f, 1f)
    translationY = (1f - p) * rise * density
    val scale = scaleFrom + (1f - scaleFrom) * p
    scaleX = scale
    scaleY = scale
}
