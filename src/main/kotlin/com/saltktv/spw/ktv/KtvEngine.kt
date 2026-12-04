package com.saltktv.spw.ktv

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint
import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.LyricsLine
import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import com.xuncorp.spw.workshop.api.PluginPermission
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.saltktv.spw.ktv.audio.AccompanimentMatcher
import com.saltktv.spw.ktv.audio.AccompanimentMode
import com.saltktv.spw.ktv.audio.BassOutputDevice
import com.saltktv.spw.ktv.audio.BassStagePlayer
import com.saltktv.spw.ktv.audio.KtvRecorder
import com.saltktv.spw.ktv.audio.PreseparationState
import com.saltktv.spw.ktv.audio.RecordedTake
import com.saltktv.spw.ktv.audio.SeparationStatus
import com.saltktv.spw.ktv.library.KtvQueueManager
import com.saltktv.spw.ktv.library.LibraryIndex
import com.saltktv.spw.ktv.library.SongPref
import com.saltktv.spw.ktv.library.SongPrefsStore
import com.saltktv.spw.ktv.library.SongScoreSummary
import com.saltktv.spw.ktv.lyrics.KaraokeLine
import com.saltktv.spw.ktv.lyrics.KaraokeLyrics
import com.saltktv.spw.ktv.lyrics.LyricsResolver
import com.saltktv.spw.ktv.lyrics.PlaybackTimeline
import com.saltktv.spw.ktv.scoring.LiveScoringState
import com.saltktv.spw.ktv.scoring.MicrophoneScorer
import com.saltktv.spw.ktv.scoring.ReferenceMelodyExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.awt.FileDialog
import java.awt.Frame
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.concurrent.atomic.AtomicLong
import javax.swing.SwingUtilities
import kotlin.math.abs

enum class KtvEngineMode {
    FOLLOW_SPW,
    STAGE_ENGINE
}

data class OrderFeedback(
    val id: Long,
    val trackId: String,
    val message: String
)

data class KtvUiState(
    val mode: KtvEngineMode = KtvEngineMode.FOLLOW_SPW,
    val activeTrack: MediaItem? = null,
    val coverBytes: ByteArray? = null,
    val lyrics: KaraokeLyrics = KaraokeLyrics.EMPTY,
    val isPlaying: Boolean = false,
    val durationMs: Long = 0L,
    val lyricsOffsetMs: Long = 0L,
    val accompanimentMode: AccompanimentMode = AccompanimentMode.ORIGINAL,
    val hasPairedInstrumental: Boolean = false,
    val pitchSemitones: Float = 0f,
    val masterVolume: Float = 1.0f,
    val accompanimentVolume: Float = 1.0f,
    val vocalVolume: Float = 1.0f,
    val aiPreseparationEnabled: Boolean = true,
    val separationStatus: SeparationStatus = SeparationStatus(),
    val bassAvailable: Boolean = false,
    val pitchShiftSupported: Boolean = false,
    val outputDevices: List<BassOutputDevice> = emptyList(),
    val selectedOutputDeviceIndex: Int = -1,
    val activeOutputDeviceName: String = "跟随当前输出设备",
    val statusHint: String? = null,
    val sidebarStatus: String? = null,
    val orderFeedback: OrderFeedback? = null,
    val finishedScoreSummary: SongScoreSummary? = null,
    val scoreTrackTitle: String? = null,
    val lastRecording: RecordedTake? = null,
    val isPreviewPlaying: Boolean = false,
    val previewPositionMs: Long = 0L,
    val previewDurationMs: Long = 0L,
    val recordingSaveMessage: String? = null,
    val recordingSyncOffsetMs: Long = 0L,
    val autoAdvanceRemainingSec: Int? = null,
    val canSkipIntro: Boolean = false
)

class KtvEngine : AutoCloseable {

    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val libraryIndex = LibraryIndex(scope)
    val queueManager = KtvQueueManager()
    val songPrefsStore = SongPrefsStore()
    val recorder = KtvRecorder()
    val stagePlayer = BassStagePlayer(recorder = recorder)
    val timeline = PlaybackTimeline()

    @Volatile
    var onAiPreseparationUserChanged: ((Boolean) -> Unit)? = null

    private val queueStateFile: Path = SongPrefsStore.defaultDataDir().resolve("queue_state.json")

    @Volatile
    private var persistenceEnabled: Boolean = false

    @Volatile
    private var queueRestoredFromDisk: Boolean = false

    private val queueActionLock = Any()

    private val _uiState = MutableStateFlow(
        KtvUiState(
            bassAvailable = stagePlayer.isAvailable,
            pitchShiftSupported = stagePlayer.supportsPitchShift,
            aiPreseparationEnabled = stagePlayer.isAiPreseparationEnabled()
        )
    )
    val uiState: StateFlow<KtvUiState> = _uiState.asStateFlow()

    val preseparationState: StateFlow<PreseparationState> = stagePlayer.preseparationState

    val scorer = MicrophoneScorer(
        bassProvider = { stagePlayer.bassNativeOrNull() },
        wasapiProvider = { stagePlayer.wasapiNativeOrNull() },
        targetOutputDeviceSupplier = { stagePlayer.resolvedOutputDeviceInfo() },
        positionSupplier = { effectiveLyricsTimeMs() },
        activeLineSupplier = { currentActiveLine() },
        isPlayingSupplier = { _uiState.value.isPlaying },
        pitchShiftSupplier = { _uiState.value.pitchSemitones },
        micSampleSink = { samples, count -> recorder.pushMicSamples(samples, count) },
        audioPositionSupplier = { rawPlaybackTimeMs() }
    )
    val scoringState: StateFlow<LiveScoringState> = scorer.state

    @Volatile
    private var hostMediaItem: MediaItem? = null

    @Volatile
    private var hostSpwLyrics: KaraokeLyrics = KaraokeLyrics.EMPTY

    @Volatile
    private var hostIsPlaying: Boolean = false

    @Volatile
    private var hostIsPlayingAuthoritative: Boolean = false

    @Volatile
    private var hostPositionMs: Long = 0L

    private val trackGeneration = AtomicLong(0L)
    private val trackOpenMutex = Mutex()

    @Volatile
    private var trackLoadJob: Job? = null

    @Volatile
    private var autoAdvanceJob: Job? = null

    @Volatile
    private var melodyJob: Job? = null

    @Volatile
    private var stemMelodyJob: Job? = null

    @Volatile
    private var lyricsJob: Job? = null

    @Volatile
    private var stageTickerJob: Job? = null

    @Volatile
    private var hostPollJob: Job? = null

    @Volatile
    private var closed = false

    @Volatile
    private var lastSyncedSpwVolume: Float? = null

    @Volatile
    private var userAdjustedKtvMasterVolume: Boolean = false

    @Volatile
    private var defaultAutoMicOnEnter: Boolean = false

    @Volatile
    private var defaultAutoMonitorOnEnter: Boolean = false

    private val feedbackCounter = AtomicLong(0L)

