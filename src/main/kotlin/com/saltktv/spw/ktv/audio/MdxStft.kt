package com.saltktv.spw.ktv.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * PyTorch-compatible STFT / iSTFT for UVR MDX-Net (n_fft=6144 = 3 * 2048, hop=1024, dim_f=3072).
 * Uses exact periodic Hann window, reflection center padding, and window-squared overlap normalization.
 */
class MdxStft(
    val nFft: Int = 6144,
    val hopLength: Int = 1024,
    val dimF: Int = 3072
) {
    val nBins: Int = nFft / 2 + 1
    val pad: Int = nFft / 2

    private val window = FloatArray(nFft) { n ->
        (0.5 * (1.0 - cos(2.0 * PI * n / nFft))).toFloat()
    }
    private val windowSq = FloatArray(nFft) { n -> window[n] * window[n] }

    private val fft = Fft6144()

    // Reusable work buffers (single-threaded per MdxStft instance)
    private val re = FloatArray(nFft)
    private val im = FloatArray(nFft)

    fun forward(
        left: FloatArray,
        right: FloatArray,
        chunkSamples: Int,
        dimT: Int,
        outSpec: FloatArray
    ) {
        val paddedLen = chunkSamples + 2 * pad
        val padded = FloatArray(paddedLen)

        for (ch in 0..1) {
            val src = if (ch == 0) left else right
            fillReflectPadded(src, chunkSamples, padded)

            val realChanOffset = (ch * 2) * dimF * dimT
            val imagChanOffset = (ch * 2 + 1) * dimF * dimT

            for (t in 0 until dimT) {
                val frameOffset = t * hopLength
                for (n in 0 until nFft) {
                    re[n] = padded[frameOffset + n] * window[n]
                    im[n] = 0f
                }
                fft.forward(re, im)

                // Zero lowest 3 bins (<21.5 Hz) to match UVR SeperateMDX.run_model
                for (f in 0 until 3) {
                    outSpec[realChanOffset + f * dimT + t] = 0f
                    outSpec[imagChanOffset + f * dimT + t] = 0f
                }
                for (f in 3 until dimF) {
                    val dstIdx = f * dimT + t
                    outSpec[realChanOffset + dstIdx] = re[f]
                    outSpec[imagChanOffset + dstIdx] = im[f]
                }
            }
        }
    }

    fun inverse(
        spec: FloatArray,
        dimT: Int,
        outLeft: FloatArray,
        outRight: FloatArray,
        chunkSamples: Int
    ) {
        val paddedLen = chunkSamples + 2 * pad
        val acc = FloatArray(paddedLen)
        val winEnv = FloatArray(paddedLen)

        for (ch in 0..1) {
            acc.fill(0f)
            winEnv.fill(0f)

            val realChanOffset = (ch * 2) * dimF * dimT
            val imagChanOffset = (ch * 2 + 1) * dimF * dimT

            for (t in 0 until dimT) {
                re.fill(0f)
                im.fill(0f)

                // DC bin
                re[0] = spec[realChanOffset + t]
                im[0] = 0f

                for (f in 1 until dimF) {
                    val srcIdx = f * dimT + t
                    val rv = spec[realChanOffset + srcIdx]
                    val iv = spec[imagChanOffset + srcIdx]
                    re[f] = rv
                    im[f] = iv
                    // Conjugate symmetry for real iFFT
                    re[nFft - f] = rv
                    im[nFft - f] = -iv
                }
                // Nyquist bin (dimF == 3072, nFft/2 == 3072) stays 0 since dimF == nFft/2

                fft.inverse(re, im)

                val frameOffset = t * hopLength
                for (n in 0 until nFft) {
                    acc[frameOffset + n] += re[n] * window[n]
                    winEnv[frameOffset + n] += windowSq[n]
                }
            }

            val dst = if (ch == 0) outLeft else outRight
            for (i in 0 until chunkSamples) {
                val idx = pad + i
                val env = winEnv[idx]
                dst[i] = if (env > 1e-8f) acc[idx] / env else 0f
            }
        }
    }

    private fun fillReflectPadded(src: FloatArray, len: Int, dst: FloatArray) {
        if (len <= 1) {
            dst.fill(if (len == 1) src[0] else 0f)
            return
        }
        // Left reflect pad
        for (i in 0 until pad) {
            val r = (pad - i) % (2 * (len - 1))
            val mapped = if (r < len) r else 2 * (len - 1) - r
            dst[i] = src[mapped]
        }
        // Center
        System.arraycopy(src, 0, dst, pad, len)
        // Right reflect pad
        for (i in 0 until pad) {
            val idx = len - 2 - i
            val r = if (idx >= 0) idx else (-idx) % (2 * (len - 1))
            val mapped = if (r < len) r else 2 * (len - 1) - r
            dst[pad + len + i] = src[mapped]
        }
    }
}

