package com.saltktv.spw.ktv.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.saltktv.spw.ktv.lyrics.DuetPart
import com.saltktv.spw.ktv.lyrics.KaraokeLine
import com.saltktv.spw.ktv.lyrics.KaraokeLyrics
import com.saltktv.spw.ktv.lyrics.KaraokeWord
import com.saltktv.spw.ktv.scoring.LiveScoringState
import com.saltktv.spw.ktv.scoring.PhraseGrade
import com.saltktv.spw.ktv.scoring.YinPitchDetector
import com.saltktv.spw.ktv.ui.design.KtvPalette
import com.saltktv.spw.ktv.ui.design.KtvRadius
import com.saltktv.spw.ktv.ui.design.KtvText
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun KtvLyricsStage(
    lyrics: KaraokeLyrics,
    positionMs: Long,
    centeredMode: Boolean,
    showTranslation: Boolean,
    scoringState: LiveScoringState,
    referenceContour: List<Pair<Long, Float>> = emptyList(),
    modifier: Modifier = Modifier,
    onSeekToLine: ((Long) -> Unit)? = null,
    audioPositionMs: Long = positionMs
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 36.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        if (scoringState.enabled) {
            PitchRibbonHud(
                scoringState = scoringState,
                currentTimeMs = audioPositionMs,
                referenceContour = referenceContour
            )
        } else {
            Spacer(modifier = Modifier.height(10.dp))
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            if (lyrics.lines.isEmpty()) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    KtvText(
                        text = "暂无时间戳歌词",
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Bold,
                        color = KtvPalette.TextSecondary.copy(alpha = 0.86f)
                    )
                    KtvText(
                        text = "支持同目录 .ttml / .elrc / .spl / .lrc 及 SPW 内置歌词",
                        fontSize = 13.sp,
                        color = KtvPalette.TextMuted
                    )
                }
            } else {
                val activeIdx = lyrics.activeLineIndexAt(positionMs)
                val countdown = lyrics.countdownSecondsAt(positionMs)

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    if (countdown != null) {
                        CountdownDots(secondsLeft = countdown)
                        Spacer(modifier = Modifier.height(22.dp))
                    }

                    if (centeredMode) {
                        CenteredScrollingStage(
                            lyrics = lyrics,
                            activeIdx = activeIdx,
                            positionMs = positionMs,
                            showTranslation = showTranslation,
                            onSeekToLine = onSeekToLine
                        )
                    } else {
                        DualLineStaggeredStage(
                            lyrics = lyrics,
                            activeIdx = activeIdx,
                            positionMs = positionMs,
                            showTranslation = showTranslation
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CountdownDots(secondsLeft: Int) {
    val pillShape = RoundedCornerShape(KtvRadius.Pill)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .clip(pillShape)
            .background(KtvPalette.GlassSurfaceElevated)
            .border(1.dp, KtvPalette.Cyan.copy(alpha = 0.36f), pillShape)
            .padding(horizontal = 16.dp, vertical = 7.dp)
    ) {
        KtvText(
            text = "准备入唱",
            fontSize = 12.sp,
            color = KtvPalette.Cyan,
            fontWeight = FontWeight.SemiBold
        )
        for (dot in 3 downTo 1) {
            val active = dot <= secondsLeft
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(if (active) KtvPalette.Rose else Color(0x28FFFFFF))
            )
        }
        KtvText(
            text = "${secondsLeft}s",
            fontSize = 13.sp,
            color = KtvPalette.TextPrimary,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun DualLineStaggeredStage(
    lyrics: KaraokeLyrics,
    activeIdx: Int,
    positionMs: Long,
    showTranslation: Boolean
) {
    val lines = lyrics.lines
    val upperLine: KaraokeLine?
    val lowerLine: KaraokeLine?
    val upperActive: Boolean
    val lowerActive: Boolean

    if (activeIdx < 0) {
        upperLine = lines.getOrNull(0)
        lowerLine = lines.getOrNull(1)
        upperActive = false
        lowerActive = false
    } else if (activeIdx % 2 == 0) {
        upperLine = lines[activeIdx]
        lowerLine = lines.getOrNull(activeIdx + 1)
        upperActive = true
        lowerActive = false
    } else {
        upperLine = lines.getOrNull(activeIdx + 1)
        lowerLine = lines[activeIdx]
        upperActive = false
        lowerActive = true
    }

    Column(
        modifier = Modifier.fillMaxWidth(0.92f),
        verticalArrangement = Arrangement.spacedBy(34.dp)
    ) {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.CenterStart
        ) {
            if (upperLine != null) {
                KaraokeLyricLineBlock(
                    line = upperLine,
                    positionMs = positionMs,
                    isActive = upperActive,
                    showTranslation = showTranslation,
                    alignEnd = false
                )
            }
        }

        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.CenterEnd
        ) {
            if (lowerLine != null) {
                KaraokeLyricLineBlock(
                    line = lowerLine,
                    positionMs = positionMs,
                    isActive = lowerActive,
                    showTranslation = showTranslation,
                    alignEnd = true
                )
            }
        }
    }
}

@Composable
private fun CenteredScrollingStage(
    lyrics: KaraokeLyrics,
    activeIdx: Int,
    positionMs: Long,
    showTranslation: Boolean,
    onSeekToLine: ((Long) -> Unit)? = null
) {
    val lines = lyrics.lines
    val centerIdx = if (activeIdx >= 0) activeIdx else 0
    val prevLine = lines.getOrNull(centerIdx - 1)
    val curLine = lines.getOrNull(centerIdx)
    val nextLine = lines.getOrNull(centerIdx + 1)
    val next2Line = lines.getOrNull(centerIdx + 2)

    @Composable
    fun seekableModifier(startMs: Long): Modifier {
        val cb = onSeekToLine ?: return Modifier
        val source = remember(startMs) { MutableInteractionSource() }
        return Modifier
            .clip(RoundedCornerShape(KtvRadius.Sm))
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = source, indication = null) { cb(startMs) }
            .padding(horizontal = 10.dp, vertical = 2.dp)
    }

    Column(
        modifier = Modifier.fillMaxWidth(0.90f),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        if (prevLine != null && activeIdx >= 0) {
            KtvText(
                text = prevLine.mainText,
                fontSize = 19.sp,
                fontWeight = FontWeight.Medium,
                color = KtvPalette.TextMuted.copy(alpha = 0.42f),
                maxLines = 2,
                textAlign = TextAlign.Center,
                modifier = seekableModifier(prevLine.startMs)
            )
        }
        if (curLine != null) {
            Box(modifier = seekableModifier(curLine.startMs)) {
                KaraokeLyricLineBlock(
                    line = curLine,
                    positionMs = positionMs,
                    isActive = activeIdx >= 0,
                    showTranslation = showTranslation,
                    alignEnd = false,
                    centered = true
                )
            }
        }
        if (nextLine != null) {
            KtvText(
                text = nextLine.mainText,
                fontSize = 23.sp,
                fontWeight = FontWeight.Medium,
                color = KtvPalette.TextSecondary.copy(alpha = 0.66f),
                maxLines = 2,
                textAlign = TextAlign.Center,
                modifier = seekableModifier(nextLine.startMs)
            )
        }
        if (next2Line != null) {
            KtvText(
                text = next2Line.mainText,
                fontSize = 17.sp,
                color = KtvPalette.TextMuted.copy(alpha = 0.36f),
                maxLines = 2,
                textAlign = TextAlign.Center,
                modifier = seekableModifier(next2Line.startMs)
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KaraokeLyricLineBlock(
    line: KaraokeLine,
    positionMs: Long,
    isActive: Boolean,
    showTranslation: Boolean,
    alignEnd: Boolean,
    centered: Boolean = false
) {
    val highlightColor = when (line.duetPart) {
        DuetPart.SECONDARY -> KtvPalette.Rose
        DuetPart.PRIMARY -> KtvPalette.Cyan
        DuetPart.DEFAULT -> KtvPalette.Cyan
    }
    val fontSize: TextUnit = if (isActive) 44.sp else 30.sp
    val baseColor = if (isActive) KtvPalette.TextPrimary.copy(alpha = 0.96f) else KtvPalette.TextSecondary.copy(alpha = 0.56f)
    val horizAlign = when {
        centered -> Alignment.CenterHorizontally
        alignEnd -> Alignment.End
        else -> Alignment.Start
    }

    Column(horizontalAlignment = horizAlign) {
        if (isActive && line.words.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = when {
                    centered -> Arrangement.Center
                    alignEnd -> Arrangement.End
                    else -> Arrangement.Start
                },
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                for (word in line.words) {
                    SweepingWord(
                        word = word,
                        positionMs = positionMs,
                        fontSize = fontSize,
                        baseColor = baseColor,
                        highlightColor = highlightColor
                    )
                }
            }
        } else {
            BasicText(
                text = line.mainText,
                style = TextStyle(
                    color = baseColor,
                    fontSize = fontSize,
                    fontWeight = if (isActive) FontWeight.ExtraBold else FontWeight.SemiBold,
                    textAlign = when {
                        centered -> TextAlign.Center
                        alignEnd -> TextAlign.End
                        else -> TextAlign.Start
                    },
                    shadow = Shadow(
                        color = Color(if (isActive) 0x8F000000 else 0x55000000),
                        offset = Offset(0f, 3f),
                        blurRadius = if (isActive) 10f else 6f
                    )
                )
            )
        }

        if (showTranslation && !line.romanText.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            KtvText(
                text = line.romanText,
                fontSize = if (isActive) 15.sp else 12.5.sp,
                color = KtvPalette.CyanSoft.copy(alpha = if (isActive) 0.88f else 0.44f),
                maxLines = 2
            )
        }

        if (showTranslation && !line.subText.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(5.dp))
            KtvText(
                text = line.subText,
                fontSize = if (isActive) 19.sp else 14.5.sp,
                fontWeight = FontWeight.Medium,
                color = if (isActive) KtvPalette.TextSecondary.copy(alpha = 0.90f) else KtvPalette.TextMuted.copy(alpha = 0.54f),
                maxLines = 2
            )
        }
    }
}

@Composable
private fun SweepingWord(
    word: KaraokeWord,
    positionMs: Long,
    fontSize: TextUnit,
    baseColor: Color,
    highlightColor: Color
) {
    val progress = when {
        positionMs <= word.startMs -> 0f
        positionMs >= word.endMs -> 1f
        else -> ((positionMs - word.startMs).toFloat() / word.durationMs.toFloat()).coerceIn(0f, 1f)
    }

    val textStyle = remember(baseColor, fontSize) {
        TextStyle(
            color = baseColor,
            fontSize = fontSize,
            fontWeight = FontWeight.ExtraBold,
            shadow = Shadow(
                color = Color(0x99000000),
                offset = Offset(0f, 3f),
                blurRadius = 9f
            )
        )
    }
    val highlightStyle = remember(textStyle, highlightColor) {
        textStyle.copy(
            color = highlightColor,
            shadow = Shadow(
                color = highlightColor.copy(alpha = 0.58f),
                offset = Offset(0f, 0f),
                blurRadius = 16f
            )
        )
    }

    Box {
        BasicText(text = word.text, style = textStyle)
        if (progress > 0f) {
            BasicText(
                text = word.text,
                style = highlightStyle,
                modifier = Modifier.drawWithContent {
                    val clipRight = size.width * progress
                    clipRect(left = 0f, top = 0f, right = clipRight, bottom = size.height) {
                        this@drawWithContent.drawContent()
                    }
                }
            )
        }
    }
}

private data class FlatNoteBar(
    val startMs: Long,
    val endMs: Long,
    val midi: Float
)

private fun buildFlatNoteBars(contour: List<Pair<Long, Float>>): List<FlatNoteBar> {
    if (contour.isEmpty()) return emptyList()
    val rawBars = ArrayList<FlatNoteBar>()
    var runStart = contour[0].first
    var runEnd = contour[0].first + 50L
    var curQuant = contour[0].second.roundToInt().toFloat()

    for (i in 1 until contour.size) {
        val (t, m) = contour[i]
        val q = m.roundToInt().toFloat()
        if (t - runEnd <= 100L && abs(q - curQuant) <= 0.5f) {
            runEnd = t + 50L
        } else {
            if (runEnd - runStart >= 90L) {
                rawBars.add(FlatNoteBar(runStart, runEnd, curQuant))
            }
            runStart = t
            runEnd = t + 50L
            curQuant = q
        }
    }
    if (runEnd - runStart >= 90L || rawBars.isEmpty()) {
        rawBars.add(FlatNoteBar(runStart, runEnd, curQuant))
    }

    val merged = ArrayList<FlatNoteBar>(rawBars.size)
    for (b in rawBars) {
        val last = merged.lastOrNull()
        if (last != null && abs(last.midi - b.midi) <= 0.5f && b.startMs - last.endMs <= 110L) {
            merged[merged.lastIndex] = last.copy(endMs = b.endMs)
        } else {
            merged.add(b)
        }
    }
    return merged
}

@Composable
private fun PitchRibbonHud(
    scoringState: LiveScoringState,
    currentTimeMs: Long,
    referenceContour: List<Pair<Long, Float>>
) {
    val pts = scoringState.ribbonPoints
    val noteBars = remember(referenceContour) { buildFlatNoteBars(referenceContour) }

    val targetCenter = remember(noteBars, pts) {
        val midis = if (noteBars.isNotEmpty()) {
            noteBars.map { it.midi }
        } else {
            pts.mapNotNull { it.targetMidi ?: it.userMidi }
        }
        if (midis.isEmpty()) 60f
        else midis.average().toFloat().coerceIn(48f, 74f)
    }
    val smoothCenter by animateFloatAsState(
        targetValue = targetCenter,
        animationSpec = tween(durationMillis = 320)
    )

    val liveTargetMidi = scoringState.targetMidi
    val liveRawUserMidi = scoringState.detectedMidi?.let { raw ->
        liveTargetMidi?.let { tm -> YinPitchDetector.foldToNearestOctave(raw, tm) } ?: raw
    }
    val smoothCursorMidi by animateFloatAsState(
        targetValue = liveRawUserMidi ?: liveTargetMidi ?: smoothCenter,
        animationSpec = tween(durationMillis = 70)
    )

    val liveRank = when {
        scoringState.totalScore >= 95 -> "SSS"
        scoringState.totalScore >= 90 -> "SS"
        scoringState.totalScore >= 82 -> "S"
        scoringState.totalScore >= 70 -> "A"
        scoringState.totalScore >= 55 -> "B"
        else -> "C"
    }

    val hudShape = RoundedCornerShape(KtvRadius.Lg)
    Row(
        modifier = Modifier
            .fillMaxWidth(0.92f)
            .clip(hudShape)
            .background(KtvPalette.GlassSurface)
            .border(1.dp, KtvPalette.BorderSubtle, hudShape)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Left: Score, metallic rank badge & combo pill
        Column(
            modifier = Modifier.width(124.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(verticalAlignment = Alignment.Bottom) {
                    KtvText(
                        text = "${scoringState.totalScore}",
                        fontSize = 24.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = KtvPalette.Gold
                    )
                    Spacer(modifier = Modifier.width(2.dp))
                    KtvText(
                        text = "分",
                        fontSize = 11.sp,
                        color = KtvPalette.TextMuted,
                        modifier = Modifier.padding(bottom = 3.dp)
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(KtvRadius.Xs))
                        .background(
                            Brush.linearGradient(
                                if (scoringState.totalScore >= 82) {
                                    listOf(KtvPalette.Gold, KtvPalette.Amber)
                                } else {
                                    listOf(Color(0xFF334155), Color(0xFF475569))
                                }
                            )
                        )
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    KtvText(
                        text = liveRank,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = if (scoringState.totalScore >= 82) Color(0xFF0A0D16) else KtvPalette.TextPrimary
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (scoringState.combo >= 2) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(KtvRadius.Pill))
                            .background(KtvPalette.Cyan.copy(alpha = 0.16f))
                            .border(1.dp, KtvPalette.Cyan.copy(alpha = 0.38f), RoundedCornerShape(KtvRadius.Pill))
                            .padding(horizontal = 6.dp, vertical = 1.dp)
                    ) {
                        KtvText(
                            text = "x${scoringState.combo}",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = KtvPalette.CyanSoft
                        )
                    }
                }
                val gradeText = scoringState.lastPhraseGrade?.label
                    ?: if (scoringState.hasReferenceMelody) "人声准轨" else "节奏活度"
                val gradeColor = when (scoringState.lastPhraseGrade) {
                    PhraseGrade.PERFECT -> KtvPalette.Gold
                    PhraseGrade.GREAT -> KtvPalette.Mint
                    PhraseGrade.GOOD -> KtvPalette.CyanSoft
                    else -> KtvPalette.TextSecondary
                }
                KtvText(
                    text = gradeText,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = gradeColor
                )
            }
        }

        // Center: 5-line pitch staff with Gold-Mint hit pills and luminous playhead beam
        val staffShape = remember { RoundedCornerShape(KtvRadius.Md) }
        val wakePath = remember { Path() }
        val playheadBrush = remember {
            Brush.verticalGradient(listOf(Color.Transparent, Color(0xB8FFFFFF), Color.Transparent))
        }
        val pillHitColors = remember { listOf(KtvPalette.Mint, KtvPalette.Gold) }
        val wakeColors = remember { listOf(Color.Transparent, KtvPalette.Gold.copy(alpha = 0.7f)) }
        Canvas(
            modifier = Modifier
                .weight(1f)
                .height(72.dp)
                .clip(staffShape)
                .background(KtvPalette.TrackSurface)
                .border(1.dp, KtvPalette.BorderHairline, staffShape)
        ) {
            val w = size.width
            val h = size.height
            val pastMs = 1200f
            val futureMs = 2800f
            val totalWindowMs = pastMs + futureMs
            val nowX = w * (pastMs / totalWindowMs)
            val startMs = currentTimeMs - pastMs
            val minMidi = smoothCenter - 6.5f
            val maxMidi = smoothCenter + 6.5f
            val borderStroke = Stroke(width = 1.dp.toPx())
            val wakeStroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)

            fun mapX(tMs: Long): Float = ((tMs - startMs) / totalWindowMs) * w
            fun mapY(midi: Float): Float {
                val norm = ((midi - minMidi) / (maxMidi - minMidi)).coerceIn(0.14f, 0.86f)
                return h * (1f - norm)
            }

            // Crisp 5-line staff
            for (row in 0..4) {
                val y = h * (0.16f + row * 0.17f)
                drawLine(
                    color = if (row == 2) KtvPalette.Cyan.copy(alpha = 0.14f) else Color(0x0DFFFFFF),
                    start = Offset(0f, y),
                    end = Offset(w, y),
                    strokeWidth = 1.dp.toPx()
                )
            }

            val pillH = 5.5.dp.toPx()
            val gapInset = 2.5.dp.toPx()
            val pillRadius = CornerRadius(pillH / 2f, pillH / 2f)

            for (bar in noteBars) {
                val rawLeft = mapX(bar.startMs)
                val rawRight = mapX(bar.endMs)
                if (rawRight < -4f || rawLeft > w + 4f) continue
                val inset = if (rawRight - rawLeft > gapInset * 3.5f) gapInset else 0f
                val left = (rawLeft + inset).coerceAtLeast(0f)
                val right = (rawRight - inset).coerceAtMost(w)
                val barW = (right - left).coerceAtLeast(pillH)
                val cy = mapY(bar.midi)
                val top = cy - pillH / 2f

                drawRoundRect(
                    color = Color(0x3094A3B8),
                    topLeft = Offset(left, top),
                    size = Size(barW, pillH),
                    cornerRadius = pillRadius
                )
                drawRoundRect(
                    color = Color(0x52CBD5E1),
                    topLeft = Offset(left, top),
                    size = Size(barW, pillH),
                    cornerRadius = pillRadius,
                    style = borderStroke
                )

                if (left < nowX) {
                    val litRight = minOf(right, nowX)
                    val litW = (litRight - left).coerceAtLeast(0f)
                    if (litW > 1f) {
                        val hitAny = pts.any {
                            it.positionMs in (bar.startMs - 50L)..(bar.endMs + 50L) && it.accurate
                        }
                        if (hitAny) {
                            drawRoundRect(
                                brush = Brush.horizontalGradient(
                                    colors = pillHitColors,
                                    startX = left,
                                    endX = left + litW
                                ),
                                topLeft = Offset(left, top),
                                size = Size(litW, pillH),
                                cornerRadius = pillRadius
                            )
                        }
                    }
                }
            }

            wakePath.reset()
            var hasWake = false
            for (pt in pts) {
                val uMidi = pt.userMidi ?: continue
                if (pt.positionMs < currentTimeMs - 650L || pt.positionMs > currentTimeMs) continue
                val x = mapX(pt.positionMs)
                val y = mapY(uMidi)
                if (!hasWake) {
                    wakePath.moveTo(x, y)
                    hasWake = true
                } else {
                    wakePath.lineTo(x, y)
                }
            }
            if (hasWake) {
                drawPath(
                    path = wakePath,
                    brush = Brush.horizontalGradient(
                        colors = wakeColors,
                        startX = mapX(currentTimeMs - 650L),
                        endX = nowX
                    ),
                    style = wakeStroke
                )
            }

            // Luminous playhead beam
            drawLine(
                brush = playheadBrush,
                start = Offset(nowX, 0f),
                end = Offset(nowX, h),
                strokeWidth = 1.5.dp.toPx()
            )

            if (scoringState.isSinging) {
                val cy = mapY(smoothCursorMidi)
                val onPitch = scoringState.semitoneDeviation?.let { abs(it) <= 1.25f } == true
                val dotColor = if (onPitch) KtvPalette.Gold else KtvPalette.Cyan
                drawCircle(color = dotColor.copy(alpha = 0.28f), radius = 9.dp.toPx(), center = Offset(nowX, cy))
                drawCircle(color = dotColor, radius = 4.5.dp.toPx(), center = Offset(nowX, cy))
                drawCircle(color = Color.White, radius = 2.dp.toPx(), center = Offset(nowX, cy))
            }
        }

        // Right: Accuracy status & thin gradient mic meter
        Column(
            horizontalAlignment = Alignment.End,
            modifier = Modifier.width(86.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val dev = scoringState.semitoneDeviation
            val pitchLabel = when {
                !scoringState.isSinging -> "待唱"
                dev == null -> "已收音"
                abs(dev) <= 1.0f -> "音准完美"
                dev > 1.0f -> "偏高 +${"%.1f".format(dev)}"
                else -> "偏低 ${"%.1f".format(dev)}"
            }
            KtvText(
                text = pitchLabel,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                color = when {
                    !scoringState.isSinging -> KtvPalette.TextMuted
                    dev == null || abs(dev) <= 1.0f -> KtvPalette.Mint
                    else -> KtvPalette.RoseLight
                }
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(KtvRadius.Pill))
                    .background(Color(0x26FFFFFF))
            ) {
                val frac = (scoringState.micRms * 5.5f).coerceIn(0f, 1f)
                if (frac > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(frac)
                            .height(4.dp)
                            .background(
                                Brush.horizontalGradient(
                                    listOf(KtvPalette.Mint, KtvPalette.Cyan, KtvPalette.Gold)
                                )
                            )
                    )
                }
            }
        }
    }
}
