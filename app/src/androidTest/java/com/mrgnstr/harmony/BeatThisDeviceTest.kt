package com.mrgnstr.harmony

import android.content.ContentUris
import android.provider.MediaStore
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mrgnstr.harmony.core.tempo.AudioFileTempo
import com.mrgnstr.harmony.core.tempo.BeatGrid
import com.mrgnstr.harmony.core.tempo.BeatThis
import com.mrgnstr.harmony.core.tempo.BeatThisInput
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Harmony's Beat This! against the reference (the Python package on a desktop, tools/beatthis/reference.py) on bad guy:
 * - [model]: the reference's own spectrogram through the app's model and peak picking: the same beats;
 * - [file]: the song decoded here (MediaCodec, 6 segments, [com.mrgnstr.harmony.core.tempo.Resampler], [BeatThisInput]): beats
 *   within a frame of the reference's.
 * Read-only. Needs badguy.spect and badguy.beats (reference.py song) in app/build/beatthis-assets/beatthis/ and, for [file],
 * bad guy in the device's music; skipped without them. Logs under "BeatThisTest".
 */
@RunWith(AndroidJUnit4::class)
class BeatThisDeviceTest {
    private val assets = InstrumentationRegistry.getInstrumentation().context.assets
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val beatThis = BeatThis(context, CoroutineScope(Dispatchers.Default))

    private fun floats(name: String): FloatArray? = runCatching { assets.open("beatthis/$name").use { it.readBytes() } }.getOrNull()?.let { bytes ->
        val fb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        FloatArray(fb.remaining()).also { fb.get(it) }
    }

    /** The reference's beats (s, as frames) matched against [got] (frames): (matched within [tolerance] frames, reference count). */
    private fun compare(label: String, got: FloatArray, tolerance: Float): Pair<Int, Int> {
        val ref = floats("badguy.beats")!!.map { it * BeatThisInput.FPS }
        val matched = ref.count { r -> got.any { abs(it - r) <= tolerance } }
        val offsets = ref.mapNotNull { r -> got.minByOrNull { abs(it - r) }?.minus(r)?.takeIf { abs(it) <= 2 } }
        Log.i(TAG, "$label: ${got.size} beats, reference ${ref.size}; within $tolerance frames: $matched; mean offset %.2f frames"
            .format(offsets.average()))
        return matched to ref.size
    }

    @Test
    fun model() = runBlocking {
        val spect = floats("badguy.spect")
        assumeTrue(spect != null && floats("badguy.beats") != null)
        val t0 = System.nanoTime()
        val got = beatThis.beatFrames(spect!!, spect.size / BeatThisInput.BANDS)
        Log.i(TAG, "model: ${(System.nanoTime() - t0) / 1_000_000} ms; ${BeatGrid.tempo(got)}")
        val (matched, total) = compare("model on the reference spectrogram", got, 0.01f)
        assertTrue("$matched of $total", matched == total && got.size == total)
    }

    @Test
    fun file() = runBlocking {
        assumeTrue(floats("badguy.beats") != null)
        val uri = context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Audio.Media._ID),
            "${MediaStore.Audio.Media.TITLE} = ?", arrayOf("bad guy"), null,
        )!!.use { c -> if (c.moveToFirst()) ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, c.getLong(0)) else null }
        assumeTrue(uri != null)
        val t0 = System.nanoTime()
        val (spect, frames, _) = AudioFileTempo.spectrogram(context, uri!!, segments = 6)
        val t1 = System.nanoTime()
        val got = beatThis.beatFrames(spect, frames)
        val t2 = System.nanoTime()
        Log.i(TAG, "file: decoded and spectrogram ${(t1 - t0) / 1_000_000} ms, model ${(t2 - t1) / 1_000_000} ms; $frames frames; ${BeatGrid.tempo(got)}")
        // This spectrogram against the reference's: how close the decoding and resampling came.
        floats("badguy.spect")?.let { ref ->
            var sum = 0.0; var max = 0f
            val n = minOf(ref.size, spect.size)
            for (i in 0 until n) { val d = abs(ref[i] - spect[i]); sum += d; max = maxOf(max, d) }
            Log.i(TAG, "spectrogram vs reference (${ref.size / BeatThisInput.BANDS} frames there): mean diff %.4f, max %.3f".format(sum / n, max))
        }
        val (matched, total) = compare("decoded here", got, 1f)
        assertTrue("$matched of $total", matched >= total * 0.98)
    }

    private companion object {
        const val TAG = "BeatThisTest"
    }
}
