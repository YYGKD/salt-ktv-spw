package com.saltktv.spw.ktv.audio

import java.io.RandomAccessFile
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.tanh

data class RecordedTake(
    val file: Path,
    val trackTitle: String,
    val artist: String,
    val durationMs: Long
)

/**
 * Non-blocking, glitch-free real-time KTV recorder that mixes the active 44.1 kHz stereo playback
 * output with live microphone vocals into a standard 16-bit stereo PCM WAV file.
 *
 * Unlike bursty BASS_FX_Tempo decode reads, mixing is driven strictly when BOTH delayed music frames
 * (aligned to speaker playback via smoothed [leadFrames]) and continuous mic frames are available,
 * preventing buffer underrun buzz/crackles and mid-syllable stutters.
 */
class KtvRecorder : AutoCloseable {

    private val micLock = ReentrantLock()
    private val micCapacity = 44100 * 4 // 4 seconds mono 44.1 kHz
    private val micRing = FloatArray(micCapacity)
    private var micReadIdx = 0
    private var micWriteIdx = 0
    private var micAvailable = 0

    // Stereo float ring (interleaved L,R) delaying future music chunks by BASS/Tempo buffer lead
    private val musicRingFrames = 44100 * 4 // 4 seconds stereo capacity
    private val musicDelayRing = FloatArray(musicRingFrames * 2)
    private var musReadFrame = 0
    private var musWriteFrame = 0
    private var musAvailableFrames = 0

    private var smoothedLeadFrames = -1
    private var lastMicSample = 0f

    @Volatile
    var recordingSyncOffsetMs: Long = 0L

    @Volatile
    private var playbackPaused: Boolean = false

    // Tight studio micro-room ambience for vocal warmth in saved takes
    private val roomDelayL = FloatArray((44100 * 0.017).toInt())
    private val roomDelayR = FloatArray((44100 * 0.023).toInt())
    private var roomIdxL = 0
    private var roomIdxR = 0

    private val recordingActive = AtomicBoolean(false)
    private val micTouched = AtomicBoolean(false)
    private val recordedFrames = AtomicLong(0L)
    private val closed = AtomicBoolean(false)

    @Volatile
    private var currentTitle: String = ""

    @Volatile
    private var currentArtist: String = ""

    private val writerLock = Any()
    private var writeQueue: ArrayBlockingQueue<ByteArray>? = null
    private var writerThread: Thread? = null
    private var activeTempPath: Path? = null

    fun isRecording(): Boolean = recordingActive.get()

    fun setPlaybackPaused(paused: Boolean) {
        playbackPaused = paused
    }

    fun beginTake(trackTitle: String, artist: String) {
        cancelTake()
        val dir = MdxVocalSeparator.appDataRoot().resolve("recordings")
        Files.createDirectories(dir)
        val tmp = dir.resolve("recording_in_progress.wav")
        Files.deleteIfExists(tmp)

        micLock.withLock {
            micReadIdx = 0
            micWriteIdx = 0
            micAvailable = 0
            musReadFrame = 0
            musWriteFrame = 0
            musAvailableFrames = 0
            smoothedLeadFrames = -1
            lastMicSample = 0f
            roomDelayL.fill(0f)
            roomDelayR.fill(0f)
            roomIdxL = 0
            roomIdxR = 0
        }
        playbackPaused = false
        micTouched.set(false)
        recordedFrames.set(0L)
        currentTitle = trackTitle
        currentArtist = artist

        val queue = ArrayBlockingQueue<ByteArray>(512)
        val out = java.io.BufferedOutputStream(Files.newOutputStream(tmp), 65536)
        out.write(ByteArray(44)) // Placeholder WAV header patched on finish

        synchronized(writerLock) {
            activeTempPath = tmp
            writeQueue = queue
            recordingActive.set(true)
            writerThread = thread(isDaemon = true, name = "SaltKTV-RecWriter") {
                try {
                    out.use { stream ->
                        while (recordingActive.get() || queue.isNotEmpty()) {
                            val chunk = queue.poll(40L, TimeUnit.MILLISECONDS) ?: continue
                            if (chunk.isEmpty()) break
                            stream.write(chunk)
                        }
                        stream.flush()
                    }
                } catch (_: Throwable) {
                    // Best-effort cleanup handled on cancel/finish
                }
            }
        }
    }

