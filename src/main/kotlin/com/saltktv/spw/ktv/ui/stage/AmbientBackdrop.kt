package com.saltktv.spw.ktv.ui.stage

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.saltktv.spw.ktv.ui.design.CoverAmbientColors
import com.saltktv.spw.ktv.ui.design.KtvPalette
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Atmospheric dark-obsidian stage backdrop with blurred album cover,
 * cover-derived radial ambient orbs that gently breathe with audio pulse,
 * and a vertical vignette so lyrics stay high-contrast and legible.
 */
@Composable
fun AmbientBackdrop(
    coverBitmap: ImageBitmap?,
    ambientColors: CoverAmbientColors,
    audioPulseProvider: () -> Float,
    modifier: Modifier = Modifier
) {
    val primaryOrb by animateColorAsState(
        targetValue = ambientColors.primary,
        animationSpec = tween(durationMillis = 850)
    )
    val secondaryOrb by animateColorAsState(
        targetValue = ambientColors.secondary,
        animationSpec = tween(durationMillis = 850)
    )
    val tertiaryOrb by animateColorAsState(
        targetValue = ambientColors.tertiary,
        animationSpec = tween(durationMillis = 850)
    )

    val vignetteBrush = remember {
        Brush.verticalGradient(
            0.0f to KtvPalette.CanvasTop.copy(alpha = 0.72f),
            0.35f to Color(0x2E080A11),
            0.68f to Color(0x38080A11),
            1.0f to KtvPalette.CanvasBottom.copy(alpha = 0.88f)
        )
    }

    val infiniteTransition = rememberInfiniteTransition()
    val breathPhase = infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 11000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        )
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(KtvPalette.CanvasBase)
    ) {
        if (coverBitmap != null) {
            Image(
                bitmap = coverBitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .blur(52.dp)
                    .alpha(0.22f)
            )
        }

        // Read animated phase and audio level inside Canvas draw block so no 60fps recomposition occurs.
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val maxDim = size.maxDimension
            val phase = breathPhase.value
            val pulse = audioPulseProvider().coerceIn(0f, 1f)

            val orb1Center = Offset(
                x = w * (0.28f + 0.04f * cos(phase)),
                y = h * (0.28f + 0.04f * sin(phase))
            )
            val orb1Radius = maxDim * (0.58f + pulse * 0.06f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        primaryOrb.copy(alpha = (0.28f + pulse * 0.16f).coerceIn(0f, 0.55f)),
                        Color.Transparent
                    ),
                    center = orb1Center,
                    radius = orb1Radius
                ),
                center = orb1Center,
                radius = orb1Radius
            )

            val orb2Center = Offset(
                x = w * (0.76f + 0.035f * sin(phase * 0.8f)),
                y = h * (0.72f + 0.035f * cos(phase * 0.8f))
            )
            val orb2Radius = maxDim * (0.54f + pulse * 0.05f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        secondaryOrb.copy(alpha = (0.24f + pulse * 0.14f).coerceIn(0f, 0.50f)),
                        Color.Transparent
                    ),
                    center = orb2Center,
                    radius = orb2Radius
                ),
                center = orb2Center,
                radius = orb2Radius
            )

            val orb3Center = Offset(
                x = w * (0.64f + 0.03f * cos(phase * 1.2f)),
                y = h * (0.22f + 0.03f * sin(phase * 1.2f))
            )
            val orb3Radius = maxDim * 0.44f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        tertiaryOrb.copy(alpha = (0.16f + pulse * 0.11f).coerceIn(0f, 0.40f)),
                        Color.Transparent
                    ),
                    center = orb3Center,
                    radius = orb3Radius
                ),
                center = orb3Center,
                radius = orb3Radius
            )

            // Vertical vignette for crisp contrast across top bar, lyrics, and bottom deck
            drawRect(brush = vignetteBrush)
        }
    }
}
