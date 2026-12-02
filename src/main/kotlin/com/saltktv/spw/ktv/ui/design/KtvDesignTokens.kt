package com.saltktv.spw.ktv.ui.design

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.min

/**
 * Refined dark glassmorphism design tokens for SaltKTV.
 * Restrained 3-accent palette aligned with Salt Player for Windows:
 * - Rose (#FF4D7D): Primary CTA / Playback / Ordering
 * - Glacier Cyan (#38BDF8): Sweeping lyrics / AI status / Active controls
 * - Champagne Gold (#F5C451) + Mint (#34D399): Scoring / Pitch hits / Mic live
 */
object KtvPalette {
    // Deep Obsidian Canvas
    val CanvasBase = Color(0xFF080A11)
    val CanvasTop = Color(0xFF0A0D16)
    val CanvasBottom = Color(0xFF070910)

    // Frosted Glass Surfaces
    val GlassSurface = Color(0xA6101524)
    val GlassSurfaceElevated = Color(0xDE121726)
    val GlassSurfaceSubtle = Color(0x59151B2D)
    val DrawerSurface = Color(0xCC0D111C)
    val ModalSurfaceTop = Color(0xFF161B2E)
    val ModalSurfaceBottom = Color(0xFF0D111E)
    val TrackSurface = Color(0xB8060912)
    val InputSurface = Color(0x73182034)
    val ControlSurface = Color(0x14FFFFFF)
    val ControlSurfaceHover = Color(0x24FFFFFF)

    // Hairline Borders
    val BorderHairline = Color(0x17FFFFFF)
    val BorderSubtle = Color(0x26FFFFFF)
    val BorderStrong = Color(0x3DFFFFFF)

    // Brand & Semantic Accents
    val Rose = Color(0xFFFF4D7D)
    val RoseLight = Color(0xFFFB7185)
    val Cyan = Color(0xFF38BDF8)
    val CyanSoft = Color(0xFF7DD3FC)
    val Gold = Color(0xFFF5C451)
    val Amber = Color(0xFFF59E0B)
    val Mint = Color(0xFF34D399)
    val MintSoft = Color(0xFF6EE7B7)
    val Violet = Color(0xFFA855F7)
    val VioletSoft = Color(0xFFD8B4FE)
    val Danger = Color(0xFFFB7185)

    // Ambient Fallback Orbs
    val AmbientPrimaryDefault = Color(0xFF5B2168)
    val AmbientSecondaryDefault = Color(0xFF0E4A6B)
    val AmbientTertiaryDefault = Color(0xFF7C1F44)

    // Typography Hierarchy
    val TextPrimary = Color(0xFFF8FAFC)
    val TextSecondary = Color(0xFFCBD5E1)
    val TextMuted = Color(0xFF94A3B8)
    val TextSubtle = Color(0xFF64748B)
}

object KtvRadius {
    val Xs = 6.dp
    val Sm = 8.dp
    val Md = 10.dp
    val Lg = 14.dp
    val Xl = 18.dp
    val Pill = 999.dp
}

data class CoverAmbientColors(
    val primary: Color = KtvPalette.AmbientPrimaryDefault,
    val secondary: Color = KtvPalette.AmbientSecondaryDefault,
    val tertiary: Color = KtvPalette.AmbientTertiaryDefault
)

data class CoverVisuals(
    val bitmap: ImageBitmap? = null,
    val ambient: CoverAmbientColors = CoverAmbientColors()
)

/**
 * Decodes album cover artwork and extracts atmospheric ambient orb colors in a SINGLE
 * background decode pass off the Compose UI thread, keyed stably by track identity + content hash.
 */