    fun pushMicSamples(samples: FloatArray, count: Int) {
        if (!recordingActive.get() || count <= 0) return
        if (playbackPaused) return
        micTouched.set(true)

        var emittedBytes: ByteArray? = null
        var emittedFrames = 0

        micLock.withLock {
            for (i in 0 until count) {
                if (micAvailable >= micCapacity) {
                    micReadIdx = (micReadIdx + 1) % micCapacity
                    micAvailable--
                }
                micRing[micWriteIdx] = samples[i]
                micWriteIdx = (micWriteIdx + 1) % micCapacity
                micAvailable++
            }
            val pair = flushAlignedPairsLocked(forceDrain = false)
            if (pair != null) {
                emittedFrames = pair.first
                emittedBytes = pair.second
            }
        }

        val bytes = emittedBytes
        if (bytes != null && emittedFrames > 0) {
            if (writeQueue?.offer(bytes) == true) {
                recordedFrames.addAndGet(emittedFrames.toLong())
            }
        }
    }

    fun captureMixedFrameChunk(
        musicStereoSeg: MemorySegment,
        framesToWrite: Int,
        leadFrames: Int = 0
    ) {
        if (!recordingActive.get() || framesToWrite <= 0) return
        if (writeQueue == null) return

        var emittedBytes: ByteArray? = null
        var emittedFrames = 0

        micLock.withLock {
            val targetLead = (leadFrames + ((recordingSyncOffsetMs * 44100L) / 1000L).toInt())
                .coerceIn(0, 44100)
            if (smoothedLeadFrames < 0) {
                smoothedLeadFrames = targetLead
            } else {
                // Smooth BASS decode-burst jitter instead of snapping targetLead wildly per chunk
                smoothedLeadFrames = ((smoothedLeadFrames * 15L + targetLead) / 16L).toInt()
            }

            val capFrames = if (micTouched.get()) musicRingFrames else maxOf(targetLead + 8820, 22050)
            for (f in 0 until framesToWrite) {
                while (musAvailableFrames >= capFrames) {
                    musReadFrame = (musReadFrame + 1) % musicRingFrames
                    musAvailableFrames--
                }
                val off = f.toLong() * 8L
                val musL = musicStereoSeg.get(ValueLayout.JAVA_FLOAT, off)
                val musR = musicStereoSeg.get(ValueLayout.JAVA_FLOAT, off + 4L)
                val dst = musWriteFrame * 2
                musicDelayRing[dst] = musL
                musicDelayRing[dst + 1] = musR
                musWriteFrame = (musWriteFrame + 1) % musicRingFrames
                musAvailableFrames++
            }

            val pair = flushAlignedPairsLocked(forceDrain = false)
            if (pair != null) {
                emittedFrames = pair.first
                emittedBytes = pair.second
            }
        }

        val bytes = emittedBytes
        if (bytes != null && emittedFrames > 0) {
            if (writeQueue?.offer(bytes) == true) {
                recordedFrames.addAndGet(emittedFrames.toLong())
            }
        }
    }

    private fun flushAlignedPairsLocked(forceDrain: Boolean): Pair<Int, ByteArray>? {
        if (!micTouched.get() || musAvailableFrames <= 0) return null
        val holdLead = if (forceDrain) 0 else smoothedLeadFrames.coerceAtLeast(0)
        val readyMusic = musAvailableFrames - holdLead
        if (readyMusic <= 0) return null

        if (!forceDrain && micAvailable <= 0) {
            // Only wait while mic samples are about to arrive on the 3-10ms capture clock.
            // If music builds up >200ms beyond lead (e.g., mic paused/stalled), gently catch up with smooth decay.
            if (readyMusic <= 8820) return null
        }

        val countToMix = if (forceDrain) {
            readyMusic
        } else if (micAvailable > 0) {
            // Gentle 1-sample drift correction only if music & mic hardware clocks diverge >80 ms
            val diff = readyMusic - micAvailable
            if (diff > 3528) {
                minOf(readyMusic, micAvailable + 1)
            } else {
                if (diff < -3528) {
                    micReadIdx = (micReadIdx + 1) % micCapacity
                    micAvailable--
                }
                minOf(readyMusic, micAvailable)
            }
        } else {
            readyMusic - 4410
        }

        if (countToMix <= 0) return null
        val bytes = mixDelayedMusicAndMicLocked(countToMix)
        return countToMix to bytes
    }

