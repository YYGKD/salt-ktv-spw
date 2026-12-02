package com.saltktv.spw.ktv.ui.stage

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.saltktv.spw.ktv.KtvEngine
import com.saltktv.spw.ktv.KtvUiState
import com.saltktv.spw.ktv.audio.AccompanimentMode
import com.saltktv.spw.ktv.scoring.LiveScoringState
import com.saltktv.spw.ktv.ui.design.KtvFaderSlider
import com.saltktv.spw.ktv.ui.design.KtvIconButton
import com.saltktv.spw.ktv.ui.design.KtvIconType
import com.saltktv.spw.ktv.ui.design.KtvPalette
import com.saltktv.spw.ktv.ui.design.KtvPitchStepper
import com.saltktv.spw.ktv.ui.design.KtvRadius
import com.saltktv.spw.ktv.ui.design.KtvSegmentedControl
import com.saltktv.spw.ktv.ui.design.KtvStatusPill
import com.saltktv.spw.ktv.ui.design.KtvText
import com.saltktv.spw.ktv.ui.design.KtvTooltip
import com.saltktv.spw.ktv.ui.design.KtvVectorIcon
import com.saltktv.spw.ktv.ui.design.formatDurationMs

/**
 * Floating 4-stem mixer popover rendered above the control deck.
 * Consumes internal clicks so an outer click-outside scrim can dismiss it cleanly.
 */
@Composable
fun StageMixerPopover(
    engine: KtvEngine,
    uiState: KtvUiState,
    scoringState: LiveScoringState,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(KtvRadius.Lg)
    val consumeInteraction = remember { MutableInteractionSource() }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 560.dp)
            .clip(shape)
            .background(KtvPalette.GlassSurfaceElevated)
            .border(1.dp, KtvPalette.BorderSubtle, shape)
            .clickable(interactionSource = consumeInteraction, indication = null) {}
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                KtvVectorIcon(icon = KtvIconType.Sliders, tint = KtvPalette.Gold, size = 14.dp)
                KtvText(
                    text = "四轨实时调音台",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = KtvPalette.TextPrimary
                )
                if (scoringState.monitorEnabled) {
                    KtvStatusPill(text = "耳返已开", accent = KtvPalette.Violet)
                }
            }
            KtvIconButton(
                onClick = onClose,
                icon = KtvIconType.Close,
                height = 24.dp,
                tooltip = "收起混音台 (Esc)"
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            KtvFaderSlider(
                label = "主音量",
                value = uiState.masterVolume,
                minValue = 0f,
                maxValue = 1.5f,
                accent = KtvPalette.Gold,
                onValueChange = { engine.setMasterVolume(it) },
                modifier = Modifier.weight(1f)
            )
            KtvFaderSlider(
                label = "伴奏",
                value = uiState.accompanimentVolume,
                minValue = 0f,
                maxValue = 1.5f,
                accent = KtvPalette.Cyan,
                onValueChange = { engine.setAccompanimentVolume(it) },
                modifier = Modifier.weight(1f)
            )
            KtvFaderSlider(
                label = "原唱人声",
                value = uiState.vocalVolume,
                minValue = 0f,
                maxValue = 1.5f,
                accent = KtvPalette.Rose,
                onValueChange = { engine.setVocalVolume(it) },
                modifier = Modifier.weight(1f)
            )
            KtvFaderSlider(
                label = if (scoringState.monitorEnabled) "麦耳返" else "麦耳返(关)",
                value = scoringState.monitorVolume,
                minValue = 0f,
                maxValue = 1.0f,
                accent = if (scoringState.monitorEnabled) KtvPalette.Violet else KtvPalette.TextMuted,
                onValueChange = { engine.scorer.setMonitorVolume(it) },
                modifier = Modifier.weight(1f)
            )
        }
    }
}