    init {
        stagePlayer.onOutputDeviceRebound = {
            scorer.rebindMonitorOutputDevice()
            refreshOutputDevicesState()
        }
        stagePlayer.onStemsUpdated = { trackPath, origPcm, instPcm, blockReady ->
            val genSnap = trackGeneration.get()
            stemMelodyJob?.cancel()
            stemMelodyJob = scope.launch(Dispatchers.Default) {
                if (closed || trackGeneration.get() != genSnap) return@launch
                if (_uiState.value.activeTrack?.path != trackPath.toString()) return@launch
                val updated = ReferenceMelodyExtractor.extractFromStems(
                    origPcm = origPcm,
                    instPcm = instPcm,
                    blockReady = blockReady,
                    lyrics = _uiState.value.lyrics
                )
                if (!closed && trackGeneration.get() == genSnap && _uiState.value.activeTrack?.path == trackPath.toString()) {
                    melodyJob?.cancel()
                    scorer.setReferenceTrack(updated, isIsolatedStem = true)
                }
            }
        }
        refreshOutputDevicesState()
        scope.launch(Dispatchers.Default) {
            queueManager.queue.collect { list ->
                stagePlayer.updatePreseparationQueue(list.map { it.item.path to it.item.title })
                if (persistenceEnabled && queueRestoredFromDisk) {
                    launch(Dispatchers.IO) { runCatching { queueManager.saveTo(queueStateFile) } }
                }
            }
        }
        scope.launch(Dispatchers.Default) {
            queueManager.history.collect {
                if (persistenceEnabled && queueRestoredFromDisk) {
                    launch(Dispatchers.IO) { runCatching { queueManager.saveTo(queueStateFile) } }
                }
            }
        }
        scope.launch(Dispatchers.Default) {
            var lastSavedMic: String? = null
            var lastSavedGain = -1f
            var lastSavedMonVol = -1f
            var lastSavedReverb = -1f
            scorer.state.collect { st ->
                if (!persistenceEnabled) return@collect
                if (st.selectedDeviceName != lastSavedMic ||
                    abs(st.micGain - lastSavedGain) > 0.01f ||
                    abs(st.monitorVolume - lastSavedMonVol) > 0.01f ||
                    abs(st.reverbLevel - lastSavedReverb) > 0.01f
                ) {
                    lastSavedMic = st.selectedDeviceName
                    lastSavedGain = st.micGain
                    lastSavedMonVol = st.monitorVolume
                    lastSavedReverb = st.reverbLevel
                    launch(Dispatchers.IO) {
                        songPrefsStore.updateRuntimeAudioPrefs { cur ->
                            cur.copy(
                                micDeviceName = st.selectedDeviceName,
                                micGain = st.micGain,
                                monitorVolume = st.monitorVolume,
                                reverbLevel = st.reverbLevel
                            )
                        }
                    }
                }
            }
        }
    }

    fun initializeFromHost() {
        persistenceEnabled = true
        restoreRuntimeAudioPrefs()
        libraryIndex.refresh()
        scope.launch(Dispatchers.IO) {
            libraryIndex.state.collect { lib ->
                if (!queueRestoredFromDisk && !lib.loading && (lib.tracks.isNotEmpty() || !lib.permissionGranted)) {
                    queueRestoredFromDisk = true
                    if (lib.tracks.isNotEmpty() && queueManager.queue.value.isEmpty() && queueManager.history.value.isEmpty()) {
                        runCatching {
                            queueManager.loadFrom(queueStateFile) { id, path ->
                                libraryIndex.findById(id) ?: libraryIndex.findByPath(path)
                            }
                        }
                    }
                }
            }
        }
        stagePlayer.ensureAiReadyAsync()
        syncVolumeFromSpw(force = false)
        refreshOutputDevicesState()
        scorer.refreshDevices()
        scope.launch(Dispatchers.IO) {
            syncHostCurrentSnapshot()
        }
        startStageTicker()
        startHostSnapshotPoller()
    }

    private fun restoreRuntimeAudioPrefs() {
        val prefs = runCatching { songPrefsStore.getRuntimeAudioPrefs() }.getOrNull() ?: return
        scorer.setMicGain(prefs.micGain)
        scorer.setMonitorVolume(prefs.monitorVolume)
        scorer.setReverbLevel(prefs.reverbLevel)
        if (!prefs.micDeviceName.isNullOrBlank()) {
            scorer.setDeviceName(prefs.micDeviceName)
        }
        setRecordingSyncOffsetMs(prefs.recordingSyncOffsetMs, persist = false)
        if (prefs.outputDeviceIndex > 1) {
            val valid = stagePlayer.listOutputDevices().any { it.index == prefs.outputDeviceIndex }
            if (valid) {
                stagePlayer.switchOutputDevice(prefs.outputDeviceIndex)
            }
        }
    }

    fun updateSidebarStatus(status: String) {
        _uiState.update { it.copy(sidebarStatus = status) }
    }

    fun setAiPreseparationEnabled(enabled: Boolean, fromUser: Boolean = true) {
        stagePlayer.setAiPreseparationEnabled(enabled)
        if (fromUser) {
            onAiPreseparationUserChanged?.invoke(enabled)
        }
        _uiState.update {
            it.copy(
                aiPreseparationEnabled = enabled,
                statusHint = if (enabled) {
                    "已开启 AI 后台预分离（按已点歌单顺序预处理）"
                } else {
                    "已关闭 AI 后台预分离（切伴奏/导唱时按需分离）"
                }
            )
        }
    }

    fun configureMicDefaults(autoMicOnEnter: Boolean, autoMonitorOnEnter: Boolean) {
        defaultAutoMicOnEnter = autoMicOnEnter
        defaultAutoMonitorOnEnter = autoMonitorOnEnter
    }

    fun onEnterKtvMode() {
        syncVolumeFromSpw(force = false)
        refreshOutputDevicesState()
        scorer.refreshDevices()
        if (defaultAutoMonitorOnEnter) {
            scorer.setMonitorEnabled(true)
        } else if (defaultAutoMicOnEnter && !scorer.state.value.enabled) {
            scorer.start()
        }
        runCatching { WorkshopApi.playback.pause() }
        hostIsPlaying = false
        hostIsPlayingAuthoritative = true
        val state = _uiState.value
        if (state.mode == KtvEngineMode.FOLLOW_SPW) {
            timeline.onIsPlayingChanged(false)
            _uiState.update { cur ->
                if (cur.mode != KtvEngineMode.FOLLOW_SPW) cur
                else cur.copy(
                    isPlaying = false,
                    statusHint = if (cur.activeTrack != null) {
                        "已暂停 SPW 原播放 · 可在右侧点歌，或点 ▶ 演唱当前曲目"
                    } else {
                        "已进入 KTV 模式 · 请在右侧点歌台点歌"
                    }
                )
            }
        }
    }

    fun onLeaveKtvMode() {
        cancelAutoAdvance()
        stopRecordingPreview()
        scorer.setMonitorEnabled(false)
        scorer.stop()
        val state = _uiState.value
        if (state.mode == KtvEngineMode.STAGE_ENGINE && stagePlayer.isPlaying()) {
            stagePlayer.pause()
            timeline.onIsPlayingChanged(false)
            _uiState.update { cur ->
                if (cur.mode != KtvEngineMode.STAGE_ENGINE) cur
                else cur.copy(
                    isPlaying = false,
                    statusHint = "已离开 KTV，舞台播放与耳返已自动关闭"
                )
            }
        }
    }

    fun refreshOutputDevices(): List<BassOutputDevice> {
        refreshOutputDevicesState()
        return _uiState.value.outputDevices
    }

    fun switchOutputDevice(deviceIndex: Int) {
        stagePlayer.switchOutputDevice(deviceIndex)
        scorer.rebindMonitorOutputDevice()
        refreshOutputDevicesState()
        if (persistenceEnabled) {
            scope.launch(Dispatchers.IO) {
                songPrefsStore.updateRuntimeAudioPrefs { it.copy(outputDeviceIndex = deviceIndex) }
            }
        }
        val activeName = _uiState.value.activeOutputDeviceName
        _uiState.update { it.copy(statusHint = "音频输出已切换至：$activeName") }
    }

    private fun refreshOutputDevicesState() {
        val list = stagePlayer.listOutputDevices()
        val selected = stagePlayer.selectedOutputDevice
        val resolvedName = stagePlayer.resolvedOutputDeviceInfo()?.name
        val activeName = if (selected <= 0) {
            if (resolvedName != null) "跟随系统/SPW ($resolvedName)" else "跟随系统/SPW 默认"
        } else {
            list.firstOrNull { it.index == selected }?.name ?: resolvedName ?: "设备 #$selected"
        }
        _uiState.update {
            it.copy(
                outputDevices = list,
                selectedOutputDeviceIndex = selected,
                activeOutputDeviceName = activeName
            )
        }
    }

