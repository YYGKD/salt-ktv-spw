package com.saltktv.spw.ktv.scoring

import kotlin.math.ln
import kotlin.math.sqrt

data class PitchDetection(
    val frequencyHz: Float,
    val midiNote: Float,
    val confidence: Float,
    val rms: Float
)

/**
 * Pure-Kotlin YIN pitch estimator optimized for human singing voice (75 Hz - 1050 Hz).
 */
class YinPitchDetector(
    private val sampleRate: Int = 22050,
    private val bufferSize: Int = 1024,
    private val threshold: Float = 0.16f,
    minHz: Float = 75f,
    maxHz: Float = 1050f
) {
    private val halfSize = bufferSize / 2
    private val minFreqHz = minHz.coerceAtLeast(50f)
    private val maxFreqHz = maxHz.coerceAtMost(1400f)
    private val minTau = (sampleRate / maxFreqHz).toInt().coerceAtLeast(4)
    private val maxTau = (sampleRate / minFreqHz).toInt().coerceAtMost(halfSize - 2)
    private val yinBuffer = FloatArray(halfSize)

    fun detect(
        samples: FloatArray,
        noiseGateRms: Float = 0.008f,
        allowFallback: Boolean = true
    ): PitchDetection? {
        if (samples.size < bufferSize || maxTau <= minTau) return null

        var sumSq = 0.0
        for (i in 0 until bufferSize) {
            val s = samples[i]
            sumSq += (s * s).toDouble()
        }
        val rms = sqrt(sumSq / bufferSize).toFloat()
        if (rms < noiseGateRms) return null

        // Step 1 & 2: Difference function
        yinBuffer[0] = 1f
        for (tau in 1..maxTau) {
            var diffSum = 0.0
            for (i in 0 until halfSize) {
                val delta = samples[i] - samples[i + tau]
                diffSum += (delta * delta).toDouble()
            }
            yinBuffer[tau] = diffSum.toFloat()
        }

        // Step 3: Cumulative mean normalized difference function (CMNDF)
        var runningSum = 0.0
        for (tau in 1..maxTau) {
            runningSum += yinBuffer[tau].toDouble()
            yinBuffer[tau] = if (runningSum > 0.0) {
                (yinBuffer[tau] * tau / runningSum).toFloat()
            } else {
                1f
            }
        }

        // Step 4: Absolute threshold
        var tauEstimate = -1
        var tau = minTau
        while (tau <= maxTau) {
            if (yinBuffer[tau] < threshold) {
                while (tau + 1 <= maxTau && yinBuffer[tau + 1] < yinBuffer[tau]) {
                    tau++
                }
                tauEstimate = tau
                break
            }
            tau++
        }

        if (tauEstimate == -1) {
            if (!allowFallback) return null
            // Pick global minimum only if reasonably periodic
            var bestTau = minTau
            var bestVal = yinBuffer[minTau]
            for (t in (minTau + 1)..maxTau) {
                if (yinBuffer[t] < bestVal) {
                    bestVal = yinBuffer[t]
                    bestTau = t
                }
            }
            if (bestVal > 0.30f) return null
            tauEstimate = bestTau
        }

        // Step 5: Parabolic interpolation for sub-sample precision
        val betterTau = if (tauEstimate > minTau && tauEstimate < maxTau) {
            val s0 = yinBuffer[tauEstimate - 1]
            val s1 = yinBuffer[tauEstimate]
            val s2 = yinBuffer[tauEstimate + 1]
            val denom = 2f * (2f * s1 - s2 - s0)
            if (kotlin.math.abs(denom) > 1e-6f) {
                val delta = ((s2 - s0) / denom).coerceIn(-1f, 1f)
                tauEstimate + delta
            } else {
                tauEstimate.toFloat()
            }
        } else {
            tauEstimate.toFloat()
        }

        if (betterTau <= 0f) return null
        val freq = sampleRate / betterTau
        if (freq !in (minFreqHz - 5f)..(maxFreqHz + 50f)) return null
        val confidence = (1f - yinBuffer[tauEstimate]).coerceIn(0f, 1f)
        val midi = hzToMidi(freq)
        return PitchDetection(freq, midi, confidence, rms)
    }

    companion object {
        private val LN2 = ln(2.0)

        fun hzToMidi(hz: Float): Float {
            return (69.0 + 12.0 * (ln(hz.toDouble() / 440.0) / LN2)).toFloat()
        }

        fun octaveFoldedSemitoneDiff(userMidi: Float, targetMidi: Float): Float {
            val raw = userMidi - targetMidi
            val plus = raw + 12f
            val minus = raw - 12f
            var best = raw
            if (kotlin.math.abs(plus) < kotlin.math.abs(best)) best = plus
            if (kotlin.math.abs(minus) < kotlin.math.abs(best)) best = minus
            return best
        }

        fun foldToNearestOctave(userMidi: Float, targetMidi: Float): Float {
            return targetMidi + octaveFoldedSemitoneDiff(userMidi, targetMidi)
        }
    }
}
