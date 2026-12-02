package com.saltktv.spw.ktv.audio

import kotlinx.coroutines.flow.StateFlow
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicIntegerArray
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.math.sqrt
import kotlin.math.tanh

enum class AccompanimentMode {
    ORIGINAL,
    AI_SEPARATED,
    PAIRED_INSTRUMENTAL
}

data class SeparationStatus(
    val active: Boolean = false,
    val aiAvailable: Boolean = false,
    val completedBlocks: Int = 0,
    val totalBlocks: Int = 0,
    val fromCache: Boolean = false,
    val usingPairedFile: Boolean = false,
    val errorMessage: String? = null
) {
    val progress: Float
        get() = if (totalBlocks > 0) (completedBlocks.toFloat() / totalBlocks.toFloat()).coerceIn(0f, 1f) else 0f

    val isDone: Boolean
        get() = totalBlocks > 0 && completedBlocks >= totalBlocks
}

/**
 * Dual-stem BASS + BASS_FX stage player with built-in UVR-MDX-NET-Inst_HQ_3 AI streaming separation
 * orchestrated by a single sequential [AiPreseparationCoordinator], plus recording preview support.
 */
class BassStagePlayer(
    private val recorder: KtvRecorder? = null
) : AutoCloseable {

    private val lock = Any()
    private val bassResult: Result<BassNative> = BassNative.loadOrNull()
    private val bass: BassNative? = bassResult.getOrNull()

    private val mdxInitialized = AtomicBoolean(false)
    private val mdxLazy: Result<MdxVocalSeparator> by lazy {
        mdxInitialized.set(true)
        MdxVocalSeparator.createOrNull()
    }
    private val wasapiLazy: Result<BassWasapiNative> by lazy {
        val engine = bass ?: return@lazy Result.failure(IllegalStateException("BASS unavailable"))
        BassWasapiNative.loadOrNull(engine)
    }

    private val callbackArena = Arena.ofShared()
    private val streamDispatcher = StreamCallbackDispatcher()
    private val streamProcStub: MemorySegment? = if (bass != null) {
        runCatching { BassNative.createStreamProcUpcallStub(callbackArena, streamDispatcher, "onStreamRead") }.getOrNull()
    } else null

    @Volatile
    private var activeSession: StemStreamSession? = null
    private var activeChannel: Int = 0
    private var activeDspHandle: Int = 0
    private var activeContextId: Long = 0L
    private var activeFallbackPath: Path? = null
    @Volatile
    private var directPlaybackStarted: Boolean = false

    private var previewChannel: Int = 0
    private var previewDurationMs: Long = 0L

    @Volatile
    var accompanimentMode: AccompanimentMode = AccompanimentMode.ORIGINAL
        private set

    @Volatile
    var pitchSemitones: Float = 0f
        private set

    @Volatile
    var masterVolume: Float = 1.0f
        private set

    @Volatile
    var accompanimentVolume: Float = 1.0f
        private set

    @Volatile
    var vocalVolume: Float = 1.0f
        private set

    @Volatile
    var separationStatus: SeparationStatus = SeparationStatus()
        private set

    @Volatile
    private var seekAnchorMs: Long = 0L

    @Volatile
    private var currentPairedPath: Path? = null

    @Volatile
    var selectedOutputDevice: Int = -1
        private set

    @Volatile
    var lastBoundOutputDevice: Int = -1
        private set

    @Volatile
    private var desiredPlaying: Boolean = false

    @Volatile
    var onOutputDeviceRebound: ((Int) -> Unit)? = null

    @Volatile
    var onStemsUpdated: ((Path, ShortArray, ShortArray?, BooleanArray?) -> Unit)? = null

    @Volatile
    private var playedClockFrame: Int = 0

    @Volatile
    private var playedClockNano: Long = System.nanoTime()

    @Volatile
    private var playedClockPlaying: Boolean = false

    private val aiCoordinator = AiPreseparationCoordinator(
        activeSessionSupplier = { activeSession },
        mdxProvider = { mdxLazy.getOrNull() },
        mdxErrorProvider = { mdxLazy.exceptionOrNull()?.message },
        pcmDecoder = { path -> bass?.decodeToStereo44100Int16(path) },
        isAiRequestedForActiveMix = {
            vocalVolume < 0.95f || accompanimentMode == AccompanimentMode.AI_SEPARATED
        },
        activeStatusConsumer = { st -> separationStatus = st }
    )

    val preseparationState: StateFlow<PreseparationState> = aiCoordinator.state

    val isAvailable: Boolean
        get() = bass != null

    val supportsPitchShift: Boolean
        get() = bass?.supportsPitchShift == true

    val initError: Throwable?
        get() = bassResult.exceptionOrNull()

    internal fun bassNativeOrNull(): BassNative? = bass

    internal fun wasapiNativeOrNull(): BassWasapiNative? = wasapiLazy.getOrNull()

    fun listOutputDevices(): List<BassOutputDevice> = bass?.listOutputDevices().orEmpty()

    fun currentOutputDeviceIndex(): Int = bass?.currentOutputDevice() ?: -1

    fun resolvedOutputDeviceInfo(): BassOutputDevice? {
        val engine = bass ?: return null
        val devices = engine.listOutputDevices()
        val targetIdx = resolveTargetDeviceLocked(engine)
        val exact = devices.firstOrNull { it.index == targetIdx }
        if (exact != null && exact.index > 1) return exact
        return devices.firstOrNull { it.index > 1 && it.isDefault } ?: exact
    }

    fun hasPairedInstrumental(): Boolean = currentPairedPath != null

    fun isAiPreseparationEnabled(): Boolean = aiCoordinator.isEnabled()

    fun setAiPreseparationEnabled(enabled: Boolean) {
        aiCoordinator.setEnabled(enabled)
        synchronized(lock) {
            val session = activeSession
            if (session != null) {
                val keepActive = !session.isComplete() && session.pairedPath == null &&
                    (enabled || session.aiExplicitlyRequested || vocalVolume < 0.95f || accompanimentMode == AccompanimentMode.AI_SEPARATED)
                separationStatus = separationStatus.copy(active = keepActive)
            } else if (!enabled) {
                separationStatus = separationStatus.copy(active = false)
            }
        }
    }

    fun updatePreseparationQueue(entries: List<Pair<String, String>>) {
        aiCoordinator.updateQueue(entries)
    }

    fun ensureAiReadyAsync() {
        thread(isDaemon = true, name = "SaltKTV-AiWarmup") {
            val ok = mdxLazy.isSuccess
            separationStatus = separationStatus.copy(
                aiAvailable = ok,
                errorMessage = mdxLazy.exceptionOrNull()?.message
            )
            aiCoordinator.notifyWorkAvailable()
        }
    }

    fun openTrack(
        originalPath: Path,
        autoPlay: Boolean = true,
        startPositionMs: Long = 0L,
        isCancelled: () -> Boolean = { false }
    ): TrackAudioInfo {
        val engine = bass ?: throw IllegalStateException("BASS engine unavailable", initError)
        val paired = AccompanimentMatcher.findPairedInstrumental(originalPath.toString())

        synchronized(lock) {
            stopPreviewLocked(engine)
            releaseActiveLocked(engine)
            currentPairedPath = paired
            activeFallbackPath = originalPath
            seekAnchorMs = startPositionMs.coerceAtLeast(0L)
            desiredPlaying = autoPlay
        }

        if (isCancelled()) {
            return TrackAudioInfo(0L, paired != null, paired, engine.supportsPitchShift)
        }

        val origPcm = engine.decodeToStereo44100Int16(originalPath)
        val totalFrames = origPcm.size / 2
        val durationMs = (totalFrames.toLong() * 1000L) / MdxVocalSeparator.SAMPLE_RATE

        val cachedInst = if (paired == null && totalFrames > 0) {
            MdxVocalSeparator.tryLoadCachedInstrumental(originalPath, totalFrames)
        } else null
        val inheritedPartial = if (paired == null && cachedInst == null && totalFrames > 0) {
            aiCoordinator.takePartialIfMatching(originalPath)?.takeIf { it.totalFrames == totalFrames }
        } else null

        if (isCancelled()) {
            return TrackAudioInfo(durationMs, paired != null, paired, engine.supportsPitchShift)
        }

        synchronized(lock) {
            if (isCancelled()) {
                return TrackAudioInfo(durationMs, paired != null, paired, engine.supportsPitchShift)
            }
            val targetDev = resolveTargetDeviceLocked(engine)
            lastBoundOutputDevice = engine.ensureOutputDevice(targetDev)

            if (totalFrames > 0 && streamProcStub != null) {
                val session = StemStreamSession(
                    originalPath = originalPath,
                    pairedPath = paired,
                    origPcm = origPcm,
                    totalFrames = totalFrames,
                    initialFrame = ((startPositionMs.coerceAtLeast(0L) * MdxVocalSeparator.SAMPLE_RATE) / 1000L)
                        .toInt().coerceIn(0, totalFrames),
                    preloadedCache = cachedInst,
                    inheritedPartial = inheritedPartial
                )
                val finalHandle = createBoundTempoStreamLocked(engine, session)

                if (finalHandle != 0) {
                    activeSession = session
                    activeChannel = finalHandle
                    applyMixVolumesToSessionLocked(session)
                    engine.setVolume(finalHandle, masterVolume.coerceIn(0f, 1f))
                    if (engine.supportsPitchShift) {
                        engine.setPitchSemitones(finalHandle, pitchSemitones)
                    }
                    session.prepareInitialStems()
                    updatePlayedClockLocked(
                        ((startPositionMs.coerceAtLeast(0L) * MdxVocalSeparator.SAMPLE_RATE) / 1000L)
                            .toInt().coerceIn(0, totalFrames),
                        playing = autoPlay && !isCancelled()
                    )
                    if (autoPlay && !isCancelled()) {
                        engine.play(finalHandle, restart = true)
                    }
                    onOutputDeviceRebound?.invoke(lastBoundOutputDevice)
                    aiCoordinator.notifyWorkAvailable()
                    return TrackAudioInfo(
                        durationMs = durationMs,
                        hasPairedInstrumental = paired != null,
                        pairedInstrumentalPath = paired,
                        pitchShiftSupported = engine.supportsPitchShift
                    )
                } else {
                    session.close()
                }
            }

            val direct = engine.createPlaybackFloatStream(originalPath)
            if (direct == 0) {
                throw IllegalStateException("Failed to open stream for $originalPath (BASS error ${engine.lastError()})")
            }
            activeChannel = direct
            engine.setVolume(direct, masterVolume.coerceIn(0f, 1f))
            if (startPositionMs > 0L) {
                engine.setPositionMs(direct, startPositionMs)
            }
            if (autoPlay && !isCancelled()) {
                engine.play(direct, restart = false)
                directPlaybackStarted = true
            }
            return TrackAudioInfo(
                durationMs = engine.getDurationMs(direct),
                hasPairedInstrumental = paired != null,
                pairedInstrumentalPath = paired,
                pitchShiftSupported = false
            )
        }
    }

    fun startPreview(wavPath: Path, startPositionMs: Long = 0L): Long {
        val engine = bass ?: return 0L
        synchronized(lock) {
            stopPreviewLocked(engine)
            if (activeChannel != 0) {
                desiredPlaying = false
                playedClockPlaying = false
                recorder?.setPlaybackPaused(true)
                runCatching { engine.pause(activeChannel) }
            }
            val targetDev = resolveTargetDeviceLocked(engine)
            lastBoundOutputDevice = engine.ensureOutputDevice(targetDev)
            val chan = engine.createPlaybackFloatStream(wavPath)
            if (chan == 0) return 0L
            previewChannel = chan
            previewDurationMs = engine.getDurationMs(chan)
            engine.setVolume(chan, masterVolume.coerceIn(0f, 1f))
            if (startPositionMs > 0L) {
                engine.setPositionMs(chan, startPositionMs.coerceIn(0L, previewDurationMs.coerceAtLeast(1L)))
            }
            engine.play(chan, restart = false)
            return previewDurationMs
        }
    }

    fun seekPreview(positionMs: Long): Long {
        val engine = bass ?: return 0L
        synchronized(lock) {
            if (previewChannel == 0) return 0L
            val clamped = positionMs.coerceIn(0L, previewDurationMs.coerceAtLeast(0L))
            engine.setPositionMs(previewChannel, clamped)
            return clamped
        }
    }

    fun stopPreview() {
        val engine = bass ?: return
        synchronized(lock) {
            stopPreviewLocked(engine)
        }
    }

    fun isPreviewPlaying(): Boolean {
        val engine = bass ?: return false
        synchronized(lock) {
            if (previewChannel == 0) return false
            val state = engine.isActive(previewChannel)
            return state == BassNative.BASS_ACTIVE_PLAYING || state == BassNative.BASS_ACTIVE_STALLED
        }
    }

    fun getPreviewPositionMs(): Long {
        val engine = bass ?: return 0L
        synchronized(lock) {
            if (previewChannel == 0) return 0L
            return engine.getPositionMs(previewChannel).coerceIn(0L, previewDurationMs.coerceAtLeast(1L))
        }
    }

    fun getPreviewDurationMs(): Long = previewDurationMs

    fun setMixVolumes(master: Float, accompaniment: Float, vocal: Float) {
        masterVolume = master.coerceIn(0f, 1.5f)
        accompanimentVolume = accompaniment.coerceIn(0f, 1.5f)
        vocalVolume = vocal.coerceIn(0f, 1.5f)
        accompanimentMode = when {
            vocalVolume <= 0.03f && currentPairedPath != null -> AccompanimentMode.PAIRED_INSTRUMENTAL
            vocalVolume <= 0.03f -> AccompanimentMode.AI_SEPARATED
            vocalVolume >= 0.95f && accompanimentVolume >= 0.95f -> AccompanimentMode.ORIGINAL
            else -> AccompanimentMode.AI_SEPARATED
        }
        val wakeAi = vocalVolume < 0.95f || accompanimentMode == AccompanimentMode.AI_SEPARATED
        synchronized(lock) {
            activeSession?.let {
                if (wakeAi) it.aiExplicitlyRequested = true
                applyMixVolumesToSessionLocked(it)
                if (activeChannel != 0) {
                    bass?.setVolume(activeChannel, masterVolume.coerceIn(0f, 1f))
                }
            } ?: run {
                if (activeChannel != 0) bass?.setVolume(activeChannel, masterVolume.coerceIn(0f, 1f))
            }
            if (previewChannel != 0) {
                bass?.setVolume(previewChannel, masterVolume.coerceIn(0f, 1f))
            }
        }
        if (wakeAi) {
            aiCoordinator.notifyWorkAvailable()
        }
    }

    fun setMasterVolume(volume: Float) {
        setMixVolumes(volume, accompanimentVolume, vocalVolume)
    }

    fun setAccompanimentVolume(volume: Float) {
        setMixVolumes(masterVolume, volume, vocalVolume)
    }

    fun setVocalVolume(volume: Float) {
        setMixVolumes(masterVolume, accompanimentVolume, volume)
    }

    fun setAccompanimentMode(requested: AccompanimentMode) {
        when (requested) {
            AccompanimentMode.ORIGINAL -> {
                setMixVolumes(masterVolume, 1.0f, 1.0f)
            }
            AccompanimentMode.PAIRED_INSTRUMENTAL, AccompanimentMode.AI_SEPARATED -> {
                setMixVolumes(masterVolume, 1.05f, 0.0f)
            }
        }
    }

    fun toggleVocalAccompaniment(): AccompanimentMode {
        val next = if (vocalVolume > 0.1f) {
            if (hasPairedInstrumental()) AccompanimentMode.PAIRED_INSTRUMENTAL
            else AccompanimentMode.AI_SEPARATED
        } else {
            AccompanimentMode.ORIGINAL
        }
        setAccompanimentMode(next)
        return accompanimentMode
    }

    fun setPitchSemitones(semitones: Float) {
        val clamped = semitones.coerceIn(-6f, 6f)
        pitchSemitones = clamped
        val engine = bass ?: return
        synchronized(lock) {
            if (activeChannel != 0 && engine.supportsPitchShift) {
                engine.setPitchSemitones(activeChannel, clamped)
            }
        }
    }

    fun play() {
        val engine = bass ?: return
        synchronized(lock) {
            stopPreviewLocked(engine)
            desiredPlaying = true
            recorder?.setPlaybackPaused(false)
            if (activeChannel != 0) {
                if (!engine.play(activeChannel, restart = false)) {
                    rebindOrRecreateLocked(engine, resolveTargetDeviceLocked(engine))
                }
                if (activeSession == null) {
                    directPlaybackStarted = true
                }
                val curMs = if (activeSession != null) {
                    (seekAnchorMs + engine.getPositionMs(activeChannel)).coerceAtMost(activeSession!!.durationMs)
                } else {
                    engine.getPositionMs(activeChannel)
                }
                updatePlayedClockLocked(((curMs * MdxVocalSeparator.SAMPLE_RATE) / 1000L).toInt(), playing = true)
            }
        }
    }

    fun pause() {
        val engine = bass ?: return
        synchronized(lock) {
            desiredPlaying = false
            playedClockPlaying = false
            recorder?.setPlaybackPaused(true)
            if (activeChannel != 0) {
                engine.pause(activeChannel)
            }
        }
    }

    fun switchOutputDevice(deviceIndex: Int) {
        selectedOutputDevice = deviceIndex
        val engine = bass ?: return
        val reboundDev: Int
        synchronized(lock) {
            val target = if (deviceIndex > 0) deviceIndex else resolveSystemDefaultOrHostDevice(engine)
            reboundDev = rebindOrRecreateLocked(engine, target)
            if (previewChannel != 0) {
                engine.setChannelDevice(previewChannel, reboundDev)
            }
        }
        onOutputDeviceRebound?.invoke(reboundDev)
    }

    fun syncOutputDeviceIfChanged() {
        val engine = bass ?: return
        var reboundTo: Int? = null
        synchronized(lock) {
            val hostDev = engine.currentOutputDevice()
            val targetDev = resolveTargetDeviceLocked(engine)
            val chanState = if (activeChannel != 0) engine.isActive(activeChannel) else BassNative.BASS_ACTIVE_STOPPED
            val streamDead = desiredPlaying &&
                (activeChannel == 0 || chanState == BassNative.BASS_ACTIVE_STOPPED || chanState == BASS_ACTIVE_PAUSED_DEVICE) &&
                activeSession?.endedReached != true

            val needsRebind = (hostDev < 0) ||
                (lastBoundOutputDevice > 0 && targetDev != lastBoundOutputDevice) ||
                streamDead

            if (needsRebind) {
                val target = rebindOrRecreateLocked(engine, targetDev)
                reboundTo = target
                if (previewChannel != 0) {
                    engine.setChannelDevice(previewChannel, target)
                }
            }
        }
        reboundTo?.let { onOutputDeviceRebound?.invoke(it) }
    }

    fun seekTo(positionMs: Long) {
        val engine = bass ?: return
        synchronized(lock) {
            recorder?.onSeek()
            val session = activeSession
            if (session != null && activeChannel != 0) {
                val targetFrame = ((positionMs.coerceAtLeast(0L) * MdxVocalSeparator.SAMPLE_RATE) / 1000L)
                    .toInt().coerceIn(0, session.totalFrames)
                val wasPlaying = isPlayingLocked(engine)
                engine.stop(activeChannel)
                engine.resetChannelPosition(activeChannel)
                seekAnchorMs = (targetFrame.toLong() * 1000L) / MdxVocalSeparator.SAMPLE_RATE
                session.seekToFrame(targetFrame)
                updatePlayedClockLocked(targetFrame, playing = wasPlaying)
                if (wasPlaying) {
                    engine.play(activeChannel, restart = true)
                }
            } else if (activeChannel != 0) {
                engine.setPositionMs(activeChannel, positionMs)
            }
        }
        aiCoordinator.notifyWorkAvailable()
    }

    fun stopAndReleaseStream() {
        val engine = bass ?: return
        synchronized(lock) {
            desiredPlaying = false
            stopPreviewLocked(engine)
            releaseActiveLocked(engine)
            currentPairedPath = null
            activeFallbackPath = null
            separationStatus = separationStatus.copy(active = false, completedBlocks = 0, totalBlocks = 0)
        }
        aiCoordinator.notifyWorkAvailable()
    }

    private fun stopPreviewLocked(engine: BassNative) {
        if (previewChannel != 0) {
            runCatching { engine.stop(previewChannel) }
            runCatching { engine.freeStream(previewChannel) }
            previewChannel = 0
        }
        previewDurationMs = 0L
    }

    private fun resolveTargetDeviceLocked(engine: BassNative): Int {
        if (selectedOutputDevice > 0) return selectedOutputDevice
        return resolveSystemDefaultOrHostDevice(engine)
    }

    private fun resolveSystemDefaultOrHostDevice(engine: BassNative): Int {
        val devices = engine.listOutputDevices()
        val spwDeviceId = readSpwConfiguredOutputDeviceId()
        if (!spwDeviceId.isNullOrBlank() &&
            !spwDeviceId.equals("default", ignoreCase = true) &&
            !spwDeviceId.equals("auto", ignoreCase = true)
        ) {
            val matched = devices.firstOrNull {
                (it.driver != null && it.driver.equals(spwDeviceId, ignoreCase = true)) ||
                    it.name.equals(spwDeviceId, ignoreCase = true) ||
                    it.index.toString() == spwDeviceId
            }
            if (matched != null) return matched.index
        }
        val sysDefault = devices.firstOrNull { it.index > 1 && it.isDefault }
        if (sysDefault != null) return sysDefault.index
        return 1
    }

    private fun readSpwConfiguredOutputDeviceId(): String? {
        return runCatching {
            val cls = Class.forName("com.xuncorp.voxzen.util.AppConfig")
            val inst = cls.getField("INSTANCE").get(null)
            cls.getMethod("getAudioOutputDeviceId").invoke(inst) as? String
        }.getOrNull()
    }

    private fun createBoundTempoStreamLocked(engine: BassNative, session: StemStreamSession): Int {
        val stub = streamProcStub ?: return 0
        if (activeContextId != 0L) {
            STREAM_REGISTRY.remove(activeContextId)
            activeContextId = 0L
        }
        val ctxId = NEXT_CONTEXT.incrementAndGet()
        STREAM_REGISTRY[ctxId] = session

        engine.setConfigOption(BassNative.BASS_CONFIG_BUFFER, 120)
        val customDecode = engine.createCustomStream(
            freq = MdxVocalSeparator.SAMPLE_RATE,
            channels = 2,
            decodeOnly = engine.supportsPitchShift,
            procStub = stub,
            userData = MemorySegment.ofAddress(ctxId)
        )
        val finalHandle = if (customDecode != 0 && engine.supportsPitchShift) {
            val tempo = engine.createTempoStream(customDecode)
            if (tempo != 0) {
                engine.setChannelAttribute(tempo, BassNative.BASS_ATTRIB_TEMPO_OPTION_SEQUENCE_MS, 40f)
                engine.setChannelAttribute(tempo, BassNative.BASS_ATTRIB_TEMPO_OPTION_SEEKWINDOW_MS, 15f)
                engine.setChannelAttribute(tempo, BassNative.BASS_ATTRIB_TEMPO_OPTION_OVERLAP_MS, 8f)
                tempo
            } else {
                engine.freeStream(customDecode)
                0
            }
        } else {
            customDecode
        }
        engine.setConfigOption(BassNative.BASS_CONFIG_BUFFER, 500)
        if (finalHandle == 0) {
            STREAM_REGISTRY.remove(ctxId)
        } else {
            activeContextId = ctxId
            val dspStub = session.dspStub
            if (dspStub != null) {
                activeDspHandle = engine.addDsp(finalHandle, dspStub, MemorySegment.ofAddress(ctxId), priority = 0)
            }
        }
        return finalHandle
    }

    private fun rebindOrRecreateLocked(engine: BassNative, targetDev: Int): Int {
        val boundDev = engine.ensureOutputDevice(targetDev)
        lastBoundOutputDevice = boundDev

        val session = activeSession
        if (session == null) {
            val fallback = activeFallbackPath
            if (fallback != null && activeChannel != 0) {
                val curState = engine.isActive(activeChannel)
                val moved = curState != BASS_ACTIVE_PAUSED_DEVICE && engine.setChannelDevice(activeChannel, boundDev)
                if (!moved) {
                    val pos = engine.getPositionMs(activeChannel)
                    runCatching { engine.freeStream(activeChannel) }
                    val direct = engine.createPlaybackFloatStream(fallback)
                    activeChannel = direct
                    if (direct != 0) {
                        engine.setVolume(direct, masterVolume.coerceIn(0f, 1f))
                        if (pos > 0L) engine.setPositionMs(direct, pos)
                        if (desiredPlaying) {
                            engine.play(direct, restart = false)
                            directPlaybackStarted = true
                        }
                    }
                }
            }
            return boundDev
        }

        val activeState = if (activeChannel != 0) engine.isActive(activeChannel) else BassNative.BASS_ACTIVE_STOPPED
        if (activeChannel != 0 &&
            activeState != BASS_ACTIVE_PAUSED_DEVICE &&
            engine.setChannelDevice(activeChannel, boundDev) &&
            (!desiredPlaying || activeState != BassNative.BASS_ACTIVE_STOPPED)
        ) {
            return boundDev
        }

        val resumePosMs = if (activeChannel != 0) {
            (seekAnchorMs + engine.getPositionMs(activeChannel)).coerceIn(0L, session.durationMs)
        } else {
            session.currentFrameMs()
        }
        if (activeChannel != 0) {
            if (activeDspHandle != 0) {
                runCatching { engine.removeDsp(activeChannel, activeDspHandle) }
                activeDspHandle = 0
            }
            runCatching { engine.stop(activeChannel) }
            runCatching { engine.freeStream(activeChannel) }
            activeChannel = 0
        }
        val resumeFrame = ((resumePosMs * MdxVocalSeparator.SAMPLE_RATE) / 1000L).toInt().coerceIn(0, session.totalFrames)
        seekAnchorMs = (resumeFrame.toLong() * 1000L) / MdxVocalSeparator.SAMPLE_RATE
        session.seekToFrame(resumeFrame)

        val recreated = createBoundTempoStreamLocked(engine, session)
        activeChannel = recreated
        if (recreated != 0) {
            applyMixVolumesToSessionLocked(session)
            engine.setVolume(recreated, masterVolume.coerceIn(0f, 1f))
            if (engine.supportsPitchShift) {
                engine.setPitchSemitones(recreated, pitchSemitones)
            }
            updatePlayedClockLocked(resumeFrame, playing = desiredPlaying)
            if (desiredPlaying) {
                engine.play(recreated, restart = true)
            }
        }
        return boundDev
    }

    fun getPositionMs(): Long {
        val engine = bass ?: return 0L
        synchronized(lock) {
            if (activeChannel == 0) return 0L
            val posMs = if (activeSession != null) {
                (seekAnchorMs + engine.getPositionMs(activeChannel)).coerceAtMost(activeSession!!.durationMs)
            } else {
                engine.getPositionMs(activeChannel)
            }
            val playing = isPlayingLocked(engine)
            updatePlayedClockLocked(((posMs * MdxVocalSeparator.SAMPLE_RATE) / 1000L).toInt(), playing = playing)
            return posMs
        }
    }

    private fun updatePlayedClockLocked(frame: Int, playing: Boolean) {
        playedClockFrame = frame.coerceAtLeast(0)
        playedClockNano = System.nanoTime()
        playedClockPlaying = playing
    }

    fun getDurationMs(): Long {
        val engine = bass ?: return 0L
        synchronized(lock) {
            activeSession?.let { return it.durationMs }
            if (activeChannel == 0) return 0L
            return engine.getDurationMs(activeChannel)
        }
    }

    fun hasActiveStream(): Boolean = synchronized(lock) { activeChannel != 0 }

    fun isPlaying(): Boolean {
        val engine = bass ?: return false
        synchronized(lock) {
            return isPlayingLocked(engine)
        }
    }

    fun isEnded(): Boolean {
        val engine = bass ?: return false
        synchronized(lock) {
            if (activeChannel == 0) return false
            val stopped = engine.isActive(activeChannel) == BassNative.BASS_ACTIVE_STOPPED
            if (!stopped) return false
            val session = activeSession
            return if (session != null) session.endedReached else directPlaybackStarted
        }
    }

    fun latestAudioLevel(): Float = activeSession?.latestRmsLevel ?: 0f

    private fun applyMixVolumesToSessionLocked(session: StemStreamSession) {
        session.masterVol = masterVolume
        session.instVol = accompanimentVolume
        session.vocalVol = vocalVolume
    }

    private fun releaseActiveLocked(engine: BassNative) {
        directPlaybackStarted = false
        if (activeChannel != 0) {
            if (activeDspHandle != 0) {
                runCatching { engine.removeDsp(activeChannel, activeDspHandle) }
                activeDspHandle = 0
            }
            runCatching { engine.stop(activeChannel) }
            runCatching { engine.freeStream(activeChannel) }
            activeChannel = 0
        }
        if (activeContextId != 0L) {
            STREAM_REGISTRY.remove(activeContextId)
            activeContextId = 0L
        }
        val oldSession = activeSession
        activeSession = null
        oldSession?.close()
    }

    private fun isPlayingLocked(engine: BassNative): Boolean {
        if (activeChannel == 0) return false
        val state = engine.isActive(activeChannel)
        return state == BassNative.BASS_ACTIVE_PLAYING || state == BassNative.BASS_ACTIVE_STALLED
    }

    override fun close() {
        val engine = bass
        synchronized(lock) {
            if (engine != null) {
                stopPreviewLocked(engine)
                releaseActiveLocked(engine)
            }
        }
        aiCoordinator.close()
        synchronized(lock) {
            if (mdxInitialized.get() && mdxLazy.isSuccess) {
                runCatching { mdxLazy.getOrNull()?.close() }
            }
            runCatching { callbackArena.close() }
        }
    }

    data class TrackAudioInfo(
        val durationMs: Long,
        val hasPairedInstrumental: Boolean,
        val pairedInstrumentalPath: Path?,
        val pitchShiftSupported: Boolean
    )

    internal inner class StemStreamSession(
        val originalPath: Path,
        @Volatile var pairedPath: Path?,
        private val origPcm: ShortArray,
        val totalFrames: Int,
        initialFrame: Int,
        preloadedCache: ShortArray?,
        inheritedPartial: PartialSeparationData?
    ) : AutoCloseable {

        val durationMs: Long = (totalFrames.toLong() * 1000L) / MdxVocalSeparator.SAMPLE_RATE
        val blockCount = MdxVocalSeparator.blockCountFor(totalFrames)
        private val blockReady = AtomicIntegerArray(blockCount)
        private val doneCount = AtomicInteger(0)

        private val dspArena = Arena.ofShared()
        private val dspDispatcher = PostTempoDspDispatcher()
        val dspStub: MemorySegment? = if (bass != null) {
            runCatching { BassNative.createDspUpcallStub(dspArena, dspDispatcher, "onPostTempoDsp") }.getOrNull()
        } else null

        @Volatile
        private var instPcm: ShortArray? = preloadedCache ?: inheritedPartial?.instBuf

        @Volatile
        var aiExplicitlyRequested: Boolean = false

        @Volatile
        var masterVol: Float = 1f

        @Volatile
        var instVol: Float = 1f

        @Volatile
        var vocalVol: Float = 1f

        @Volatile
        var latestRmsLevel: Float = 0f
            private set

        @Volatile
        var endedReached: Boolean = false
            private set

        @Volatile
        private var lastStemBlend: Float = -1f

        private val cursorFrame = AtomicInteger(initialFrame)
        private val dspAnchorFrame = AtomicInteger(initialFrame)
        private val dspFramesCursor = AtomicLong(0L)
        private val closedFlag = AtomicBoolean(false)
        private var pairedLoaderThread: Thread? = null

        init {
            if (preloadedCache != null) {
                for (i in 0 until blockCount) {
                    blockReady.set(i, 1)
                }
                doneCount.set(blockCount)
            } else if (inheritedPartial != null) {
                var count = 0
                val src = inheritedPartial.blockReady
                val limit = minOf(blockCount, src.size)
                for (i in 0 until limit) {
                    if (src[i]) {
                        blockReady.set(i, 1)
                        count++
                    }
                }
                doneCount.set(count)
            }
        }

        private fun copyBlockReadyBooleans(): BooleanArray = BooleanArray(blockCount) { blockReady.get(it) != 0 }

        fun seekToFrame(frame: Int) {
            val clamped = frame.coerceIn(0, totalFrames)
            endedReached = false
            lastStemBlend = -1f
            cursorFrame.set(clamped)
            dspAnchorFrame.set(clamped)
            dspFramesCursor.set(0L)
        }

        fun currentFrameMs(): Long = (cursorFrame.get().toLong() * 1000L) / MdxVocalSeparator.SAMPLE_RATE

        fun isClosed(): Boolean = closedFlag.get()

        fun isComplete(): Boolean = doneCount.get() >= blockCount

        fun completedBlockCount(): Int = doneCount.get()

        fun progressFraction(): Float {
            val done = doneCount.get()
            return if (blockCount > 0) (done.toFloat() / blockCount.toFloat()).coerceIn(0f, 1f) else 0f
        }

        fun needsAiSeparation(presepEnabled: Boolean, activeMixNeedsAi: Boolean): Boolean {
            if (closedFlag.get() || pairedPath != null || isComplete()) return false
            return presepEnabled || aiExplicitlyRequested || activeMixNeedsAi
        }

        fun prepareInitialStems() {
            val engine = bass
            val paired = pairedPath
            if (paired != null && engine != null) {
                pairedLoaderThread = thread(isDaemon = true, name = "SaltKTV-PairedLoader") {
                    runCatching {
                        val pairedPcm = engine.decodeToStereo44100Int16(paired)
                        if (closedFlag.get()) return@runCatching
                        val aligned = ShortArray(totalFrames * 2)
                        val copyLen = minOf(aligned.size, pairedPcm.size)
                        System.arraycopy(pairedPcm, 0, aligned, 0, copyLen)
                        instPcm = aligned
                        for (i in 0 until blockCount) {
                            blockReady.set(i, 1)
                        }
                        doneCount.set(blockCount)
                        separationStatus = SeparationStatus(
                            active = false,
                            aiAvailable = true,
                            completedBlocks = blockCount,
                            totalBlocks = blockCount,
                            usingPairedFile = true
                        )
                        onStemsUpdated?.invoke(originalPath, origPcm, aligned, copyBlockReadyBooleans())
                    }.onFailure {
                        if (!closedFlag.get()) {
                            pairedPath = null
                            if (currentPairedPath == paired) {
                                currentPairedPath = null
                            }
                            separationStatus = SeparationStatus(
                                active = aiCoordinator.isEnabled() || aiExplicitlyRequested || vocalVolume < 0.95f,
                                aiAvailable = (mdxInitialized.get() && mdxLazy.isSuccess) || separationStatus.aiAvailable,
                                completedBlocks = doneCount.get(),
                                totalBlocks = blockCount,
                                usingPairedFile = false
                            )
                            aiCoordinator.notifyWorkAvailable()
                        }
                    }
                }
                return
            }

            if (instPcm != null && isComplete()) {
                separationStatus = SeparationStatus(
                    active = false,
                    aiAvailable = true,
                    completedBlocks = blockCount,
                    totalBlocks = blockCount,
                    fromCache = true
                )
                onStemsUpdated?.invoke(originalPath, origPcm, instPcm, copyBlockReadyBooleans())
                return
            }

            separationStatus = SeparationStatus(
                active = aiCoordinator.isEnabled() || aiExplicitlyRequested || vocalVolume < 0.95f,
                aiAvailable = (mdxInitialized.get() && mdxLazy.isSuccess) || separationStatus.aiAvailable,
                completedBlocks = doneCount.get(),
                totalBlocks = blockCount
            )
        }

        fun separateOneNextBlock(mdx: MdxVocalSeparator) {
            if (closedFlag.get() || mdx.closed || isComplete()) return
            val buf = instPcm ?: ShortArray(totalFrames * 2).also { instPcm = it }
            val playBlk = MdxVocalSeparator.blockIndexForFrame(cursorFrame.get())
            val nextBlk = findNextUnseparatedBlock(playBlk)
            if (nextBlk < 0) {
                doneCount.set(blockCount)
                return
            }
            val prevReady = nextBlk > 0 && blockReady.get(nextBlk - 1) != 0
            val nextReady = nextBlk + 1 < blockCount && blockReady.get(nextBlk + 1) != 0
            mdx.separateBlockInto(
                blockIndex = nextBlk,
                origInterleaved = origPcm,
                instInterleaved = buf,
                totalFrames = totalFrames,
                prevBlockReady = prevReady,
                nextBlockReady = nextReady
            )
            if (closedFlag.get() || mdx.closed) return
            val done = if (blockReady.compareAndSet(nextBlk, 0, 1)) {
                doneCount.incrementAndGet()
            } else {
                doneCount.get()
            }
            if (!closedFlag.get()) {
                separationStatus = SeparationStatus(
                    active = done < blockCount,
                    aiAvailable = true,
                    completedBlocks = done,
                    totalBlocks = blockCount
                )
            }
            if (!closedFlag.get() && !mdx.closed && done >= blockCount) {
                MdxVocalSeparator.saveCachedInstrumentalSync(originalPath, totalFrames, buf)
                onStemsUpdated?.invoke(originalPath, origPcm, buf, copyBlockReadyBooleans())
            } else if (!closedFlag.get() && !mdx.closed && (done == 2 || done == blockCount / 2)) {
                onStemsUpdated?.invoke(originalPath, origPcm, buf, copyBlockReadyBooleans())
            }
        }

        private fun findNextUnseparatedBlock(startBlock: Int): Int {
            for (offset in 0 until blockCount) {
                val idx = (startBlock + offset) % blockCount
                if (blockReady.get(idx) == 0) return idx
            }
            return -1
        }

        fun readMixedFloatStream(buffer: MemorySegment, byteLength: Int): Int {
            if (closedFlag.get() || byteLength <= 0) return BassNative.BASS_STREAMPROC_END
            val framesRequested = byteLength / 8
            val startFrame = cursorFrame.get()
            if (startFrame >= totalFrames) {
                endedReached = true
                return BassNative.BASS_STREAMPROC_END
            }

            val framesToWrite = minOf(framesRequested, totalFrames - startFrame)
            val bytesToWrite = framesToWrite * 8
            val seg = buffer.reinterpret(bytesToWrite.toLong())

            val iVol = instVol
            val vVol = vocalVol
            val instBuf = instPcm
            var stemBlend = lastStemBlend
            val blendStep = 1f / 220f // ~5ms smooth ramp at 44.1 kHz

            var sumSq = 0.0
            for (f in 0 until framesToWrite) {
                val frameIdx = startFrame + f
                val sampleIdx = frameIdx * 2
                val origL = origPcm[sampleIdx] / 32768f
                val origR = origPcm[sampleIdx + 1] / 32768f

                val blk = MdxVocalSeparator.blockIndexForFrame(frameIdx)
                val stemAvailable = instBuf != null && blk < blockCount && blockReady.get(blk) != 0
                val targetBlend = if (stemAvailable) 1f else 0f
                if (stemBlend < 0f) {
                    stemBlend = targetBlend
                } else if (stemBlend < targetBlend) {
                    stemBlend = minOf(targetBlend, stemBlend + blendStep)
                } else if (stemBlend > targetBlend) {
                    stemBlend = maxOf(targetBlend, stemBlend - blendStep)
                }

                val outL: Float
                val outR: Float
                if (stemBlend <= 0f || instBuf == null) {
                    outL = softLimit(origL)
                    outR = softLimit(origR)
                } else {
                    val instL = instBuf[sampleIdx] / 32768f
                    val instR = instBuf[sampleIdx + 1] / 32768f
                    val vocL = origL - instL
                    val vocR = origR - instR
                    val stemOutL = softLimit(iVol * instL + vVol * vocL)
                    val stemOutR = softLimit(iVol * instR + vVol * vocR)
                    if (stemBlend >= 1f) {
                        outL = stemOutL
                        outR = stemOutR
                    } else {
                        outL = softLimit(origL * (1f - stemBlend) + stemOutL * stemBlend)
                        outR = softLimit(origR * (1f - stemBlend) + stemOutR * stemBlend)
                    }
                }

                val outOffset = f.toLong() * 8L
                seg.set(ValueLayout.JAVA_FLOAT, outOffset, outL)
                seg.set(ValueLayout.JAVA_FLOAT, outOffset + 4L, outR)

                val mono = 0.5f * (outL + outR)
                sumSq += (mono * mono).toDouble()
            }
            lastStemBlend = stemBlend

            if (framesToWrite > 0) {
                latestRmsLevel = sqrt((sumSq / framesToWrite).toFloat()).coerceIn(0f, 1f)
            }

            val nextPos = startFrame + framesToWrite
            cursorFrame.set(nextPos)
            return if (nextPos >= totalFrames) {
                endedReached = true
                bytesToWrite or BassNative.BASS_STREAMPROC_END
            } else {
                bytesToWrite
            }
        }

        fun processPostTempoDsp(buffer: MemorySegment, byteLength: Int) {
            if (closedFlag.get() || buffer.address() == 0L || byteLength <= 0) return
            val frames = byteLength / 8
            if (frames <= 0) return
            val seg = buffer.reinterpret((frames * 8).toLong())

            val dspStart = dspAnchorFrame.get() + dspFramesCursor.getAndAdd(frames.toLong()).toInt()
            val estPlayed = if (playedClockPlaying) {
                val elapsedNs = (System.nanoTime() - playedClockNano).coerceIn(0L, 1_000_000_000L)
                playedClockFrame + ((elapsedNs * MdxVocalSeparator.SAMPLE_RATE) / 1_000_000_000L).toInt()
            } else {
                playedClockFrame
            }
            val leadFrames = (dspStart - estPlayed).coerceIn(0, 44100)
            recorder?.captureMixedFrameChunk(seg, frames, leadFrames)

            val mVol = masterVol
            if (mVol > 1.001f) {
                val totalSamples = frames * 2
                var i = 0
                while (i < totalSamples) {
                    val off = i.toLong() * 4L
                    val v = softLimit(seg.get(ValueLayout.JAVA_FLOAT, off) * mVol)
                    seg.set(ValueLayout.JAVA_FLOAT, off, v)
                    i++
                }
            }
        }

        private fun softLimit(x: Float): Float {
            return if (x > 0.98f || x < -0.98f) tanh(x.toDouble()).toFloat() else x
        }

        override fun close() {
            closedFlag.set(true)
            pairedLoaderThread?.interrupt()
            pairedLoaderThread = null
            runCatching { dspArena.close() }
        }
    }

    internal class PostTempoDspDispatcher {
        @Suppress("unused")
        fun onPostTempoDsp(dspHandle: Int, channel: Int, buffer: MemorySegment, byteLength: Int, user: MemorySegment) {
            if (buffer.address() == 0L || byteLength <= 0) return
            val session = STREAM_REGISTRY[user.address()] ?: return
            runCatching {
                session.processPostTempoDsp(buffer, byteLength)
            }
        }
    }

    internal class StreamCallbackDispatcher {
        @Suppress("unused")
        fun onStreamRead(handle: Int, buffer: MemorySegment, length: Int, user: MemorySegment): Int {
            if (buffer.address() == 0L || length <= 0) return BassNative.BASS_STREAMPROC_END
            val session = STREAM_REGISTRY[user.address()] ?: return BassNative.BASS_STREAMPROC_END
            return runCatching {
                session.readMixedFloatStream(buffer, length)
            }.getOrDefault(BassNative.BASS_STREAMPROC_END)
        }
    }

    private companion object {
        const val BASS_ACTIVE_PAUSED_DEVICE = 4
        val NEXT_CONTEXT = AtomicLong(1L)
        val STREAM_REGISTRY = ConcurrentHashMap<Long, StemStreamSession>()
    }
}
