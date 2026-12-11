package com.havi.musiclink.ui.screens.display

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.havi.musiclink.core.model.DisplayMode
import com.havi.musiclink.core.model.DisplaySettings
import com.havi.musiclink.ui.components.AppleText
import com.havi.musiclink.ui.components.CappedFontScale
import com.havi.musiclink.ui.theme.AppleMotion
import com.havi.musiclink.ui.theme.AppleTheme
import kotlinx.coroutines.delay

/** The ESP32 module drawn upright (portrait): 240 × 320 screen inside a thin bezel. */
private val ScreenWidth = 108.dp
private val ScreenHeight = 144.dp
private val Bezel = 7.dp

/** Relative widths of the placeholder lyric lines. */
private val LyricLineWidths = listOf(0.62f, 0.86f, 0.5f, 0.78f, 0.66f, 0.9f, 0.56f)

/**
 * A small live picture of the ESP32's screen: the module turns to the chosen orientation (the
 * shorter way round) while the old layout fades into the new one, and the cover, title and
 * lyric lines are laid out like the device does for the chosen mode. Brightness and the colour
 * sliders tint it roughly the way they change the real panel.
 */
@Composable
internal fun ScreenMockup(
    settings: DisplaySettings,
    title: String,
    artist: String,
    artwork: Bitmap?,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val colors = AppleTheme.colors
    val angleTracker = remember { RotationAngle(settings.rotation) }
    val targetAngle = angleTracker.angleFor(settings.rotation)
    val angle by animateFloatAsState(targetAngle, AppleMotion.smooth(), label = "mockupRotation")
    val face = ScreenFace(
        angle = targetAngle,
        landscape = settings.rotation % 2 == 1,
        mode = settings.mode,
        landscapeLyrics = settings.landscapeLyrics,
        showProgress = settings.showProgress,
    )
    val dim by animateFloatAsState(
        targetValue = (1f - settings.brightness.coerceIn(0, 255) / 255f) * 0.85f,
        label = "mockupDim",
    )
    val coverFilter = remember(settings.contrast, settings.blackLevel, settings.saturation) {
        ColorFilter.colorMatrix(panelMatrix(settings.contrast, settings.blackLevel, settings.saturation))
    }
    val image = remember(artwork) { artwork?.asImageBitmap() }
    val bezelColor = if (colors.isDark) Color(0xFF3A3A3C) else Color(0xFF1C1C1E)

    Box(
        modifier
            .fillMaxWidth()
            .height(ScreenHeight + Bezel * 2 + 36.dp)
            .clearAndSetSemantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        // The module itself: portrait in layout, turned on screen.
        Box(
            Modifier
                .size(ScreenWidth + Bezel * 2, ScreenHeight + Bezel * 2)
                .graphicsLayer { rotationZ = angle }
                .background(bezelColor, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            // Pin header along the module's bottom edge, so its turn is easy to follow.
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 2.dp)
                    .size(width = 40.dp, height = 3.dp)
                    .background(Color(0xFFB8A15A), RoundedCornerShape(1.5.dp)),
            )
            Box(
                Modifier
                    .size(ScreenWidth, ScreenHeight)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color.Black),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedContent(
                    targetState = face,
                    transitionSpec = {
                        ContentTransform(
                            targetContentEnter = fadeIn(tween(durationMillis = 260, delayMillis = 60)),
                            initialContentExit = fadeOut(tween(durationMillis = 220)),
                            sizeTransform = null,
                        )
                    },
                    label = "mockupFace",
                ) { shown ->
                    val width: Dp = if (shown.landscape) ScreenHeight else ScreenWidth
                    val height: Dp = if (shown.landscape) ScreenWidth else ScreenHeight
                    // Laid out for the screen's own orientation, then turned back so it ends upright.
                    Box(
                        Modifier
                            .requiredSize(width, height)
                            .graphicsLayer { rotationZ = -shown.angle },
                    ) {
                        CappedFontScale(maxScale = 1f) {
                            ScreenContent(
                                face = shown,
                                title = title,
                                artist = artist,
                                cover = { coverModifier -> Cover(image, coverFilter, coverModifier) },
                            )
                        }
                    }
                }
                // Backlight: a dimmer panel just looks darker.
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = dim }
                        .background(Color.Black),
                )
            }
        }
    }
}

/** What the screen is showing; a change cross-fades the mock-up. */
private data class ScreenFace(
    /** Cumulative module angle (degrees) this layout belongs to. */
    val angle: Float,
    val landscape: Boolean,
    val mode: DisplayMode,
    val landscapeLyrics: Boolean,
    val showProgress: Boolean,
)

