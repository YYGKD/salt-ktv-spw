package com.saltktv.spw.ktv.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.saltktv.spw.ktv.KtvEngine
import com.saltktv.spw.ktv.KtvEngineMode
import com.saltktv.spw.ktv.KtvUiState
import com.saltktv.spw.ktv.audio.AccompanimentMode
import com.saltktv.spw.ktv.remote.LanKtvServer
import com.saltktv.spw.ktv.scoring.LiveScoringState
import java.awt.Dimension
import java.awt.GraphicsEnvironment
import java.awt.KeyEventDispatcher
import java.awt.KeyboardFocusManager
import java.awt.event.KeyEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.JFrame
import javax.swing.SwingUtilities
import kotlin.math.roundToInt

class KtvStageWindow(
    private val engine: KtvEngine,
    private val lanServer: LanKtvServer
) : AutoCloseable {

    private var frame: ComposeWindow? = null
    private var fullscreen = false
    private val closed = AtomicBoolean(false)
    private var suppressLeaveOnNextClose = false

    @Volatile
    var onRequestDockToEmbedded: (() -> Unit)? = null

    @Volatile
    var isEmbeddedAvailableProvider: () -> Boolean = { false }

    var showPickerState = mutableStateOf(true)
    var centeredLyricsState = mutableStateOf(false)
    var showTranslationState = mutableStateOf(true)
    var showQrModalState = mutableStateOf(false)
    var showTuningModalState = mutableStateOf(false)

    private val keyDispatcher = KeyEventDispatcher { event ->
        val win = frame ?: return@KeyEventDispatcher false
        if (!win.isActive) return@KeyEventDispatcher false
        handleStageKeyEvent(
            event = event,
            isFullscreenActive = fullscreen,
            onToggleFs = { toggleFullscreen() },
            onExitEmbedded = null
        )
    }

    fun handleStageKeyEvent(
        event: KeyEvent,
        isFullscreenActive: Boolean,
        onToggleFs: () -> Unit,
        onExitEmbedded: (() -> Unit)?
    ): Boolean {
        if (event.id != KeyEvent.KEY_PRESSED) return false
        val focusOwner = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
        val typingInField = focusOwner != null && event.modifiersEx == 0 &&
            event.keyCode != KeyEvent.VK_ESCAPE && event.keyCode != KeyEvent.VK_F11
        if (typingInField && showPickerState.value &&
            (event.keyChar.isLetterOrDigit() || event.keyCode == KeyEvent.VK_SPACE || event.keyCode == KeyEvent.VK_BACK_SPACE)
        ) {
            return false
        }

        return when (event.keyCode) {
            KeyEvent.VK_F11 -> {
                onToggleFs()
                true
            }
            KeyEvent.VK_ESCAPE -> {
                when {
                    showQrModalState.value -> showQrModalState.value = false
                    showTuningModalState.value -> showTuningModalState.value = false
                    engine.uiState.value.finishedScoreSummary != null -> engine.dismissScoreSummary()
                    onExitEmbedded != null -> onExitEmbedded()
                    isFullscreenActive -> onToggleFs()
                    else -> return false
                }
                true
            }
            KeyEvent.VK_SPACE -> {
                engine.togglePlayPause()
                true
            }
            else -> false
        }
    }

    fun isStandaloneOpen(): Boolean = frame?.isDisplayable == true

    fun hasOpenModalOrScore(): Boolean =
        showQrModalState.value || showTuningModalState.value || engine.uiState.value.finishedScoreSummary != null

    fun dismissTopModalOrScore(): Boolean {
        return when {
            showQrModalState.value -> {
                showQrModalState.value = false
                true
            }
            showTuningModalState.value -> {
                showTuningModalState.value = false
                true
            }
            engine.uiState.value.finishedScoreSummary != null -> {
                engine.dismissScoreSummary()
                true
            }
            else -> false
        }
    }

    fun open(enterKtvAudioMode: Boolean = true) {
        if (closed.get()) return
        if (enterKtvAudioMode) {
            engine.onEnterKtvMode()
        }
        SwingUtilities.invokeLater {
            if (closed.get()) return@invokeLater
            val existing = frame
            if (existing != null) {
                if (existing.extendedState and JFrame.ICONIFIED != 0) {
                    existing.extendedState = existing.extendedState and JFrame.ICONIFIED.inv()
                }
                existing.isVisible = true
                existing.toFront()
                return@invokeLater
            }
            KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(keyDispatcher)
            createWindow(isFullscreen = fullscreen)
        }
    }

    /**
     * Closes the standalone window during a handoff back to embedded mode without stopping audio/mic.
     */
    fun closeForEmbeddedHandoff() {
        SwingUtilities.invokeLater {
            val existing = frame ?: return@invokeLater
            suppressLeaveOnNextClose = true
            frame = null
            KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(keyDispatcher)
            existing.dispose()
        }
    }

    @Composable
    fun EmbeddedStageContent(
        isHostMaximized: Boolean,
        onToggleHostMaximize: () -> Unit,
        onPopOutStandalone: () -> Unit,
        onCloseEmbedded: () -> Unit
    ) {
        KtvStageRoot(
            engine = engine,
            lanServer = lanServer,
            isFullscreen = isHostMaximized,
            isEmbeddedInHost = true,
            showPicker = showPickerState.value,
            onTogglePicker = { showPickerState.value = !showPickerState.value },
            centeredLyrics = centeredLyricsState.value,
            onToggleCenteredLyrics = { centeredLyricsState.value = !centeredLyricsState.value },
            showTranslation = showTranslationState.value,
            onToggleTranslation = { showTranslationState.value = !showTranslationState.value },
            showQrModal = showQrModalState.value,
            onSetQrModal = { showQrModalState.value = it },
            showTuningModal = showTuningModalState.value,
            onSetTuningModal = { showTuningModalState.value = it },
            onToggleFullscreen = onToggleHostMaximize,
            onPopOutStandalone = onPopOutStandalone,
            onCloseEmbedded = onCloseEmbedded
        )
    }

    fun toggleFullscreen() {
        SwingUtilities.invokeLater {
            if (closed.get()) return@invokeLater
            fullscreen = !fullscreen
            val old = frame
            frame = null
            if (old != null) {
                suppressLeaveOnNextClose = true
                old.dispose()
            }
            createWindow(isFullscreen = fullscreen)
        }
    }

    private fun createWindow(isFullscreen: Boolean) {
        val win = ComposeWindow()
        win.title = "SaltKTV 欢唱舞台 · Salt Player for Windows"
        win.defaultCloseOperation = JFrame.DISPOSE_ON_CLOSE
        win.minimumSize = Dimension(960, 620)
        if (isFullscreen) {
            val bounds = GraphicsEnvironment.getLocalGraphicsEnvironment()
                .defaultScreenDevice.defaultConfiguration.bounds
            win.isUndecorated = true
            win.bounds = bounds
        } else {
            win.isUndecorated = false
            win.setSize(1320, 820)
            win.setLocationRelativeTo(null)
        }

        win.setContent {
            val dockCallback = if (isEmbeddedAvailableProvider()) {
                { onRequestDockToEmbedded?.invoke() ?: Unit }
            } else {
                null
            }
            KtvStageRoot(
                engine = engine,
                lanServer = lanServer,
                isFullscreen = isFullscreen,
                isEmbeddedInHost = false,
                showPicker = showPickerState.value,
                onTogglePicker = { showPickerState.value = !showPickerState.value },
                centeredLyrics = centeredLyricsState.value,
                onToggleCenteredLyrics = { centeredLyricsState.value = !centeredLyricsState.value },
                showTranslation = showTranslationState.value,
                onToggleTranslation = { showTranslationState.value = !showTranslationState.value },
                showQrModal = showQrModalState.value,
                onSetQrModal = { showQrModalState.value = it },
                showTuningModal = showTuningModalState.value,
                onSetTuningModal = { showTuningModalState.value = it },
                onToggleFullscreen = { toggleFullscreen() },
                onDockEmbedded = dockCallback
            )
        }

        win.addWindowListener(object : WindowAdapter() {
            override fun windowClosed(e: WindowEvent?) {
                val suppress = suppressLeaveOnNextClose
                suppressLeaveOnNextClose = false
                if (frame === win) {
                    frame = null
                    KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(keyDispatcher)
                    if (!suppress) {
                        engine.onLeaveKtvMode()
                    }
                }
            }
        })

        frame = win
        win.isVisible = true
        win.toFront()
    }

    fun applyConfigDefaults(centered: Boolean, showTranslation: Boolean, openPicker: Boolean) {
        centeredLyricsState.value = centered
        showTranslationState.value = showTranslation
        showPickerState.value = openPicker
    }

    fun currentUiDefaults(): Triple<Boolean, Boolean, Boolean> =
        Triple(centeredLyricsState.value, showTranslationState.value, showPickerState.value)

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            SwingUtilities.invokeLater {
                KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(keyDispatcher)
                suppressLeaveOnNextClose = true
                frame?.dispose()
                frame = null
            }
        }
    }
}

