package com.saltktv.spw.ktv.ui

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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.saltktv.spw.ktv.KtvEngine
import com.saltktv.spw.ktv.KtvUiState
import com.saltktv.spw.ktv.audio.AccompanimentMode
import com.saltktv.spw.ktv.audio.PreseparationState
import com.saltktv.spw.ktv.audio.RecordedTake
import com.saltktv.spw.ktv.library.SongScoreSummary
import com.saltktv.spw.ktv.remote.LanKtvServer
import com.saltktv.spw.ktv.remote.LanServerState
import com.saltktv.spw.ktv.remote.QrCodeGenerator
import com.saltktv.spw.ktv.scoring.LiveScoringState
import com.saltktv.spw.ktv.ui.design.KtvActionButton
import com.saltktv.spw.ktv.ui.design.KtvFaderSlider
import com.saltktv.spw.ktv.ui.design.KtvIconButton
import com.saltktv.spw.ktv.ui.design.KtvIconType
import com.saltktv.spw.ktv.ui.design.KtvPalette
import com.saltktv.spw.ktv.ui.design.KtvRadius
import com.saltktv.spw.ktv.ui.design.KtvSectionCard
import com.saltktv.spw.ktv.ui.design.KtvSegmentedControl
import com.saltktv.spw.ktv.ui.design.KtvStatusPill
import com.saltktv.spw.ktv.ui.design.KtvText
import com.saltktv.spw.ktv.ui.design.KtvToggleSwitch
import com.saltktv.spw.ktv.ui.design.KtvVectorIcon
import com.saltktv.spw.ktv.ui.design.formatDurationMs
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
fun ScoreSummaryModal(
    trackTitle: String,
    summary: SongScoreSummary,
    hasQueueNext: Boolean,
    lastRecording: RecordedTake?,
    isPreviewPlaying: Boolean,
    previewPositionMs: Long,
    previewDurationMs: Long,
    recordingSaveMessage: String?,
    onTogglePreview: () -> Unit,
    onSeekPreview: (Long) -> Unit,
    onSaveRecording: () -> Unit,
    onReplay: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
    autoAdvanceRemainingSec: Int? = null,
    onCancelAutoAdvance: (() -> Unit)? = null
) {
    ModalBackdrop(onClose = onClose) {
        val cardShape = RoundedCornerShape(KtvRadius.Xl)
        Column(
            modifier = Modifier
                .width(460.dp)
                .clip(cardShape)
                .background(
                    Brush.verticalGradient(
                        listOf(KtvPalette.ModalSurfaceTop, KtvPalette.ModalSurfaceBottom)
                    )
                )
                .drawBehind {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                KtvPalette.Gold.copy(alpha = 0.16f),
                                KtvPalette.Rose.copy(alpha = 0.05f),
                                Color.Transparent
                            ),
                            center = Offset(size.width * 0.86f, size.height * 0.12f),
                            radius = size.width * 0.62f
                        ),
                        center = Offset(size.width * 0.86f, size.height * 0.12f),
                        radius = size.width * 0.62f
                    )
                }
                .border(1.dp, KtvPalette.Gold.copy(alpha = 0.35f), cardShape)
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            KtvText(
                text = "本曲演唱成绩单",
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = KtvPalette.Gold,
                letterSpacing = 1.2.sp
            )
            Spacer(modifier = Modifier.height(6.dp))
            KtvText(
                text = trackTitle,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                color = KtvPalette.TextPrimary,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(18.dp))

            // Hero Rank Emblem + Final Score
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                val emblemShape = RoundedCornerShape(KtvRadius.Lg)
                Box(
                    modifier = Modifier
                        .size(76.dp)
                        .clip(emblemShape)
                        .background(
                            Brush.linearGradient(
                                listOf(KtvPalette.Gold, KtvPalette.Amber, KtvPalette.Rose)
                            )
                        )
                        .border(1.dp, Color.White.copy(alpha = 0.30f), emblemShape),
                    contentAlignment = Alignment.Center
                ) {
                    KtvText(
                        text = summary.rank,
                        fontSize = if (summary.rank.length >= 3) 24.sp else 30.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = KtvPalette.CanvasBase
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        KtvText(
                            text = "${summary.finalScore}",
                            fontSize = 44.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = KtvPalette.Gold
                        )
                        KtvText(
                            text = "分",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = KtvPalette.TextSecondary,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                    }
                    KtvText(
                        text = "共完成 ${summary.gradedLines} 句有效乐句评定",
                        fontSize = 11.5.sp,
                        color = KtvPalette.TextMuted
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // 3 Equal-Width Metric Stat Boxes
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ScoreMetricStatBox(
                    label = "音准命中",
                    value = "${summary.pitchAccuracyPercent}%",
                    accent = KtvPalette.Mint,
                    modifier = Modifier.weight(1f)
                )
                ScoreMetricStatBox(
                    label = "节奏活度",
                    value = "${summary.rhythmActivityPercent}%",
                    accent = KtvPalette.Cyan,
                    modifier = Modifier.weight(1f)
                )
                ScoreMetricStatBox(
                    label = "最高连击",
                    value = "x${summary.bestCombo}",
                    accent = KtvPalette.Gold,
                    modifier = Modifier.weight(1f)
                )
            }

            // Recorded Take Preview & Waveform Scrub Bar
            if (lastRecording != null) {
                Spacer(modifier = Modifier.height(14.dp))
                val durDisplay = if (previewDurationMs > 0L) previewDurationMs else lastRecording.durationMs
                val total = durDisplay.coerceAtLeast(1L)
                val latestTotal by rememberUpdatedState(total)
                val latestOnSeekPreview by rememberUpdatedState(onSeekPreview)
                var dragFraction by remember(lastRecording.file) { mutableStateOf<Float?>(null) }

                val clampedPos = dragFraction?.let { (it * total).toLong() }
                    ?: previewPositionMs.coerceIn(0L, total)
                val frac = dragFraction ?: (clampedPos.toFloat() / total.toFloat()).coerceIn(0f, 1f)

                val waveformBars = remember(lastRecording.trackTitle, lastRecording.durationMs) {
                    val count = 36
                    val seed = lastRecording.trackTitle.hashCode() xor lastRecording.durationMs.toInt()
                    FloatArray(count) { i ->
                        val phase = i.toFloat() / (count - 1).toFloat()
                        val envelope = sin(phase * PI).toFloat() * 0.55f + 0.45f
                        val waveA = abs(sin(i * 0.67 + (seed and 0xFF) * 0.05))
                        val waveB = abs(cos(i * 1.31 + ((seed shr 8) and 0xFF) * 0.07))
                        ((0.28 + 0.44 * waveA + 0.28 * waveB).toFloat() * envelope).coerceIn(0.22f, 1.0f)
                    }
                }
                val activeWaveBrush = remember {
                    Brush.horizontalGradient(listOf(KtvPalette.Mint, KtvPalette.Cyan))
                }

                KtvSectionCard(
                    paddingHorizontal = 13.dp,
                    paddingVertical = 11.dp
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            KtvVectorIcon(
                                icon = KtvIconType.Mic,
                                tint = KtvPalette.Cyan,
                                size = 13.dp
                            )
                            KtvText(
                                text = "本曲混音录音回放",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = KtvPalette.TextPrimary
                            )
                        }
                        KtvText(
                            text = "${formatDurationMs(clampedPos)} / ${formatDurationMs(durDisplay)}",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = KtvPalette.CyanSoft
                        )
                    }

                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(34.dp)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .pointerInput(lastRecording.file) {
                                detectTapGestures { offset ->
                                    val ratio = (offset.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                                    latestOnSeekPreview((ratio * latestTotal).toLong())
                                }
                            }
                            .pointerInput(lastRecording.file) {
                                detectHorizontalDragGestures(
                                    onDragStart = { start ->
                                        dragFraction = (start.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                                    },
                                    onDragEnd = {
                                        dragFraction?.let { ratio ->
                                            latestOnSeekPreview((ratio * latestTotal).toLong())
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
                        val barCount = waveformBars.size
                        val gap = 3.dp.toPx()
                        val barW = ((size.width - gap * (barCount - 1)) / barCount).coerceAtLeast(2f)
                        val cy = size.height / 2f

                        for (i in 0 until barCount) {
                            val x = i * (barW + gap)
                            val barCenterFrac = (x + barW * 0.5f) / size.width.coerceAtLeast(1f)
                            val barH = (size.height * 0.82f * waveformBars[i]).coerceAtLeast(4.dp.toPx())
                            val topLeft = Offset(x, cy - barH / 2f)
                            val barSize = Size(barW, barH)
                            val cr = CornerRadius(barW / 2f, barW / 2f)

                            if (barCenterFrac <= frac) {
                                drawRoundRect(
                                    brush = activeWaveBrush,
                                    topLeft = topLeft,
                                    size = barSize,
                                    cornerRadius = cr
                                )
                            } else {
                                drawRoundRect(
                                    color = Color(0x28FFFFFF),
                                    topLeft = topLeft,
                                    size = barSize,
                                    cornerRadius = cr
                                )
                            }
                        }

                        if (frac > 0f || isPreviewPlaying) {
                            val headW = 2.dp.toPx()
                            val headX = (frac * size.width).coerceIn(
                                headW / 2f,
                                (size.width - headW / 2f).coerceAtLeast(headW / 2f)
                            )
                            val headH = size.height * 0.92f
                            drawRoundRect(
                                color = Color.White.copy(alpha = 0.92f),
                                topLeft = Offset(headX - headW / 2f, cy - headH / 2f),
                                size = Size(headW, headH),
                                cornerRadius = CornerRadius(headW / 2f, headW / 2f)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        KtvActionButton(
                            label = if (isPreviewPlaying) "暂停试听" else if (clampedPos > 0L) "继续试听" else "试听录音",
                            icon = if (isPreviewPlaying) KtvIconType.Pause else KtvIconType.Play,
                            active = isPreviewPlaying,
                            accent = KtvPalette.Mint,
                            onClick = onTogglePreview,
                            modifier = Modifier.weight(1f)
                        )
                        KtvActionButton(
                            label = "导出 WAV",
                            icon = KtvIconType.Save,
                            active = true,
                            accent = KtvPalette.Cyan,
                            onClick = onSaveRecording,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    if (recordingSaveMessage != null) {
                        KtvText(
                            text = recordingSaveMessage,
                            fontSize = 11.sp,
                            color = KtvPalette.Gold,
                            maxLines = 2
                        )
                    }
                }
            }

            if (autoAdvanceRemainingSec != null && hasQueueNext) {
                Spacer(modifier = Modifier.height(14.dp))
                val bannerShape = RoundedCornerShape(KtvRadius.Md)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(bannerShape)
                        .background(KtvPalette.Rose.copy(alpha = 0.12f))
                        .border(1.dp, KtvPalette.Rose.copy(alpha = 0.30f), bannerShape)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    KtvText(
                        text = "${autoAdvanceRemainingSec} 秒后自动切至下一首",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = KtvPalette.RoseLight
                    )
                    if (onCancelAutoAdvance != null) {
                        KtvActionButton(
                            label = "取消自动切歌",
                            compact = true,
                            onClick = onCancelAutoAdvance
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Bottom CTA Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                KtvActionButton(
                    label = "重唱本曲",
                    icon = KtvIconType.Replay,
                    onClick = onReplay,
                    modifier = Modifier.weight(1f)
                )
                KtvActionButton(
                    label = "下一首",
                    icon = KtvIconType.SkipNext,
                    primary = hasQueueNext,
                    accent = KtvPalette.Rose,
                    onClick = onNext,
                    modifier = Modifier.weight(1.1f)
                )
                KtvActionButton(
                    label = "关闭",
                    onClick = onClose,
                    modifier = Modifier.weight(0.85f)
                )
            }
        }
    }
}

@Composable
private fun ScoreMetricStatBox(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    val boxShape = RoundedCornerShape(KtvRadius.Md)
    Column(
        modifier = modifier
            .clip(boxShape)
            .background(KtvPalette.GlassSurfaceSubtle)
            .border(1.dp, accent.copy(alpha = 0.24f), boxShape)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        KtvText(
            text = value,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            color = accent
        )
        KtvText(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = KtvPalette.TextMuted
        )
    }
}

@Composable
fun QrRemoteModal(
    serverState: LanServerState,
    lanServer: LanKtvServer,
    onClose: () -> Unit
) {
    ModalBackdrop(onClose = onClose) {
        val cardShape = RoundedCornerShape(KtvRadius.Xl)
        Column(
            modifier = Modifier
                .width(420.dp)
                .clip(cardShape)
                .background(
                    Brush.verticalGradient(
                        listOf(KtvPalette.ModalSurfaceTop, KtvPalette.ModalSurfaceBottom)
                    )
                )
                .border(1.dp, KtvPalette.BorderSubtle, cardShape)
                .padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    KtvVectorIcon(
                        icon = KtvIconType.QrCode,
                        tint = KtvPalette.Cyan,
                        size = 16.dp
                    )
                    KtvText(
                        text = "局域网扫码点歌 · 遥控",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = KtvPalette.TextPrimary
                    )
                    if (serverState.running) {
                        KtvStatusPill(text = "运行中", accent = KtvPalette.Mint)
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (serverState.running) {
                        KtvIconButton(
                            onClick = { lanServer.refreshLanUrls() },
                            icon = KtvIconType.Refresh,
                            height = 28.dp,
                            tooltip = "刷新局域网网卡地址"
                        )
                    }
                    KtvIconButton(
                        onClick = onClose,
                        icon = KtvIconType.Close,
                        height = 28.dp,
                        tooltip = "关闭 (Esc)"
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            val urls = remember(serverState.lanUrls, serverState.port) {
                serverState.lanUrls.ifEmpty { listOf("http://127.0.0.1:${serverState.port}/") }
            }
            var selectedUrl by remember(urls) { mutableStateOf(urls.first()) }
            val activeUrl = if (selectedUrl in urls) selectedUrl else urls.first()

            if (serverState.running) {
                val qr = remember(activeUrl) { QrCodeGenerator.encode(activeUrl) }
                if (qr != null) {
                    val qrFrameShape = RoundedCornerShape(14.dp)
                    Box(
                        modifier = Modifier
                            .size(210.dp)
                            .clip(qrFrameShape)
                            .background(Color.White)
                            .padding(12.dp)
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val cellW = size.width / qr.size
                            val cellH = size.height / qr.size
                            for (y in 0 until qr.size) {
                                for (x in 0 until qr.size) {
                                    if (qr.isDark(x, y)) {
                                        drawRect(
                                            color = KtvPalette.CanvasBase,
                                            topLeft = Offset(x * cellW, y * cellH),
                                            size = Size(cellW + 0.4f, cellH + 0.4f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                KtvText(
                    text = if (urls.size > 1) "手机连接同一 Wi-Fi 后扫码（点击下方地址可切换网卡二维码）"
                    else "手机与电脑连接同一 Wi-Fi 后扫码即可点歌与调音",
                    fontSize = 12.sp,
                    color = KtvPalette.TextSecondary,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(10.dp))
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    urls.forEach { url ->
                        val isSelected = url == activeUrl
                        val urlPillShape = RoundedCornerShape(KtvRadius.Pill)
                        val pillInteraction = remember(url) { MutableInteractionSource() }
                        Box(
                            modifier = Modifier
                                .clip(urlPillShape)
                                .background(
                                    if (isSelected) KtvPalette.Cyan.copy(alpha = 0.22f)
                                    else KtvPalette.ControlSurface
                                )
                                .border(
                                    1.dp,
                                    if (isSelected) KtvPalette.Cyan.copy(alpha = 0.55f) else KtvPalette.BorderHairline,
                                    urlPillShape
                                )
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable(interactionSource = pillInteraction, indication = null) {
                                    selectedUrl = url
                                }
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            KtvText(
                                text = if (isSelected && urls.size > 1) "✓ $url" else url,
                                fontSize = 12.sp,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (isSelected) KtvPalette.Cyan else KtvPalette.TextSecondary
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
                KtvActionButton(
                    label = "停止局域网服务",
                    icon = KtvIconType.Stop,
                    active = true,
                    accent = KtvPalette.Danger,
                    onClick = { lanServer.stop() },
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                KtvSectionCard(
                    paddingHorizontal = 14.dp,
                    paddingVertical = 14.dp
                ) {
                    KtvText(
                        text = serverState.errorMessage
                            ?: "局域网点歌服务当前未开启。开启后可用手机浏览器直接搜歌、点歌、顶歌、切歌和调音。",
                        fontSize = 12.5.sp,
                        color = if (serverState.errorMessage != null) KtvPalette.Danger else KtvPalette.TextSecondary,
                        maxLines = 4
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
                KtvActionButton(
                    label = "开启服务 (端口 ${serverState.port})",
                    icon = KtvIconType.Play,
                    primary = true,
                    accent = KtvPalette.Cyan,
                    onClick = { lanServer.start(serverState.port) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
fun AudioTuningModal(
    engine: KtvEngine,
    uiState: KtvUiState,
    scoringState: LiveScoringState,
    preseparationState: PreseparationState,
    onClose: () -> Unit
) {
    LaunchedEffect(Unit) {
        engine.refreshOutputDevices()
        engine.scorer.refreshDevices()
    }

    ModalBackdrop(onClose = onClose) {
        var selectedTab by remember { mutableStateOf(0) }
        val bodyScroll = rememberScrollState()
        LaunchedEffect(selectedTab) {
            bodyScroll.scrollTo(0)
        }

        val cardShape = RoundedCornerShape(KtvRadius.Xl)

        Column(
            modifier = Modifier
                .width(620.dp)
                .heightIn(min = 460.dp, max = 600.dp)
                .clip(cardShape)
                .background(
                    Brush.verticalGradient(
                        listOf(KtvPalette.ModalSurfaceTop, KtvPalette.ModalSurfaceBottom)
                    )
                )
                .border(1.dp, KtvPalette.BorderSubtle, cardShape)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Pinned Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    KtvVectorIcon(
                        icon = KtvIconType.Sliders,
                        tint = KtvPalette.Cyan,
                        size = 16.dp
                    )
                    KtvText(
                        text = "舞台与音频设置",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = KtvPalette.TextPrimary
                    )
                    KtvStatusPill(
                        text = if (scoringState.enabled) "麦克风已开" else "AI 双轨待命",
                        accent = if (scoringState.enabled) KtvPalette.Mint else KtvPalette.Cyan
                    )
                }
                KtvActionButton(
                    label = "完成",
                    icon = KtvIconType.Check,
                    primary = true,
                    accent = KtvPalette.Cyan,
                    compact = true,
                    onClick = onClose
                )
            }

            // Pinned Top Segmented Navigation
            KtvSegmentedControl(
                items = listOf("音频设备", "人声与耳返", "伴奏与歌词"),
                selectedIndex = selectedTab,
                onSelect = { selectedTab = it },
                accent = KtvPalette.Cyan,
                equalWidth = true,
                modifier = Modifier.fillMaxWidth()
            )

            // Scrollable Tab Content
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth()
                    .verticalScroll(bodyScroll),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (selectedTab) {
                    0 -> AudioDevicesTab(
                        engine = engine,
                        uiState = uiState,
                        scoringState = scoringState
                    )
                    1 -> VocalMonitorTab(
                        engine = engine,
                        uiState = uiState,
                        scoringState = scoringState
                    )
                    else -> AccompanimentLyricsTab(
                        engine = engine,
                        uiState = uiState,
                        preseparationState = preseparationState
                    )
                }
            }
        }
    }
}

@Composable
private fun AudioDevicesTab(
    engine: KtvEngine,
    uiState: KtvUiState,
    scoringState: LiveScoringState
) {
    // 1. 输出设备（伴奏与耳返同步输出）
    KtvSectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                KtvVectorIcon(
                    icon = KtvIconType.Headphones,
                    tint = KtvPalette.Cyan,
                    size = 15.dp
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    KtvText(
                        text = "输出设备",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = KtvPalette.TextPrimary
                    )
                    KtvText(
                        text = "伴奏与耳返同步 · 当前：${uiState.activeOutputDeviceName}",
                        fontSize = 11.sp,
                        color = KtvPalette.TextMuted
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            KtvIconButton(
                onClick = { engine.refreshOutputDevices() },
                icon = KtvIconType.Refresh,
                height = 28.dp,
                tooltip = "刷新输出设备列表"
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            DeviceOptionRow(
                title = "跟随系统 / SPW 默认",
                selected = uiState.selectedOutputDeviceIndex == -1,
                accent = KtvPalette.Cyan,
                badge = "推荐",
                onClick = { engine.switchOutputDevice(-1) }
            )
            uiState.outputDevices.filter { it.index > 1 }.forEach { dev ->
                DeviceOptionRow(
                    title = dev.name,
                    selected = uiState.selectedOutputDeviceIndex == dev.index,
                    accent = KtvPalette.Cyan,
                    badge = if (dev.isDefault) "系统默认" else null,
                    onClick = { engine.switchOutputDevice(dev.index) }
                )
            }
        }
    }

    // 2. 输入设备（麦克风采集与打分）
    KtvSectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                KtvVectorIcon(
                    icon = KtvIconType.Mic,
                    tint = KtvPalette.Mint,
                    size = 15.dp
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    KtvText(
                        text = "输入设备（麦克风）",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = KtvPalette.TextPrimary
                    )
                    KtvText(
                        text = "当前：${scoringState.selectedDeviceName}",
                        fontSize = 11.sp,
                        color = KtvPalette.TextMuted
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            KtvIconButton(
                onClick = { engine.scorer.refreshDevices() },
                icon = KtvIconType.Refresh,
                height = 28.dp,
                tooltip = "刷新输入设备列表"
            )
        }

        val extraInputDevices = scoringState.availableDevices.filter { it != "默认麦克风" }
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            DeviceOptionRow(
                title = "跟随系统默认麦克风",
                selected = scoringState.selectedDeviceName == "默认麦克风",
                accent = KtvPalette.Mint,
                badge = "推荐",
                onClick = { engine.scorer.setDeviceName("默认麦克风") }
            )
            extraInputDevices.forEach { dev ->
                DeviceOptionRow(
                    title = dev,
                    selected = scoringState.selectedDeviceName == dev,
                    accent = KtvPalette.Mint,
                    onClick = { engine.scorer.setDeviceName(dev) }
                )
            }
            if (scoringState.availableDevices.isEmpty() || extraInputDevices.isEmpty()) {
                KtvText(
                    text = "未检测到额外硬件麦克风，将尝试使用系统默认输入",
                    fontSize = 11.sp,
                    color = KtvPalette.TextMuted,
                    maxLines = 2,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(KtvPalette.BorderHairline)
        )

        MicRmsMeterStrip(
            scoringState = scoringState,
            inactiveHint = "开启麦克风后可在此实时测麦"
        )

        if (scoringState.errorMessage != null) {
            KtvText(
                text = scoringState.errorMessage,
                fontSize = 11.5.sp,
                color = KtvPalette.Danger,
                maxLines = 2
            )
        }
    }
}

@Composable
private fun VocalMonitorTab(
    engine: KtvEngine,
    uiState: KtvUiState,
    scoringState: LiveScoringState
) {
    // 1. 开关与电平卡片
    KtvSectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            KtvText(
                text = "拾音开关与实时电平",
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = KtvPalette.TextPrimary
            )
            if (scoringState.statusMessage != null) {
                KtvStatusPill(
                    text = scoringState.statusMessage,
                    accent = KtvPalette.Mint
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            ToggleCell(
                icon = KtvIconType.Mic,
                title = "麦克风拾音打分",
                checked = scoringState.enabled,
                accent = KtvPalette.Mint,
                onCheckedChange = { engine.scorer.setEnabled(it) },
                modifier = Modifier.weight(1f)
            )
            ToggleCell(
                icon = KtvIconType.Headphones,
                title = "WASAPI 低延迟耳返",
                checked = scoringState.monitorEnabled,
                accent = KtvPalette.Violet,
                onCheckedChange = { engine.scorer.setMonitorEnabled(it) },
                modifier = Modifier.weight(1f)
            )
        }

        MicRmsMeterStrip(
            scoringState = scoringState,
            inactiveHint = "实时拾音电平（未开启麦克风）"
        )

        if (scoringState.errorMessage != null) {
            KtvText(
                text = scoringState.errorMessage,
                fontSize = 11.5.sp,
                color = KtvPalette.Danger,
                maxLines = 2
            )
        }
    }

    // 2. 人声调音卡片
    KtvSectionCard {
        KtvText(
            text = "人声增益与 KTV 混响",
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = KtvPalette.TextPrimary
        )

        KtvFaderSlider(
            label = "麦克风拾音增益",
            value = scoringState.micGain,
            minValue = 0.2f,
            maxValue = 3.0f,
            accent = KtvPalette.Mint,
            onValueChange = { engine.scorer.setMicGain(it) },
            modifier = Modifier.fillMaxWidth()
        )

        KtvFaderSlider(
            label = "耳返人声 KTV 混响（内置高通防喷 + 噪声门）",
            value = scoringState.reverbLevel,
            minValue = 0.0f,
            maxValue = 0.8f,
            accent = KtvPalette.Violet,
            onValueChange = { engine.scorer.setReverbLevel(it) },
            valueFormatter = { v ->
                when {
                    v <= 0.02f -> "干声"
                    v < 0.28f -> "轻房间 ${(v * 100).roundToInt()}%"
                    v < 0.55f -> "KTV 包厢 ${(v * 100).roundToInt()}%"
                    else -> "演唱会 ${(v * 100).roundToInt()}%"
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
    }

    // 3. 录音对齐卡片
    KtvSectionCard {
        val syncSign = if (uiState.recordingSyncOffsetMs > 0L) "+" else ""
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                KtvText(
                    text = "录音人声对齐微调",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = KtvPalette.TextPrimary
                )
                KtvText(
                    text = "无线/蓝牙耳机若人声偏晚可调负值",
                    fontSize = 11.sp,
                    color = KtvPalette.TextMuted
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            KtvStatusPill(
                text = if (uiState.recordingSyncOffsetMs == 0L) "auto · 0 ms" else "$syncSign${uiState.recordingSyncOffsetMs} ms",
                accent = if (uiState.recordingSyncOffsetMs == 0L) KtvPalette.TextMuted else KtvPalette.Cyan
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(-100L, -40L, 0L, 40L, 100L).forEach { off ->
                val lbl = when {
                    off == 0L -> "自动对齐"
                    off > 0L -> "+${off}ms"
                    else -> "${off}ms"
                }
                KtvActionButton(
                    label = lbl,
                    compact = true,
                    active = uiState.recordingSyncOffsetMs == off,
                    accent = KtvPalette.Cyan,
                    onClick = { engine.setRecordingSyncOffsetMs(off) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun AccompanimentLyricsTab(
    engine: KtvEngine,
    uiState: KtvUiState,
    preseparationState: PreseparationState
) {
    // 1. AI 伴奏引擎与预分离卡片
    KtvSectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            KtvText(
                text = "AI 伴奏引擎与预分离",
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = KtvPalette.TextPrimary
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                KtvText(
                    text = if (uiState.aiPreseparationEnabled) "后台按序预分离" else "按需即时分离",
                    fontSize = 11.sp,
                    color = if (uiState.aiPreseparationEnabled) KtvPalette.Mint else KtvPalette.TextMuted
                )
                KtvToggleSwitch(
                    checked = uiState.aiPreseparationEnabled,
                    onCheckedChange = { engine.setAiPreseparationEnabled(it) },
                    accent = KtvPalette.Mint
                )
            }
        }

        val sep = uiState.separationStatus
        val sepLabel = when {
            sep.usingPairedFile -> "同目录真伴奏已就绪 ✓"
            sep.fromCache -> "AI 双轨缓存秒加载 ✓"
            sep.isDone && preseparationState.activeJobTitle != null ->
                "当前曲目已就绪 · 正在预分离《${preseparationState.activeJobTitle}》${(preseparationState.activeProgress * 100).roundToInt()}%"
            sep.isDone -> "内置 UVR MDX-Net AI 分离完成 ✓"
            sep.active ->
                "内置 AI 实时分离中 ${(sep.progress * 100).roundToInt()}% (${sep.completedBlocks}/${sep.totalBlocks} 段)"
            preseparationState.activeJobTitle != null ->
                "正在按歌单顺序预分离：《${preseparationState.activeJobTitle}》 ${(preseparationState.activeProgress * 100).roundToInt()}%"
            sep.errorMessage != null -> sep.errorMessage
            !uiState.aiPreseparationEnabled -> "当前为按需模式：切换伴奏或导唱时即时启动分离"
            else -> "内置 UVR-MDX-NET-Inst_HQ_3 引擎待命"
        }
        KtvText(
            text = sepLabel,
            fontSize = 11.5.sp,
            color = if (sep.errorMessage != null) KtvPalette.Danger else KtvPalette.CyanSoft,
            maxLines = 2
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            KtvActionButton(
                label = "原唱",
                compact = true,
                active = uiState.vocalVolume >= 0.95f && uiState.accompanimentVolume >= 0.95f,
                accent = KtvPalette.Cyan,
                onClick = { engine.applyVocalPreset(1.0f, 1.0f, "已切换：原唱") },
                modifier = Modifier.weight(1f)
            )
            KtvActionButton(
                label = "轻声导唱",
                compact = true,
                active = uiState.vocalVolume in 0.1f..0.45f,
                accent = KtvPalette.Cyan,
                onClick = { engine.applyVocalPreset(1.0f, 0.25f, "已切换：轻声导唱") },
                modifier = Modifier.weight(1f)
            )
            KtvActionButton(
                label = "AI 纯净伴奏",
                compact = true,
                active = uiState.vocalVolume <= 0.03f && uiState.accompanimentMode == AccompanimentMode.AI_SEPARATED,
                accent = KtvPalette.Rose,
                onClick = { engine.setAccompanimentMode(AccompanimentMode.AI_SEPARATED) },
                modifier = Modifier.weight(1f)
            )
            KtvActionButton(
                label = "同目录真伴奏",
                compact = true,
                active = uiState.accompanimentMode == AccompanimentMode.PAIRED_INSTRUMENTAL,
                enabled = uiState.hasPairedInstrumental,
                accent = KtvPalette.Mint,
                onClick = { engine.setAccompanimentMode(AccompanimentMode.PAIRED_INSTRUMENTAL) },
                modifier = Modifier.weight(1f)
            )
        }
    }

    // 2. 实时升降调卡片
    KtvSectionCard {
        val semiInt = uiState.pitchSemitones.roundToInt()
        val semiSign = if (semiInt > 0) "+" else ""
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            KtvText(
                text = "实时升降调",
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = KtvPalette.TextPrimary
            )
            KtvStatusPill(
                text = if (semiInt == 0) {
                    if (uiState.pitchShiftSupported) "原调 · BASS_FX" else "需 bass_fx.dll"
                } else {
                    "$semiSign$semiInt 半音"
                },
                accent = if (semiInt != 0) KtvPalette.Gold else KtvPalette.Cyan
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(-4f, -2f, -1f, 0f, 1f, 2f, 4f).forEach { semi ->
                val targetInt = semi.toInt()
                val label = when {
                    targetInt == 0 -> "原调"
                    targetInt > 0 -> "+$targetInt"
                    else -> "$targetInt"
                }
                KtvActionButton(
                    label = label,
                    compact = true,
                    active = semiInt == targetInt,
                    accent = if (targetInt == 0) KtvPalette.Cyan else KtvPalette.Gold,
                    onClick = { engine.setPitchSemitones(semi) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }

    // 3. 歌词时间微调卡片
    KtvSectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            KtvText(
                text = "歌词时间微调",
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = KtvPalette.TextPrimary
            )
            val offsetSign = if (uiState.lyricsOffsetMs > 0L) "+" else ""
            KtvStatusPill(
                text = "$offsetSign${uiState.lyricsOffsetMs} ms",
                accent = if (uiState.lyricsOffsetMs == 0L) KtvPalette.TextMuted else KtvPalette.Cyan
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            KtvActionButton(
                label = "-500ms",
                compact = true,
                onClick = { engine.setLyricsOffsetMs(uiState.lyricsOffsetMs - 500L) },
                modifier = Modifier.weight(1f)
            )
            KtvActionButton(
                label = "-100ms",
                compact = true,
                onClick = { engine.setLyricsOffsetMs(uiState.lyricsOffsetMs - 100L) },
                modifier = Modifier.weight(1f)
            )
            KtvActionButton(
                label = "归零",
                compact = true,
                active = uiState.lyricsOffsetMs == 0L,
                accent = KtvPalette.Cyan,
                onClick = { engine.setLyricsOffsetMs(0L) },
                modifier = Modifier.weight(1f)
            )
            KtvActionButton(
                label = "+100ms",
                compact = true,
                onClick = { engine.setLyricsOffsetMs(uiState.lyricsOffsetMs + 100L) },
                modifier = Modifier.weight(1f)
            )
            KtvActionButton(
                label = "+500ms",
                compact = true,
                onClick = { engine.setLyricsOffsetMs(uiState.lyricsOffsetMs + 500L) },
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun DeviceOptionRow(
    title: String,
    selected: Boolean,
    accent: Color,
    badge: String? = null,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val shape = RoundedCornerShape(KtvRadius.Sm)

    val bgColor = when {
        selected -> accent.copy(alpha = if (hovered) 0.20f else 0.14f)
        hovered -> KtvPalette.ControlSurfaceHover
        else -> KtvPalette.ControlSurface
    }
    val borderColor = when {
        selected -> accent.copy(alpha = 0.48f)
        hovered -> KtvPalette.BorderSubtle
        else -> KtvPalette.BorderHairline
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bgColor)
            .border(1.dp, borderColor, shape)
            .hoverable(interactionSource)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        // Radio indicator circle
        Box(
            modifier = Modifier
                .size(14.dp)
                .clip(CircleShape)
                .border(
                    width = 1.5.dp,
                    color = if (selected) accent else KtvPalette.TextSubtle,
                    shape = CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            if (selected) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(accent)
                )
            }
        }

        KtvText(
            text = title,
            fontSize = 12.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) KtvPalette.TextPrimary else if (hovered) KtvPalette.TextPrimary else KtvPalette.TextSecondary,
            modifier = Modifier.weight(1f)
        )

        if (badge != null) {
            KtvStatusPill(text = badge, accent = accent)
        }

        if (selected) {
            KtvVectorIcon(
                icon = KtvIconType.Check,
                tint = accent,
                size = 13.dp
            )
        }
    }
}

@Composable
private fun MicRmsMeterStrip(
    scoringState: LiveScoringState,
    inactiveHint: String
) {
    val meterLevel = if (scoringState.enabled) (scoringState.micRms * 5f).coerceIn(0f, 1f) else 0f
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            KtvText(
                text = when {
                    !scoringState.enabled -> inactiveHint
                    scoringState.isSinging -> "实时拾音电平 · 检测到人声"
                    else -> "实时拾音电平 · 等待人声"
                },
                fontSize = 11.sp,
                fontWeight = if (scoringState.enabled && scoringState.isSinging) FontWeight.SemiBold else FontWeight.Normal,
                color = when {
                    !scoringState.enabled -> KtvPalette.TextMuted
                    scoringState.isSinging -> KtvPalette.Mint
                    else -> KtvPalette.TextSecondary
                }
            )
            KtvText(
                text = if (scoringState.enabled) "${(meterLevel * 100).roundToInt()}%" else "--",
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = if (scoringState.enabled) KtvPalette.TextSecondary else KtvPalette.TextSubtle
            )
        }
        val meterShape = RoundedCornerShape(KtvRadius.Pill)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(meterShape)
                .background(Color(0x18FFFFFF))
        ) {
            if (scoringState.enabled) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(meterLevel.coerceAtLeast(0.015f))
                        .height(6.dp)
                        .clip(meterShape)
                        .background(
                            Brush.horizontalGradient(
                                listOf(KtvPalette.Mint, KtvPalette.Cyan, KtvPalette.Rose)
                            )
                        )
                )
            }
        }
    }
}

@Composable
private fun ToggleCell(
    icon: KtvIconType,
    title: String,
    checked: Boolean,
    accent: Color,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val cellShape = RoundedCornerShape(KtvRadius.Sm)
    val cellInteraction = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .clip(cellShape)
            .background(if (checked) accent.copy(alpha = 0.10f) else KtvPalette.ControlSurface)
            .border(
                1.dp,
                if (checked) accent.copy(alpha = 0.32f) else KtvPalette.BorderHairline,
                cellShape
            )
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = cellInteraction, indication = null) { onCheckedChange(!checked) }
            .padding(horizontal = 11.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            KtvVectorIcon(
                icon = icon,
                tint = if (checked) accent else KtvPalette.TextMuted,
                size = 14.dp
            )
            KtvText(
                text = title,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = if (checked) KtvPalette.TextPrimary else KtvPalette.TextSecondary
            )
        }
        KtvToggleSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            accent = accent
        )
    }
}

@Composable
private fun ModalBackdrop(
    onClose: () -> Unit,
    content: @Composable () -> Unit
) {
    val backdropSource = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xB304060D))
            .clickable(interactionSource = backdropSource, indication = null, onClick = onClose),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier.clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
        ) {
            content()
        }
    }
}