/**
 * Compact single-row stage control deck with a seekable progress bar on top
 * and transport, vocal mode, pitch stepper, mic/monitor, mixer & tuning actions below.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StageControlDeck(
    engine: KtvEngine,
    uiState: KtvUiState,
    scoringState: LiveScoringState,
    liveTimeMsProvider: () -> Long,
    showMixerPopover: Boolean,
    onToggleMixerPopover: () -> Unit,
    onOpenTuning: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(KtvPalette.GlassSurface)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(KtvPalette.BorderHairline)
        )

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 10.dp)
        ) {
            val compactDeck = maxWidth < 680.dp
            val groupSpacing = if (compactDeck) 6.dp else 10.dp

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                StageProgressRow(
                    durationMs = uiState.durationMs,
                    liveTimeMsProvider = liveTimeMsProvider,
                    onSeek = { engine.seekTo(it) }
                )

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Left: Transport controls
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(groupSpacing),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        KtvIconButton(
                            onClick = { engine.replayCurrent() },
                            icon = KtvIconType.Replay,
                            tooltip = "重唱本曲"
                        )
                        PlayPauseFab(
                            isPlaying = uiState.isPlaying,
                            onClick = { engine.togglePlayPause() }
                        )
                        KtvIconButton(
                            onClick = { engine.nextSong() },
                            icon = KtvIconType.SkipNext,
                            tooltip = "切歌（下一首）"
                        )
                    }

                    // Center: Vocal mode segmented control + unified pitch stepper
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(groupSpacing),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val vocalIndex = when {
                            uiState.vocalVolume <= 0.05f -> 0
                            uiState.vocalVolume <= 0.55f -> 1
                            else -> 2
                        }
                        KtvSegmentedControl(
                            items = listOf("伴奏", "导唱", "原唱"),
                            selectedIndex = vocalIndex,
                            onSelect = { idx ->
                                when (idx) {
                                    0 -> engine.setAccompanimentMode(
                                        if (uiState.hasPairedInstrumental) {
                                            AccompanimentMode.PAIRED_INSTRUMENTAL
                                        } else {
                                            AccompanimentMode.AI_SEPARATED
                                        }
                                    )
                                    1 -> engine.applyVocalPreset(1.0f, 0.25f, "已切换：轻声导唱")
                                    else -> engine.setAccompanimentMode(AccompanimentMode.ORIGINAL)
                                }
                            },
                            accent = KtvPalette.Cyan,
                            accentOverrides = mapOf(
                                0 to KtvPalette.Cyan,
                                1 to KtvPalette.Violet,
                                2 to KtvPalette.Rose
                            )
                        )

                        KtvPitchStepper(
                            semitones = uiState.pitchSemitones,
                            onDecrease = { engine.shiftPitch(-1f) },
                            onReset = { engine.setPitchSemitones(0f) },
                            onIncrease = { engine.shiftPitch(1f) }
                        )
                    }

                    // Right: Mic scoring, ear-return monitor, mixer popover, settings
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(groupSpacing),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        KtvIconButton(
                            onClick = { engine.scorer.setEnabled(!scoringState.enabled) },
                            icon = KtvIconType.Mic,
                            label = if (scoringState.enabled) "${scoringState.totalScore}分" else "开麦",
                            active = scoringState.enabled,
                            accent = KtvPalette.Mint,
                            tooltip = if (scoringState.enabled) "关闭麦克风打分" else "开启麦克风打分"
                        )
                        KtvIconButton(
                            onClick = { engine.scorer.setMonitorEnabled(!scoringState.monitorEnabled) },
                            icon = KtvIconType.Headphones,
                            label = "耳返",
                            active = scoringState.monitorEnabled,
                            accent = KtvPalette.Violet,
                            tooltip = if (scoringState.monitorEnabled) "关闭人声耳返监听" else "开启 WASAPI 低延迟人声耳返"
                        )
                        KtvIconButton(
                            onClick = onToggleMixerPopover,
                            icon = KtvIconType.Sliders,
                            label = if (compactDeck) null else "混音",
                            active = showMixerPopover,
                            accent = KtvPalette.Gold,
                            tooltip = if (showMixerPopover) "收起四轨混音台" else "展开四轨混音台"
                        )
                        KtvIconButton(
                            onClick = onOpenTuning,
                            icon = KtvIconType.Settings,
                            tooltip = "音效、输出设备与麦克风设置"
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StageProgressRow(
    durationMs: Long,
    liveTimeMsProvider: () -> Long,
    onSeek: (Long) -> Unit
) {
    val safeDuration = durationMs.coerceAtLeast(1L)
    val latestDuration by rememberUpdatedState(safeDuration)
    val latestOnSeek by rememberUpdatedState(onSeek)
    var dragFraction by remember(durationMs) { mutableStateOf<Float?>(null) }

    // Only recompose the timestamp text when the displayed whole second changes (1fps instead of 60fps).
    val displayedTimeText by remember(safeDuration, liveTimeMsProvider) {
        derivedStateOf {
            val ms = dragFraction?.let { (it * safeDuration).toLong() } ?: liveTimeMsProvider()
            formatDurationMs(ms)
        }
    }
    val progressBrush = remember {
        Brush.horizontalGradient(listOf(KtvPalette.Cyan, KtvPalette.Rose))
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        KtvText(
            text = displayedTimeText,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            color = KtvPalette.TextSecondary,
            modifier = Modifier.width(42.dp)
        )

        Canvas(
            modifier = Modifier
                .weight(1f)
                .height(18.dp)
                .pointerHoverIcon(PointerIcon.Hand)
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        val ratio = (offset.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                        latestOnSeek((ratio * latestDuration).toLong())
                    }
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            dragFraction = (offset.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                        },
                        onDragEnd = {
                            dragFraction?.let { ratio ->
                                latestOnSeek((ratio * latestDuration).toLong())
                            }
                            dragFraction = null
                        },
                        onDragCancel = {
                            dragFraction = null
                        },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            dragFraction = (change.position.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                        }
                    )
                }
        ) {
            val fraction = dragFraction ?: (liveTimeMsProvider().toFloat() / latestDuration.toFloat()).coerceIn(0f, 1f)
            val trackH = 4.dp.toPx()
            val cy = size.height / 2f
            val r = trackH / 2f

            drawRoundRect(
                color = Color(0x26FFFFFF),
                topLeft = Offset(0f, cy - r),
                size = Size(size.width, trackH),
                cornerRadius = CornerRadius(r, r)
            )

            val fillW = (size.width * fraction).coerceAtLeast(0f)
            if (fillW > 0f) {
                drawRoundRect(
                    brush = progressBrush,
                    topLeft = Offset(0f, cy - r),
                    size = Size(fillW, trackH),
                    cornerRadius = CornerRadius(r, r)
                )
            }

            val thumbR = if (dragFraction != null) 6.dp.toPx() else 5.dp.toPx()
            val thumbX = fillW.coerceIn(thumbR, (size.width - thumbR).coerceAtLeast(thumbR))
            drawCircle(
                color = KtvPalette.Rose.copy(alpha = 0.34f),
                radius = thumbR + 3.5.dp.toPx(),
                center = Offset(thumbX, cy)
            )
            drawCircle(
                color = Color.White,
                radius = thumbR,
                center = Offset(thumbX, cy)
            )
        }

        KtvText(
            text = formatDurationMs(durationMs),
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            color = KtvPalette.TextMuted,
            modifier = Modifier.width(42.dp)
        )
    }
}

@Composable
private fun PlayPauseFab(
    isPlaying: Boolean,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()

    KtvTooltip(text = if (isPlaying) "暂停播放 (Space)" else "开始播放 (Space)") {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(
                    Brush.linearGradient(
                        listOf(
                            KtvPalette.Rose.copy(alpha = if (hovered) 1f else 0.94f),
                            KtvPalette.RoseLight.copy(alpha = if (hovered) 1f else 0.90f)
                        )
                    )
                )
                .border(
                    width = 1.dp,
                    color = Color(0x4DFFFFFF),
                    shape = CircleShape
                )
                .hoverable(interactionSource)
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable(interactionSource = interactionSource, indication = null, onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            KtvVectorIcon(
                icon = if (isPlaying) KtvIconType.Pause else KtvIconType.Play,
                tint = Color.White,
                size = 16.dp
            )
        }
    }
}
