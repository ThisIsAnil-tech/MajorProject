package com.guardiantour.app.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Log-Mel spectrogram matching librosa:
 *   librosa.power_to_db(librosa.feature.melspectrogram(y, sr, n_fft, hop_length, n_mels,
 *       fmin, fmax, htk, norm, power, center=True, pad_mode="constant", window="hann"), ref=np.max, top_db)
 * Verified against librosa output in MelSpectrogramTest.
 */
class MelSpectrogram(private val cfg: ModelConfig) {
    private val nFft = cfg.nFft
    private val nBins = nFft / 2 + 1
    private val window = DoubleArray(nFft) { 0.5 - 0.5 * cos(2.0 * PI * it / nFft) } // periodic Hann
    private val filters: Array<DoubleArray> = melFilterBank()
    private val cosT = DoubleArray(nFft / 2) { cos(-2.0 * PI * it / nFft) }
    private val sinT = DoubleArray(nFft / 2) { sin(-2.0 * PI * it / nFft) }

    init {
        require(nFft > 0 && (nFft and (nFft - 1)) == 0) { "n_fft must be a power of two" }
    }

    /** Returns [nMels][nFrames] dB values. [samples] are floats in [-1, 1]. */
    fun compute(samples: FloatArray): Array<FloatArray> {
        val pad = if (cfg.center) nFft / 2 else 0
        val padded = DoubleArray(samples.size + 2 * pad)
        for (i in samples.indices) padded[i + pad] = samples[i].toDouble()
        val frames = 1 + (padded.size - nFft) / cfg.hopLength
        val mel = Array(cfg.nMels) { DoubleArray(frames) }
        val re = DoubleArray(nFft)
        val im = DoubleArray(nFft)
        val spec = DoubleArray(nBins)
        for (t in 0 until frames) {
            val off = t * cfg.hopLength
            for (i in 0 until nFft) { re[i] = padded[off + i] * window[i]; im[i] = 0.0 }
            fft(re, im)
            for (k in 0 until nBins) {
                val p = re[k] * re[k] + im[k] * im[k]
                spec[k] = if (cfg.power == 2.0) p else Math.pow(Math.sqrt(p), cfg.power)
            }
            for (m in 0 until cfg.nMels) {
                val f = filters[m]
                var acc = 0.0
                for (k in 0 until nBins) acc += f[k] * spec[k]
                mel[m][t] = acc
            }
        }
        return powerToDb(mel)
    }

    private fun powerToDb(s: Array<DoubleArray>): Array<FloatArray> {
        val amin = 1e-10
        var ref = 1.0
        if (cfg.dbRef == "max") { ref = 0.0; for (row in s) for (v in row) ref = max(ref, v) } else cfg.dbRef.toDoubleOrNull()?.let { ref = it }
        val refDb = 10.0 * log10(max(amin, ref))
        val out = Array(s.size) { DoubleArray(s[0].size) }
        var top = Double.NEGATIVE_INFINITY
        for (m in s.indices) for (t in s[m].indices) {
            val v = 10.0 * log10(max(amin, s[m][t])) - refDb
            out[m][t] = v; top = max(top, v)
        }
        val floor = cfg.topDb?.let { top - it }
        return Array(out.size) { m -> FloatArray(out[m].size) { t -> (if (floor != null) max(out[m][t], floor) else out[m][t]).toFloat() } }
    }

    /** In-place iterative radix-2 FFT. */
    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
        }
        var len = 2
        while (len <= n) {
            val step = n / len
            val half = len / 2
            var i = 0
            while (i < n) {
                for (k in 0 until half) {
                    val wr = cosT[k * step]; val wi = sinT[k * step]
                    val a = i + k; val b = a + half
                    val xr = re[b] * wr - im[b] * wi
                    val xi = re[b] * wi + im[b] * wr
                    re[b] = re[a] - xr; im[b] = im[a] - xi
                    re[a] += xr; im[a] += xi
                }
                i += len
            }
            len = len shl 1
        }
    }

    private fun hzToMel(f: Double): Double {
        if (cfg.melHtk) return 2595.0 * log10(1.0 + f / 700.0)
        val fSp = 200.0 / 3
        val minLogHz = 1000.0
        val minLogMel = minLogHz / fSp
        val logstep = ln(6.4) / 27.0
        return if (f >= minLogHz) minLogMel + ln(f / minLogHz) / logstep else f / fSp
    }

    private fun melToHz(m: Double): Double {
        if (cfg.melHtk) return 700.0 * (Math.pow(10.0, m / 2595.0) - 1.0)
        val fSp = 200.0 / 3
        val minLogHz = 1000.0
        val minLogMel = minLogHz / fSp
        val logstep = ln(6.4) / 27.0
        return if (m >= minLogMel) minLogHz * exp(logstep * (m - minLogMel)) else fSp * m
    }

    private fun melFilterBank(): Array<DoubleArray> {
        val sr = cfg.sampleRate.toDouble()
        val fmax = cfg.fmax ?: (sr / 2)
        val fftFreqs = DoubleArray(nBins) { it * sr / nFft }
        val minMel = hzToMel(cfg.fmin)
        val maxMel = hzToMel(fmax)
        val n = cfg.nMels
        val melF = DoubleArray(n + 2) { melToHz(minMel + (maxMel - minMel) * it / (n + 1)) }
        return Array(n) { i ->
            val lowD = melF[i + 1] - melF[i]
            val upD = melF[i + 2] - melF[i + 1]
            val enorm = if (cfg.melNorm == "slaney") 2.0 / (melF[i + 2] - melF[i]) else 1.0
            DoubleArray(nBins) { k ->
                val lower = (fftFreqs[k] - melF[i]) / lowD
                val upper = (melF[i + 2] - fftFreqs[k]) / upD
                max(0.0, min(lower, upper)) * enorm
            }
        }
    }
}