/**
 * Exact 6144-point FFT via mixed-radix Cooley-Tukey (3 x 2048).
 */
internal class Fft6144 {
    private val subN = 2048
    private val totalN = 6144

    private val subCos = FloatArray(subN / 2)
    private val subSin = FloatArray(subN / 2)
    private val bitRev = IntArray(subN)

    private val twiddleCos1 = FloatArray(subN)
    private val twiddleSin1 = FloatArray(subN)
    private val twiddleCos2 = FloatArray(subN)
    private val twiddleSin2 = FloatArray(subN)

    private val subRe0 = FloatArray(subN)
    private val subIm0 = FloatArray(subN)
    private val subRe1 = FloatArray(subN)
    private val subIm1 = FloatArray(subN)
    private val subRe2 = FloatArray(subN)
    private val subIm2 = FloatArray(subN)

    init {
        for (i in 0 until subN / 2) {
            val angle = -2.0 * PI * i / subN
            subCos[i] = cos(angle).toFloat()
            subSin[i] = sin(angle).toFloat()
        }
        val bits = Integer.numberOfTrailingZeros(subN)
        for (i in 0 until subN) {
            bitRev[i] = Integer.reverse(i) ushr (32 - bits)
        }
        for (k in 0 until subN) {
            val a1 = -2.0 * PI * k / totalN
            twiddleCos1[k] = cos(a1).toFloat()
            twiddleSin1[k] = sin(a1).toFloat()
            val a2 = -4.0 * PI * k / totalN
            twiddleCos2[k] = cos(a2).toFloat()
            twiddleSin2[k] = sin(a2).toFloat()
        }
    }

    fun forward(re: FloatArray, im: FloatArray) {
        for (j in 0 until subN) {
            val base = 3 * j
            subRe0[j] = re[base]
            subIm0[j] = im[base]
            subRe1[j] = re[base + 1]
            subIm1[j] = im[base + 1]
            subRe2[j] = re[base + 2]
            subIm2[j] = im[base + 2]
        }

        fft2048(subRe0, subIm0)
        fft2048(subRe1, subIm1)
        fft2048(subRe2, subIm2)

        val cos120 = -0.5f
        val sin120 = -0.8660254037844386f // -sqrt(3)/2

        for (k in 0 until subN) {
            val r0 = subRe0[k]
            val i0 = subIm0[k]

            val t1r = subRe1[k] * twiddleCos1[k] - subIm1[k] * twiddleSin1[k]
            val t1i = subRe1[k] * twiddleSin1[k] + subIm1[k] * twiddleCos1[k]

            val t2r = subRe2[k] * twiddleCos2[k] - subIm2[k] * twiddleSin2[k]
            val t2i = subRe2[k] * twiddleSin2[k] + subIm2[k] * twiddleCos2[k]

            val sum12r = t1r + t2r
            val sum12i = t1i + t2i
            val diff12r = t1r - t2r
            val diff12i = t1i - t2i

            // r = 0
            re[k] = r0 + sum12r
            im[k] = i0 + sum12i

            // r = 1: r0 + W3^1 * t1 + W3^2 * t2 = r0 + (-0.5)*(t1+t2) - i*(-sqrt(3)/2)*(t1-t2)?
            // W3^1 = cos120 + i*sin120, W3^2 = cos120 - i*sin120
            val realPartBase = r0 + cos120 * sum12r
            val imagPartBase = i0 + cos120 * sum12i
            val crossRe = -sin120 * diff12i
            val crossIm = sin120 * diff12r

            re[k + subN] = realPartBase + crossRe
            im[k + subN] = imagPartBase + crossIm

            // r = 2
            re[k + 2 * subN] = realPartBase - crossRe
            im[k + 2 * subN] = imagPartBase - crossIm
        }
    }

    fun inverse(re: FloatArray, im: FloatArray) {
        for (i in 0 until totalN) {
            im[i] = -im[i]
        }
        forward(re, im)
        val invN = 1.0f / totalN
        for (i in 0 until totalN) {
            re[i] *= invN
            im[i] = -im[i] * invN
        }
    }

    private fun fft2048(re: FloatArray, im: FloatArray) {
        for (i in 0 until subN) {
            val j = bitRev[i]
            if (j > i) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= subN) {
            val half = len ushr 1
            val step = subN / len
            var i = 0
            while (i < subN) {
                var wIdx = 0
                for (j in 0 until half) {
                    val wr = subCos[wIdx]
                    val wi = subSin[wIdx]
                    val idx1 = i + j
                    val idx2 = idx1 + half
                    val tr = re[idx2] * wr - im[idx2] * wi
                    val ti = re[idx2] * wi + im[idx2] * wr
                    re[idx2] = re[idx1] - tr
                    im[idx2] = im[idx1] - ti
                    re[idx1] += tr
                    im[idx1] += ti
                    wIdx += step
                }
                i += len
            }
            len = len shl 1
        }
    }
}