@Composable
fun rememberCoverVisuals(trackKey: String?, coverBytes: ByteArray?): CoverVisuals {
    val contentHash = remember(coverBytes) { coverBytes?.contentHashCode() ?: 0 }
    val visuals by produceState(
        initialValue = CoverVisuals(),
        key1 = trackKey,
        key2 = contentHash
    ) {
        if (coverBytes == null || coverBytes.isEmpty()) {
            value = CoverVisuals()
            return@produceState
        }
        value = withContext(Dispatchers.Default) {
            runCatching {
                val img = ImageIO.read(ByteArrayInputStream(coverBytes)) ?: return@runCatching CoverVisuals()
                CoverVisuals(
                    bitmap = img.toComposeImageBitmap(),
                    ambient = extractAmbientColorsFromImage(img)
                )
            }.getOrDefault(CoverVisuals())
        }
    }
    return visuals
}

private fun extractAmbientColorsFromImage(img: BufferedImage): CoverAmbientColors {
    val w = img.width
    val h = img.height
    if (w <= 0 || h <= 0) return CoverAmbientColors()

    fun sampleRegion(x0Frac: Float, y0Frac: Float, x1Frac: Float, y1Frac: Float, fallback: Color): Color {
        val x0 = (w * x0Frac).toInt().coerceIn(0, w - 1)
        val y0 = (h * y0Frac).toInt().coerceIn(0, h - 1)
        val x1 = (w * x1Frac).toInt().coerceIn(x0 + 1, w)
        val y1 = (h * y1Frac).toInt().coerceIn(y0 + 1, h)
        val stepX = max(1, (x1 - x0) / 8)
        val stepY = max(1, (y1 - y0) / 8)
        var rSum = 0L
        var gSum = 0L
        var bSum = 0L
        var count = 0L
        var y = y0
        while (y < y1) {
            var x = x0
            while (x < x1) {
                val rgb = img.getRGB(x, y)
                val r = (rgb shr 16) and 0xFF
                val g = (rgb shr 8) and 0xFF
                val b = rgb and 0xFF
                val lum = (r * 299 + g * 587 + b * 114) / 1000
                if (lum in 24..235) {
                    rSum += r
                    gSum += g
                    bSum += b
                    count++
                }
                x += stepX
            }
            y += stepY
        }
        if (count == 0L) return fallback
        return clampAmbientTone(
            (rSum / count) / 255f,
            (gSum / count) / 255f,
            (bSum / count) / 255f
        )
    }

    return CoverAmbientColors(
        primary = sampleRegion(0.0f, 0.0f, 0.55f, 0.55f, KtvPalette.AmbientPrimaryDefault),
        secondary = sampleRegion(0.45f, 0.45f, 1.0f, 1.0f, KtvPalette.AmbientSecondaryDefault),
        tertiary = sampleRegion(0.45f, 0.0f, 1.0f, 0.55f, KtvPalette.AmbientTertiaryDefault)
    )
}

@Composable
fun rememberDecodedCover(coverBytes: ByteArray?): ImageBitmap? {
    return rememberCoverVisuals(trackKey = null, coverBytes = coverBytes).bitmap
}

@Composable
fun rememberCoverAmbientColors(coverBytes: ByteArray?): CoverAmbientColors {
    return rememberCoverVisuals(trackKey = null, coverBytes = coverBytes).ambient
}

private fun clampAmbientTone(r: Float, g: Float, b: Float): Color {
    val maxC = max(r, max(g, b))
    val minC = min(r, min(g, b))
    val avg = (r + g + b) / 3f
    // Boost chromatic tint slightly while keeping overall brightness dark and atmospheric
    val satBoost = if (maxC - minC < 0.08f) 1.0f else 1.28f
    val br = (avg + (r - avg) * satBoost).coerceIn(0.06f, 0.52f)
    val bg = (avg + (g - avg) * satBoost).coerceIn(0.06f, 0.52f)
    val bb = (avg + (b - avg) * satBoost).coerceIn(0.08f, 0.56f)
    return Color(br, bg, bb, 1f)
}

fun formatDurationMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return "%02d:%02d".format(mins, secs)
}
