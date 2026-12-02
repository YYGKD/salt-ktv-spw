package com.saltktv.spw.ktv.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.saltktv.spw.ktv.KtvEngine
import com.saltktv.spw.ktv.lyrics.KaraokeLyrics
import com.saltktv.spw.ktv.remote.LanKtvServer
import com.saltktv.spw.ktv.scoring.LiveScoringState
import com.saltktv.spw.ktv.ui.design.KtvActionButton
import com.saltktv.spw.ktv.ui.design.KtvIconType
import com.saltktv.spw.ktv.ui.design.KtvPalette
import com.saltktv.spw.ktv.ui.design.KtvRadius
import com.saltktv.spw.ktv.ui.design.KtvText
import com.saltktv.spw.ktv.ui.design.rememberCoverVisuals
import com.saltktv.spw.ktv.ui.stage.AmbientBackdrop
import com.saltktv.spw.ktv.ui.stage.EmbeddedTopDragStrip
import com.saltktv.spw.ktv.ui.stage.StageControlDeck
import com.saltktv.spw.ktv.ui.stage.StageMixerPopover
import com.saltktv.spw.ktv.ui.stage.StageTopBar
import kotlinx.coroutines.delay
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

class KtvStageWindow(
    private val engine: KtvEngine,
    private val lanServer: LanKtvServer
) : AutoCloseable {

    @Volatile
    private var frame: ComposeWindow? = null
    private var fullscreen = false
    private val closed = AtomicBoolean(false)
    private var suppressLeaveOnNextClose = false

    @Volatile
    var onRequestDockToEmbedded: (() -> Unit)? = null

    @Volatile
    var isEmbeddedAvailableProvider: () -> Boolean = { false }

    @Volatile
    var onUiDefaultsChanged: ((centered: Boolean, showTranslation: Boolean, openPicker: Boolean) -> Unit)? = null

    var showPickerState = mutableStateOf(true)
    var centeredLyricsState = mutableStateOf(false)
    var showTranslationState = mutableStateOf(true)
    var showQrModalState = mutableStateOf(false)
    var showTuningModalState = mutableStateOf(false)
    var showMixerPopoverState = mutableStateOf(false)
    private val isSearchFocusedState = mutableStateOf(false)

    private fun notifyUiDefaultsChanged() {
        onUiDefaultsChanged?.invoke(
            centeredLyricsState.value,
            showTranslationState.value,
            showPickerState.value
        )
    }

    private fun resetTransientOverlays() {
        showQrModalState.value = false
        showTuningModalState.value = false
        showMixerPopoverState.value = false
        isSearchFocusedState.value = false
    }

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
                    showMixerPopoverState.value -> showMixerPopoverState.value = false
                    onExitEmbedded != null -> {
                        resetTransientOverlays()
                        onExitEmbedded()
                    }
                    isFullscreenActive -> onToggleFs()
                    else -> return false
                }
                true
            }
            KeyEvent.VK_SPACE -> {
                if (event.modifiersEx != 0 || isSearchFocusedState.value || hasOpenModalOrScore()) {
                    return false
                }
                engine.togglePlayPause()
                true
            }
            KeyEvent.VK_LEFT -> {
                if (event.modifiersEx != 0 || isSearchFocusedState.value || hasOpenModalOrScore()) return false
                engine.seekTo((engine.rawPlaybackTimeMs() - 5000L).coerceAtLeast(0L))
                true
            }
            KeyEvent.VK_RIGHT -> {
                if (event.modifiersEx != 0 || isSearchFocusedState.value || hasOpenModalOrScore()) return false
                engine.seekTo(engine.rawPlaybackTimeMs() + 5000L)
                true
            }
            KeyEvent.VK_OPEN_BRACKET -> {
                if (event.modifiersEx != 0 || isSearchFocusedState.value || hasOpenModalOrScore()) return false
                engine.shiftPitch(-1f)
                true
            }
            KeyEvent.VK_CLOSE_BRACKET -> {
                if (event.modifiersEx != 0 || isSearchFocusedState.value || hasOpenModalOrScore()) return false
                engine.shiftPitch(1f)
                true
            }
            else -> false
        }
    }

    fun isStandaloneOpen(): Boolean = frame?.isDisplayable == true

    fun hasOpenModalOrScore(): Boolean =
        showQrModalState.value ||
            showTuningModalState.value ||
            showMixerPopoverState.value ||
            engine.uiState.value.finishedScoreSummary != null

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
            showMixerPopoverState.value -> {
                showMixerPopoverState.value = false
                true
            }
            else -> false
        }
    }

    fun open(enterKtvAudioMode: Boolean = true) {
        if (closed.get()) return
        SwingUtilities.invokeLater {
            if (closed.get()) return@invokeLater
            val existing = frame
            if (existing != null) {
                val wasHidden = !existing.isVisible || (existing.extendedState and JFrame.ICONIFIED != 0)
                if (existing.extendedState and JFrame.ICONIFIED != 0) {
                    existing.extendedState = existing.extendedState and JFrame.ICONIFIED.inv()
                }
                existing.isVisible = true
                existing.toFront()
                if (wasHidden && enterKtvAudioMode) {
                    engine.onEnterKtvMode()
                }
                return@invokeLater
            }
            if (enterKtvAudioMode) {
                engine.onEnterKtvMode()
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
            onTogglePicker = {
                showPickerState.value = !showPickerState.value
                notifyUiDefaultsChanged()
            },
            centeredLyrics = centeredLyricsState.value,
            onToggleCenteredLyrics = {
                centeredLyricsState.value = !centeredLyricsState.value
                notifyUiDefaultsChanged()
            },
            showTranslation = showTranslationState.value,
            onToggleTranslation = {
                showTranslationState.value = !showTranslationState.value
                notifyUiDefaultsChanged()
            },
            showQrModal = showQrModalState.value,
            onSetQrModal = { open ->
                if (open) lanServer.refreshLanUrls()
                showQrModalState.value = open
            },
            showTuningModal = showTuningModalState.value,
            onSetTuningModal = { showTuningModalState.value = it },
            onToggleFullscreen = onToggleHostMaximize,
            onPopOutStandalone = onPopOutStandalone,
            onCloseEmbedded = {
                resetTransientOverlays()
                onCloseEmbedded()
            },
            showMixerPopover = showMixerPopoverState.value,
            onSetMixerPopover = { showMixerPopoverState.value = it },
            onSearchFocusChanged = { isSearchFocusedState.value = it }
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
                onTogglePicker = {
                    showPickerState.value = !showPickerState.value
                    notifyUiDefaultsChanged()
                },
                centeredLyrics = centeredLyricsState.value,
                onToggleCenteredLyrics = {
                    centeredLyricsState.value = !centeredLyricsState.value
                    notifyUiDefaultsChanged()
                },
                showTranslation = showTranslationState.value,
                onToggleTranslation = {
                    showTranslationState.value = !showTranslationState.value
                    notifyUiDefaultsChanged()
                },
                showQrModal = showQrModalState.value,
                onSetQrModal = { open ->
                    if (open) lanServer.refreshLanUrls()
                    showQrModalState.value = open
                },
                showTuningModal = showTuningModalState.value,
                onSetTuningModal = { showTuningModalState.value = it },
                onToggleFullscreen = { toggleFullscreen() },
                onDockEmbedded = dockCallback,
                showMixerPopover = showMixerPopoverState.value,
                onSetMixerPopover = { showMixerPopoverState.value = it },
                onSearchFocusChanged = { isSearchFocusedState.value = it }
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
                        resetTransientOverlays()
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
    onCloseEmbedded: (() -> Unit)? = null,
    showMixerPopover: Boolean? = null,
    onSetMixerPopover: ((Boolean) -> Unit)? = null,
    onSearchFocusChanged: (Boolean) -> Unit = {}
) {
    val uiState by engine.uiState.collectAsState()
    val libraryState by engine.libraryIndex.state.collectAsState()
    val queue by engine.queueManager.queue.collectAsState()
    val history by engine.queueManager.history.collectAsState()
    val scoringState by engine.scoringState.collectAsState()
    val preseparationState by engine.preseparationState.collectAsState()
    val serverState by lanServer.state.collectAsState()

    var localMixerOpen by remember { mutableStateOf(false) }
    val mixerOpen = showMixerPopover ?: localMixerOpen
    val setMixerOpen: (Boolean) -> Unit = onSetMixerPopover ?: { localMixerOpen = it }

    // Separate raw audio clock (progress bar) from lyrics-offset clock (lyrics rendering).
    val rawTimeState = remember(uiState.activeTrack?.path) {
        mutableLongStateOf(engine.rawPlaybackTimeMs())
    }
    val lyricsTimeState = remember(uiState.activeTrack?.path) {
        mutableLongStateOf(engine.effectiveLyricsTimeMs())
    }
    LaunchedEffect(uiState.activeTrack?.path, uiState.isPlaying, uiState.lyricsOffsetMs, uiState.mode) {
        rawTimeState.longValue = engine.rawPlaybackTimeMs()
        lyricsTimeState.longValue = engine.effectiveLyricsTimeMs()
        if (!uiState.isPlaying) return@LaunchedEffect
        while (true) {
            withFrameNanos {
                rawTimeState.longValue = engine.rawPlaybackTimeMs()
                lyricsTimeState.longValue = engine.effectiveLyricsTimeMs()
            }
        }
    }

    // Auto-fading transient stage status hint toast (surfaces audio errors, pitch alerts, skip intro, etc.)
    var visibleHint by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(uiState.statusHint) {
        val hint = uiState.statusHint
        if (hint.isNullOrBlank()) {
            visibleHint = null
        } else {
            visibleHint = hint
            delay(2800L)
            if (visibleHint == hint) {
                visibleHint = null
            }
        }
    }

    val coverVisuals = rememberCoverVisuals(uiState.activeTrack?.path, uiState.coverBytes)

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(KtvPalette.CanvasBase)
    ) {
        val pickerWidth = if (maxWidth < 1120.dp) 350.dp else 420.dp
        var controlDeckHeightPx by remember { mutableIntStateOf(0) }

        AmbientBackdrop(
            coverBitmap = coverVisuals.bitmap,
            ambientColors = coverVisuals.ambient,
            audioPulseProvider = { engine.stagePlayer.latestAudioLevel() }
        )

        Column(modifier = Modifier.fillMaxSize()) {
            // Preserve SPW's native 40dp PlatformCaptionBarHitTest drag/double-click zone cleanly
            if (isEmbeddedInHost) {
                EmbeddedTopDragStrip()
            }

            Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        StageTopBar(
                            uiState = uiState,
                            coverBitmap = coverVisuals.bitmap,
                            nextQueuedTitle = queue.firstOrNull()?.item?.title,
                            queueCount = queue.size,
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
                            onOpenQr = {
                                setMixerOpen(false)
                                onSetQrModal(true)
                            },
                            onPopOutStandalone = onPopOutStandalone,
                            onDockEmbedded = onDockEmbedded,
                            onCloseEmbedded = onCloseEmbedded
                        )

                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                            LiveLyricsStageHost(
                                lyrics = uiState.lyrics,
                                liveTimeProvider = { lyricsTimeState.longValue },
                                audioTimeProvider = { rawTimeState.longValue },
                                centeredMode = centeredLyrics,
                                showTranslation = showTranslation,
                                scoringState = scoringState,
                                activeTrackPath = uiState.activeTrack?.path,
                                sampleContour = { startMs, endMs ->
                                    engine.scorer.sampleReferenceContour(startMs, endMs)
                                },
                                onSeekToLine = { lineStartMs ->
                                    engine.seekTo((lineStartMs - uiState.lyricsOffsetMs).coerceAtLeast(0L))
                                }
                            )

                            // Transient status toast at top-center of stage
                            androidx.compose.animation.AnimatedVisibility(
                                visible = visibleHint != null,
                                enter = fadeIn(tween(150)) + slideInVertically(tween(150)) { -it / 2 },
                                exit = fadeOut(tween(220)) + slideOutVertically(tween(220)) { -it / 2 },
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = 10.dp)
                            ) {
                                val msg = visibleHint
                                if (msg != null) {
                                    val pillShape = RoundedCornerShape(KtvRadius.Pill)
                                    Box(
                                        modifier = Modifier
                                            .clip(pillShape)
                                            .background(KtvPalette.GlassSurfaceElevated)
                                            .border(1.dp, KtvPalette.Cyan.copy(alpha = 0.35f), pillShape)
                                            .padding(horizontal = 14.dp, vertical = 6.dp)
                                    ) {
                                        KtvText(
                                            text = msg,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = KtvPalette.TextPrimary
                                        )
                                    }
                                }
                            }

                            // Floating "跳过前奏 / 间奏" pill during long intro/interlude gaps
                            androidx.compose.animation.AnimatedVisibility(
                                visible = uiState.canSkipIntro,
                                enter = fadeIn(tween(180)) + slideInVertically(tween(180)) { it / 2 },
                                exit = fadeOut(tween(150)) + slideOutVertically(tween(150)) { it / 2 },
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = 12.dp)
                            ) {
                                KtvActionButton(
                                    label = "跳过前奏 / 间奏",
                                    icon = KtvIconType.SkipNext,
                                    active = true,
                                    accent = KtvPalette.Cyan,
                                    onClick = { engine.skipIntroOrInterlude() }
                                )
                            }
                        }

                        StageControlDeck(
                            engine = engine,
                            uiState = uiState,
                            scoringState = scoringState,
                            liveTimeMsProvider = { rawTimeState.longValue },
                            showMixerPopover = mixerOpen,
                            onToggleMixerPopover = { setMixerOpen(!mixerOpen) },
                            onOpenTuning = {
                                setMixerOpen(false)
                                onSetTuningModal(true)
                            },
                            modifier = Modifier.onGloballyPositioned { coords ->
                                controlDeckHeightPx = coords.size.height
                            }
                        )
                    }

                    // Click-outside dismiss scrim + floating 4-stem mixer popover bounded inside stage column
                    if (mixerOpen) {
                        val scrimInteraction = remember { MutableInteractionSource() }
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Transparent)
                                .clickable(interactionSource = scrimInteraction, indication = null) {
                                    setMixerOpen(false)
                                }
                        )
                    }

                    val deckHeightDp = with(LocalDensity.current) { controlDeckHeightPx.toDp() }
                    androidx.compose.animation.AnimatedVisibility(
                        visible = mixerOpen,
                        enter = fadeIn(tween(150)) + slideInVertically(tween(150)) { it / 5 },
                        exit = fadeOut(tween(120)) + slideOutVertically(tween(120)) { it / 5 },
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(
                                start = 16.dp,
                                end = 16.dp,
                                bottom = deckHeightDp + 10.dp
                            )
                    ) {
                        StageMixerPopover(
                            engine = engine,
                            uiState = uiState,
                            scoringState = scoringState,
                            onClose = { setMixerOpen(false) }
                        )
                    }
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
                        panelWidth = pickerWidth,
                        onSearchFocusChanged = onSearchFocusChanged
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
                onClose = { engine.dismissScoreSummary() },
                autoAdvanceRemainingSec = uiState.autoAdvanceRemainingSec,
                onCancelAutoAdvance = { engine.cancelAutoAdvance() }
            )
        }
    }
}

