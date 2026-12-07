package com.mrgnstr.harmony.core.tempo

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Converts mono audio at [inRate] to [outRate] as it comes, a sample at a time or in blocks: a windowed sinc (Kaiser), cut
 * just under the lower rate's Nyquist, as soxr (what Beat This! was trained through) does. Output sample k is the signal at
 * k / outRate seconds after the first input sample (no delay: the filter is centred, the stream before the first sample is
 * silence), so timestamps carry over. Equal rates pass straight through, as soxr does.
 *
 * Polyphase: output k lies at input k x M / L (the rates' ratio in lowest terms), so it falls on one of L fractional positions
 * between input samples, and each position's taps are worked out once (44.1 kHz to 22.05 is a single one, 48 kHz 147). A
 * per-tap interpolated kernel made a song's decoding ~10x slower.
 */
class Resampler(inRate: Int, outRate: Int, private val out: (Float) -> Unit) {
    private val passthrough = inRate == outRate
    private val gcd = gcd(inRate, outRate)
    /** Input samples per output sample, as down / up. */
    private val up = (outRate / gcd).toLong()
    private val down = (inRate / gcd).toLong()
    /** The cutoff in cycles per input sample (x2: the sinc's scale), just under the lower rate's Nyquist. */
    private val bandwidth = min(1.0, outRate.toDouble() / inRate) * CUTOFF
    /** How far the kernel reaches either side, in input samples. */
    private val halfWidth = ZERO_CROSSINGS / bandwidth
    /** Taps per output: input samples [i0 + first, i0 + first + width) around output's position i0 + fraction. */
    private val first = -ceil(halfWidth).toInt() + 1
    private val width = 2 * ceil(halfWidth).toInt()
    /** One tap set per fractional position; an odd rate's thousands of positions are rounded to [MAX_PHASES]. */
    private val phaseCount = min(up, MAX_PHASES.toLong()).toInt()
    private val phases = Array(phaseCount) { p ->
        val frac = p.toDouble() / phaseCount
        FloatArray(width) { j -> kernel(frac - (first + j)) }
    }

    /** Input kept from [base] on: what the next output's taps reach back to. */
    private var buffer = FloatArray(4096)
    private var base = 0L
    private var count = 0L
    /** The next output sample's index. */
    private var next = 0L

    fun push(x: Float) {
        if (passthrough) { out(x); return }
        if ((count - base).toInt() == buffer.size) compact()
        buffer[(count - base).toInt()] = x
        count++
        // Every output whose last tap is now known.
        while (start(next) + first + width <= count) emit(next++, count)
    }

    fun push(data: FloatArray, size: Int) {
        if (passthrough) { for (i in 0 until size) out(data[i]); return }
        for (i in 0 until size) push(data[i])
    }

    /** The stream has ended: the outputs still owed (up to the input's length), with silence after the last sample. */
    fun finish() {
        if (passthrough) return
        val end = count
        while (next * down < end * up) emit(next++, end)
    }

    /** The input sample at or before output [k]'s position. */
    private fun start(k: Long): Long = k * down / up

    /** Output [k], from the input known up to [available] (later samples, and any before the first, are silence). */
    private fun emit(k: Long, available: Long) {
        val i0 = start(k)
        val taps = phases[((k * down % up) * phaseCount / up).toInt()]
        val from = i0 + first
        var sum = 0f
        if (from >= base && from + width <= available) {
            val o = (from - base).toInt()
            for (j in 0 until width) sum += buffer[o + j] * taps[j]
        } else {
            for (j in 0 until width) {
                val i = from + j
                if (i in 0 until available) sum += buffer[(i - base).toInt()] * taps[j]
            }
        }
        out(sum)
    }

    /** Drops what no later output reaches (or grows the buffer when all of it is still needed). */
    private fun compact() {
        val keepFrom = (start(next) + first).coerceIn(base, count)
        val drop = (keepFrom - base).toInt()
        val live = (count - keepFrom).toInt()
        val target = if (live > buffer.size / 2) FloatArray(buffer.size * 2) else buffer
        System.arraycopy(buffer, drop, target, 0, live)
        buffer = target
        base = keepFrom
    }

    /** The kernel [d] input samples from the centre: bandwidth x sinc(bandwidth x d), Kaiser windowed. */
    private fun kernel(d: Double): Float {
        if (kotlin.math.abs(d) >= halfWidth) return 0f
        val x = bandwidth * d
        val sinc = if (x == 0.0) 1.0 else sin(PI * x) / (PI * x)
        val r = d / halfWidth
        return (bandwidth * sinc * besselI0(BETA * sqrt(1 - r * r)) / I0_BETA).toFloat()
    }

    private companion object {
        /**
         * Half-way down at 95.5% of the band, with 32 lobes either side: closest to soxr's high quality (Beat This!'s
         * spectrogram through each differs by 0.001 on average, under 0.001 in every band but the top few; BeatThisInputTest).
         * 0.95 with 16 lobes cut the top bands' level noticeably; 0.98 kept too much of them.
         */
        const val CUTOFF = 0.955
        const val ZERO_CROSSINGS = 32.0
        const val BETA = 8.0
        const val MAX_PHASES = 4096
        val I0_BETA = besselI0(BETA)

        fun besselI0(x: Double): Double {
            var sum = 1.0; var term = 1.0; var k = 1
            while (term > 1e-12 * sum) { term *= (x / (2 * k)) * (x / (2 * k)); sum += term; k++ }
            return sum
        }

        tailrec fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)
    }
}
