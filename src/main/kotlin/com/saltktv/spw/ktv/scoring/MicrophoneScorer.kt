package com.saltktv.spw.ktv.scoring

import com.saltktv.spw.ktv.audio.BassNative
import com.saltktv.spw.ktv.audio.BassOutputDevice
import com.saltktv.spw.ktv.audio.BassWasapiNative
import com.saltktv.spw.ktv.audio.WasapiCoreAudioMonitor
import com.saltktv.spw.ktv.library.SongScoreSummary
import com.saltktv.spw.ktv.lyrics.KaraokeLine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.TargetDataLine
import kotlin.concurrent.thread
import kotlin.concurrent.withLock
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tanh

enum class PhraseGrade(val label: String) {
    PERFECT("PERFECT"),
    GREAT("GREAT"),
    GOOD("GOOD"),
    OK("NICE TRY")
}

data class PitchRibbonPoint(
    val positionMs: Long,
    val userMidi: Float?,
    val targetMidi: Float?,
    val accurate: Boolean
)

data class LiveScoringState(
    val enabled: Boolean = false,
    val monitorEnabled: Boolean = false,
    val selectedDeviceName: String = "默认麦克风",
    val availableDevices: List<String> = emptyList(),
    val micGain: Float = 1.6f,
    val noiseGate: Float = 0.008f,
    val monitorVolume: Float = 0.85f,
    val reverbLevel: Float = 0.20f,
    val micRms: Float = 0f,
    val isSinging: Boolean = false,
    val detectedMidi: Float? = null,
    val targetMidi: Float? = null,
    val semitoneDeviation: Float? = null,
    val totalScore: Int = 0,
    val combo: Int = 0,
    val bestCombo: Int = 0,
    val lastPhraseGrade: PhraseGrade? = null,
    val lastPhraseScore: Int? = null,
    val hasReferenceMelody: Boolean = false,
    val ribbonPoints: List<PitchRibbonPoint> = emptyList(),
    val statusMessage: String? = null,
    val errorMessage: String? = null
)

/**
 * Captures microphone audio via SPW's native BASS_WASAPI (10 ms event-driven shared WASAPI,
 * falling back to BASS_RecordStart 5 ms and JavaSound), runs real-time YIN pitch scoring,
 * feeds [micSampleSink] at 44.1 kHz, and plays ultra-low-latency (~12-20 ms) Ear-Return
 * with real-time KTV vocal DSP directly through the active output device.
 */