@Composable
fun KtvStageRoot(
    engine: KtvEngine,
    lanServer: LanKtvServer,
    isFullscreen: Boolean,
    isEmbeddedInHost: Boolean,
    showPicker: Boolean,
    onTogglePicker: () -> Unit,
    centeredLyrics: Boolean,
    onToggleCenteredLyrics: () -> Unit,
    showTranslation: Boolean,
    onToggleTranslation: () -> Unit,
    showQrModal: Boolean,
    onSetQrModal: (Boolean) -> Unit,
    showTuningModal: Boolean,
    onSetTuningModal: (Boolean) -> Unit,
    onToggleFullscreen: () -> Unit,
    onPopOutStandalone: (() -> Unit)? = null,
    onDockEmbedded: (() -> Unit)? = null,
    onCloseEmbedded: (() -> Unit)? = null
) {
    val uiState by engine.uiState.collectAsState()
    val libraryState by engine.libraryIndex.state.collectAsState()
    val queue by engine.queueManager.queue.collectAsState()
    val history by engine.queueManager.history.collectAsState()
    val scoringState by engine.scoringState.collectAsState()
    val preseparationState by engine.preseparationState.collectAsState()
    val serverState by lanServer.state.collectAsState()

    var liveTimeMs by remember(uiState.activeTrack?.path) { mutableLongStateOf(engine.effectiveLyricsTimeMs()) }

    LaunchedEffect(uiState.activeTrack?.path, uiState.isPlaying, uiState.lyricsOffsetMs, uiState.mode) {
        liveTimeMs = engine.effectiveLyricsTimeMs()
        while (true) {
            withFrameNanos {
                liveTimeMs = engine.effectiveLyricsTimeMs()
            }
        }
    }

    val coverBitmap = rememberDecodedCover(uiState.coverBytes)

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(KtvColors.BgTop, KtvColors.BgMid, KtvColors.BgBottom)
                )
            )
    ) {
        val pickerWidth = if (maxWidth < 1120.dp) 350.dp else 420.dp

        if (coverBitmap != null) {
            Image(
                bitmap = coverBitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .blur(48.dp)
                    .alpha(0.26f)
            )
        }

        val audioPulse = engine.stagePlayer.latestAudioLevel()
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        KtvColors.NeonPurple.copy(alpha = 0.14f + audioPulse * 0.14f),
                        Color.Transparent
                    ),
                    center = Offset(size.width * 0.35f, size.height * 0.35f),
                    radius = size.maxDimension * 0.55f
                ),
                center = Offset(size.width * 0.35f, size.height * 0.35f),
                radius = size.maxDimension * 0.55f
            )
        }

        Column(modifier = Modifier.fillMaxSize()) {
            // Reserve 38dp top caption strip for SPW's native PlatformCaptionBarHitTest drag/double-click zone
            if (isEmbeddedInHost) {
                EmbeddedCaptionDragStrip(isMaximized = isFullscreen)
            }

            Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    StageTopBar(
                        uiState = uiState,
                        coverBitmap = coverBitmap,
                        nextQueuedTitle = queue.firstOrNull()?.item?.title,
                        isFullscreen = isFullscreen,
                        isEmbeddedInHost = isEmbeddedInHost,
                        centeredLyrics = centeredLyrics,
                        showTranslation = showTranslation,
                        showPicker = showPicker,
                        lanRunning = serverState.running,
                        onToggleFullscreen = onToggleFullscreen,
                        onToggleCentered = onToggleCenteredLyrics,
                        onToggleTranslation = onToggleTranslation,
                        onTogglePicker = onTogglePicker,
                        onOpenQr = { onSetQrModal(true) },
                        onSwitchFollow = { engine.switchToFollowSpw() },
                        onPopOutStandalone = onPopOutStandalone,
                        onDockEmbedded = onDockEmbedded,
                        onCloseEmbedded = onCloseEmbedded
                    )

                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        val refContour = if (scoringState.enabled) {
                            engine.scorer.sampleReferenceContour(liveTimeMs - 1200L, liveTimeMs + 2800L)
                        } else {
                            emptyList()
                        }
                        key(uiState.activeTrack?.path) {
                            KtvLyricsStage(
                                lyrics = uiState.lyrics,
                                positionMs = liveTimeMs,
                                centeredMode = centeredLyrics,
                                showTranslation = showTranslation,
                                scoringState = scoringState,
                                referenceContour = refContour
                            )
                        }
                    }

                    StageControlDeck(
                        engine = engine,
                        uiState = uiState,
                        scoringState = scoringState,
                        liveTimeMs = liveTimeMs,
                        onOpenTuning = { onSetTuningModal(true) }
                    )
                }

                if (showPicker) {
                    KtvSongPickerPanel(
                        engine = engine,
                        libraryState = libraryState,
                        queue = queue,
                        history = history,
                        activeTrackPath = uiState.activeTrack?.path,
                        orderFeedback = uiState.orderFeedback,
                        preseparationState = preseparationState,
                        onClose = onTogglePicker,
                        panelWidth = pickerWidth
                    )
                }
            }
        }

        if (showQrModal) {
            QrRemoteModal(
                serverState = serverState,
                lanServer = lanServer,
                onClose = { onSetQrModal(false) }
            )
        }

        if (showTuningModal) {
            AudioTuningModal(
                engine = engine,
                uiState = uiState,
                scoringState = scoringState,
                preseparationState = preseparationState,
                onClose = { onSetTuningModal(false) }
            )
        }

        val finishedScore = uiState.finishedScoreSummary
        if (finishedScore != null) {
            ScoreSummaryModal(
                trackTitle = uiState.scoreTrackTitle ?: uiState.activeTrack?.title ?: "当前歌曲",
                summary = finishedScore,
                hasQueueNext = queue.isNotEmpty(),
                lastRecording = uiState.lastRecording,
                isPreviewPlaying = uiState.isPreviewPlaying,
                previewPositionMs = uiState.previewPositionMs,
                previewDurationMs = uiState.previewDurationMs,
                recordingSaveMessage = uiState.recordingSaveMessage,
                onTogglePreview = { engine.toggleRecordingPreview() },
                onSeekPreview = { engine.seekRecordingPreview(it) },
                onSaveRecording = { engine.saveLastRecordingWithDialog() },
                onReplay = { engine.replayCurrent() },
                onNext = { engine.nextSong() },
                onClose = { engine.dismissScoreSummary() }
            )
        }
    }
}