    private fun mixDelayedMusicAndMicLocked(popFrames: Int): ByteArray {
        val bytes = ByteArray(popFrames * 4)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (f in 0 until popFrames) {
            val src = musReadFrame * 2
            val musL = musicDelayRing[src]
            val musR = musicDelayRing[src + 1]
            musReadFrame = (musReadFrame + 1) % musicRingFrames
            musAvailableFrames--

            val dryMic = if (micAvailable > 0) {
                val v = micRing[micReadIdx]
                micReadIdx = (micReadIdx + 1) % micCapacity
                micAvailable--
                lastMicSample = v
                v
            } else {
                // Smooth exponential release instead of instant jump to 0f (prevents crackle)
                lastMicSample *= 0.992f
                lastMicSample
            }

            val dl = roomDelayL[roomIdxL]
            val dr = roomDelayR[roomIdxR]
            roomDelayL[roomIdxL] = dryMic * 0.40f + dr * 0.14f
            roomDelayR[roomIdxR] = dryMic * 0.40f + dl * 0.14f
            roomIdxL = (roomIdxL + 1) % roomDelayL.size
            roomIdxR = (roomIdxR + 1) % roomDelayR.size

            val mixL = softLimit(musL + (dryMic + dl * 0.12f) * 1.05f)
            val mixR = softLimit(musR + (dryMic + dr * 0.12f) * 1.05f)

            val sL = (mixL * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
            val sR = (mixR * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
            bb.putShort(sL)
            bb.putShort(sR)
        }
        return bytes
    }

    fun finishTake(): RecordedTake? {
        var tailBytes: ByteArray? = null
        var tailFrames = 0
        micLock.withLock {
            if (recordingActive.get() && micTouched.get() && musAvailableFrames > 0) {
                val pair = flushAlignedPairsLocked(forceDrain = true)
                if (pair != null) {
                    tailFrames = pair.first
                    tailBytes = pair.second
                }
            }
        }
        val finalTailBytes = tailBytes
        if (finalTailBytes != null && tailFrames > 0) {
            if (writeQueue?.offer(finalTailBytes) == true) {
                recordedFrames.addAndGet(tailFrames.toLong())
            }
        }

        val tmpPath: Path
        val t: Thread?
        val queue: ArrayBlockingQueue<ByteArray>?
        synchronized(writerLock) {
            if (!recordingActive.compareAndSet(true, false)) {
                return null
            }
            tmpPath = activeTempPath ?: return null
            t = writerThread
            queue = writeQueue
            writerThread = null
            writeQueue = null
            activeTempPath = null
        }

        queue?.offer(ByteArray(0))
        runCatching { t?.join(3000L) }

        val frames = recordedFrames.get()
        if (!micTouched.get() || frames < 22050L || !Files.isRegularFile(tmpPath)) {
            runCatching { Files.deleteIfExists(tmpPath) }
            return null
        }

        val dataBytes = frames * 4L
        if (dataBytes <= 0L || dataBytes > Int.MAX_VALUE - 64L) {
            runCatching { Files.deleteIfExists(tmpPath) }
            return null
        }

        val finalWav = tmpPath.parent.resolve("last_recording.wav")
        runCatching {
            patchWavHeader(tmpPath, sampleRate = 44100, channels = 2, dataSize = dataBytes.toInt())
            Files.move(tmpPath, finalWav, StandardCopyOption.REPLACE_EXISTING)
        }.onFailure {
            runCatching { Files.deleteIfExists(tmpPath) }
            return null
        }

        val durationMs = (frames * 1000L) / 44100L
        return RecordedTake(
            file = finalWav,
            trackTitle = currentTitle,
            artist = currentArtist,
            durationMs = durationMs
        )
    }

    fun cancelTake() {
        val tmpPath: Path?
        val t: Thread?
        val queue: ArrayBlockingQueue<ByteArray>?
        synchronized(writerLock) {
            recordingActive.set(false)
            tmpPath = activeTempPath
            t = writerThread
            queue = writeQueue
            activeTempPath = null
            writerThread = null
            writeQueue = null
        }
        queue?.offer(ByteArray(0))
        runCatching { t?.join(800L) }
        if (tmpPath != null) {
            runCatching { Files.deleteIfExists(tmpPath) }
        }
    }

    private fun patchWavHeader(path: Path, sampleRate: Int, channels: Int, dataSize: Int) {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        val byteRate = sampleRate * channels * 2
        val blockAlign = (channels * 2).toShort()
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + dataSize)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1)
        header.putShort(channels.toShort())
        header.putInt(sampleRate)
        header.putInt(byteRate)
        header.putShort(blockAlign)
        header.putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(dataSize)
        RandomAccessFile(path.toFile(), "rw").use { raf ->
            raf.seek(0L)
            raf.write(header.array())
        }
    }

    private fun softLimit(x: Float): Float {
        return if (x > 0.98f || x < -0.98f) tanh(x.toDouble()).toFloat() else x
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            cancelTake()
        }
    }
}