    private fun syncVolumeFromSpw(force: Boolean) {
        val spwVol = readSpwPlayerVolume()?.coerceIn(0f, 1.0f) ?: return
        val prevSynced = lastSyncedSpwVolume
        val spwChanged = prevSynced == null || abs(spwVol - prevSynced) > 0.005f
        if (force || !userAdjustedKtvMasterVolume || spwChanged) {
            lastSyncedSpwVolume = spwVol
            userAdjustedKtvMasterVolume = false
            stagePlayer.setMasterVolume(spwVol)
            _uiState.update { it.copy(masterVolume = stagePlayer.masterVolume) }
        }
    }

    private fun readSpwPlayerVolume(): Float? {
        return runCatching {
            val cls = Class.forName("com.xuncorp.voxzen.util.AppConfig")
            val inst = cls.getField("INSTANCE").get(null)
            (cls.getMethod("getVolume").invoke(inst) as? Number)?.toFloat()
        }.getOrNull()
    }

    fun rawPlaybackTimeMs(): Long {
        return timeline.currentTimeMs().coerceAtLeast(0L)
    }

    fun effectiveLyricsTimeMs(): Long {
        val raw = timeline.currentTimeMs()
        return (raw + _uiState.value.lyricsOffsetMs).coerceAtLeast(0L)
    }

    fun skipIntroOrInterlude(): Boolean {
        val state = _uiState.value
        val nextStart = state.lyrics.nextSingingLineStartMs(effectiveLyricsTimeMs()) ?: return false
        val targetAudioMs = (nextStart - 2500L - state.lyricsOffsetMs).coerceAtLeast(0L)
        seekTo(targetAudioMs)
        _uiState.update { it.copy(canSkipIntro = false, statusHint = "已跳过前奏 / 间奏") }
        return true
    }

    fun cancelAutoAdvance() {
        autoAdvanceJob?.cancel()
        autoAdvanceJob = null
        _uiState.update { it.copy(autoAdvanceRemainingSec = null) }
    }

    fun currentActiveLine(): KaraokeLine? {
        val lyrics = _uiState.value.lyrics
        val idx = lyrics.activeLineIndexAt(effectiveLyricsTimeMs())
        return lyrics.lines.getOrNull(idx)
    }

    // --- Recording Preview & Save ---

    fun toggleRecordingPreview() {
        cancelAutoAdvance()
        val take = _uiState.value.lastRecording ?: return
        if (!Files.isRegularFile(take.file)) {
            _uiState.update { it.copy(recordingSaveMessage = "未找到录音文件") }
            return
        }
        if (stagePlayer.isPreviewPlaying()) {
            val pausedAt = stagePlayer.getPreviewPositionMs()
            stagePlayer.stopPreview()
            _uiState.update {
                it.copy(
                    isPreviewPlaying = false,
                    previewPositionMs = pausedAt.coerceIn(0L, (it.previewDurationMs.takeIf { d -> d > 0L } ?: take.durationMs).coerceAtLeast(1L))
                )
            }
        } else {
            val knownDur = _uiState.value.previewDurationMs.takeIf { it > 0L } ?: take.durationMs
            val startAt = _uiState.value.previewPositionMs.takeIf {
                it in 1L until (knownDur - 250L).coerceAtLeast(1L)
            } ?: 0L
            val dur = stagePlayer.startPreview(take.file, startPositionMs = startAt)
            _uiState.update {
                it.copy(
                    isPreviewPlaying = dur > 0L,
                    previewPositionMs = startAt.coerceIn(0L, dur.coerceAtLeast(1L)),
                    previewDurationMs = if (dur > 0L) dur else take.durationMs,
                    recordingSaveMessage = null
                )
            }
        }
    }

    fun seekRecordingPreview(positionMs: Long) {
        cancelAutoAdvance()
        val take = _uiState.value.lastRecording ?: return
        if (!Files.isRegularFile(take.file)) return
        val total = _uiState.value.previewDurationMs.takeIf { it > 0L } ?: take.durationMs.coerceAtLeast(1L)
        val clamped = positionMs.coerceIn(0L, total)
        if (stagePlayer.isPreviewPlaying()) {
            val actual = stagePlayer.seekPreview(clamped)
            _uiState.update { it.copy(previewPositionMs = actual) }
        } else {
            val dur = stagePlayer.startPreview(take.file, startPositionMs = clamped)
            _uiState.update {
                it.copy(
                    isPreviewPlaying = dur > 0L,
                    previewPositionMs = clamped.coerceIn(0L, dur.coerceAtLeast(1L)),
                    previewDurationMs = if (dur > 0L) dur else take.durationMs,
                    recordingSaveMessage = null
                )
            }
        }
    }

    fun setRecordingSyncOffsetMs(offsetMs: Long, persist: Boolean = true) {
        val clamped = offsetMs.coerceIn(-300L, 300L)
        recorder.recordingSyncOffsetMs = clamped
        _uiState.update { it.copy(recordingSyncOffsetMs = clamped) }
        if (persist && persistenceEnabled) {
            scope.launch(Dispatchers.IO) {
                songPrefsStore.updateRuntimeAudioPrefs { it.copy(recordingSyncOffsetMs = clamped) }
            }
        }
    }

    fun stopRecordingPreview() {
        stagePlayer.stopPreview()
        _uiState.update {
            it.copy(isPreviewPlaying = false, previewPositionMs = 0L)
        }
    }

    fun saveLastRecordingWithDialog() {
        autoAdvanceJob?.cancel()
        autoAdvanceJob = null
        val take = _uiState.value.lastRecording ?: return
        if (!Files.isRegularFile(take.file)) {
            _uiState.update { it.copy(recordingSaveMessage = "未找到录音文件") }
            return
        }
        val safeTitle = take.trackTitle.replace(Regex("""[\\/:*?"<>|]"""), "_").ifBlank { "KTV录音" }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss").format(Date())
        val defaultName = "$safeTitle-$stamp.wav"
        val defaultDir = Path.of(System.getProperty("user.home"), "Music", "SaltKTV")

        SwingUtilities.invokeLater {
            runCatching { Files.createDirectories(defaultDir) }
            val dialog = FileDialog(null as Frame?, "保存 KTV 录音 (.wav)", FileDialog.SAVE)
            dialog.directory = defaultDir.toAbsolutePath().toString()
            dialog.file = defaultName
            dialog.isVisible = true
            val selectedFile = dialog.file ?: return@invokeLater
            val selectedDir = dialog.directory ?: defaultDir.toAbsolutePath().toString()
            var target = Path.of(selectedDir, selectedFile)
            if (!target.fileName.toString().lowercase().endsWith(".wav")) {
                target = target.resolveSibling("${target.fileName}.wav")
            }
            scope.launch(Dispatchers.IO) {
                runCatching {
                    target.parent?.let { Files.createDirectories(it) }
                    Files.copy(take.file, target, StandardCopyOption.REPLACE_EXISTING)
                }.onSuccess {
                    _uiState.update { it.copy(recordingSaveMessage = "已保存：${target.toAbsolutePath()}") }
                }.onFailure { err ->
                    _uiState.update { it.copy(recordingSaveMessage = "保存失败：${err.message ?: err::class.simpleName}") }
                }
            }
        }
    }

    fun saveLastRecordingTo(destination: Path): Result<Path> {
        val take = _uiState.value.lastRecording
            ?: return Result.failure(IllegalStateException("没有可保存的录音"))
        return runCatching {
            destination.parent?.let { Files.createDirectories(it) }
            Files.copy(take.file, destination, StandardCopyOption.REPLACE_EXISTING)
            destination
        }.onSuccess { saved ->
            _uiState.update { it.copy(recordingSaveMessage = "已保存：${saved.toAbsolutePath()}") }
        }
    }

    // --- Host SPW PlaybackExtension callbacks ---

