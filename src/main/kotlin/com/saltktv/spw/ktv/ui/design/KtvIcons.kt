package com.saltktv.spw.ktv.ui.design

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

enum class KtvIconType {
    ChevronLeft,
    ChevronRight,
    Play,
    Pause,
    Stop,
    Replay,
    SkipNext,
    LyricsDual,
    LyricsCenter,
    QrCode,
    PopOut,
    DockIn,
    FullscreenEnter,
    FullscreenExit,
    QueueMusic,
    Mic,
    Headphones,
    Sliders,
    Settings,
    Search,
    Close,
    Refresh,
    HeartFilled,
    PinTop,
    ArrowUp,
    Trash,
    Save,
    Check
}

/**
 * Minimalist pure-Compose Canvas vector icon set (1.75dp rounded stroke)
 * so the plugin stays 100% free of Material Icons / external icon-font dependencies.
 */
@Composable
fun KtvVectorIcon(
    icon: KtvIconType,
    tint: Color,
    size: Dp = 15.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = Stroke(
            width = (w * 0.085f).coerceAtLeast(1.4f),
            cap = StrokeCap.Round,
            join = StrokeJoin.Round
        )

        when (icon) {
            KtvIconType.ChevronLeft -> {
                val p = Path().apply {
                    moveTo(w * 0.62f, h * 0.22f)
                    lineTo(w * 0.34f, h * 0.50f)
                    lineTo(w * 0.62f, h * 0.78f)
                }
                drawPath(p, color = tint, style = stroke)
            }

            KtvIconType.ChevronRight -> {
                val p = Path().apply {
                    moveTo(w * 0.38f, h * 0.22f)
                    lineTo(w * 0.66f, h * 0.50f)
                    lineTo(w * 0.38f, h * 0.78f)
                }
                drawPath(p, color = tint, style = stroke)
            }

            KtvIconType.Play -> {
                val p = Path().apply {
                    moveTo(w * 0.28f, h * 0.18f)
                    lineTo(w * 0.82f, h * 0.50f)
                    lineTo(w * 0.28f, h * 0.82f)
                    close()
                }
                drawPath(p, color = tint)
            }

            KtvIconType.Pause -> {
                val barW = w * 0.19f
                val cr = CornerRadius(w * 0.06f, w * 0.06f)
                drawRoundRect(tint, Offset(w * 0.24f, h * 0.18f), Size(barW, h * 0.64f), cr)
                drawRoundRect(tint, Offset(w * 0.57f, h * 0.18f), Size(barW, h * 0.64f), cr)
            }

            KtvIconType.Stop -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.22f, h * 0.22f),
                    size = Size(w * 0.56f, h * 0.56f),
                    cornerRadius = CornerRadius(w * 0.1f, w * 0.1f)
                )
            }

            KtvIconType.Replay -> {
                drawArc(
                    color = tint,
                    startAngle = -140f,
                    sweepAngle = 290f,
                    useCenter = false,
                    topLeft = Offset(w * 0.16f, h * 0.16f),
                    size = Size(w * 0.68f, h * 0.68f),
                    style = stroke
                )
                val arrow = Path().apply {
                    moveTo(w * 0.18f, h * 0.18f)
                    lineTo(w * 0.18f, h * 0.42f)
                    lineTo(w * 0.42f, h * 0.42f)
                }
                drawPath(arrow, color = tint, style = stroke)
            }

            KtvIconType.SkipNext -> {
                val tri = Path().apply {
                    moveTo(w * 0.18f, h * 0.20f)
                    lineTo(w * 0.64f, h * 0.50f)
                    lineTo(w * 0.18f, h * 0.80f)
                    close()
                }
                drawPath(tri, color = tint)
                drawLine(tint, Offset(w * 0.78f, h * 0.22f), Offset(w * 0.78f, h * 0.78f), strokeWidth = stroke.width, cap = StrokeCap.Round)
            }

            KtvIconType.LyricsDual -> {
                drawLine(tint, Offset(w * 0.14f, h * 0.34f), Offset(w * 0.72f, h * 0.34f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.28f, h * 0.66f), Offset(w * 0.86f, h * 0.66f), strokeWidth = stroke.width, cap = StrokeCap.Round)
            }

            KtvIconType.LyricsCenter -> {
                drawLine(tint, Offset(w * 0.22f, h * 0.26f), Offset(w * 0.78f, h * 0.26f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.14f, h * 0.50f), Offset(w * 0.86f, h * 0.50f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.24f, h * 0.74f), Offset(w * 0.76f, h * 0.74f), strokeWidth = stroke.width, cap = StrokeCap.Round)
            }

            KtvIconType.QrCode -> {
                val box = w * 0.27f
                val cr = CornerRadius(w * 0.05f, w * 0.05f)
                drawRoundRect(tint, Offset(w * 0.14f, h * 0.14f), Size(box, box), cr, style = stroke)
                drawRoundRect(tint, Offset(w * 0.59f, h * 0.14f), Size(box, box), cr, style = stroke)
                drawRoundRect(tint, Offset(w * 0.14f, h * 0.59f), Size(box, box), cr, style = stroke)
                drawRect(tint, Offset(w * 0.59f, h * 0.59f), Size(w * 0.11f, h * 0.11f))
                drawRect(tint, Offset(w * 0.75f, h * 0.59f), Size(w * 0.11f, h * 0.11f))
                drawRect(tint, Offset(w * 0.59f, h * 0.75f), Size(w * 0.27f, h * 0.11f))
            }

            KtvIconType.PopOut -> {
                val box = Path().apply {
                    moveTo(w * 0.48f, h * 0.20f)
                    lineTo(w * 0.20f, h * 0.20f)
                    lineTo(w * 0.20f, h * 0.80f)
                    lineTo(w * 0.80f, h * 0.80f)
                    lineTo(w * 0.80f, h * 0.52f)
                }
                drawPath(box, color = tint, style = stroke)
                drawLine(tint, Offset(w * 0.48f, h * 0.52f), Offset(w * 0.82f, h * 0.18f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                val head = Path().apply {
                    moveTo(w * 0.60f, h * 0.18f)
                    lineTo(w * 0.82f, h * 0.18f)
                    lineTo(w * 0.82f, h * 0.40f)
                }
                drawPath(head, color = tint, style = stroke)
            }

            KtvIconType.DockIn -> {
                drawRoundRect(tint, Offset(w * 0.16f, h * 0.20f), Size(w * 0.68f, h * 0.60f), CornerRadius(w * 0.1f, w * 0.1f), style = stroke)
                drawLine(tint, Offset(w * 0.40f, h * 0.20f), Offset(w * 0.40f, h * 0.80f), strokeWidth = stroke.width)
            }

            KtvIconType.FullscreenEnter -> {
                drawCornerBracket(w, h, tint, stroke, expand = true)
            }

            KtvIconType.FullscreenExit -> {
                drawCornerBracket(w, h, tint, stroke, expand = false)
            }

            KtvIconType.QueueMusic -> {
                val note = Path().apply {
                    moveTo(w * 0.36f, h * 0.72f)
                    lineTo(w * 0.36f, h * 0.24f)
                    lineTo(w * 0.82f, h * 0.16f)
                    lineTo(w * 0.82f, h * 0.64f)
                }
                drawPath(note, color = tint, style = stroke)
                drawCircle(tint, radius = w * 0.11f, center = Offset(w * 0.26f, h * 0.74f))
                drawCircle(tint, radius = w * 0.11f, center = Offset(w * 0.72f, h * 0.66f))
            }

            KtvIconType.Mic -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.37f, h * 0.12f),
                    size = Size(w * 0.26f, h * 0.44f),
                    cornerRadius = CornerRadius(w * 0.13f, w * 0.13f),
                    style = stroke
                )
                drawArc(
                    color = tint,
                    startAngle = 0f,
                    sweepAngle = 180f,
                    useCenter = false,
                    topLeft = Offset(w * 0.23f, h * 0.28f),
                    size = Size(w * 0.54f, h * 0.42f),
                    style = stroke
                )
                drawLine(tint, Offset(w * 0.50f, h * 0.70f), Offset(w * 0.50f, h * 0.88f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.36f, h * 0.88f), Offset(w * 0.64f, h * 0.88f), strokeWidth = stroke.width, cap = StrokeCap.Round)
            }

            KtvIconType.Headphones -> {
                drawArc(
                    color = tint,
                    startAngle = 180f,
                    sweepAngle = 180f,
                    useCenter = false,
                    topLeft = Offset(w * 0.16f, h * 0.18f),
                    size = Size(w * 0.68f, h * 0.66f),
                    style = stroke
                )
                val cr = CornerRadius(w * 0.08f, w * 0.08f)
                drawRoundRect(tint, Offset(w * 0.14f, h * 0.52f), Size(w * 0.18f, h * 0.30f), cr, style = stroke)
                drawRoundRect(tint, Offset(w * 0.68f, h * 0.52f), Size(w * 0.18f, h * 0.30f), cr, style = stroke)
            }

            KtvIconType.Sliders -> {
                val cols = listOf(0.24f to 0.62f, 0.50f to 0.36f, 0.76f to 0.68f)
                for ((cx, knobY) in cols) {
                    drawLine(tint, Offset(w * cx, h * 0.16f), Offset(w * cx, h * (knobY - 0.10f)), strokeWidth = stroke.width, cap = StrokeCap.Round)
                    drawLine(tint, Offset(w * cx, h * (knobY + 0.10f)), Offset(w * cx, h * 0.84f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                    drawLine(tint, Offset(w * (cx - 0.09f), h * knobY), Offset(w * (cx + 0.09f), h * knobY), strokeWidth = stroke.width, cap = StrokeCap.Round)
                }
            }

            KtvIconType.Settings -> {
                drawCircle(tint, radius = w * 0.14f, center = Offset(w * 0.5f, h * 0.5f), style = stroke)
                drawCircle(tint, radius = w * 0.32f, center = Offset(w * 0.5f, h * 0.5f), style = stroke)
                val ticks = listOf(
                    Offset(0.5f, 0.10f) to Offset(0.5f, 0.18f),
                    Offset(0.5f, 0.82f) to Offset(0.5f, 0.90f),
                    Offset(0.10f, 0.5f) to Offset(0.18f, 0.5f),
                    Offset(0.82f, 0.5f) to Offset(0.90f, 0.5f)
                )
                for ((a, b) in ticks) {
                    drawLine(tint, Offset(w * a.x, h * a.y), Offset(w * b.x, h * b.y), strokeWidth = stroke.width, cap = StrokeCap.Round)
                }
            }

            KtvIconType.Search -> {
                drawCircle(tint, radius = w * 0.28f, center = Offset(w * 0.44f, h * 0.44f), style = stroke)
                drawLine(tint, Offset(w * 0.65f, h * 0.65f), Offset(w * 0.86f, h * 0.86f), strokeWidth = stroke.width, cap = StrokeCap.Round)
            }

            KtvIconType.Close -> {
                drawLine(tint, Offset(w * 0.24f, h * 0.24f), Offset(w * 0.76f, h * 0.76f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.76f, h * 0.24f), Offset(w * 0.24f, h * 0.76f), strokeWidth = stroke.width, cap = StrokeCap.Round)
            }

            KtvIconType.Refresh -> {
                drawArc(
                    color = tint,
                    startAngle = -30f,
                    sweepAngle = 290f,
                    useCenter = false,
                    topLeft = Offset(w * 0.18f, h * 0.18f),
                    size = Size(w * 0.64f, h * 0.64f),
                    style = stroke
                )
                val head = Path().apply {
                    moveTo(w * 0.82f, h * 0.18f)
                    lineTo(w * 0.82f, h * 0.40f)
                    lineTo(w * 0.60f, h * 0.40f)
                }
                drawPath(head, color = tint, style = stroke)
            }

            KtvIconType.HeartFilled -> {
                val p = Path().apply {
                    moveTo(w * 0.50f, h * 0.84f)
                    cubicTo(w * 0.14f, h * 0.58f, w * 0.12f, h * 0.24f, w * 0.33f, h * 0.20f)
                    cubicTo(w * 0.43f, h * 0.18f, w * 0.50f, h * 0.27f, w * 0.50f, h * 0.34f)
                    cubicTo(w * 0.50f, h * 0.27f, w * 0.57f, h * 0.18f, w * 0.67f, h * 0.20f)
                    cubicTo(w * 0.88f, h * 0.24f, w * 0.86f, h * 0.58f, w * 0.50f, h * 0.84f)
                    close()
                }
                drawPath(p, color = tint)
            }

            KtvIconType.PinTop -> {
                drawLine(tint, Offset(w * 0.22f, h * 0.20f), Offset(w * 0.78f, h * 0.20f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.50f, h * 0.36f), Offset(w * 0.50f, h * 0.84f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                val head = Path().apply {
                    moveTo(w * 0.28f, h * 0.56f)
                    lineTo(w * 0.50f, h * 0.34f)
                    lineTo(w * 0.72f, h * 0.56f)
                }
                drawPath(head, color = tint, style = stroke)
            }

            KtvIconType.ArrowUp -> {
                drawLine(tint, Offset(w * 0.50f, h * 0.22f), Offset(w * 0.50f, h * 0.80f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                val head = Path().apply {
                    moveTo(w * 0.26f, h * 0.46f)
                    lineTo(w * 0.50f, h * 0.22f)
                    lineTo(w * 0.74f, h * 0.46f)
                }
                drawPath(head, color = tint, style = stroke)
            }

            KtvIconType.Trash -> {
                drawLine(tint, Offset(w * 0.18f, h * 0.26f), Offset(w * 0.82f, h * 0.26f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.38f, h * 0.16f), Offset(w * 0.62f, h * 0.16f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                val body = Path().apply {
                    moveTo(w * 0.26f, h * 0.26f)
                    lineTo(w * 0.32f, h * 0.84f)
                    lineTo(w * 0.68f, h * 0.84f)
                    lineTo(w * 0.74f, h * 0.26f)
                }
                drawPath(body, color = tint, style = stroke)
            }

            KtvIconType.Save -> {
                drawLine(tint, Offset(w * 0.50f, h * 0.16f), Offset(w * 0.50f, h * 0.64f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                val head = Path().apply {
                    moveTo(w * 0.30f, h * 0.46f)
                    lineTo(w * 0.50f, h * 0.66f)
                    lineTo(w * 0.70f, h * 0.46f)
                }
                drawPath(head, color = tint, style = stroke)
                val tray = Path().apply {
                    moveTo(w * 0.18f, h * 0.68f)
                    lineTo(w * 0.18f, h * 0.84f)
                    lineTo(w * 0.82f, h * 0.84f)
                    lineTo(w * 0.82f, h * 0.68f)
                }
                drawPath(tray, color = tint, style = stroke)
            }

            KtvIconType.Check -> {
                val p = Path().apply {
                    moveTo(w * 0.20f, h * 0.52f)
                    lineTo(w * 0.42f, h * 0.74f)
                    lineTo(w * 0.82f, h * 0.28f)
                }
                drawPath(p, color = tint, style = stroke)
            }
        }
    }
}

private fun DrawScope.drawCornerBracket(
    w: Float,
    h: Float,
    tint: Color,
    stroke: Stroke,
    expand: Boolean
) {
    val p1 = Path()
    val p2 = Path()
    if (expand) {
        p1.moveTo(w * 0.58f, h * 0.16f)
        p1.lineTo(w * 0.84f, h * 0.16f)
        p1.lineTo(w * 0.84f, h * 0.42f)
        p2.moveTo(w * 0.42f, h * 0.84f)
        p2.lineTo(w * 0.16f, h * 0.84f)
        p2.lineTo(w * 0.16f, h * 0.58f)
        drawLine(tint, Offset(w * 0.56f, h * 0.44f), Offset(w * 0.84f, h * 0.16f), strokeWidth = stroke.width, cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.16f, h * 0.84f), Offset(w * 0.44f, h * 0.56f), strokeWidth = stroke.width, cap = StrokeCap.Round)
    } else {
        p1.moveTo(w * 0.84f, h * 0.42f)
        p1.lineTo(w * 0.58f, h * 0.42f)
        p1.lineTo(w * 0.58f, h * 0.16f)
        p2.moveTo(w * 0.16f, h * 0.58f)
        p2.lineTo(w * 0.42f, h * 0.58f)
        p2.lineTo(w * 0.42f, h * 0.84f)
    }
    drawPath(p1, color = tint, style = stroke)
    drawPath(p2, color = tint, style = stroke)
}
