package com.mrgnstr.harmony.core.tempo

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The spectrogram against Beat This!'s own (torchaudio), from tools/beatthis/reference.py's fixed test signal: built at
 * 22.05 kHz it must match to float rounding; from 48 kHz through [Resampler] it is compared with the same signal through soxr.
 */
class BeatThisInputTest {
    private fun signal(rate: Int, seconds: Double = 3.0): FloatArray = FloatArray((rate * seconds).toInt()) { i ->
        val t = i.toDouble() / rate
        val x = 0.3 * sin(2 * PI * 220 * t) + 0.2 * sin(2 * PI * 3520 * t) + 0.1 * sin(2 * PI * (50 * t + 1500 * t * t))
        val click = if (floor(t * 4) != floor((t - 1.0 / rate) * 4)) 1.0 else 0.0
        (x + 0.5 * click).toFloat()
    }

    private val reference: Pair<FloatArray, FloatArray> by lazy {
        val bytes = javaClass.getResourceAsStream("/beatthis/synthetic.bin")!!.readBytes()
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val a = b.int; val c = b.int
        FloatArray(a * BeatThisInput.BANDS) { b.float } to FloatArray(c * BeatThisInput.BANDS) { b.float }
    }

    private fun spectrogram(rate: Int, blocks: Boolean): FloatArray {
        val input = BeatThisInput(rate)
        val x = signal(rate)
        if (blocks) {
            var i = 0
            while (i < x.size) { val n = minOf(1000, x.size - i); input.push(x.copyOfRange(i, i + n), n); i += n }
        } else x.forEach(input::push)
        return input.spectrogram()
    }

    @Test
    fun matchesTorchaudioAt22k() {
        val ref = reference.first
        val got = spectrogram(22050, blocks = true)
        assertEquals(ref.size, got.size)
        var max = 0f
        for (i in ref.indices) max = maxOf(max, abs(ref[i] - got[i]))
        assertTrue("max diff $max", max < 2e-3f)
    }

    @Test
    fun sampleBySampleMatchesBlocks() {
        val a = spectrogram(48000, blocks = false)
        val b = spectrogram(48000, blocks = true)
        assertEquals(a.size, b.size)
        for (i in a.indices) assertEquals(a[i], b[i], 0f)
    }

    /** soxr and this resampler differ only in their filters: close everywhere, closest below the top band. */
    @Test
    fun resampledCloseToSoxr() {
        val ref = reference.second
        val got = spectrogram(48000, blocks = true)
        assertEquals(ref.size, got.size)
        val bands = BeatThisInput.BANDS
        var max = 0f; var maxBelowTop = 0f; var sum = 0.0
        // The first and last frames see the stream's edges, where the two resamplers' filters start up differently.
        for (t in 2 until ref.size / bands - 2) for (b in 0 until bands) {
            val d = abs(ref[t * bands + b] - got[t * bands + b])
            max = maxOf(max, d); sum += d
            if (b < bands - 4) maxBelowTop = maxOf(maxBelowTop, d)
        }
        val mean = sum / ((ref.size / bands - 4) * bands)
        println("vs soxr: mean %.5f, max %.4f, max below the top 4 bands %.4f".format(mean, max, maxBelowTop))
        assertTrue("mean $mean", mean < 0.005)
        assertTrue("max below top $maxBelowTop", maxBelowTop < 0.01f)
    }
}