    fun onHostStateChanged(state: PlaybackExtensionPoint.State) {
        when (state) {
            PlaybackExtensionPoint.State.Idle -> {
                hostIsPlaying = false
                if (_uiState.value.mode == KtvEngineMode.FOLLOW_SPW) {
                    timeline.onIsPlayingChanged(false)
                    _uiState.update { cur ->
                        if (cur.mode != KtvEngineMode.FOLLOW_SPW) cur else cur.copy(isPlaying = false)
                    }
                }
            }
            PlaybackExtensionPoint.State.Buffering -> {
                if (_uiState.value.mode == KtvEngineMode.FOLLOW_SPW) {
                    timeline.onBufferingChanged(true)
                }
            }
            PlaybackExtensionPoint.State.Ready -> {
                if (_uiState.value.mode == KtvEngineMode.FOLLOW_SPW) {
                    timeline.onBufferingChanged(false)
                    scope.launch(Dispatchers.IO) { syncHostCurrentSnapshot() }
                }
            }
            PlaybackExtensionPoint.State.Ended -> {
                hostIsPlaying = false
                if (_uiState.value.mode == KtvEngineMode.FOLLOW_SPW) {
                    timeline.onEnded()
                    _uiState.update { cur ->
                        if (cur.mode != KtvEngineMode.FOLLOW_SPW) cur else cur.copy(isPlaying = false)
                    }
                }
            }
        }
    }

    fun onHostIsPlayingChanged(isPlaying: Boolean) {
        hostIsPlayingAuthoritative = true
        hostIsPlaying = isPlaying
        if (_uiState.value.mode == KtvEngineMode.FOLLOW_SPW) {
            timeline.onIsPlayingChanged(isPlaying)
            _uiState.update { cur ->
                if (cur.mode != KtvEngineMode.FOLLOW_SPW) cur else cur.copy(isPlaying = isPlaying)
            }
            if (isPlaying && _uiState.value.activeTrack == null) {
                scope.launch(Dispatchers.IO) { syncHostCurrentSnapshot() }
            }
        }
    }

    fun onHostSeekTo(positionMs: Long) {
        hostPositionMs = positionMs
        if (_uiState.value.mode == KtvEngineMode.FOLLOW_SPW) {
            timeline.onSeekTo(positionMs)
        }
    }

    fun onHostPositionUpdated(positionMs: Long) {
        hostPositionMs = positionMs
        if (_uiState.value.mode == KtvEngineMode.FOLLOW_SPW) {
            timeline.onPositionUpdated(positionMs, directHardwareClock = false)
        }
    }

    fun onHostBeforeLoadLyrics(mediaItem: MediaItem) {
        val prevPath = hostMediaItem?.path
        hostMediaItem = mediaItem
        if (prevPath != mediaItem.path) {
            hostSpwLyrics = KaraokeLyrics.EMPTY
            hostPositionMs = 0L
            if (_uiState.value.mode == KtvEngineMode.FOLLOW_SPW) {
                scope.launch(Dispatchers.IO) {
                    applyFollowTrack(enrichMediaItem(mediaItem), KaraokeLyrics.EMPTY)
                }
            }
        }
    }

    fun onHostLyricsLinesUpdated(rawLines: List<LyricsLine>) {
        val converted = KaraokeLyrics.fromSpwLyricsLines(rawLines)
        hostSpwLyrics = converted
        if (_uiState.value.mode == KtvEngineMode.FOLLOW_SPW) {
            scope.launch(Dispatchers.IO) {
                val item = resolveCurrentHostMediaItem()
                applyFollowTrack(item, converted)
            }
        }
    }

    // --- KTV Stage & Queue Operations ---

    fun orderSong(item: MediaItem, requestedBy: String = "本机点歌"): Boolean {
        synchronized(queueActionLock) {
            val curState = _uiState.value
            val shouldStartImmediately = curState.mode == KtvEngineMode.FOLLOW_SPW ||
                (queueManager.current.value == null && !curState.isPlaying && trackLoadJob?.isActive != true)
            return if (shouldStartImmediately && stagePlayer.isAvailable) {
                playSongInStageEngine(item, requestedBy, startPosMs = 0L)
                emitOrderFeedback(item.id.ifBlank { item.path }, "▶ 正在唱《${item.title}》")
                true
            } else {
                queueManager.enqueue(item, requestedBy)
                val pos = queueManager.queue.value.size
                emitOrderFeedback(item.id.ifBlank { item.path }, "✓ 已点《${item.title}》(排第 $pos 位)")
                false
            }
        }
    }

    fun playSongNow(item: MediaItem, requestedBy: String = "立即演唱") {
        synchronized(queueActionLock) {
            if (!stagePlayer.isAvailable) {
                _uiState.update {
                    it.copy(statusHint = "BASS 引擎不可用：${stagePlayer.initError?.message ?: "请检查 SPW 安装目录"}")
                }
                return
            }
            playSongInStageEngine(item, requestedBy, startPosMs = 0L)
            emitOrderFeedback(item.id.ifBlank { item.path }, "▶ 正在唱《${item.title}》")
        }
    }

    fun playQueuedSongNow(queueId: Long) {
        synchronized(queueActionLock) {
            val queued = queueManager.popByQueueId(queueId) ?: return
            playSongNow(queued.item, queued.requestedBy)
        }
    }

    fun insertNext(item: MediaItem, requestedBy: String = "本机插播") {
        synchronized(queueActionLock) {
            queueManager.insertNext(item, requestedBy)
            emitOrderFeedback(item.id.ifBlank { item.path }, "⚡ 已插播为下一首：《${item.title}》")
        }
    }

    private fun emitOrderFeedback(trackKey: String, message: String) {
        val id = feedbackCounter.incrementAndGet()
        _uiState.update { it.copy(orderFeedback = OrderFeedback(id, trackKey, message)) }
        scope.launch {
            delay(2200L)
            _uiState.update { cur ->
                if (cur.orderFeedback?.id == id) cur.copy(orderFeedback = null) else cur
            }
        }
    }

    fun nextSong() {
        synchronized(queueActionLock) {
            cancelAutoAdvance()
            stopRecordingPreview()
            while (true) {
                val queued = queueManager.popNext() ?: break
                val localPath = runCatching { Path.of(queued.item.path) }.getOrNull()
                if (localPath != null && Files.isRegularFile(localPath)) {
                    playSongInStageEngine(queued.item, queued.requestedBy, startPosMs = 0L)
                    emitOrderFeedback(queued.item.id.ifBlank { queued.item.path }, "⏭ 已切歌：《${queued.item.title}》")
                    return
                }
                _uiState.update { it.copy(statusHint = "已跳过缺失文件：《${queued.item.title}》") }
            }
            if (_uiState.value.mode == KtvEngineMode.FOLLOW_SPW) {
                runCatching { WorkshopApi.playback.next() }
            } else {
                trackGeneration.incrementAndGet()
                trackLoadJob?.cancel()
                lyricsJob?.cancel()
                melodyJob?.cancel()
                stemMelodyJob?.cancel()
                recorder.cancelTake()
                stagePlayer.stopAndReleaseStream()
                queueManager.clearCurrent()
                timeline.onEnded()
                _uiState.update {
                    it.copy(
                        isPlaying = false,
                        finishedScoreSummary = null,
                        autoAdvanceRemainingSec = null,
                        canSkipIntro = false,
                        statusHint = "已点歌单已播完，可在点歌台继续点歌"
                    )
                }
            }
        }
    }

