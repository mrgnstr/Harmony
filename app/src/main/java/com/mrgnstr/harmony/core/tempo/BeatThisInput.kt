package com.mrgnstr.harmony.core.tempo

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.ln1p
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Beat This!'s input, built as the audio comes: mono audio at [sampleRate] is brought to 22.05 kHz ([Resampler]) and cut into
 * its log-mel spectrogram, 50 frames a second of 128 bands, exactly as its `LogMelSpect` does (torchaudio's centred STFT with
 * reflected edges, 1024-point periodic Hann, hop 441, magnitude over sqrt(1024), Slaney mel 30 Hz-11 kHz without area
 * normalisation, log(1 + 1000 x)). Frame t is centred on t x 20 ms. Fed from a decoded file (a [BeatThisInput] at 22.05 kHz, so no
 * resampling, fed in blocks) or from playback ([push] a sample at a time); [finish] once at the end, then [spectrogram].
 */
class BeatThisInput(sampleRate: Int) {
    private val resampler = Resampler(sampleRate, RATE, ::feed)
    private val inputRate = sampleRate

    /** Samples at 22.05 kHz from [kept] on (a frame needs 512 either side of its centre). */
    private var window = FloatArray(4 * N_FFT)
    private var kept = 0L
    private var count = 0L
    /** The first 513 samples, for the reflected start. */
    private val head = FloatArray(N_FFT / 2 + 1)
    private var frames = 0
    private var spect = FloatArray(64 * BANDS)
    private var finished = false
    /** Mono samples taken in, at the input rate. */
    var samples = 0L; private set
    /** Ran past [MAX_FRAMES] (a very long mix): the rest is ignored. */
    var overflow = false; private set

    val durationMs: Long get() = samples * 1000 / inputRate

    private val re = FloatArray(N_FFT)
    private val im = FloatArray(N_FFT)
    private val frame = FloatArray(N_FFT)

    fun push(x: Float) { samples++; resampler.push(x) }

    fun push(data: FloatArray, size: Int) { samples += size; resampler.push(data, size) }

    private fun feed(x: Float) {
        if (count < head.size) head[count.toInt()] = x
        val at = (count - kept).toInt()
        if (at == window.size) {
            // Keep the last frame's reach (1024 samples) and move it to the front.
            val drop = at - N_FFT
            System.arraycopy(window, drop, window, 0, N_FFT)
            kept += drop
        }
        window[(count - kept).toInt()] = x
        count++
        // Frame t needs samples up to t x 441 + 512 (its window's last), unless it reaches past the end (then [finish]).
        // (Frame 0's reflected start needs samples 1-512, which this also waits for.)
        while (!overflow && frames.toLong() * HOP + N_FFT / 2 < count) emitFrame(count)
    }

    /** The audio has ended: the frames that reach past it, with the end reflected, as torch does. */
    fun finish() {
        if (finished) return
        finished = true
        resampler.finish()
        // torch.stft with center=True: 1 + n // hop frames.
        val total = if (count == 0L) 0 else (1 + count / HOP).toInt()
        while (!overflow && frames < total) emitFrame(count)
    }

    /** Frames x 128 bands, row by row. */
    fun spectrogram(): FloatArray { finish(); return spect.copyOf(frames * BANDS) }

    val frameCount: Int get() = frames

    /** Sample [i] of the audio known up to [n] samples, with both ends reflected (torch's "reflect" padding). */
    private fun sample(i: Long, n: Long): Float {
        var j = i
        if (j < 0) j = -j
        if (j >= n) j = 2 * (n - 1) - j
        if (j < 0) j = 0  // shorter than the reflection (a few ms of audio)
        return if (j < head.size && j < kept) head[j.toInt()] else window[(j - kept).toInt().coerceIn(0, window.size - 1)]
    }

