package com.saltktv.spw.ktv.scoring

import com.saltktv.spw.ktv.audio.AccompanimentMatcher
import com.saltktv.spw.ktv.audio.BassNative
import com.saltktv.spw.ktv.audio.MdxVocalSeparator
import com.saltktv.spw.ktv.lyrics.KaraokeLyrics
import kotlinx.coroutines.isActive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

class ReferencePitchTrack(
    val stepMs: Int,
    val midiNotes: FloatArray,
    val confidences: FloatArray,
    val fromIsolatedVocals: Boolean = false
) {
    fun targetMidiAt(positionMs: Long, pitchOffsetSemitones: Float): Float? {
        if (midiNotes.isEmpty() || positionMs < 0L) return null
        val idx = (positionMs / stepMs).toInt()
        if (idx !in midiNotes.indices) return null
        val midi = midiNotes[idx]
        if (midi <= 0f || confidences[idx] < 0.70f) return null
        return midi + pitchOffsetSemitones
    }
}

/**
 * Extracts a clean, note-stabilized lead vocal melody contour for KTV pitch bars & scoring.
 *
 * When AI-separated stems or paired instrumentals are available, it extracts `vocal = orig - inst`
 * with anti-aliased 2:1 decimation, 2nd-order vocal bandpass filtering (145-900 Hz),
 * vocal-to-original energy ratio gating, strict non-fallback YIN pitch estimation, and
 * plateau/median note stabilization.
 */
object ReferenceMelodyExtractor {

    private const val STEP_MS = 50
    private const val SRC_RATE = MdxVocalSeparator.SAMPLE_RATE
    private const val TARGET_RATE = 22050
    private const val YIN_SIZE = 1024

    suspend fun extract(audioPath: Path, lyrics: KaraokeLyrics? = null): ReferencePitchTrack? {
        if (!Files.isRegularFile(audioPath)) return null
        val bass = BassNative.loadOrNull().getOrNull() ?: return null
        val origPcm = runCatching { bass.decodeToStereo44100Int16(audioPath) }.getOrNull() ?: return null
        val totalFrames = origPcm.size / 2
        if (totalFrames <= 0) return null

        val pairedPath = AccompanimentMatcher.findPairedInstrumental(audioPath.toString())
        val instPcm = if (pairedPath != null) {
            runCatching {
                val p = bass.decodeToStereo44100Int16(pairedPath)
                if (p.size >= origPcm.size) p else {
                    ShortArray(origPcm.size).also { System.arraycopy(p, 0, it, 0, p.size) }
                }
            }.getOrNull()
        } else {
            MdxVocalSeparator.tryLoadCachedInstrumental(audioPath, totalFrames)
        }

        return extractFromStems(
            origPcm = origPcm,
            instPcm = instPcm,
            blockReady = null,
            lyrics = lyrics
        )
    }