    fun replayCurrent() {
        cancelAutoAdvance()
        stopRecordingPreview()
        val state = _uiState.value
        if (state.mode == KtvEngineMode.STAGE_ENGINE) {
            val active = state.activeTrack ?: return
            if (!stagePlayer.hasActiveStream() || stagePlayer.isEnded()) {
                playSongInStageEngine(active, queueManager.current.value?.requestedBy ?: "重唱", 0L)
                return
            }
            scorer.resetSongScoring()
            recorder.beginTake(active.title, active.artist)
            _uiState.update {
                it.copy(
                    finishedScoreSummary = null,
                    autoAdvanceRemainingSec = null,
                    lastRecording = null,
                    recordingSaveMessage = null
                )
            }
            stagePlayer.seekTo(0L)
            stagePlayer.play()
            timeline.onTrackChanged(state.durationMs, 0L)
            timeline.onIsPlayingChanged(true)
            _uiState.update { cur ->
                if (cur.activeTrack?.path == active.path) cur.copy(isPlaying = true) else cur
            }
        } else {
            scorer.resetSongScoring()
            runCatching { WorkshopApi.playback.seekTo(0L) }
            timeline.onSeekTo(0L)
        }
    }

    fun togglePlayPause() {
        val state = _uiState.value
        if (state.mode == KtvEngineMode.STAGE_ENGINE) {
            if (trackLoadJob?.isActive == true) return
            if (stagePlayer.isPlaying()) {
                stagePlayer.pause()
                recorder.setPlaybackPaused(true)
                timeline.onIsPlayingChanged(false)
                _uiState.update { it.copy(isPlaying = false) }
            } else if (!stagePlayer.hasActiveStream() || stagePlayer.isEnded()) {
                val active = state.activeTrack
                if (active != null) {
                    playSongInStageEngine(
                        item = active,
                        requestedBy = queueManager.current.value?.requestedBy ?: "继续演唱",
                        startPosMs = 0L,
                        autoPlay = true
                    )
                } else if (queueManager.queue.value.isNotEmpty()) {
                    nextSong()
                } else {
                    _uiState.update { it.copy(isPlaying = false, statusHint = "请先在右侧点歌台点歌") }
                }
            } else {
                runCatching { WorkshopApi.playback.pause() }
                recorder.setPlaybackPaused(false)
                stagePlayer.play()
                timeline.onIsPlayingChanged(true)
                _uiState.update { it.copy(isPlaying = true) }
            }
        } else {
            val active = state.activeTrack ?: hostMediaItem
            val localPath = active?.path?.let { p -> runCatching { Path.of(p) }.getOrNull() }
            if (active != null && localPath != null && Files.isRegularFile(localPath) && stagePlayer.isAvailable) {
                ensureStageHandoffIfNeeded(autoPlay = true)
            } else if (queueManager.queue.value.isNotEmpty() && stagePlayer.isAvailable) {
                nextSong()
            } else {
                _uiState.update { it.copy(statusHint = "请先在右侧点歌台选择一首歌曲") }
            }
        }
    }

    fun seekTo(positionMs: Long) {
        val state = _uiState.value
        val clamped = positionMs.coerceIn(0L, state.durationMs.coerceAtLeast(positionMs))
        if (state.mode == KtvEngineMode.STAGE_ENGINE) {
            stagePlayer.seekTo(clamped)
            timeline.onPositionUpdated(clamped, directHardwareClock = true)
        } else {
            runCatching { WorkshopApi.playback.seekTo(clamped) }
            timeline.onSeekTo(clamped)
        }
    }

    fun toggleVocalMode(): AccompanimentMode {
        val state = _uiState.value
        val next = stagePlayer.toggleVocalAccompaniment()
        if (state.mode == KtvEngineMode.FOLLOW_SPW) {
            ensureStageHandoffIfNeeded(autoPlay = state.isPlaying, preserveVocalMix = true)
        }
        persistCurrentSongVocalPref(if (next == AccompanimentMode.ORIGINAL) "ORIGINAL" else "ACCOMPANIMENT")
        syncMixStateFromPlayer(
            hint = when (next) {
                AccompanimentMode.ORIGINAL -> "已切换：原唱"
                AccompanimentMode.PAIRED_INSTRUMENTAL -> "已切换：同目录真伴奏"
                AccompanimentMode.AI_SEPARATED -> "已切换：内置 AI 纯净伴奏"
            }
        )
        return next
    }

    fun setAccompanimentMode(mode: AccompanimentMode) {
        val state = _uiState.value
        stagePlayer.setAccompanimentMode(mode)
        if (mode != AccompanimentMode.ORIGINAL && state.mode == KtvEngineMode.FOLLOW_SPW) {
            ensureStageHandoffIfNeeded(autoPlay = state.isPlaying, preserveVocalMix = true)
        }
        persistCurrentSongVocalPref(if (mode == AccompanimentMode.ORIGINAL) "ORIGINAL" else "ACCOMPANIMENT")
        syncMixStateFromPlayer()
    }

    fun setMasterVolume(volume: Float) {
        userAdjustedKtvMasterVolume = true
        stagePlayer.setMasterVolume(volume)
        syncMixStateFromPlayer()
    }

    fun setAccompanimentVolume(volume: Float) {
        val state = _uiState.value
        stagePlayer.setAccompanimentVolume(volume)
        if (state.mode == KtvEngineMode.FOLLOW_SPW) {
            ensureStageHandoffIfNeeded(autoPlay = state.isPlaying, preserveVocalMix = true)
        }
        syncMixStateFromPlayer()
    }

    fun setVocalVolume(volume: Float) {
        val state = _uiState.value
        stagePlayer.setVocalVolume(volume)
        if (state.mode == KtvEngineMode.FOLLOW_SPW) {
            ensureStageHandoffIfNeeded(autoPlay = state.isPlaying, preserveVocalMix = true)
        }
        syncMixStateFromPlayer()
    }

    fun applyVocalPreset(accompanimentVol: Float, vocalVol: Float, label: String? = null) {
        val state = _uiState.value
        stagePlayer.setMixVolumes(stagePlayer.masterVolume, accompanimentVol, vocalVol)
        if (state.mode == KtvEngineMode.FOLLOW_SPW) {
            ensureStageHandoffIfNeeded(autoPlay = state.isPlaying, preserveVocalMix = true)
        }
        val prefKey = when {
            vocalVol <= 0.05f -> "ACCOMPANIMENT"
            vocalVol <= 0.55f -> "GUIDE"
            else -> "ORIGINAL"
        }
        persistCurrentSongVocalPref(prefKey)
        syncMixStateFromPlayer(label)
    }

    fun shiftPitch(deltaSemitones: Float) {
        setPitchSemitones(_uiState.value.pitchSemitones + deltaSemitones)
    }

    fun setPitchSemitones(semitones: Float) {
        val clamped = semitones.coerceIn(-6f, 6f)
        stagePlayer.setPitchSemitones(clamped)
        persistCurrentSongPref { it.copy(pitchSemitones = stagePlayer.pitchSemitones) }
        val state = _uiState.value
        if (clamped != 0f && state.mode == KtvEngineMode.FOLLOW_SPW) {
            ensureStageHandoffIfNeeded(autoPlay = state.isPlaying, pitchOverride = clamped)
        }
        _uiState.update {
            it.copy(
                pitchSemitones = stagePlayer.pitchSemitones,
                statusHint = if (stagePlayer.supportsPitchShift) {
                    val sign = if (clamped > 0f) "+" else ""
                    "音调：$sign${formatPitch(clamped)} 半音"
                } else {
                    "当前环境未检测到 bass_fx.dll，暂无法变调"
                }
            )
        }
    }

    fun setLyricsOffsetMs(offsetMs: Long) {
        val clamped = offsetMs.coerceIn(-10_000L, 10_000L)
        persistCurrentSongPref { it.copy(lyricsOffsetMs = clamped) }
        _uiState.update { it.copy(lyricsOffsetMs = clamped) }
    }

    private fun persistCurrentSongVocalPref(vocalMode: String) {
        persistCurrentSongPref { it.copy(vocalMode = vocalMode) }
    }

    private fun persistCurrentSongPref(transform: (SongPref) -> SongPref) {
        if (!persistenceEnabled) return
        val key = _uiState.value.activeTrack?.path?.takeIf { it.isNotBlank() } ?: return
        scope.launch(Dispatchers.IO) {
            runCatching { songPrefsStore.updateSongPref(key, transform) }
        }
    }

