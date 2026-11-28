package com.saltktv.spw.ktv.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.math.roundToInt

object KtvColors {
    val BgTop = Color(0xFF070A13)
    val BgMid = Color(0xFF120D24)
    val BgBottom = Color(0xFF091321)

    val Card = Color(0xCC13192B)
    val CardSolid = Color(0xFF141A2D)
    val CardBorder = Color(0x33FFFFFF)
    val PanelSurface = Color(0xEB0E1322)

    val NeonCyan = Color(0xFF22D3EE)
    val NeonBlue = Color(0xFF38BDF8)
    val NeonPink = Color(0xFFFF3B7F)
    val NeonPurple = Color(0xFFA855F7)
    val Gold = Color(0xFFFACC15)
    val Emerald = Color(0xFF34D399)
    val Coral = Color(0xFFFB7185)

    val TextPrimary = Color(0xFFF8FAFC)
    val TextSecondary = Color(0xFFCBD5E1)
    val TextMuted = Color(0xFF94A3B8)
}

@Composable
fun KtvText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = KtvColors.TextPrimary,
    fontSize: TextUnit = 14.sp,
    fontWeight: FontWeight = FontWeight.Normal,
    maxLines: Int = 1,
    overflow: TextOverflow = TextOverflow.Ellipsis
) {
    BasicText(
        text = text,
        modifier = modifier,
        style = TextStyle(
            color = color,
            fontSize = fontSize,
            fontWeight = fontWeight
        ),
        maxLines = maxLines,
        overflow = overflow
    )
}

@Composable
fun KtvPillButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    accent: Color = KtvColors.NeonCyan,
    enabled: Boolean = true
) {
    val shape = RoundedCornerShape(10.dp)
    val bg: Brush = when {
        !enabled -> Brush.horizontalGradient(listOf(Color(0x331E293B), Color(0x331E293B)))
        active -> Brush.horizontalGradient(listOf(accent.copy(alpha = 0.85f), accent.copy(alpha = 0.55f)))
        else -> Brush.horizontalGradient(listOf(Color(0x991E293B), Color(0x99172033)))
    }
    val borderColor = when {
        !enabled -> Color(0x22FFFFFF)
        active -> accent.copy(alpha = 0.9f)
        else -> KtvColors.CardBorder
    }
    Box(
        modifier = modifier
            .clip(shape)
            .background(bg)
            .border(1.dp, borderColor, shape)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            KtvText(
                text = label,
                color = if (enabled) KtvColors.TextPrimary else KtvColors.TextMuted,
                fontSize = 13.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
            )
        }
    }
}

@Composable
fun KtvVolumeSlider(
    label: String,
    value: Float,
    minValue: Float = 0f,
    maxValue: Float = 1.5f,
    accent: Color = KtvColors.NeonCyan,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val span = (maxValue - minValue).coerceAtLeast(0.01f)
    val fraction = ((value - minValue) / span).coerceIn(0f, 1f)
    val pct = (value * 100f).roundToInt()

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            KtvText(text = label, fontSize = 11.sp, color = KtvColors.TextSecondary, fontWeight = FontWeight.Medium)
            KtvText(text = "$pct%", fontSize = 11.sp, color = accent, fontWeight = FontWeight.SemiBold)
        }
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(18.dp)
                .pointerInput(minValue, maxValue) {
                    detectTapGestures { offset ->
                        val ratio = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                        onValueChange(minValue + ratio * span)
                    }
                }
                .pointerInput(minValue, maxValue) {
                    detectHorizontalDragGestures { change, _ ->
                        change.consume()
                        val ratio = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                        onValueChange(minValue + ratio * span)
                    }
                }
        ) {
            val trackH = 5.dp.toPx()
            val cy = size.height / 2f
            val r = trackH / 2f
            drawRoundRect(
                color = Color(0x33FFFFFF),
                topLeft = Offset(0f, cy - r),
                size = Size(size.width, trackH),
                cornerRadius = CornerRadius(r, r)
            )
            val fillW = (size.width * fraction).coerceAtLeast(0f)
            if (fillW > 0f) {
                drawRoundRect(
                    brush = Brush.horizontalGradient(listOf(accent.copy(alpha = 0.65f), accent)),
                    topLeft = Offset(0f, cy - r),
                    size = Size(fillW, trackH),
                    cornerRadius = CornerRadius(r, r)
                )
            }
            val thumbR = 6.dp.toPx()
            val thumbX = fillW.coerceIn(thumbR, (size.width - thumbR).coerceAtLeast(thumbR))
            drawCircle(color = accent.copy(alpha = 0.35f), radius = thumbR + 3.dp.toPx(), center = Offset(thumbX, cy))
            drawCircle(color = Color.White, radius = thumbR, center = Offset(thumbX, cy))
        }
    }
}

@Composable
fun rememberDecodedCover(coverBytes: ByteArray?): ImageBitmap? {
    return remember(coverBytes) {
        if (coverBytes == null || coverBytes.isEmpty()) return@remember null
        runCatching {
            val buffered = ImageIO.read(ByteArrayInputStream(coverBytes)) ?: return@runCatching null
            buffered.toComposeImageBitmap()
        }.getOrNull()
    }
}

fun formatDurationMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return "%02d:%02d".format(mins, secs)
}