class MicrophoneScorer(
    private val bassProvider: () -> BassNative?,
    private val wasapiProvider: () -> BassWasapiNative? = { null },
    private val targetOutputDeviceSupplier: () -> BassOutputDevice? = { null },
    private val positionSupplier: () -> Long,
    private val activeLineSupplier: () -> KaraokeLine?,
    private val isPlayingSupplier: () -> Boolean,
    private val pitchShiftSupplier: () -> Float,
    private val micSampleSink: ((FloatArray, Int) -> Unit)? = null,
    private val audioPositionSupplier: () -> Long = positionSupplier
) : AutoCloseable {

    private val lock = Any()
    private val _state = MutableStateFlow(LiveScoringState(availableDevices = listInputDevices()))
    val state: StateFlow<LiveScoringState> = _state.asStateFlow()

    @Volatile
    private var closed = false

    @Volatile
    private var running = false
    private var captureThread: Thread? = null
    private var analysisThread: Thread? = null

    private val callbackArena = Arena.ofShared()
    private val callbacks = NativeCallbackBridge()
    private val recordStub: MemorySegment = BassNative.createRecordProcUpcallStub(callbackArena, callbacks, "onBassRecord")
    private val monitorStub: MemorySegment = BassNative.createStreamProcUpcallStub(callbackArena, callbacks, "onBassMonitorRead")
    private val wasapiInStub: MemorySegment = BassWasapiNative.createWasapiProcUpcallStub(callbackArena, callbacks, "onWasapiIn")

    @Volatile
    private var activeRecordChannel: Int = 0

    @Volatile
    private var activeMonitorChannel: Int = 0

    @Volatile
    private var ownedWasapiInDev: Int = -1

    @Volatile
    private var coreAudioMonitor: WasapiCoreAudioMonitor? = null

    @Volatile
    private var captureRate: Int = 48000

    @Volatile
    private var captureChannels: Int = 1

    @Volatile
    private var monitorRate: Int = 48000

    @Volatile
    private var monitorChannels: Int = 2

    @Volatile
    private var referenceTrack: ReferencePitchTrack? = null

    @Volatile
    private var isolatedReferenceTrack: Boolean = false

    // Ring buffer for Ear-Return (max 28 ms cap, 10 ms trim target)
    private val monitorLock = ReentrantLock()
    private val monitorRing = FloatArray(8192)
    private var monReadIdx = 0
    private var monWriteIdx = 0
    private var monAvailable = 0
    private var monLastSample = 0f

    // Real-time KTV Ear-Return DSP state (zero allocation in audio callback, guarded by monitorLock)
    private var monHpPrevIn = 0f
    private var monHpPrevOut = 0f
    private var monEnv = 0f
    private var monGateGain = 0f
    private val monRevBufL = FloatArray(8192)
    private val monRevBufR = FloatArray(8192)
    private var monRevIdxL = 0
    private var monRevIdxR = 0
    private var monRevLpL = 0f
    private var monRevLpR = 0f

    // Resampling state for callback thread (no allocations per callback)
    private var inScratch = FloatArray(4096)
    private var gainedScratch = FloatArray(4096)
    private var monResampleScratch = FloatArray(4096)
    private var rec441Scratch = FloatArray(4096)
    private var monResamplePhase = 0.0
    private var monPrevSample = 0f
    private var recPhase = 0.0
    private var recPrevSample = 0f
    private var yinPhase = 0.0
    private var yinPrevSample = 0f

    // Analysis ring (22,050 Hz downsampled for YIN, O(1) circular write)
    private val analysisLock = ReentrantLock()
    private val analysisCondition = analysisLock.newCondition()
    private val yinRing = FloatArray(1024)
    private var yinWriteIdx = 0
    private var samplesSinceAnalysis = 0
    private var pendingAnalysis = false

    // Per-song & per-line scoring accumulators
    private var totalVoicedSamples = 0
    private var totalAccurateSum = 0.0
    private var totalLyricActiveWindows = 0
    private var totalLyricSungWindows = 0
    private var combo = 0
    private var bestCombo = 0
    private var gradedLines = 0
    private var accurateStreakFrames = 0
    private var missStreakFrames = 0

    // 3-frame median filter for live detected MIDI
    private var midiHist0 = 0f
    private var midiHist1 = 0f
    private var midiHist2 = 0f
    private var midiHistCount = 0

    private var trackedLineStartMs: Long = -1L
    private var lineSamples = 0
    private var lineScoreAccum = 0.0

    private val ribbonBuffer = ArrayDeque<PitchRibbonPoint>(96)

    fun refreshDevices(): List<String> {
        val devices = listInputDevices()
        _state.value = _state.value.copy(availableDevices = devices)
        return devices
    }

    fun hasIsolatedReferenceTrack(): Boolean = synchronized(lock) {
        referenceTrack != null && isolatedReferenceTrack
    }

    fun setReferenceTrack(track: ReferencePitchTrack?, isIsolatedStem: Boolean = false) {
        synchronized(lock) {
            referenceTrack = track
            isolatedReferenceTrack = track != null && (isIsolatedStem || track.fromIsolatedVocals)
            _state.value = _state.value.copy(hasReferenceMelody = track != null)
        }
    }

    fun sampleReferenceContour(startMs: Long, endMs: Long): List<Pair<Long, Float>> {
        val track = referenceTrack ?: return emptyList()
        val shift = pitchShiftSupplier()
        val step = track.stepMs.toLong().coerceAtLeast(25L)
        val first = (startMs.coerceAtLeast(0L) / step) * step
        val out = ArrayList<Pair<Long, Float>>(((endMs - first) / step).toInt().coerceIn(8, 256))
        var t = first
        while (t <= endMs) {
            val midi = track.targetMidiAt(t, shift)
            if (midi != null) {
                out.add(t to midi)
            }
            t += step
        }
        return out
    }

    fun resetSongScoring() {
        synchronized(lock) {
            totalVoicedSamples = 0
            totalAccurateSum = 0.0
            totalLyricActiveWindows = 0
            totalLyricSungWindows = 0
            combo = 0
            bestCombo = 0
            gradedLines = 0
            accurateStreakFrames = 0
            missStreakFrames = 0
            midiHist0 = 0f
            midiHist1 = 0f
            midiHist2 = 0f
            midiHistCount = 0
            trackedLineStartMs = -1L
            lineSamples = 0
            lineScoreAccum = 0.0
            ribbonBuffer.clear()
            _state.value = _state.value.copy(
                totalScore = 0,
                combo = 0,
                bestCombo = 0,
                lastPhraseGrade = null,
                lastPhraseScore = null,
                ribbonPoints = emptyList()
            )
        }
    }

    private fun computeCoverageWeightedPitchAccLocked(): Double {
        if (totalVoicedSamples <= 0) return 0.0
        val rawPitchAcc = (totalAccurateSum / totalVoicedSamples) * 100.0
        val coverage = if (totalLyricActiveWindows > 0) {
            (totalLyricSungWindows.toDouble() / totalLyricActiveWindows).coerceIn(0.0, 1.0)
        } else {
            0.0
        }
        val sampleRamp = (totalVoicedSamples / 8.0).coerceIn(0.0, 1.0)
        val coverageWeight = if (totalLyricActiveWindows >= 16) {
            (coverage / 0.35).coerceIn(0.0, 1.0) * sampleRamp
        } else {
            sampleRamp
        }
        return rawPitchAcc * coverageWeight
    }

    fun buildSummary(): SongScoreSummary {
        synchronized(lock) {
            finalizePendingLineLocked()
            val weightedPitchAcc = computeCoverageWeightedPitchAccLocked()
            val pitchAcc = weightedPitchAcc.roundToInt().coerceIn(0, 100)
            val rhythmPct = if (totalLyricActiveWindows > 0) {
                ((totalLyricSungWindows.toDouble() / totalLyricActiveWindows) * 100.0).roundToInt().coerceIn(0, 100)
            } else {
                0
            }
            val score = if (totalVoicedSamples == 0 && totalLyricSungWindows == 0) {
                0
            } else if (referenceTrack != null && totalVoicedSamples > 0) {
                (weightedPitchAcc * 0.72 + rhythmPct * 0.28).roundToInt().coerceIn(0, 100)
            } else {
                (rhythmPct * 0.75 + weightedPitchAcc * 0.25).roundToInt().coerceIn(0, 100)
            }
            val rank = when {
                score >= 95 -> "SSS"
                score >= 90 -> "SS"
                score >= 82 -> "S"
                score >= 70 -> "A"
                score >= 55 -> "B"
                else -> "C"
            }
            return SongScoreSummary(
                finalScore = score,
                rank = rank,
                pitchAccuracyPercent = pitchAcc,
                rhythmActivityPercent = rhythmPct,
                bestCombo = bestCombo,
                gradedLines = gradedLines
            )
        }
    }

    fun setDeviceName(name: String) {
        val shouldRestart = synchronized(lock) {
            if (closed) return
            val wasEnabled = _state.value.enabled
            _state.value = _state.value.copy(selectedDeviceName = name)
            wasEnabled
        }
        if (shouldRestart) {
            stop()
            val canStart = synchronized(lock) { !closed }
            if (canStart) start()
        }
    }

    fun setMonitorEnabled(enabled: Boolean) {
        synchronized(lock) {
            if (closed) return
            _state.value = _state.value.copy(monitorEnabled = enabled)
            if (enabled) {
                if (!running) {
                    start()
                } else {
                    ensureMonitorOutputActiveLocked()
                }
            } else {
                stopMonitorOutputLocked()
            }
        }
    }

    fun setMicGain(gain: Float) {
        _state.value = _state.value.copy(micGain = gain.coerceIn(0.2f, 4.0f))
    }

    fun setNoiseGate(gate: Float) {
        _state.value = _state.value.copy(noiseGate = gate.coerceIn(0.002f, 0.08f))
    }

    fun setMonitorVolume(vol: Float) {
        _state.value = _state.value.copy(monitorVolume = vol.coerceIn(0f, 1.5f))
    }

    fun setReverbLevel(level: Float) {
        _state.value = _state.value.copy(reverbLevel = level.coerceIn(0f, 0.8f))
    }

    fun setEnabled(enabled: Boolean) {
        if (enabled) start() else stop()
    }

    fun rebindMonitorOutputDevice() {
        synchronized(lock) {
            if (closed || !running || !_state.value.monitorEnabled) return
            stopMonitorOutputLocked()
            ensureMonitorOutputActiveLocked()
        }
    }

    fun start() {
        synchronized(lock) {
            if (closed || running) return
            running = true
            monResamplePhase = 0.0
            recPhase = 0.0
            yinPhase = 0.0
            analysisLock.withLock {
                yinRing.fill(0f)
                yinWriteIdx = 0
                samplesSinceAnalysis = 0
                pendingAnalysis = false
            }
            _state.value = _state.value.copy(
                enabled = true,
                errorMessage = null,
                statusMessage = "正在启动低延迟麦克风采集..."
            )
            analysisThread = thread(isDaemon = true, name = "SaltKTV-MicAnalysis") {
                runAnalysisLoop()
            }

            if (_state.value.monitorEnabled) {
                ensureMonitorOutputActiveLocked()
            }

            val wasapi = wasapiProvider()
            if (wasapi != null && startWasapiCapture(wasapi)) {
                return
            }

            val bass = bassProvider()
            if (bass != null && startBassRecording(bass)) {
                return
            }

            captureThread = thread(isDaemon = true, name = "SaltKTV-JavaSoundMic") {
                runJavaSoundFallbackLoop()
            }
        }
    }

    fun stop() {
        val cThread: Thread?
        val aThread: Thread?
        synchronized(lock) {
            running = false
            cThread = captureThread
            aThread = analysisThread
            captureThread = null
            analysisThread = null
            stopWasapiCapture()
            stopBassRecording()
            stopMonitorOutputLocked()
            _state.value = _state.value.copy(
                enabled = false,
                micRms = 0f,
                isSinging = false,
                detectedMidi = null,
                statusMessage = null
            )
        }
        analysisLock.withLock { analysisCondition.signalAll() }
        cThread?.join(400)
        aThread?.join(400)
    }

    private fun initWasapiLowestLatency(
        wasapi: BassWasapiNative,
        device: Int,
        procStub: MemorySegment
    ): Boolean {
        for (bufSec in floatArrayOf(0.0f, 0.005f, 0.010f)) {
            if (wasapi.initEventShared(device, bufSec, procStub, MemorySegment.ofAddress(1L))) {
                return true
            }
        }
        return wasapi.initSharedNonEvent(device, 0.005f, 0.005f, procStub, MemorySegment.ofAddress(1L))
    }

    private fun startWasapiCapture(wasapi: BassWasapiNative): Boolean {
        return runCatching {
            val inputs = wasapi.listDevices().filter { it.isInput }
            val selectedName = _state.value.selectedDeviceName
            val chosen = inputs.firstOrNull { it.name == selectedName }
                ?: inputs.firstOrNull { it.isDefault }
                ?: inputs.firstOrNull()
            val targetIdx = chosen?.index ?: -2
            if (chosen?.isInitialized == true) return false

            if (!initWasapiLowestLatency(wasapi, targetIdx, wasapiInStub)) {
                return false
            }
            val actualDev = wasapi.getCurrentDevice()
            val info = wasapi.getActiveInfo()
            val cRate = info?.freq?.takeIf { it > 0 } ?: (chosen?.mixFreq?.takeIf { it > 0 } ?: 48000)
            val cChans = info?.chans?.takeIf { it > 0 } ?: (chosen?.mixChans?.takeIf { it > 0 } ?: 1)
            captureRate = cRate
            captureChannels = cChans
            ownedWasapiInDev = actualDev
            if (!wasapi.startDevice(actualDev)) {
                wasapi.stopAndFreeDevice(actualDev)
                ownedWasapiInDev = -1
                return false
            }
            val inMs = if (info != null && cRate > 0 && cChans > 0) {
                ((info.bufLenBytes * 1000.0) / (cRate * cChans * 4.0)).roundToInt().coerceAtLeast(1)
            } else 5
            _state.value = _state.value.copy(
                statusMessage = "WASAPI 麦就绪 (${inMs}ms)：${chosen?.name ?: selectedName}",
                errorMessage = null
            )
            true
        }.getOrDefault(false)
    }

    private fun stopWasapiCapture() {
        val dev = ownedWasapiInDev
        ownedWasapiInDev = -1
        if (dev >= 0) {
            wasapiProvider()?.stopAndFreeDevice(dev)
        }
    }

    private fun startBassRecording(bass: BassNative): Boolean {
        var deviceInited = false
        return runCatching {
            val devices = bass.listRecordDevices()
            val selectedName = _state.value.selectedDeviceName
            val chosen = devices.firstOrNull { it.name == selectedName }
                ?: devices.firstOrNull { it.isDefault }
                ?: devices.firstOrNull()
            val devIndex = chosen?.index ?: -1
            if (!bass.initRecordDevice(devIndex)) {
                return false
            }
            deviceInited = true
            val hwRate = bass.getHardwareSampleRate()
            var usedRate = hwRate
            var rchan = bass.startRecording(hwRate, 1, recordStub, MemorySegment.ofAddress(1L), periodMs = 5)
            if (rchan == 0 && hwRate != 44100) {
                rchan = bass.startRecording(44100, 1, recordStub, MemorySegment.ofAddress(1L), periodMs = 5)
                if (rchan != 0) usedRate = 44100
            }
            if (rchan == 0) {
                runCatching { bass.freeRecordDevice() }
                return false
            }
            captureRate = usedRate
            captureChannels = 1
            activeRecordChannel = rchan
            _state.value = _state.value.copy(
                statusMessage = "BASS 麦克风已就绪：${chosen?.name ?: selectedName}",
                errorMessage = null
            )
            true
        }.onFailure {
            if (deviceInited && activeRecordChannel == 0) {
                runCatching { bass.freeRecordDevice() }
            }
        }.getOrDefault(false)
    }

    private fun stopBassRecording() {
        val bass = bassProvider() ?: return
        val rchan = activeRecordChannel
        activeRecordChannel = 0
        if (rchan != 0) {
            runCatching { bass.stop(rchan) }
            runCatching { bass.freeRecordDevice() }
        }
    }

    private fun ensureMonitorOutputActiveLocked() {
        if (closed || !running) return
        if (coreAudioMonitor != null) return
        val bass = bassProvider()
        if (bass != null && activeMonitorChannel != 0 && bass.isActive(activeMonitorChannel) == BassNative.BASS_ACTIVE_PLAYING) {
            return
        }
        stopMonitorOutputLocked()

        monitorLock.withLock {
            monReadIdx = 0
            monWriteIdx = 0
            monAvailable = 0
            monLastSample = 0f
            monHpPrevIn = 0f
            monHpPrevOut = 0f
            monEnv = 0f
            monGateGain = 0f
            monRevBufL.fill(0f)
            monRevBufR.fill(0f)
            monRevIdxL = 0
            monRevIdxR = 0
            monRevLpL = 0f
            monRevLpR = 0f
        }

        val target = targetOutputDeviceSupplier()

        // 1. Direct Windows CoreAudio COM shared event-driven WASAPI (~10 ms).
        //    Never use BASS_WASAPI_Init on output because basswasapi.dll puts BASS_Init on the same
        //    device into BASS_ACTIVE_PAUSED_DEVICE (4) and blocks BASS_ChannelPlay with BASS_ERROR_START (9).
        val coreMon = WasapiCoreAudioMonitor.tryStart(
            endpointId = target?.driver,
            onDeviceLost = {
                if (!closed && running) {
                    thread(isDaemon = true, name = "SaltKTV-MonRebind") {
                        runCatching { Thread.sleep(120L) }
                        rebindMonitorOutputDevice()
                    }
                }
            }
        ) { seg, frames, chans ->
            fillMonitorOutputFrames(seg, frames, chans)
        }
        if (coreMon != null) {
            monitorRate = coreMon.sampleRate
            monitorChannels = coreMon.channels
            coreAudioMonitor = coreMon
            return
        }

        // 2. Low-latency BASS NOBUFFER fallback matching exact hardware rate on the active BASS device
        if (bass == null) return
        bass.setConfigOption(BassNative.BASS_CONFIG_UPDATEPERIOD, 5)
        bass.setConfigOption(BassNative.BASS_CONFIG_DEV_PERIOD, 5)
        val devIdx = target?.index?.takeIf { it > 0 } ?: 1
        bass.ensureOutputDevice(devIdx)
        val hwRate = bass.getHardwareSampleRate()
        monitorRate = hwRate
        monitorChannels = 2

        val mchan = bass.createCustomStream(
            freq = hwRate,
            channels = 2,
            decodeOnly = false,
            procStub = monitorStub,
            userData = MemorySegment.ofAddress(1L)
        )
        if (mchan != 0) {
            bass.setChannelAttribute(mchan, BassNative.BASS_ATTRIB_NOBUFFER, 1.0f)
            activeMonitorChannel = mchan
            bass.play(mchan, restart = true)
        }
    }

    private fun stopMonitorOutputLocked() {
        val core = coreAudioMonitor
        coreAudioMonitor = null
        if (core != null) {
            runCatching { core.close() }
        }
        val mchan = activeMonitorChannel
        activeMonitorChannel = 0
        if (mchan != 0) {
            val bass = bassProvider()
            runCatching { bass?.stop(mchan) }
            runCatching { bass?.freeStream(mchan) }
        }
    }

    private fun handleCapturedMonoSamples(samples: FloatArray, count: Int, inFreq: Int) {
        if (!running || count <= 0) return
        val cfg = _state.value
        val gain = cfg.micGain
        val monitorOn = cfg.monitorEnabled

        if (gainedScratch.size < count) {
            gainedScratch = FloatArray(count)
        }
        for (i in 0 until count) {
            gainedScratch[i] = softLimit(samples[i] * gain)
        }

        // 1. Push to live Ear-Return ring (0 resampling when inFreq == monitorRate, <20 ms tight cap)
        if (monitorOn) {
            val mRate = monitorRate.coerceAtLeast(8000)
            val monSamples: FloatArray
            val monCount: Int
            if (inFreq == mRate) {
                monSamples = gainedScratch
                monCount = count
            } else {
                val est = ((count.toLong() * mRate) / inFreq).toInt() + 8
                if (monResampleScratch.size < est) monResampleScratch = FloatArray(est)
                val step = inFreq.toDouble() / mRate.toDouble()
                var outN = 0
                var phase = monResamplePhase
                var prev = monPrevSample
                while (phase < count) {
                    val idx0 = phase.toInt()
                    val frac = (phase - idx0).toFloat()
                    val s0 = if (idx0 == 0) prev else gainedScratch[idx0 - 1]
                    val s1 = gainedScratch[idx0]
                    if (outN < monResampleScratch.size) {
                        monResampleScratch[outN++] = s0 + (s1 - s0) * frac
                    }
                    phase += step
                }
                monResamplePhase = phase - count
                monPrevSample = gainedScratch[count - 1]
                monSamples = monResampleScratch
                monCount = outN
            }

            val maxCap = (mRate * 0.028).toInt().coerceAtLeast(1024) // ~28ms ceiling
            val trimTarget = (mRate * 0.010).toInt().coerceAtLeast(384) // ~10ms target cushion
            monitorLock.withLock {
                for (i in 0 until monCount) {
                    if (monAvailable >= monitorRing.size) {
                        monReadIdx = (monReadIdx + 1) % monitorRing.size
                        monAvailable--
                    }
                    monitorRing[monWriteIdx] = monSamples[i]
                    monWriteIdx = (monWriteIdx + 1) % monitorRing.size
                    monAvailable++
                }
                if (monAvailable > maxCap) {
                    val drop = monAvailable - trimTarget
                    monReadIdx = (monReadIdx + drop) % monitorRing.size
                    monAvailable -= drop
                }
            }
        }

        // 2. Feed 44,100 Hz stream to KtvRecorder (if recording song)
        if (micSampleSink != null) {
            if (inFreq == 44100) {
                micSampleSink.invoke(gainedScratch, count)
            } else {
                val est = ((count.toLong() * 44100L) / inFreq).toInt() + 8
                if (rec441Scratch.size < est) rec441Scratch = FloatArray(est)
                val step = inFreq.toDouble() / 44100.0
                var outN = 0
                var phase = recPhase
                val prev = recPrevSample
                while (phase < count) {
                    val idx0 = phase.toInt()
                    val frac = (phase - idx0).toFloat()
                    val s0 = if (idx0 == 0) prev else gainedScratch[idx0 - 1]
                    val s1 = gainedScratch[idx0]
                    if (outN < rec441Scratch.size) {
                        rec441Scratch[outN++] = s0 + (s1 - s0) * frac
                    }
                    phase += step
                }
                recPhase = phase - count
                recPrevSample = gainedScratch[count - 1]
                if (outN > 0) micSampleSink.invoke(rec441Scratch, outN)
            }
        }

        // 3. Downsample to 22,050 Hz for YIN pitch scoring (O(1) circular buffer write)
        analysisLock.withLock {
            val step = inFreq.toDouble() / 22050.0
            var phase = yinPhase
            val prev = yinPrevSample
            val ringLen = yinRing.size
            while (phase < count) {
                val idx0 = phase.toInt()
                val frac = (phase - idx0).toFloat()
                val s0 = if (idx0 == 0) prev else gainedScratch[idx0 - 1]
                val s1 = gainedScratch[idx0]
                val s = s0 + (s1 - s0) * frac
                yinRing[yinWriteIdx] = s
                yinWriteIdx = (yinWriteIdx + 1) % ringLen
                samplesSinceAnalysis++
                if (samplesSinceAnalysis >= 512) {
                    samplesSinceAnalysis = 0
                    pendingAnalysis = true
                    analysisCondition.signalAll()
                }
                phase += step
            }
            yinPhase = phase - count
            yinPrevSample = gainedScratch[count - 1]
        }
    }

    private fun runAnalysisLoop() {
        val detector = YinPitchDetector(sampleRate = 22050, bufferSize = 1024)
        val snapshot = FloatArray(1024)
        while (running) {
            analysisLock.withLock {
                while (running && !pendingAnalysis) {
                    analysisCondition.await(100L, TimeUnit.MILLISECONDS)
                }
                if (!running) return
                pendingAnalysis = false
                val w = yinWriteIdx
                val firstLen = yinRing.size - w
                System.arraycopy(yinRing, w, snapshot, 0, firstLen)
                if (w > 0) {
                    System.arraycopy(yinRing, 0, snapshot, firstLen, w)
                }
            }
            val gate = _state.value.noiseGate
            val rms = computeRms(snapshot)
            val singing = rms >= gate
            val pitch = if (singing) detector.detect(snapshot, noiseGateRms = gate) else null
            processFrameScore(rms = rms, singing = singing, detectedMidi = pitch?.midiNote)
        }
    }

    private fun runJavaSoundFallbackLoop() {
        val candidateRates = listOf(48000, 44100, 22050)
        var targetLine: TargetDataLine? = null
        var chosenRate = 48000
        var chosenChannels = 1

        try {
            outer@ for (rate in candidateRates) {
                for (ch in listOf(1, 2)) {
                    val fmt = AudioFormat(rate.toFloat(), 16, ch, true, false)
                    val line = openJavaSoundTargetLine(fmt, _state.value.selectedDeviceName)
                    if (line != null) {
                        val opened = runCatching {
                            line.open(fmt, 2048)
                            line.start()
                            true
                        }.getOrDefault(false)
                        if (opened) {
                            targetLine = line
                            chosenRate = rate
                            chosenChannels = ch
                            break@outer
                        } else {
                            runCatching { line.close() }
                        }
                    }
                }
            }

            if (targetLine == null) {
                _state.value = _state.value.copy(
                    enabled = false,
                    errorMessage = "未找到可用的麦克风输入设备（请检查 Windows 麦克风权限）"
                )
                running = false
                return
            }

            captureRate = chosenRate
            captureChannels = chosenChannels
            _state.value = _state.value.copy(
                statusMessage = "JavaSound 麦克风已就绪 ($chosenRate Hz)",
                errorMessage = null
            )

            val hopFrames = 256
            val readBytes = ByteArray(hopFrames * chosenChannels * 2)
            val floatBuf = FloatArray(hopFrames)
            var emptyReads = 0

            while (running) {
                val read = targetLine.read(readBytes, 0, readBytes.size)
                if (read <= 0) {
                    emptyReads++
                    if (emptyReads >= 100) break
                    runCatching { Thread.sleep(5L) }
                    continue
                }
                emptyReads = 0
                val frames = read / (chosenChannels * 2)
                for (f in 0 until frames) {
                    val base = f * chosenChannels * 2
                    val lo = readBytes[base].toInt() and 0xFF
                    val hi = readBytes[base + 1].toInt()
                    val s = ((hi shl 8) or lo) / 32768.0f
                    floatBuf[f] = if (chosenChannels == 2) {
                        val lo2 = readBytes[base + 2].toInt() and 0xFF
                        val hi2 = readBytes[base + 3].toInt()
                        0.5f * (s + (((hi2 shl 8) or lo2) / 32768.0f))
                    } else s
                }
                handleCapturedMonoSamples(floatBuf, frames, chosenRate)
            }
        } catch (t: Throwable) {
            _state.value = _state.value.copy(
                enabled = false,
                errorMessage = "麦克风采集出错：${t.message ?: t::class.simpleName}"
            )
            running = false
        } finally {
            runCatching {
                targetLine?.stop()
                targetLine?.close()
            }
            if (!running) {
                synchronized(lock) {
                    stopMonitorOutputLocked()
                }
            }
        }
    }

    private fun processFrameScore(rms: Float, singing: Boolean, detectedMidi: Float?) {
        val posMs = positionSupplier()
        val audioPosMs = audioPositionSupplier()
        val line = activeLineSupplier()
        val playing = isPlayingSupplier()
        val pitchShift = pitchShiftSupplier()

        synchronized(lock) {
            val targetMidi = if (playing) referenceTrack?.targetMidiAt(audioPosMs, pitchShift) else null
            val smoothedMidi = if (singing && detectedMidi != null) {
                midiHist0 = midiHist1
                midiHist1 = midiHist2
                midiHist2 = detectedMidi
                midiHistCount = (midiHistCount + 1).coerceAtMost(3)
                if (midiHistCount >= 3) medianOfThree(midiHist0, midiHist1, midiHist2) else detectedMidi
            } else {
                midiHistCount = 0
                null
            }

            var dev: Float? = null
            var accurate = false

            if (playing && (line != null || referenceTrack != null)) {
                if (line != null && trackedLineStartMs != line.startMs) {
                    finalizePendingLineLocked()
                    trackedLineStartMs = line.startMs
                }

                val inLineWindow = if (line != null) {
                    posMs in line.startMs..line.endMs
                } else {
                    targetMidi != null
                }

                if (inLineWindow || targetMidi != null) {
                    totalLyricActiveWindows++
                    if (singing) {
                        totalLyricSungWindows++
                    }
                }

                if (singing && smoothedMidi != null) {
                    if (targetMidi != null) {
                        val diff = YinPitchDetector.octaveFoldedSemitoneDiff(smoothedMidi, targetMidi)
                        dev = diff
                        val absDiff = abs(diff)
                        val frameAccuracy = when {
                            absDiff <= 0.8f -> 1.0
                            absDiff <= 3.5f -> (1.0 - (absDiff - 0.8) / 2.7).coerceIn(0.15, 1.0)
                            else -> 0.10
                        }
                        accurate = absDiff <= 1.25f
                        totalVoicedSamples++
                        totalAccurateSum += frameAccuracy
                        lineSamples++
                        lineScoreAccum += frameAccuracy

                        if (accurate) {
                            missStreakFrames = 0
                            accurateStreakFrames++
                            if (accurateStreakFrames >= COMBO_CADENCE_FRAMES) {
                                accurateStreakFrames = 0
                                combo++
                                if (combo > bestCombo) bestCombo = combo
                            }
                        } else if (absDiff > 2.2f) {
                            accurateStreakFrames = 0
                            missStreakFrames++
                            if (missStreakFrames >= MISS_RESET_FRAMES) {
                                combo = 0
                            }
                        }
                    } else if (referenceTrack == null && inLineWindow) {
                        // Fallback lyric-window activity scoring only when no reference melody exists
                        val frameAccuracy = 0.85
                        accurate = true
                        totalVoicedSamples++
                        totalAccurateSum += frameAccuracy
                        lineSamples++
                        lineScoreAccum += frameAccuracy

                        missStreakFrames = 0
                        accurateStreakFrames++
                        if (accurateStreakFrames >= COMBO_CADENCE_FRAMES) {
                            accurateStreakFrames = 0
                            combo++
                            if (combo > bestCombo) bestCombo = combo
                        }
                    }
                    // When referenceTrack != null && targetMidi == null (unpitched breath / interlude),
                    // do not award free 0.85 pitch accuracy or combo.
                } else if (targetMidi != null) {
                    // Silent during an active reference melody note
                    accurateStreakFrames = 0
                    missStreakFrames++
                    if (missStreakFrames >= SILENT_MISS_RESET_FRAMES) {
                        combo = 0
                    }
                }
            }

            if (playing) {
                val ribbonUser = if (singing && smoothedMidi != null) {
                    if (targetMidi != null) YinPitchDetector.foldToNearestOctave(smoothedMidi, targetMidi) else smoothedMidi
                } else null
                ribbonBuffer.addLast(
                    PitchRibbonPoint(
                        positionMs = audioPosMs,
                        userMidi = ribbonUser,
                        targetMidi = targetMidi,
                        accurate = accurate
                    )
                )
                while (ribbonBuffer.size > 90) {
                    ribbonBuffer.removeFirst()
                }
            }

            val weightedPitchAcc = computeCoverageWeightedPitchAccLocked()
            val rhythmPct = if (totalLyricActiveWindows > 0) {
                (totalLyricSungWindows.toDouble() / totalLyricActiveWindows) * 100.0
            } else 0.0
            val liveScore = when {
                totalVoicedSamples == 0 && totalLyricSungWindows == 0 -> 0
                referenceTrack != null && totalVoicedSamples > 0 ->
                    (weightedPitchAcc * 0.72 + rhythmPct * 0.28).roundToInt().coerceIn(0, 100)
                else ->
                    (rhythmPct * 0.75 + weightedPitchAcc * 0.25).roundToInt().coerceIn(0, 100)
            }

            _state.value = _state.value.copy(
                micRms = rms,
                isSinging = singing,
                detectedMidi = smoothedMidi,
                targetMidi = targetMidi,
                semitoneDeviation = dev,
                totalScore = liveScore,
                combo = combo,
                bestCombo = bestCombo,
                ribbonPoints = if (playing) ribbonBuffer.toList() else _state.value.ribbonPoints
            )
        }
    }

    private fun finalizePendingLineLocked() {
        if (trackedLineStartMs >= 0L) {
            if (lineSamples >= 4) {
                val lineAvg = ((lineScoreAccum / lineSamples) * 100.0).roundToInt().coerceIn(0, 100)
                val grade = when {
                    lineAvg >= 86 -> PhraseGrade.PERFECT
                    lineAvg >= 70 -> PhraseGrade.GREAT
                    lineAvg >= 52 -> PhraseGrade.GOOD
                    else -> PhraseGrade.OK
                }
                gradedLines++
                if (lineAvg < 52) {
                    combo = 0
                    accurateStreakFrames = 0
                    missStreakFrames = 0
                }
                _state.value = _state.value.copy(
                    lastPhraseGrade = grade,
                    lastPhraseScore = lineAvg
                )
            } else if (totalLyricActiveWindows > 0) {
                // Missed phrase completely
                combo = 0
                accurateStreakFrames = 0
                missStreakFrames = 0
            }
        }
        lineSamples = 0
        lineScoreAccum = 0.0
    }

    private fun medianOfThree(a: Float, b: Float, c: Float): Float {
        return maxOf(minOf(a, b), minOf(maxOf(a, b), c))
    }

    private fun computeRms(buf: FloatArray): Float {
        var sum = 0.0
        for (v in buf) sum += (v * v).toDouble()
        return sqrt(sum / buf.size).toFloat()
    }

    private fun openJavaSoundTargetLine(format: AudioFormat, preferredName: String): TargetDataLine? {
        val info = DataLine.Info(TargetDataLine::class.java, format)
        if (preferredName != "默认麦克风") {
            for (mixerInfo in AudioSystem.getMixerInfo()) {
                if (mixerInfo.name == preferredName) {
                    val mixer = AudioSystem.getMixer(mixerInfo)
                    if (mixer.isLineSupported(info)) {
                        return runCatching { mixer.getLine(info) as TargetDataLine }.getOrNull()
                    }
                }
            }
        }
        return runCatching {
            if (AudioSystem.isLineSupported(info)) AudioSystem.getLine(info) as TargetDataLine else null
        }.getOrNull()
    }

    private fun listInputDevices(): List<String> {
        wasapiProvider()?.let { wasapi ->
            val list = runCatching {
                wasapi.listDevices().filter { it.isInput }.map { it.name }.distinct()
            }.getOrNull()
            if (!list.isNullOrEmpty()) return list
        }
        bassProvider()?.let { bass ->
            val bassList = runCatching { bass.listRecordDevices().map { it.name }.distinct() }.getOrNull()
            if (!bassList.isNullOrEmpty()) return bassList
        }
        val probeFormat = AudioFormat(44100f, 16, 1, true, false)
        val targetInfo = DataLine.Info(TargetDataLine::class.java, probeFormat)
        val devices = ArrayList<String>()
        devices += "默认麦克风"
        for (mixerInfo in AudioSystem.getMixerInfo()) {
            val mixer = AudioSystem.getMixer(mixerInfo)
            if (mixer.isLineSupported(targetInfo)) {
                devices += mixerInfo.name
            }
        }
        return devices.distinct()
    }

    private fun fillMonitorOutputBuffer(buffer: MemorySegment, byteLength: Int, outChannels: Int): Int {
        if (buffer.address() == 0L || byteLength <= 0) return 0
        val ch = outChannels.coerceAtLeast(1)
        val bytesPerFrame = ch * 4
        val frames = byteLength / bytesPerFrame
        if (frames <= 0) return 0
        fillMonitorOutputFrames(buffer, frames, ch)
        return frames * bytesPerFrame
    }

    private fun fillMonitorOutputFrames(buffer: MemorySegment, frames: Int, outChannels: Int) {
        if (buffer.address() == 0L || frames <= 0) return
        val ch = outChannels.coerceAtLeast(1)
        val bytesPerFrame = ch * 4
        val seg = buffer.reinterpret((frames * bytesPerFrame).toLong())
        val cfg = _state.value
        val vol = if (cfg.monitorEnabled) cfg.monitorVolume else 0f
        val rev = if (cfg.monitorEnabled) cfg.reverbLevel.coerceIn(0f, 0.8f) else 0f
        val gateThresh = cfg.noiseGate.coerceAtLeast(0.001f)
        val mRate = monitorRate.coerceAtLeast(8000)

        // 85 Hz 1-pole high-pass plosive filter coefficient
        val rc = 1.0 / (2.0 * PI * 85.0)
        val dt = 1.0 / mRate.toDouble()
        val hpAlpha = (rc / (rc + dt)).toFloat()

        val lenL = (mRate * 0.023).toInt().coerceIn(64, monRevBufL.size - 1)
        val lenR = (mRate * 0.037).toInt().coerceIn(64, monRevBufR.size - 1)
        val gateLow = gateThresh * 0.35f
        val gateSpan = (gateThresh - gateLow).coerceAtLeast(0.0005f)

        monitorLock.withLock {
            for (f in 0 until frames) {
                val sample = if (monAvailable > 0) {
                    val v = monitorRing[monReadIdx]
                    monReadIdx = (monReadIdx + 1) % monitorRing.size
                    monAvailable--
                    monLastSample = v
                    v
                } else {
                    monLastSample *= 0.995f
                    monLastSample
                }

                // 1. 85 Hz 1-pole HPF plosive suppression
                val hp = hpAlpha * (monHpPrevOut + sample - monHpPrevIn)
                monHpPrevIn = sample
                monHpPrevOut = hp

                // 2. Smooth soft noise gate suppressing idle hiss
                val absHp = abs(hp)
                val envCoeff = if (absHp > monEnv) 0.05f else 0.0015f
                monEnv += envCoeff * (absHp - monEnv)
                val targetGate = when {
                    monEnv >= gateThresh -> 1f
                    monEnv <= gateLow -> 0f
                    else -> (monEnv - gateLow) / gateSpan
                }
                val gateCoeff = if (targetGate > monGateGain) 0.02f else 0.002f
                monGateGain += gateCoeff * (targetGate - monGateGain)
                val dry = hp * monGateGain

                // 3. Lightweight 2-tap stereo micro-reverb (zero allocation)
                val outL: Float
                val outR: Float
                if (rev > 0.001f) {
                    val tapL = monRevBufL[monRevIdxL]
                    val tapR = monRevBufR[monRevIdxR]
                    monRevLpL += 0.35f * (tapL - monRevLpL)
                    monRevLpR += 0.35f * (tapR - monRevLpR)
                    monRevBufL[monRevIdxL] = dry * 0.55f + monRevLpR * 0.32f
                    monRevBufR[monRevIdxR] = dry * 0.55f + monRevLpL * 0.32f
                    monRevIdxL = (monRevIdxL + 1) % lenL
                    monRevIdxR = (monRevIdxR + 1) % lenR
                    outL = softLimit((dry + monRevLpL * rev) * vol)
                    outR = softLimit((dry + monRevLpR * rev) * vol)
                } else {
                    val monoOut = softLimit(dry * vol)
                    outL = monoOut
                    outR = monoOut
                }

                val baseByte = f.toLong() * bytesPerFrame.toLong()
                if (ch == 1) {
                    seg.set(ValueLayout.JAVA_FLOAT, baseByte, 0.5f * (outL + outR))
                } else {
                    seg.set(ValueLayout.JAVA_FLOAT, baseByte, outL)
                    seg.set(ValueLayout.JAVA_FLOAT, baseByte + 4L, outR)
                    var c = 2
                    while (c < ch) {
                        seg.set(ValueLayout.JAVA_FLOAT, baseByte + (c.toLong() * 4L), 0f)
                        c++
                    }
                }
            }
        }
    }

    private fun processFloatInputBuffer(buffer: MemorySegment, byteLength: Int, chCount: Int, inFreq: Int) {
        if (!running || buffer.address() == 0L || byteLength < 4) return
        val ch = chCount.coerceAtLeast(1)
        val frames = byteLength / (ch * 4)
        if (frames <= 0) return
        val seg = buffer.reinterpret((frames * ch * 4).toLong())
        if (inScratch.size < frames) {
            inScratch = FloatArray(frames)
        }
        if (ch == 1) {
            for (i in 0 until frames) {
                inScratch[i] = seg.get(ValueLayout.JAVA_FLOAT, i.toLong() * 4L)
            }
        } else {
            for (i in 0 until frames) {
                val base = (i * ch).toLong() * 4L
                inScratch[i] = 0.5f * (seg.get(ValueLayout.JAVA_FLOAT, base) + seg.get(ValueLayout.JAVA_FLOAT, base + 4L))
            }
        }
        handleCapturedMonoSamples(inScratch, frames, inFreq)
    }

    internal inner class NativeCallbackBridge {
        @Suppress("unused")
        fun onWasapiIn(buffer: MemorySegment, byteLength: Int, user: MemorySegment): Int {
            if (!running) return 0
            processFloatInputBuffer(buffer, byteLength, captureChannels, captureRate)
            return 1
        }

        @Suppress("unused")
        fun onBassRecord(handle: Int, buffer: MemorySegment, byteLength: Int, user: MemorySegment): Int {
            if (!running) return 0
            processFloatInputBuffer(buffer, byteLength, captureChannels, captureRate)
            return 1
        }

        @Suppress("unused")
        fun onBassMonitorRead(handle: Int, buffer: MemorySegment, byteLength: Int, user: MemorySegment): Int {
            return fillMonitorOutputBuffer(buffer, byteLength, monitorChannels)
        }
    }

    private fun softLimit(x: Float): Float {
        return if (x > 0.98f || x < -0.98f) tanh(x.toDouble()).toFloat() else x
    }

    override fun close() {
        synchronized(lock) {
            closed = true
        }
        stop()
        runCatching { callbackArena.close() }
    }

    private companion object {
        const val COMBO_CADENCE_FRAMES = 11 // ~255 ms at 22,050 Hz / 512 hop
        const val MISS_RESET_FRAMES = 10
        const val SILENT_MISS_RESET_FRAMES = 16
    }
}