/**
 * Turns rotation steps (0–3, a quarter turn each) into a running angle, always taking the shorter
 * way round (3 → 0 turns +90°, not −270°). Idempotent for repeated calls with the same rotation.
 */
private class RotationAngle(initialRotation: Int) {
    private var rotation = initialRotation.mod(4)
    private var angle = rotation * 90f

    fun angleFor(newRotation: Int): Float {
        val target = newRotation.mod(4)
        if (target != rotation) {
            val steps = when ((target - rotation).mod(4)) {
                1 -> 1
                2 -> 2
                else -> -1
            }
            angle += steps * 90f
            rotation = target
        }
        return angle
    }
}

@Composable
private fun ScreenContent(
    face: ScreenFace,
    title: String,
    artist: String,
    cover: @Composable (Modifier) -> Unit,
) {
    when {
        face.mode == DisplayMode.EYES -> EyesFace(landscape = face.landscape)
        face.mode == DisplayMode.PICTURE -> PictureFace()
        face.mode == DisplayMode.LYRICS -> Box(Modifier.fillMaxSize().padding(10.dp), contentAlignment = Alignment.Center) {
            LyricLines(lines = if (face.landscape) 5 else 7, modifier = Modifier.fillMaxWidth())
        }
        face.landscape -> Row(
            Modifier
                .fillMaxSize()
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            cover(
                Modifier
                    .fillMaxHeight()
                    .aspectRatio(1f),
            )
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                TrackText(title, artist)
                if (face.landscapeLyrics) {
                    Spacer(Modifier.height(6.dp))
                    LyricLines(lines = 3, modifier = Modifier.fillMaxWidth(), lineHeight = 3.dp)
                }
                if (face.showProgress) {
                    Spacer(Modifier.height(6.dp))
                    ProgressLine()
                }
            }
        }
        else -> Column(
            Modifier
                .fillMaxSize()
                .padding(10.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            cover(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f),
            )
            Spacer(Modifier.height(8.dp))
            TrackText(title, artist)
            if (face.showProgress) {
                Spacer(Modifier.height(6.dp))
                ProgressLine()
            }
        }
    }
}

@Composable
private fun Cover(image: ImageBitmap?, filter: ColorFilter, modifier: Modifier) {
    val shape = RoundedCornerShape(3.dp)
    if (image != null) {
        Image(
            bitmap = image,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            colorFilter = filter,
            modifier = modifier.clip(shape),
        )
    } else {
        Box(
            modifier
                .clip(shape)
                .background(Brush.linearGradient(listOf(Color(0xFF5E5CE6), Color(0xFFFA2D48)))),
        )
    }
}

@Composable
private fun TrackText(title: String, artist: String) {
    AppleText(
        text = title,
        style = TextStyle(fontSize = 8.sp, lineHeight = 10.sp, fontWeight = FontWeight.SemiBold),
        color = Color.White,
        maxLines = 1,
    )
    AppleText(
        text = artist,
        style = TextStyle(fontSize = 7.sp, lineHeight = 9.sp),
        color = Color.White.copy(alpha = 0.6f),
        maxLines = 1,
    )
}

@Composable
private fun ProgressLine() {
    Box(
        Modifier
            .fillMaxWidth()
            .height(2.dp)
            .background(Color.White.copy(alpha = 0.25f), RoundedCornerShape(1.dp)),
    ) {
        Box(
            Modifier
                .fillMaxWidth(0.4f)
                .fillMaxHeight()
                .background(Color.White, RoundedCornerShape(1.dp)),
        )
    }
}

/** The device's cyan, the eyes' resting colour (Eyes.h, Mood::Neutral). */
private val EyeColor = Color(0xFF3FE0FF)

/**
 * The eyes screen in miniature: the device's proportions (eye width 31.5% of the screen, centres
 * 1.44 eye widths apart, corners 30%), a soft glow, a gentle bob on a ~100 BPM beat and a blink
 * every few seconds.
 */