    suspend fun extractFromStems(
        origPcm: ShortArray,
        instPcm: ShortArray?,
        blockReady: BooleanArray?,
        lyrics: KaraokeLyrics? = null
    ): ReferencePitchTrack {
        val totalFrames = origPcm.size / 2
        if (totalFrames <= 0) {
            return ReferencePitchTrack(STEP_MS, FloatArray(0), FloatArray(0), fromIsolatedVocals = false)
        }

        val hasAnyStem = instPcm != null && (blockReady == null || blockReady.any { it })
        val stepFramesSrc = (SRC_RATE * STEP_MS) / 1000 // 2205 frames at 44.1 kHz
        val stepCount = (totalFrames + stepFramesSrc - 1) / stepFramesSrc
        val midiRaw = FloatArray(stepCount)
        val confRaw = FloatArray(stepCount)

        // 2nd-order Butterworth vocal bandpass: 82-880 Hz for isolated stems (supports male bass/baritone E2), 100-880 Hz for fallback
        val hpStem = BiquadFilter.highPass(cutoffHz = 82.0, sampleRate = TARGET_RATE.toDouble(), q = 0.7071)
        val lpStem = BiquadFilter.lowPass(cutoffHz = 880.0, sampleRate = TARGET_RATE.toDouble(), q = 0.7071)
        val hpFallback = BiquadFilter.highPass(cutoffHz = 100.0, sampleRate = TARGET_RATE.toDouble(), q = 0.7071)
        val lpFallback = BiquadFilter.lowPass(cutoffHz = 880.0, sampleRate = TARGET_RATE.toDouble(), q = 0.7071)

        // Strict YIN for lead singing frequencies with zero loose fallback
        val yinStem = YinPitchDetector(
            sampleRate = TARGET_RATE,
            bufferSize = YIN_SIZE,
            threshold = 0.17f,
            minHz = 82f,
            maxHz = 880f
        )
        val yinFallback = YinPitchDetector(
            sampleRate = TARGET_RATE,
            bufferSize = YIN_SIZE,
            threshold = 0.17f,
            minHz = 100f,
            maxHz = 880f
        )
        val ring = FloatArray(YIN_SIZE)
        var ringPos = 0
        val frameCopy = FloatArray(YIN_SIZE)
        val hasTimedLyrics = lyrics != null && lyrics.lines.isNotEmpty()

        for (stepIdx in 0 until stepCount) {
            if (!coroutineContext.isActive) break
            val startSrc = stepIdx * stepFramesSrc
            val endSrc = minOf(totalFrames, startSrc + stepFramesSrc)
            val centerMs = (startSrc.toLong() * 1000L) / SRC_RATE + (STEP_MS / 2L)

            // Feed 2:1 anti-aliased averaged vocal signal (44.1 kHz -> 22.05 kHz) into YIN ring
            var f = startSrc
            var usedPureStem = false
            var stepOrigSq = 0.0
            var stepVocSq = 0.0
            var stepSamples = 0

            while (f + 1 < endSrc) {
                val blk = MdxVocalSeparator.blockIndexForFrame(f)
                val stemOk = instPcm != null &&
                    ((f + 1) * 2 + 1) < instPcm.size &&
                    (blockReady == null || (blk < blockReady.size && blockReady[blk]))

                val idx0 = f * 2
                val idx1 = (f + 1) * 2
                val orig0 = 0.5f * (origPcm[idx0] + origPcm[idx0 + 1]) / 32768f
                val orig1 = 0.5f * (origPcm[idx1] + origPcm[idx1 + 1]) / 32768f
                val origAvg = 0.5f * (orig0 + orig1)

                val s = if (stemOk) {
                    usedPureStem = true
                    val vocL0 = (origPcm[idx0] - instPcm[idx0]) / 32768f
                    val vocR0 = (origPcm[idx0 + 1] - instPcm[idx0 + 1]) / 32768f
                    val vocL1 = (origPcm[idx1] - instPcm[idx1]) / 32768f
                    val vocR1 = (origPcm[idx1 + 1] - instPcm[idx1 + 1]) / 32768f
                    0.25f * (vocL0 + vocR0 + vocL1 + vocR1)
                } else {
                    val l0 = origPcm[idx0] / 32768f
                    val r0 = origPcm[idx0 + 1] / 32768f
                    val l1 = origPcm[idx1] / 32768f
                    val r1 = origPcm[idx1 + 1] / 32768f
                    val l = 0.5f * (l0 + l1)
                    val r = 0.5f * (r0 + r1)
                    0.5f * (l + r)
                }

                stepOrigSq += (origAvg * origAvg).toDouble()
                stepVocSq += (s * s).toDouble()
                stepSamples++

                val filtered = if (stemOk) lpStem.process(hpStem.process(s)) else lpFallback.process(hpFallback.process(s))
                ring[ringPos] = filtered
                ringPos = (ringPos + 1) % YIN_SIZE
                f += 2
            }

            if (hasTimedLyrics && !lyrics.isNearSingingLine(centerMs, paddingMs = 200L)) {
                midiRaw[stepIdx] = 0f
                confRaw[stepIdx] = 0f
                continue
            }

            if (stepSamples <= 0) continue
            val origRms = sqrt(stepOrigSq / stepSamples).toFloat()
            val vocRms = sqrt(stepVocSq / stepSamples).toFloat()
            // When pure stems exist, reject faint instrumental bleed (<20% of mix RMS or below -34 dBFS)
            if (usedPureStem && (vocRms < 0.020f || vocRms < origRms * 0.20f)) {
                midiRaw[stepIdx] = 0f
                confRaw[stepIdx] = 0f
                continue
            }

            for (k in 0 until YIN_SIZE) {
                frameCopy[k] = ring[(ringPos + k) % YIN_SIZE]
            }

            val gate = if (usedPureStem) 0.016f else 0.022f
            val minFreq = if (usedPureStem) 82f else 100f
            val yin = if (usedPureStem) yinStem else yinFallback
            val detected = yin.detect(frameCopy, noiseGateRms = gate, allowFallback = false)
            if (detected != null && detected.confidence >= 0.72f && detected.frequencyHz in minFreq..880f) {
                midiRaw[stepIdx] = detected.midiNote
                confRaw[stepIdx] = detected.confidence
            } else {
                midiRaw[stepIdx] = 0f
                confRaw[stepIdx] = 0f
            }
        }

        val stabilized = stabilizeNoteContour(midiRaw, confRaw)
        return ReferencePitchTrack(
            stepMs = STEP_MS,
            midiNotes = stabilized,
            confidences = confRaw,
            fromIsolatedVocals = hasAnyStem
        )
    }