    fun dismissScoreSummary() {
        cancelAutoAdvance()
        stopRecordingPreview()
        _uiState.update {
            it.copy(
                finishedScoreSummary = null,
                autoAdvanceRemainingSec = null,
                recordingSaveMessage = null
            )
        }
        if (queueManager.queue.value.isEmpty() && !stagePlayer.isPlaying()) {
            queueManager.clearCurrent()
        }
    }

    fun switchToFollowSpw() {
        autoAdvanceJob?.cancel()
        autoAdvanceJob = null
        stopRecordingPreview()
        trackGeneration.incrementAndGet()
        trackLoadJob?.cancel()
        lyricsJob?.cancel()
        melodyJob?.cancel()
        recorder.cancelTake()
        stagePlayer.stopAndReleaseStream()
        stagePlayer.setAccompanimentMode(AccompanimentMode.ORIGINAL)
        stagePlayer.setPitchSemitones(0f)
        queueManager.clearCurrent()
        _uiState.update {
            it.copy(
                mode = KtvEngineMode.FOLLOW_SPW,
                accompanimentMode = AccompanimentMode.ORIGINAL,
                accompanimentVolume = 1.0f,
                vocalVolume = 1.0f,
                pitchSemitones = 0f,
                separationStatus = SeparationStatus(),
                finishedScoreSummary = null,
                statusHint = "已切回 SPW 跟唱同步模式"
            )
        }
        scope.launch(Dispatchers.IO) {
            syncHostCurrentSnapshot()
        }
    }

    private fun syncMixStateFromPlayer(hint: String? = _uiState.value.statusHint) {
        _uiState.update {
            it.copy(
                accompanimentMode = stagePlayer.accompanimentMode,
                masterVolume = stagePlayer.masterVolume,
                accompanimentVolume = stagePlayer.accompanimentVolume,
                vocalVolume = stagePlayer.vocalVolume,
                separationStatus = stagePlayer.separationStatus,
                statusHint = hint
            )
        }
    }

    private fun ensureStageHandoffIfNeeded(
        autoPlay: Boolean,
        pitchOverride: Float? = null,
        preserveVocalMix: Boolean = false
    ) {
        val state = _uiState.value
        if (state.mode == KtvEngineMode.STAGE_ENGINE) return
        if (!stagePlayer.isAvailable) {
            _uiState.update { it.copy(statusHint = "BASS 引擎未就绪，无法接管音频流") }
            return
        }
        val active = state.activeTrack ?: hostMediaItem ?: return
        val localPath = runCatching { Path.of(active.path) }.getOrNull()
        if (localPath == null || !Files.isRegularFile(localPath)) {
            _uiState.update { it.copy(statusHint = "当前曲目不是本地音频文件，无法接管音频流") }
            return
        }
        val resumePos = timeline.currentTimeMs()
        playSongInStageEngine(
            item = active,
            requestedBy = "接管当前播放",
            startPosMs = resumePos,
            keepExistingLyrics = state.lyrics,
            autoPlay = autoPlay,
            pitchOverride = pitchOverride,
            preserveVocalMix = preserveVocalMix
        )
    }

    private fun playSongInStageEngine(
        item: MediaItem,
        requestedBy: String,
        startPosMs: Long,
        keepExistingLyrics: KaraokeLyrics? = null,
        autoPlay: Boolean = true,
        pitchOverride: Float? = null,
        preserveVocalMix: Boolean = false
    ) {
        val localPath = runCatching { Path.of(item.path) }.getOrNull()
        if (localPath == null || !Files.isRegularFile(localPath)) {
            _uiState.update { it.copy(statusHint = "文件不存在或不是本地路径：${item.path}") }
            return
        }

        val gen = trackGeneration.incrementAndGet()
        cancelAutoAdvance()
        stopRecordingPreview()
        trackLoadJob?.cancel()
        lyricsJob?.cancel()
        melodyJob?.cancel()
        stemMelodyJob?.cancel()
        recorder.cancelTake()

        runCatching { WorkshopApi.playback.pause() }
        hostIsPlaying = false
        hostIsPlayingAuthoritative = true
        queueManager.setCurrentDirect(item, requestedBy)
        scorer.resetSongScoring()
        stagePlayer.stopAndReleaseStream()

        // Restore per-song saved pitch/lyrics offset/vocal preference, or cleanly reset to 0 for new tracks
        val savedPref = if (persistenceEnabled) {
            runCatching { songPrefsStore.getSongPref(item.path) }.getOrNull()
        } else null
        val restoredPitch = (pitchOverride ?: savedPref?.pitchSemitones ?: 0f).coerceIn(-6f, 6f)
        val restoredLyricsOffset = savedPref?.lyricsOffsetMs?.coerceIn(-10_000L, 10_000L) ?: 0L
        stagePlayer.setPitchSemitones(restoredPitch)

        val immediateLyrics = keepExistingLyrics?.takeIf {
            it.lines.isNotEmpty() && hostMediaItem?.path == item.path
        } ?: KaraokeLyrics.EMPTY

        val hasPaired = AccompanimentMatcher.findPairedInstrumental(item.path) != null
        if (!preserveVocalMix) {
            when (savedPref?.vocalMode) {
                "ORIGINAL" -> stagePlayer.setAccompanimentMode(AccompanimentMode.ORIGINAL)
                "GUIDE" -> stagePlayer.setMixVolumes(stagePlayer.masterVolume, 1.0f, 0.25f)
                "ACCOMPANIMENT" -> stagePlayer.setAccompanimentMode(
                    if (hasPaired) AccompanimentMode.PAIRED_INSTRUMENTAL else AccompanimentMode.AI_SEPARATED
                )
            }
        }
        timeline.onTrackChanged(item.duration.coerceAtLeast(0L), startPosMs)
        timeline.onIsPlayingChanged(false)

        _uiState.update { cur ->
            cur.copy(
                mode = KtvEngineMode.STAGE_ENGINE,
                activeTrack = item,
                coverBytes = null,
                lyrics = immediateLyrics,
                isPlaying = false,
                durationMs = item.duration.coerceAtLeast(0L),
                lyricsOffsetMs = restoredLyricsOffset,
                pitchSemitones = stagePlayer.pitchSemitones,
                accompanimentMode = stagePlayer.accompanimentMode,
                masterVolume = stagePlayer.masterVolume,
                accompanimentVolume = stagePlayer.accompanimentVolume,
                vocalVolume = stagePlayer.vocalVolume,
                separationStatus = SeparationStatus(aiAvailable = stagePlayer.separationStatus.aiAvailable),
                hasPairedInstrumental = hasPaired,
                finishedScoreSummary = null,
                autoAdvanceRemainingSec = null,
                canSkipIntro = false,
                lastRecording = null,
                recordingSaveMessage = null,
                statusHint = "正在加载《${item.title}》..."
            )
        }

        loadCoverForTrack(item, expectedGen = gen)
        if (immediateLyrics.lines.isEmpty()) {
            loadLyricsAsync(item, preferSpwHost = (hostMediaItem?.path == item.path), expectedGen = gen)
        }
        extractMelodyAsync(localPath, expectedGen = gen)

        trackLoadJob = scope.launch(Dispatchers.IO) {
            trackOpenMutex.withLock {
                if (!isActive || trackGeneration.get() != gen) return@withLock

                recorder.beginTake(item.title, item.artist)
                if (!autoPlay) {
                    recorder.setPlaybackPaused(true)
                }
                val info = runCatching {
                    stagePlayer.openTrack(
                        originalPath = localPath,
                        autoPlay = autoPlay,
                        startPositionMs = startPosMs,
                        isCancelled = { trackGeneration.get() != gen || closed }
                    )
                }.getOrElse { err ->
                    recorder.cancelTake()
                    if (err is CancellationException) throw err
                    if (trackGeneration.get() == gen) {
                        _uiState.update { cur ->
                            cur.copy(
                                isPlaying = false,
                                statusHint = "打开音频失败：${err.message ?: err::class.simpleName}"
                            )
                        }
                    }
                    return@withLock
                }

                if (!isActive || trackGeneration.get() != gen) {
                    recorder.cancelTake()
                    return@withLock
                }

                refreshOutputDevicesState()
                val resolvedDuration = if (info.durationMs > 0L) info.durationMs else item.duration
                timeline.onTrackChanged(resolvedDuration, startPosMs)
                timeline.onIsPlayingChanged(autoPlay)

                _uiState.update { cur ->
                    if (trackGeneration.get() != gen) cur
                    else cur.copy(
                        mode = KtvEngineMode.STAGE_ENGINE,
                        activeTrack = item,
                        isPlaying = autoPlay,
                        durationMs = resolvedDuration,
                        accompanimentMode = stagePlayer.accompanimentMode,
                        masterVolume = stagePlayer.masterVolume,
                        accompanimentVolume = stagePlayer.accompanimentVolume,
                        vocalVolume = stagePlayer.vocalVolume,
                        separationStatus = stagePlayer.separationStatus,
                        hasPairedInstrumental = info.hasPairedInstrumental,
                        statusHint = when {
                            info.hasPairedInstrumental -> "已匹配同目录真伴奏"
                            stagePlayer.separationStatus.fromCache -> "AI 双轨缓存已秒加载"
                            cur.aiPreseparationEnabled -> "AI 人声分离队列处理中"
                            else -> "已就绪（按需 AI 分离待命）"
                        }
                    )
                }
            }
        }
    }