@Composable
private fun LiveLyricsStageHost(
    lyrics: KaraokeLyrics,
    liveTimeProvider: () -> Long,
    audioTimeProvider: () -> Long,
    centeredMode: Boolean,
    showTranslation: Boolean,
    scoringState: LiveScoringState,
    activeTrackPath: String?,
    sampleContour: (Long, Long) -> List<Pair<Long, Float>>,
    onSeekToLine: (Long) -> Unit
) {
    val liveTimeMs = liveTimeProvider()
    val audioTimeMs = audioTimeProvider()
    // Quantize melody contour lookups to 250ms buckets on raw audio clock so pitch ribbon stays aligned even with lyricsOffsetMs!
    val contourBucket = audioTimeMs / 250L
    val refContour = remember(activeTrackPath, contourBucket, scoringState.enabled) {
        if (scoringState.enabled) {
            val bucketMs = contourBucket * 250L
            sampleContour(bucketMs - 1400L, bucketMs + 3200L)
        } else {
            emptyList()
        }
    }
    key(activeTrackPath) {
        KtvLyricsStage(
            lyrics = lyrics,
            positionMs = liveTimeMs,
            centeredMode = centeredMode,
            showTranslation = showTranslation,
            scoringState = scoringState,
            referenceContour = refContour,
            onSeekToLine = onSeekToLine,
            audioPositionMs = audioTimeMs
        )
    }
}