@Composable
private fun EyesFace(landscape: Boolean) {
    val bob = remember { Animatable(0f) }
    val lid = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        while (true) {
            bob.animateTo(1f, tween(durationMillis = 180))
            bob.animateTo(0f, tween(durationMillis = 420))
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(2_800)
            lid.animateTo(0.08f, tween(durationMillis = 70))
            lid.animateTo(1f, tween(durationMillis = 130))
        }
    }
    val eyeWidth = if (landscape) ScreenWidth * 0.33f else ScreenWidth * 0.315f
    val eyeHeight = eyeWidth * 1.28f
    val inner = if (landscape) ScreenHeight * 0.38f - eyeWidth else eyeWidth * 0.44f
    Row(
        Modifier
            .fillMaxSize()
            .graphicsLayer { translationY = -bob.value * 3.dp.toPx() },
        horizontalArrangement = Arrangement.spacedBy(inner, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(2) {
            Box(contentAlignment = Alignment.Center) {
                Box(
                    Modifier
                        .size(eyeWidth + 4.dp, eyeHeight + 4.dp)
                        .graphicsLayer { scaleY = lid.value }
                        .background(EyeColor.copy(alpha = 0.16f), RoundedCornerShape(eyeWidth * 0.36f)),
                )
                Box(
                    Modifier
                        .size(eyeWidth, eyeHeight)
                        .graphicsLayer { scaleY = lid.value }
                        .background(EyeColor, RoundedCornerShape(eyeWidth * 0.3f)),
                )
            }
        }
    }
}

/** Placeholder lyric lines; the "current" line steps down every couple of seconds. */
@Composable
private fun LyricLines(lines: Int, modifier: Modifier = Modifier, lineHeight: Dp = 4.dp) {
    var current by remember { mutableIntStateOf(0) }
    LaunchedEffect(lines) {
        while (true) {
            delay(1_600)
            current = (current + 1) % lines
        }
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(lineHeight * 1.6f)) {
        repeat(lines) { index ->
            val color by animateColorAsState(
                targetValue = if (index == current) Color.White else Color.White.copy(alpha = 0.28f),
                animationSpec = tween(durationMillis = 300),
                label = "lyricLine",
            )
            Box(
                Modifier
                    .fillMaxWidth(LyricLineWidths[index % LyricLineWidths.size])
                    .height(lineHeight)
                    .background(color, RoundedCornerShape(lineHeight / 2)),
            )
        }
    }
}

/**
 * Roughly what the device's colour tuning does, applied to the cover: saturation, then contrast
 * around mid-grey, then the black level lift. (Midtones/gamma isn't linear, so it's left out.)
 */
private fun panelMatrix(contrast: Float, blackLevel: Float, saturation: Float): ColorMatrix {
    val c = contrast.coerceIn(0.5f, 2f)
    val offset = 128f * (1f - c)
    val lift = blackLevel.coerceIn(0f, 0.3f)
    val keep = 1f - lift
    val liftMatrix = ColorMatrix(
        floatArrayOf(
            keep, 0f, 0f, 0f, lift * 255f,
            0f, keep, 0f, 0f, lift * 255f,
            0f, 0f, keep, 0f, lift * 255f,
            0f, 0f, 0f, 1f, 0f,
        ),
    )
    val contrastMatrix = ColorMatrix(
        floatArrayOf(
            c, 0f, 0f, 0f, offset,
            0f, c, 0f, 0f, offset,
            0f, 0f, c, 0f, offset,
            0f, 0f, 0f, 1f, 0f,
        ),
    )
    val saturationMatrix = ColorMatrix()
    saturationMatrix.setToSaturation(saturation.coerceIn(0f, 2f))
    // this × other applies `other` first: saturation, then contrast, then the lift.
    liftMatrix.timesAssign(contrastMatrix)
    liftMatrix.timesAssign(saturationMatrix)
    return liftMatrix
}

/** Picture mode: a small pixel scene (dusk sky in bands, a sun, dark hills), like song art. */
@Composable
private fun PictureFace() {
    Canvas(Modifier.fillMaxSize()) {
        val bands = listOf(0xFF2A2350, 0xFF4A2F63, 0xFF7A3E6A, 0xFFB5566A, 0xFFE07A5F).map { Color(it) }
        val bandH = size.height * 0.7f / bands.size
        bands.forEachIndexed { i, c -> drawRect(c, topLeft = Offset(0f, i * bandH), size = Size(size.width, bandH + 1f)) }
        drawCircle(Color(0xFFFFD27A), radius = size.minDimension * 0.11f, center = Offset(size.width * 0.66f, size.height * 0.5f))
        drawRect(Color(0xFF1E1730), topLeft = Offset(0f, size.height * 0.7f), size = Size(size.width, size.height * 0.3f))
        val step = size.width / 12f
        for (k in 0 until 12) {
            val h = size.height * (0.04f + 0.03f * ((k * 7) % 4))
            drawRect(Color(0xFF2C2140), topLeft = Offset(k * step, size.height * 0.7f - h), size = Size(step + 1f, h))
        }
    }
}