    private fun startStageTicker() {
        stageTickerJob?.cancel()
        stageTickerJob = scope.launch(Dispatchers.Default) {
            var tickCount = 0L
            while (isActive && !closed) {
                tickCount++
                val genSnap = trackGeneration.get()
                val loadingNow = trackLoadJob?.isActive == true
                val state = _uiState.value

                // Update recording preview progress when active
                if (state.isPreviewPlaying) {
                    val prevPlaying = stagePlayer.isPreviewPlaying()
                    val prevPos = stagePlayer.getPreviewPositionMs()
                    if (!prevPlaying) {
                        stagePlayer.stopPreview()
                        _uiState.update { it.copy(isPreviewPlaying = false, previewPositionMs = 0L) }
                    } else if (prevPos != state.previewPositionMs) {
                        _uiState.update { it.copy(previewPositionMs = prevPos) }
                    }
                }

                val trackSnap = state.activeTrack
                if (!loadingNow && state.mode == KtvEngineMode.STAGE_ENGINE && trackSnap != null && genSnap == trackGeneration.get()) {
                    if (tickCount % 8L == 0L) {
                        stagePlayer.syncOutputDeviceIfChanged()
                    }
                    val playing = stagePlayer.isPlaying()
                    val posMs = stagePlayer.getPositionMs()
                    if (genSnap != trackGeneration.get()) {
                        delay(25L)
                        continue
                    }
                    timeline.onPositionUpdated(posMs, directHardwareClock = true)

                    val sep = stagePlayer.separationStatus
                    val skipAvail = playing && state.lyrics.nextSingingLineStartMs(effectiveLyricsTimeMs()) != null
                    if (playing != state.isPlaying || sep != state.separationStatus || skipAvail != state.canSkipIntro) {
                        if (playing != state.isPlaying) {
                            timeline.onIsPlayingChanged(playing)
                        }
                        _uiState.update { cur ->
                            if (trackGeneration.get() != genSnap || cur.activeTrack?.path != trackSnap.path) {
                                cur
                            } else {
                                cur.copy(isPlaying = playing, separationStatus = sep, canSkipIntro = skipAvail)
                            }
                        }
                    }

                    if (!playing && state.isPlaying && stagePlayer.isEnded() && trackGeneration.get() == genSnap) {
                        onStageTrackFinished(trackSnap, genSnap)
                    }
                }
                delay(25L)
            }
        }
    }

    private fun onStageTrackFinished(finishedTrack: MediaItem, expectedGen: Long) {
        if (trackGeneration.get() != expectedGen) return
        timeline.onEnded()
        val take = recorder.finishTake()
        val scoringActive = scorer.state.value.enabled
        val summary = if (scoringActive) scorer.buildSummary() else null
        queueManager.recordFinished(finishedTrack, summary)

        // Do NOT pop next song yet so ScoreSummaryModal retains "立即唱下一首", preview, and save!
        val hasNext = queueManager.queue.value.isNotEmpty()
        if (summary != null || take != null) {
            val displaySummary = summary ?: SongScoreSummary(
                finalScore = 0,
                rank = "-",
                pitchAccuracyPercent = 0,
                rhythmActivityPercent = 0,
                bestCombo = 0,
                gradedLines = 0
            )
            _uiState.update { cur ->
                if (trackGeneration.get() != expectedGen) cur
                else cur.copy(
                    isPlaying = false,
                    finishedScoreSummary = displaySummary,
                    scoreTrackTitle = finishedTrack.title,
                    lastRecording = take,
                    isPreviewPlaying = false,
                    previewPositionMs = 0L,
                    previewDurationMs = take?.durationMs ?: 0L,
                    statusHint = if (take != null) "演唱完毕 · 可试听或保存本曲录音" else "当前歌曲演唱完毕"
                )
            }
            autoAdvanceJob?.cancel()
            // Only auto-advance when there is no recording to save/preview; when a recording exists,
            // never auto-skip out from under the user before they preview or save it.
            if (hasNext && take == null) {
                autoAdvanceJob = scope.launch {
                    for (sec in 5 downTo 1) {
                        if (trackGeneration.get() != expectedGen ||
                            _uiState.value.finishedScoreSummary != displaySummary ||
                            _uiState.value.isPreviewPlaying ||
                            _uiState.value.mode != KtvEngineMode.STAGE_ENGINE ||
                            queueManager.queue.value.isEmpty()
                        ) {
                            _uiState.update { it.copy(autoAdvanceRemainingSec = null) }
                            return@launch
                        }
                        _uiState.update { it.copy(autoAdvanceRemainingSec = sec) }
                        delay(1000L)
                    }
                    _uiState.update { it.copy(autoAdvanceRemainingSec = null) }
                    if (trackGeneration.get() == expectedGen &&
                        _uiState.value.finishedScoreSummary == displaySummary &&
                        !_uiState.value.isPreviewPlaying &&
                        _uiState.value.mode == KtvEngineMode.STAGE_ENGINE &&
                        queueManager.queue.value.isNotEmpty()
                    ) {
                        nextSong()
                    }
                }
            }
        } else if (hasNext) {
            nextSong()
        } else {
            queueManager.clearCurrent()
            _uiState.update { cur ->
                if (trackGeneration.get() != expectedGen) cur
                else cur.copy(
                    isPlaying = false,
                    finishedScoreSummary = null,
                    scoreTrackTitle = finishedTrack.title,
                    lastRecording = null,
                    statusHint = "当前歌曲演唱完毕"
                )
            }
        }
    }

    private fun startHostSnapshotPoller() {
        hostPollJob?.cancel()
        hostPollJob = scope.launch(Dispatchers.IO) {
            while (isActive && !closed) {
                delay(1500L)
                if (_uiState.value.mode == KtvEngineMode.FOLLOW_SPW) {
                    val current = resolveCurrentHostMediaItem()
                    if (current != null && current.path != _uiState.value.activeTrack?.path) {
                        syncHostCurrentSnapshot()
                    }
                }
            }
        }
    }