    private fun emitFrame(n: Long) {
        if (frames >= MAX_FRAMES) { overflow = true; return }
        val centre = frames.toLong() * HOP
        for (k in 0 until N_FFT) frame[k] = sample(centre - N_FFT / 2 + k, n)
        for (k in 0 until N_FFT) { re[k] = frame[k] * HANN[k]; im[k] = 0f }
        fft(re, im)
        if ((frames + 1) * BANDS > spect.size) spect = spect.copyOf(min(MAX_FRAMES * BANDS, spect.size * 2))
        val row = frames * BANDS
        for (b in 0 until BANDS) {
            var sum = 0f
            val w = MEL[b]
            val from = MEL_FROM[b]
            for (j in w.indices) {
                val k = from + j
                sum += w[j] * sqrt(re[k] * re[k] + im[k] * im[k])
            }
            spect[row + b] = ln1p(LOG_MULTIPLIER * sum * NORM)
        }
        frames++
    }

    companion object {
        const val RATE = 22050
        const val N_FFT = 1024
        const val HOP = 441
        const val BANDS = 128
        const val FPS = 50
        /** 20 minutes of frames; a longer track is analysed from its first 20 minutes. */
        const val MAX_FRAMES = 20 * 60 * FPS
        private const val F_MIN = 30.0
        private const val F_MAX = 11000.0
        private const val LOG_MULTIPLIER = 1000f
        /** torch.stft(normalized=True): the frame length's square root. */
        private val NORM = (1 / sqrt(N_FFT.toDouble())).toFloat()

        private val HANN = FloatArray(N_FFT) { (0.5 - 0.5 * cos(2 * PI * it / N_FFT)).toFloat() }
        private val COS = FloatArray(N_FFT / 2) { cos(-2 * PI * it / N_FFT).toFloat() }
        private val SIN = FloatArray(N_FFT / 2) { sin(-2 * PI * it / N_FFT).toFloat() }

        private fun hzToMel(f: Double): Double {
            val sp = 200.0 / 3
            return if (f < 1000.0) f / sp else 1000.0 / sp + ln(f / 1000.0) / (ln(6.4) / 27.0)
        }

        private fun melToHz(m: Double): Double {
            val sp = 200.0 / 3
            val minLogMel = 1000.0 / sp
            return if (m < minLogMel) m * sp else 1000.0 * exp(ln(6.4) / 27.0 * (m - minLogMel))
        }

        /** torchaudio's melscale_fbanks(513, 30, 11000, 128, 22050, norm=None, "slaney"), each band as its nonzero bins. */
        private val MEL_FROM = IntArray(BANDS)
        private val MEL: Array<FloatArray> = run {
            val bins = N_FFT / 2 + 1
            val freqs = DoubleArray(bins) { it * (RATE / 2).toDouble() / (bins - 1) }
            val mMin = hzToMel(F_MIN); val mMax = hzToMel(F_MAX)
            val pts = DoubleArray(BANDS + 2) { melToHz(mMin + (mMax - mMin) * it / (BANDS + 1)) }
            Array(BANDS) { b ->
                val w = DoubleArray(bins) { k ->
                    val down = (freqs[k] - pts[b]) / (pts[b + 1] - pts[b])
                    val up = (pts[b + 2] - freqs[k]) / (pts[b + 2] - pts[b + 1])
                    max(0.0, min(down, up))
                }
                val first = w.indexOfFirst { it > 0 }.coerceAtLeast(0)
                val last = w.indexOfLast { it > 0 }.coerceAtLeast(first)
                MEL_FROM[b] = first
                FloatArray(last - first + 1) { w[first + it].toFloat() }
            }
        }

        /** In-place radix-2 FFT of [N_FFT] points. */
        private fun fft(re: FloatArray, im: FloatArray) {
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
                for (i in 0 until n step len) {
                    for (k in 0 until len / 2) {
                        val wr = COS[k * step]; val wi = SIN[k * step]
                        val a = i + k; val b = a + len / 2
                        val xr = re[b] * wr - im[b] * wi
                        val xi = re[b] * wi + im[b] * wr
                        re[b] = re[a] - xr; im[b] = im[a] - xi
                        re[a] += xr; im[a] += xi
                    }
                }
                len = len shl 1
            }
        }
    }
}