@Composable
private fun EmbeddedCaptionDragStrip(isMaximized: Boolean) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(38.dp)
            .background(Color(0x99040710))
            .padding(horizontal = 18.dp)
    ) {
        KtvText(
            text = if (isMaximized) {
                "SaltKTV 欢唱舞台 · 已嵌入 SPW 主窗口（双击顶部还原窗口 · Esc 返回 SPW）"
            } else {
                "SaltKTV 欢唱舞台 · 拖动此处移动窗口 / 双击最大化 · Esc 返回 SPW"
            },
            fontSize = 11.sp,
            color = KtvColors.TextMuted,
            modifier = Modifier.align(Alignment.Center)
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StageTopBar(
    uiState: KtvUiState,
    coverBitmap: androidx.compose.ui.graphics.ImageBitmap?,
    nextQueuedTitle: String?,
    isFullscreen: Boolean,
    isEmbeddedInHost: Boolean,
    centeredLyrics: Boolean,
    showTranslation: Boolean,
    showPicker: Boolean,
    lanRunning: Boolean,
    onToggleFullscreen: () -> Unit,
    onToggleCentered: () -> Unit,
    onToggleTranslation: () -> Unit,
    onTogglePicker: () -> Unit,
    onOpenQr: () -> Unit,
    onSwitchFollow: () -> Unit,
    onPopOutStandalone: (() -> Unit)?,
    onDockEmbedded: (() -> Unit)?,
    onCloseEmbedded: (() -> Unit)?
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0x66060912))
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f)
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0x551E293B))
                    .border(1.dp, KtvColors.CardBorder, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (coverBitmap != null) {
                    Image(
                        bitmap = coverBitmap,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    KtvText(text = "KTV", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = KtvColors.NeonCyan)
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                val track = uiState.activeTrack
                KtvText(
                    text = track?.title ?: "等待播放歌曲（在右侧点歌台点歌，或在 SPW 中播放）",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
                val sep = uiState.separationStatus
                val aiTag = when {
                    sep.usingPairedFile -> " · 真伴奏 ✓"
                    sep.fromCache -> " · AI缓存 ✓"
                    sep.isDone -> " · AI双轨 ✓"
                    sep.active -> " · AI分离 ${(sep.progress * 100).roundToInt()}%"
                    else -> ""
                }
                val modeTag = if (uiState.mode == KtvEngineMode.STAGE_ENGINE) "KTV 舞台$aiTag" else "KTV 待机（SPW 已暂停）"
                val nextTag = nextQueuedTitle?.let { " · 下一首：$it" } ?: ""
                KtvText(
                    text = "${track?.artist ?: "SaltKTV"} · $modeTag$nextTag",
                    fontSize = 12.sp,
                    color = KtvColors.TextSecondary
                )
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (uiState.mode == KtvEngineMode.STAGE_ENGINE) {
                KtvPillButton(label = "切回跟唱", onClick = onSwitchFollow)
            }
            KtvPillButton(
                label = if (centeredLyrics) "双行KTV" else "多行居中",
                onClick = onToggleCentered
            )
            val hasSubLyrics = uiState.lyrics.lines.any {
                !it.subText.isNullOrBlank() || !it.romanText.isNullOrBlank()
            }
            KtvPillButton(
                label = when {
                    !hasSubLyrics -> "译文(无)"
                    showTranslation -> "译文:开"
                    else -> "译文:关"
                },
                active = hasSubLyrics && showTranslation,
                enabled = hasSubLyrics,
                onClick = onToggleTranslation
            )
            KtvPillButton(
                label = if (lanRunning) "扫码点歌 ●" else "扫码点歌",
                active = lanRunning,
                accent = KtvColors.NeonCyan,
                onClick = onOpenQr
            )
            KtvPillButton(
                label = when {
                    isEmbeddedInHost && isFullscreen -> "还原窗口"
                    isEmbeddedInHost -> "最大化 F11"
                    isFullscreen -> "退出全屏"
                    else -> "全屏 F11"
                },
                active = isFullscreen,
                onClick = onToggleFullscreen
            )
            KtvPillButton(
                label = if (showPicker) "隐藏点歌台" else "点歌台",
                active = showPicker,
                accent = KtvColors.NeonPink,
                onClick = onTogglePicker
            )
            if (isEmbeddedInHost && onPopOutStandalone != null) {
                KtvPillButton(
                    label = "独立窗口",
                    accent = KtvColors.NeonBlue,
                    onClick = onPopOutStandalone
                )
            } else if (!isEmbeddedInHost && onDockEmbedded != null) {
                KtvPillButton(
                    label = "嵌入主窗口",
                    accent = KtvColors.NeonBlue,
                    onClick = onDockEmbedded
                )
            }
            if (isEmbeddedInHost && onCloseEmbedded != null) {
                KtvPillButton(
                    label = "返回 SPW",
                    accent = KtvColors.NeonPink,
                    onClick = onCloseEmbedded
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StageControlDeck(
    engine: KtvEngine,
    uiState: KtvUiState,
    scoringState: LiveScoringState,
    liveTimeMs: Long,
    onOpenTuning: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0x99070B14))
            .border(1.dp, Color(0x18FFFFFF))
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Progress bar
        val duration = uiState.durationMs.coerceAtLeast(1L)
        val fraction = (liveTimeMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            KtvText(text = formatDurationMs(liveTimeMs), fontSize = 12.sp, color = KtvColors.TextSecondary)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(14.dp)
                    .pointerInput(duration) {
                        detectTapGestures { offset ->
                            val ratio = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                            engine.seekTo((ratio * duration).toLong())
                        }
                    },
                contentAlignment = Alignment.CenterStart
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(Color(0x33FFFFFF))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(fraction)
                            .height(5.dp)
                            .background(Brush.horizontalGradient(listOf(KtvColors.NeonCyan, KtvColors.NeonPink)))
                    )
                }
            }
            KtvText(text = formatDurationMs(uiState.durationMs), fontSize = 12.sp, color = KtvColors.TextSecondary)
        }

        // Direct 3-stem Volume Mixers right in the main deck!
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            KtvVolumeSlider(
                label = "主音量",
                value = uiState.masterVolume,
                minValue = 0f,
                maxValue = 1.5f,
                accent = KtvColors.Gold,
                onValueChange = { engine.setMasterVolume(it) },
                modifier = Modifier.weight(1f)
            )
            KtvVolumeSlider(
                label = "伴奏音量",
                value = uiState.accompanimentVolume,
                minValue = 0f,
                maxValue = 1.5f,
                accent = KtvColors.NeonCyan,
                onValueChange = { engine.setAccompanimentVolume(it) },
                modifier = Modifier.weight(1f)
            )
            KtvVolumeSlider(
                label = "人声音量",
                value = uiState.vocalVolume,
                minValue = 0f,
                maxValue = 1.5f,
                accent = KtvColors.NeonPink,
                onValueChange = { engine.setVocalVolume(it) },
                modifier = Modifier.weight(1f)
            )
            if (scoringState.enabled || scoringState.monitorEnabled) {
                KtvVolumeSlider(
                    label = "耳返音量",
                    value = scoringState.monitorVolume,
                    minValue = 0f,
                    maxValue = 1.0f,
                    accent = KtvColors.NeonPurple,
                    onValueChange = { engine.scorer.setMonitorVolume(it) },
                    modifier = Modifier.weight(0.9f)
                )
            }
        }

        // Playback, Accompaniment, Pitch & Mic actions
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                KtvPillButton(
                    label = if (uiState.isPlaying) "⏸ 暂停" else "▶ 播放",
                    active = true,
                    accent = KtvColors.NeonPink,
                    onClick = { engine.togglePlayPause() }
                )
                KtvPillButton(label = "↺ 重唱", onClick = { engine.replayCurrent() })
                KtvPillButton(label = "⏭ 切歌", onClick = { engine.nextSong() })
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val vocalLabel = when {
                    uiState.vocalVolume <= 0.03f && uiState.accompanimentMode == AccompanimentMode.PAIRED_INSTRUMENTAL -> "真伴奏"
                    uiState.vocalVolume <= 0.03f && uiState.accompanimentMode == AccompanimentMode.AI_SEPARATED -> "AI纯伴奏"
                    uiState.vocalVolume <= 0.03f -> "纯伴奏"
                    uiState.vocalVolume in 0.1f..0.45f -> "轻导唱"
                    else -> "原唱"
                }
                KtvPillButton(
                    label = vocalLabel,
                    active = uiState.vocalVolume < 0.95f,
                    accent = KtvColors.NeonCyan,
                    onClick = { engine.toggleVocalMode() }
                )
                KtvPillButton(
                    label = "导唱",
                    active = uiState.vocalVolume in 0.1f..0.45f,
                    accent = KtvColors.NeonBlue,
                    onClick = { engine.applyVocalPreset(1.0f, 0.25f, "已切换：轻声导唱") }
                )
                KtvPillButton(label = "降调 -1", onClick = { engine.shiftPitch(-1f) })
                val pitchStr = when {
                    uiState.pitchSemitones > 0f -> "+${uiState.pitchSemitones.toInt()}"
                    uiState.pitchSemitones < 0f -> "${uiState.pitchSemitones.toInt()}"
                    else -> "原调"
                }
                KtvPillButton(
                    label = pitchStr,
                    active = uiState.pitchSemitones != 0f,
                    onClick = { engine.setPitchSemitones(0f) }
                )
                KtvPillButton(label = "升调 +1", onClick = { engine.shiftPitch(1f) })
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                KtvPillButton(
                    label = if (scoringState.enabled) "🎤 打分:${scoringState.totalScore}" else "🎤 开麦打分",
                    active = scoringState.enabled,
                    accent = KtvColors.Emerald,
                    onClick = { engine.scorer.setEnabled(!scoringState.enabled) }
                )
                KtvPillButton(
                    label = if (scoringState.monitorEnabled) "🎧 耳返:开" else "🎧 耳返",
                    active = scoringState.monitorEnabled,
                    accent = KtvColors.NeonPurple,
                    onClick = { engine.scorer.setMonitorEnabled(!scoringState.monitorEnabled) }
                )
                KtvPillButton(label = "音效 / 设置", onClick = onOpenTuning)
            }
        }
    }
}