    /**
     * Cleans 1-frame accompaniment glitches, rejects isolated octave outliers, and quantizes
     * vibrato fluctuations onto steady musical note plateaus.
     */
    private fun stabilizeNoteContour(midiRaw: FloatArray, confRaw: FloatArray): FloatArray {
        val n = midiRaw.size
        val cleaned = FloatArray(n)
        for (i in 0 until n) {
            val cur = midiRaw[i]
            if (cur <= 0f) continue
            val prev = midiRaw.getOrNull(i - 1)?.takeIf { it > 0f }
            val next = midiRaw.getOrNull(i + 1)?.takeIf { it > 0f }
            if (prev == null && next == null) {
                confRaw[i] = 0f
                continue
            }
            val pVal = prev ?: cur
            val nVal = next ?: cur
            if (prev != null && next != null && abs(cur - pVal) > 4.5f && abs(cur - nVal) > 4.5f) {
                // Single-frame octave/instrument jump -> snap to neighbor median if neighbors agree
                if (abs(pVal - nVal) <= 2f) {
                    cleaned[i] = 0.5f * (pVal + nVal)
                } else {
                    confRaw[i] = 0f
                }
                continue
            }
            cleaned[i] = medianOfThree(pVal, cur, nVal)
        }

        // Quantize vibrato onto clean flat musical semitones when sustained
        val out = FloatArray(n)
        var i = 0
        while (i < n) {
            val v = cleaned[i]
            if (v <= 0f) {
                i++
                continue
            }
            var j = i + 1
            while (j < n && cleaned[j] > 0f && abs(cleaned[j] - v) <= 0.75f) {
                j++
            }
            val len = j - i
            if (len >= 2) {
                var sum = 0f
                for (k in i until j) sum += cleaned[k]
                val avgSemitone = (sum / len).roundToInt().toFloat()
                for (k in i until j) out[k] = avgSemitone
            } else {
                out[i] = v.roundToInt().toFloat()
            }
            i = j
        }
        return out
    }

    private fun medianOfThree(a: Float, b: Float, c: Float): Float {
        return maxOf(minOf(a, b), minOf(maxOf(a, b), c))
    }

    private class BiquadFilter private constructor(
        private val b0: Float,
        private val b1: Float,
        private val b2: Float,
        private val a1: Float,
        private val a2: Float
    ) {
        private var z1 = 0f
        private var z2 = 0f

        fun process(x: Float): Float {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }

        companion object {
            fun highPass(cutoffHz: Double, sampleRate: Double, q: Double): BiquadFilter {
                val w0 = 2.0 * PI * cutoffHz / sampleRate
                val cosW0 = cos(w0)
                val alpha = sin(w0) / (2.0 * q)
                val a0 = 1.0 + alpha
                return BiquadFilter(
                    b0 = ((1.0 + cosW0) / 2.0 / a0).toFloat(),
                    b1 = (-(1.0 + cosW0) / a0).toFloat(),
                    b2 = ((1.0 + cosW0) / 2.0 / a0).toFloat(),
                    a1 = (-2.0 * cosW0 / a0).toFloat(),
                    a2 = ((1.0 - alpha) / a0).toFloat()
                )
            }

            fun lowPass(cutoffHz: Double, sampleRate: Double, q: Double): BiquadFilter {
                val w0 = 2.0 * PI * cutoffHz / sampleRate
                val cosW0 = cos(w0)
                val alpha = sin(w0) / (2.0 * q)
                val a0 = 1.0 + alpha
                return BiquadFilter(
                    b0 = ((1.0 - cosW0) / 2.0 / a0).toFloat(),
                    b1 = ((1.0 - cosW0) / a0).toFloat(),
                    b2 = ((1.0 - cosW0) / 2.0 / a0).toFloat(),
                    a1 = (-2.0 * cosW0 / a0).toFloat(),
                    a2 = ((1.0 - alpha) / a0).toFloat()
                )
            }
        }
    }
}
