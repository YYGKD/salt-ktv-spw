package com.saltktv.spw.ktv.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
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
import kotlin.math.roundToInt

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
    onClose: () -> Unit
) {
    ModalBackdrop(onClose = onClose) {
        Column(
            modifier = Modifier
                .width(480.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(Brush.verticalGradient(listOf(Color(0xFF1A1432), Color(0xFF0E1424))))
                .border(1.5.dp, KtvColors.Gold.copy(alpha = 0.6f), RoundedCornerShape(20.dp))
                .padding(26.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            KtvText(text = "本曲演唱成绩单", fontSize = 14.sp, color = KtvColors.NeonCyan, fontWeight = FontWeight.SemiBold)
            Spacer(modifier = Modifier.height(6.dp))
            KtvText(text = trackTitle, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(18.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(24.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(90.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Brush.linearGradient(listOf(KtvColors.Gold, KtvColors.NeonPink))),
                    contentAlignment = Alignment.Center
                ) {
                    KtvText(text = summary.rank, fontSize = 34.sp, fontWeight = FontWeight.ExtraBold, color = Color(0xFF090D16))
                }
                Column {
                    Row(verticalAlignment = Alignment.Bottom) {
                        KtvText(text = "${summary.finalScore}", fontSize = 44.sp, fontWeight = FontWeight.ExtraBold, color = KtvColors.Gold)
                        KtvText(text = " 分", fontSize = 16.sp, color = KtvColors.TextSecondary, modifier = Modifier.padding(bottom = 8.dp))
                    }
                    KtvText(
                        text = "音准 ${summary.pitchAccuracyPercent}% · 节奏 ${summary.rhythmActivityPercent}% · 最高连击 x${summary.bestCombo}",
                        fontSize = 13.sp,
                        color = KtvColors.TextSecondary
                    )
                }
            }

            if (lastRecording != null) {
                Spacer(modifier = Modifier.height(16.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0x551E293B))
                        .border(1.dp, KtvColors.CardBorder, RoundedCornerShape(12.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val durDisplay = if (previewDurationMs > 0L) previewDurationMs else lastRecording.durationMs
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        KtvText(
                            text = "本曲 KTV 混音录音（点击进度条可跳转）",
                            fontSize = 12.sp,
                            color = KtvColors.NeonCyan,
                            fontWeight = FontWeight.SemiBold
                        )
                        KtvText(
                            text = "${formatDurationMs(previewPositionMs.coerceIn(0L, durDisplay.coerceAtLeast(1L)))} / ${formatDurationMs(durDisplay)}",
                            fontSize = 11.sp,
                            color = KtvColors.TextSecondary
                        )
                    }
                    val total = durDisplay.coerceAtLeast(1L)
                    val frac = (previewPositionMs.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                    var dragPx by remember { mutableFloatStateOf(0f) }
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(18.dp)
                            .pointerInput(total) {
                                detectTapGestures { offset ->
                                    val ratio = (offset.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                                    onSeekPreview((ratio * total).toLong())
                                }
                            }
                            .pointerInput(total) {
                                detectHorizontalDragGestures(
                                    onDragStart = { start ->
                                        dragPx = start.x
                                        val ratio = (dragPx / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                                        onSeekPreview((ratio * total).toLong())
                                    },
                                    onHorizontalDrag = { _, dragAmount ->
                                        dragPx = (dragPx + dragAmount).coerceIn(0f, size.width.toFloat())
                                        val ratio = (dragPx / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                                        onSeekPreview((ratio * total).toLong())
                                    }
                                )
                            },
                        contentAlignment = Alignment.CenterStart
                    ) {
                        val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(Color.White.copy(alpha = 0.14f))
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(frac)
                                    .height(6.dp)
                                    .background(Brush.horizontalGradient(listOf(KtvColors.Emerald, KtvColors.NeonCyan)))
                            )
                        }
                        Box(
                            modifier = Modifier
                                .offset { IntOffset((frac * widthPx).roundToInt() - 7, 0) }
                                .size(14.dp)
                                .clip(CircleShape)
                                .background(Color.White)
                                .border(2.dp, KtvColors.NeonCyan, CircleShape)
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        KtvPillButton(
                            label = if (isPreviewPlaying) "⏹ 停止试听" else "▶ 试听刚才的录音",
                            active = isPreviewPlaying,
                            accent = KtvColors.Emerald,
                            onClick = onTogglePreview,
                            modifier = Modifier.weight(1f)
                        )
                        KtvPillButton(
                            label = "💾 保存录音 (.wav)",
                            active = true,
                            accent = KtvColors.NeonCyan,
                            onClick = onSaveRecording,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (recordingSaveMessage != null) {
                        KtvText(
                            text = recordingSaveMessage,
                            fontSize = 11.sp,
                            color = KtvColors.Gold,
                            maxLines = 2
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                KtvPillButton(label = "重唱本曲", onClick = onReplay)
                if (hasQueueNext) {
                    KtvPillButton(label = "立即唱下一首", active = true, accent = KtvColors.NeonPink, onClick = onNext)
                }
                KtvPillButton(label = "关闭", onClick = onClose)
            }
        }
    }
}

@Composable
fun QrRemoteModal(
    serverState: LanServerState,
    lanServer: LanKtvServer,
    onClose: () -> Unit
) {
    ModalBackdrop(onClose = onClose) {
        Column(
            modifier = Modifier
                .width(430.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(KtvColors.CardSolid)
                .border(1.dp, KtvColors.CardBorder, RoundedCornerShape(18.dp))
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                KtvText(text = "局域网手机扫码点歌 / 遥控", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                KtvPillButton(label = "关闭", onClick = onClose)
            }
            Spacer(modifier = Modifier.height(14.dp))

            val primaryUrl = serverState.lanUrls.firstOrNull() ?: "http://127.0.0.1:${serverState.port}/"
            if (serverState.running) {
                val qr = remember(primaryUrl) { QrCodeGenerator.encode(primaryUrl) }
                if (qr != null) {
                    Box(
                        modifier = Modifier
                            .size(210.dp)
                            .clip(RoundedCornerShape(14.dp))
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
                                            color = Color.Black,
                                            topLeft = Offset(x * cellW, y * cellH),
                                            size = Size(cellW + 0.4f, cellH + 0.4f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                KtvText(text = "请确保手机与电脑连接同一 Wi-Fi 后扫码：", fontSize = 13.sp, color = KtvColors.TextSecondary)
                Spacer(modifier = Modifier.height(6.dp))
                serverState.lanUrls.forEach { url ->
                    KtvText(text = url, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = KtvColors.NeonCyan)
                }
                if (serverState.lanUrls.isEmpty()) {
                    KtvText(text = primaryUrl, fontSize = 14.sp, color = KtvColors.NeonCyan)
                }
                Spacer(modifier = Modifier.height(14.dp))
                KtvPillButton(label = "停止局域网服务", accent = KtvColors.Coral, active = true, onClick = { lanServer.stop() })
            } else {
                KtvText(
                    text = serverState.errorMessage ?: "局域网点歌服务当前未开启，开启后可用手机浏览器直接搜歌、点歌、顶歌、切歌和调音。",
                    fontSize = 13.sp,
                    color = KtvColors.TextSecondary,
                    maxLines = 4
                )
                Spacer(modifier = Modifier.height(16.dp))
                KtvPillButton(
                    label = "开启服务 (端口 ${serverState.port})",
                    active = true,
                    accent = KtvColors.NeonCyan,
                    onClick = { lanServer.start(serverState.port) }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AudioTuningModal(
    engine: KtvEngine,
    uiState: KtvUiState,
    scoringState: LiveScoringState,
    preseparationState: PreseparationState,
    onClose: () -> Unit
) {
    ModalBackdrop(onClose = onClose) {
        val scroll = rememberScrollState()
        Column(
            modifier = Modifier
                .width(560.dp)
                .heightIn(max = 660.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(KtvColors.CardSolid)
                .border(1.dp, KtvColors.CardBorder, RoundedCornerShape(18.dp))
                .verticalScroll(scroll)
                .padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                KtvText(text = "AI 伴奏 / 输出设备 / 升降调 / 麦克风设置", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                KtvPillButton(label = "完成", active = true, onClick = onClose)
            }

            // AI separation engine status & Pre-separation switch
            val sep = uiState.separationStatus
            val sepLabel = when {
                sep.usingPairedFile -> "伴奏引擎：同目录真伴奏已就绪 ✓"
                sep.fromCache -> "伴奏引擎：AI 双轨缓存秒加载 ✓"
                sep.isDone && preseparationState.activeJobTitle != null ->
                    "当前歌已就绪 · 正在按歌单顺序预分离《${preseparationState.activeJobTitle}》${(preseparationState.activeProgress * 100).roundToInt()}%"
                sep.isDone -> "伴奏引擎：内置 UVR MDX-Net AI 分离完成 ✓"
                sep.active -> "伴奏引擎：内置 AI 实时分离中 ${(sep.progress * 100).roundToInt()}% (${sep.completedBlocks}/${sep.totalBlocks} 段)"
                preseparationState.activeJobTitle != null ->
                    "正在按歌单顺序预分离：《${preseparationState.activeJobTitle}》 ${(preseparationState.activeProgress * 100).roundToInt()}%"
                sep.errorMessage != null -> "伴奏引擎：${sep.errorMessage}"
                !uiState.aiPreseparationEnabled -> "伴奏引擎：按需分离模式（切伴奏/导唱时即时分离）"
                else -> "伴奏引擎：内置 UVR-MDX-NET-Inst_HQ_3 待命"
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                KtvText(
                    text = sepLabel,
                    fontSize = 12.sp,
                    color = KtvColors.NeonCyan,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                KtvPillButton(
                    label = if (uiState.aiPreseparationEnabled) "AI 后台预分离：开" else "AI 后台预分离：关",
                    active = uiState.aiPreseparationEnabled,
                    accent = KtvColors.Emerald,
                    onClick = { engine.setAiPreseparationEnabled(!uiState.aiPreseparationEnabled) }
                )
            }

            // Quick vocal/accompaniment presets (fast Mid-Side DSP removed)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                KtvText(text = "伴奏模式与快速预设", fontSize = 13.sp, color = KtvColors.TextSecondary, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    KtvPillButton(
                        label = "原唱 (100/100)",
                        active = uiState.vocalVolume >= 0.95f && uiState.accompanimentVolume >= 0.95f,
                        onClick = { engine.applyVocalPreset(1.0f, 1.0f, "已切换：原唱") }
                    )
                    KtvPillButton(
                        label = "轻声导唱 (100/25)",
                        active = uiState.vocalVolume in 0.1f..0.45f,
                        accent = KtvColors.NeonBlue,
                        onClick = { engine.applyVocalPreset(1.0f, 0.25f, "已切换：轻声导唱") }
                    )
                    KtvPillButton(
                        label = "AI 纯净伴奏 (105/0)",
                        active = uiState.vocalVolume <= 0.03f && uiState.accompanimentMode == AccompanimentMode.AI_SEPARATED,
                        accent = KtvColors.NeonPink,
                        onClick = { engine.setAccompanimentMode(AccompanimentMode.AI_SEPARATED) }
                    )
                    KtvPillButton(
                        label = if (uiState.hasPairedInstrumental) "同目录真伴奏 ✓" else "同目录伴奏(无)",
                        active = uiState.accompanimentMode == AccompanimentMode.PAIRED_INSTRUMENTAL,
                        enabled = uiState.hasPairedInstrumental,
                        accent = KtvColors.Emerald,
                        onClick = { engine.setAccompanimentMode(AccompanimentMode.PAIRED_INSTRUMENTAL) }
                    )
                }
            }

            // Output Device Switcher (with instant BASS rebind + Ear-Return rebind)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    KtvText(
                        text = "输出设备（伴奏与耳返同步输出）：${uiState.activeOutputDeviceName}",
                        fontSize = 13.sp,
                        color = KtvColors.TextSecondary,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    KtvPillButton(label = "刷新设备", onClick = { engine.refreshOutputDevices() })
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    KtvPillButton(
                        label = "跟随系统/SPW 默认",
                        active = uiState.selectedOutputDeviceIndex == -1,
                        accent = KtvColors.NeonCyan,
                        onClick = { engine.switchOutputDevice(-1) }
                    )
                    uiState.outputDevices.filter { it.index > 1 }.forEach { dev ->
                        val label = if (dev.isDefault) "${dev.name} (默认)" else dev.name
                        KtvPillButton(
                            label = label,
                            active = uiState.selectedOutputDeviceIndex == dev.index,
                            accent = KtvColors.NeonBlue,
                            onClick = { engine.switchOutputDevice(dev.index) }
                        )
                    }
                }
            }

            // Pitch Shift
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val sign = if (uiState.pitchSemitones > 0f) "+" else ""
                KtvText(
                    text = "实时升降调：$sign${uiState.pitchSemitones.roundToInt()} 半音（${if (uiState.pitchShiftSupported) "BASS_FX 已就绪" else "需 bass_fx.dll"}）",
                    fontSize = 13.sp,
                    color = KtvColors.TextSecondary,
                    fontWeight = FontWeight.SemiBold
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(-4f, -2f, -1f, 0f, 1f, 2f, 4f).forEach { semi ->
                        val label = when {
                            semi == 0f -> "原调"
                            semi > 0f -> "+${semi.toInt()}"
                            else -> "${semi.toInt()}"
                        }
                        KtvPillButton(
                            label = label,
                            active = uiState.pitchSemitones == semi,
                            onClick = { engine.setPitchSemitones(semi) }
                        )
                    }
                }
            }

            // Lyrics Time Offset
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                KtvText(
                    text = "歌词时间微调：${if (uiState.lyricsOffsetMs >= 0) "+" else ""}${uiState.lyricsOffsetMs} ms",
                    fontSize = 13.sp,
                    color = KtvColors.TextSecondary,
                    fontWeight = FontWeight.SemiBold
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KtvPillButton(label = "-500ms", onClick = { engine.setLyricsOffsetMs(uiState.lyricsOffsetMs - 500L) })
                    KtvPillButton(label = "-100ms", onClick = { engine.setLyricsOffsetMs(uiState.lyricsOffsetMs - 100L) })
                    KtvPillButton(label = "归零", active = uiState.lyricsOffsetMs == 0L, onClick = { engine.setLyricsOffsetMs(0L) })
                    KtvPillButton(label = "+100ms", onClick = { engine.setLyricsOffsetMs(uiState.lyricsOffsetMs + 100L) })
                    KtvPillButton(label = "+500ms", onClick = { engine.setLyricsOffsetMs(uiState.lyricsOffsetMs + 500L) })
                }
            }

            // Microphone, Live Level Meter & Mic Gain (non-duplicate with StageControlDeck)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    KtvText(text = "麦克风输入、人声耳返与拾音增益", fontSize = 13.sp, color = KtvColors.TextSecondary, fontWeight = FontWeight.SemiBold)
                    if (scoringState.statusMessage != null) {
                        KtvText(text = scoringState.statusMessage, fontSize = 11.sp, color = KtvColors.Emerald)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KtvPillButton(
                        label = if (scoringState.enabled) "麦克风：已开启" else "麦克风：已关闭",
                        active = scoringState.enabled,
                        accent = KtvColors.Emerald,
                        onClick = { engine.scorer.setEnabled(!scoringState.enabled) }
                    )
                    KtvPillButton(
                        label = if (scoringState.monitorEnabled) "人声耳返：开启（同当前输出）" else "人声耳返：关闭",
                        active = scoringState.monitorEnabled,
                        accent = KtvColors.NeonPurple,
                        onClick = { engine.scorer.setMonitorEnabled(!scoringState.monitorEnabled) }
                    )
                    KtvPillButton(label = "刷新麦列表", onClick = { engine.scorer.refreshDevices() })
                }

                // Real-time Microphone RMS input meter
                val meterLevel = (scoringState.micRms * 5f).coerceIn(0f, 1f)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        KtvText(
                            text = if (scoringState.isSinging) "麦拾音电平（检测到人声）" else "麦拾音电平",
                            fontSize = 11.sp,
                            color = if (scoringState.isSinging) KtvColors.Emerald else KtvColors.TextMuted
                        )
                        KtvText(
                            text = "${(meterLevel * 100).roundToInt()}%",
                            fontSize = 11.sp,
                            color = KtvColors.TextSecondary
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(7.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color.White.copy(alpha = 0.08f))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(meterLevel.coerceAtLeast(0.01f))
                                .height(7.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(
                                    Brush.horizontalGradient(
                                        listOf(KtvColors.Emerald, KtvColors.NeonCyan, KtvColors.NeonPink)
                                    )
                                )
                        )
                    }
                }

                KtvVolumeSlider(
                    label = "麦拾音增益（其余主/伴奏/人声/耳返音量请在舞台下方调节）",
                    value = scoringState.micGain,
                    minValue = 0.2f,
                    maxValue = 3.0f,
                    accent = KtvColors.Emerald,
                    onValueChange = { engine.scorer.setMicGain(it) },
                    modifier = Modifier.fillMaxWidth()
                )

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val syncSign = if (uiState.recordingSyncOffsetMs > 0L) "+" else ""
                    KtvText(
                        text = "录音人声对齐微调：$syncSign${uiState.recordingSyncOffsetMs} ms（无线耳机/蓝牙设备若偏晚可调负值）",
                        fontSize = 12.sp,
                        color = KtvColors.TextSecondary
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(-100L, -40L, 0L, 40L, 100L).forEach { off ->
                            val lbl = when {
                                off == 0L -> "自动对齐"
                                off > 0L -> "+${off}ms"
                                else -> "${off}ms"
                            }
                            KtvPillButton(
                                label = lbl,
                                active = uiState.recordingSyncOffsetMs == off,
                                onClick = { engine.setRecordingSyncOffsetMs(off) }
                            )
                        }
                    }
                }

                if (scoringState.errorMessage != null) {
                    KtvText(text = scoringState.errorMessage, fontSize = 12.sp, color = KtvColors.Coral)
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    scoringState.availableDevices.take(6).forEach { dev ->
                        KtvPillButton(
                            label = dev,
                            active = dev == scoringState.selectedDeviceName,
                            onClick = { engine.scorer.setDeviceName(dev) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ModalBackdrop(
    onClose: () -> Unit,
    content: @Composable () -> Unit
) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x99030610))
            .clickable(interactionSource = source, indication = null, onClick = onClose),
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