    private fun syncHostCurrentSnapshot() {
        val prevPath = _uiState.value.activeTrack?.path
        val current = resolveCurrentHostMediaItem()
        if (!hostIsPlayingAuthoritative) {
            // SPW 1.20.0+ (spw-workshop-api 0.1.0-dev24+) exposes WorkshopApi.playback.isPlaying()
            // so plugins enabled mid-playback see the initial state; guard against racing callbacks.
            val polledPlaying = runCatching { WorkshopApi.playback.isPlaying() }.getOrNull()
            if (polledPlaying != null && !hostIsPlayingAuthoritative) {
                hostIsPlaying = polledPlaying
                if (_uiState.value.mode == KtvEngineMode.FOLLOW_SPW) {
                    timeline.onIsPlayingChanged(polledPlaying)
                    _uiState.update { cur ->
                        if (cur.mode != KtvEngineMode.FOLLOW_SPW) cur else cur.copy(isPlaying = polledPlaying)
                    }
                }
            }
        }
        val spwLyrics = runCatching {
            KaraokeLyrics.fromSpwLyricsLines(WorkshopApi.playback.getLyricsLines())
        }.getOrDefault(KaraokeLyrics.EMPTY)
        val trackChanged = current?.path != prevPath
        if (trackChanged) {
            hostSpwLyrics = spwLyrics
            hostPositionMs = 0L
        } else if (spwLyrics.lines.isNotEmpty()) {
            hostSpwLyrics = spwLyrics
        }
        applyFollowTrack(current, hostSpwLyrics)
    }

    private fun resolveCurrentHostMediaItem(): MediaItem? {
        val granted = runCatching {
            WorkshopApi.manager.isPermissionGranted(PluginPermission.LIBRARY_READ)
        }.getOrDefault(false)
        val fromApi = if (granted) {
            runCatching { WorkshopApi.playback.getCurrentMediaItem() }.getOrNull()
        } else null
        return fromApi ?: hostMediaItem
    }

    private fun enrichMediaItem(item: MediaItem): MediaItem {
        if (item.id.isNotBlank() && item.duration > 0L) return item
        return libraryIndex.findByPath(item.path) ?: item
    }

    private fun applyFollowTrack(item: MediaItem?, spwLyrics: KaraokeLyrics) {
        if (_uiState.value.mode != KtvEngineMode.FOLLOW_SPW) return
        val prev = _uiState.value.activeTrack
        val sameTrack = prev != null && item != null && prev.path == item.path

        if (!sameTrack) {
            val gen = trackGeneration.incrementAndGet()
            scorer.resetSongScoring()
            val savedPref = if (persistenceEnabled && item != null) {
                runCatching { songPrefsStore.getSongPref(item.path) }.getOrNull()
            } else null
            val restoredLyricsOffset = savedPref?.lyricsOffsetMs?.coerceIn(-10_000L, 10_000L) ?: 0L
            timeline.onTrackChanged(item?.duration ?: 0L, hostPositionMs)
            timeline.onIsPlayingChanged(hostIsPlaying)
            var applied = false
            _uiState.update { cur ->
                if (cur.mode != KtvEngineMode.FOLLOW_SPW) cur
                else {
                    applied = true
                    cur.copy(
                        activeTrack = item,
                        coverBytes = null,
                        lyrics = spwLyrics,
                        durationMs = item?.duration ?: 0L,
                        lyricsOffsetMs = restoredLyricsOffset,
                        pitchSemitones = 0f,
                        isPlaying = hostIsPlaying,
                        hasPairedInstrumental = AccompanimentMatcher.findPairedInstrumental(item?.path) != null,
                        finishedScoreSummary = null,
                        autoAdvanceRemainingSec = null,
                        canSkipIntro = false
                    )
                }
            }
            if (!applied) return
            if (item != null) {
                loadCoverForTrack(item, expectedGen = gen)
                if (!spwLyrics.hasWordTiming) {
                    loadLyricsAsync(item, preferSpwHost = true, expectedGen = gen)
                }
                runCatching { Path.of(item.path) }.getOrNull()
                    ?.takeIf { Files.isRegularFile(it) }
                    ?.let { extractMelodyAsync(it, expectedGen = gen) }
            } else {
                scorer.setReferenceTrack(null)
            }
        } else {
            val genSnap = trackGeneration.get()
            _uiState.update { cur ->
                if (cur.mode != KtvEngineMode.FOLLOW_SPW || cur.activeTrack?.path != item.path) cur
                else {
                    val currentLyrics = cur.lyrics
                    val updatedLyrics = when {
                        spwLyrics.hasWordTiming -> spwLyrics
                        currentLyrics.hasWordTiming -> currentLyrics
                        spwLyrics.lines.isNotEmpty() -> spwLyrics
                        else -> currentLyrics
                    }
                    val dur = maxOf(cur.durationMs, item.duration)
                    if (dur != cur.durationMs && trackGeneration.get() == genSnap) {
                        timeline.onTrackChanged(dur, timeline.currentTimeMs())
                    }
                    cur.copy(
                        activeTrack = item,
                        lyrics = updatedLyrics,
                        durationMs = dur
                    )
                }
            }
        }
    }

    private fun loadCoverForTrack(item: MediaItem, expectedGen: Long) {
        val targetId = item.id.takeIf { it.isNotBlank() }
            ?: libraryIndex.findByPath(item.path)?.id
            ?: return
        libraryIndex.loadCoverAsync(targetId) { bytes ->
            if (bytes != null && trackGeneration.get() == expectedGen) {
                _uiState.update { cur ->
                    if (trackGeneration.get() == expectedGen && cur.activeTrack?.path == item.path) {
                        cur.copy(coverBytes = bytes)
                    } else cur
                }
            }
        }
    }

    private fun loadLyricsAsync(item: MediaItem, preferSpwHost: Boolean, expectedGen: Long) {
        lyricsJob?.cancel()
        lyricsJob = scope.launch(Dispatchers.IO) {
            val fileLyrics = LyricsResolver.resolveForTrack(item.path)
            if (!isActive || trackGeneration.get() != expectedGen) return@launch
            _uiState.update { cur ->
                if (trackGeneration.get() != expectedGen || cur.activeTrack?.path != item.path) {
                    cur
                } else {
                    val current = cur.lyrics
                    val chosen = when {
                        fileLyrics.hasWordTiming -> fileLyrics
                        preferSpwHost && current.hasWordTiming -> current
                        fileLyrics.lines.isNotEmpty() && current.lines.isEmpty() -> fileLyrics
                        preferSpwHost && current.lines.isNotEmpty() -> current
                        fileLyrics.lines.isNotEmpty() -> fileLyrics
                        else -> current
                    }
                    if (chosen != current) cur.copy(lyrics = chosen) else cur
                }
            }
        }
    }

    private fun extractMelodyAsync(path: Path, expectedGen: Long) {
        melodyJob?.cancel()
        stemMelodyJob?.cancel()
        scorer.setReferenceTrack(null, isIsolatedStem = false)
        melodyJob = scope.launch(Dispatchers.Default) {
            try {
                runCatching { lyricsJob?.join() }
                if (!isActive || trackGeneration.get() != expectedGen) return@launch
                if (scorer.hasIsolatedReferenceTrack()) return@launch
                val track = ReferenceMelodyExtractor.extract(path, _uiState.value.lyrics)
                if (isActive &&
                    trackGeneration.get() == expectedGen &&
                    _uiState.value.activeTrack?.path == path.toString() &&
                    !scorer.hasIsolatedReferenceTrack()
                ) {
                    if (track != null) {
                        scorer.setReferenceTrack(track, isIsolatedStem = false)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Fallback gracefully to vocal activity scoring
            }
        }
    }

    private fun formatPitch(v: Float): String {
        val rounded = (v * 10f).toInt() / 10f
        return if (rounded == rounded.toInt().toFloat()) "${rounded.toInt()}" else "$rounded"
    }

    override fun close() {
        closed = true
        autoAdvanceJob?.cancel()
        trackLoadJob?.cancel()
        stageTickerJob?.cancel()
        hostPollJob?.cancel()
        melodyJob?.cancel()
        stemMelodyJob?.cancel()
        lyricsJob?.cancel()
        libraryIndex.clear()
        scorer.close()
        recorder.close()
        stagePlayer.close()
        scope.cancel()
    }
}
