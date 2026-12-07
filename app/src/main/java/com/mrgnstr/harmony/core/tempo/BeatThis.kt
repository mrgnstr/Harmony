package com.mrgnstr.harmony.core.tempo

import android.content.Context
import android.util.Log
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.TensorBuffer
import com.mrgnstr.harmony.core.common.ApplicationScope
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Beat This! (CPJKU, ISMIR 2024; MIT code and weights), its `small0` model converted to LiteRT (tools/beatthis), run on the CPU:
 * a song's spectrogram ([BeatThisInput]) in, its beats out, as the package's own inference does (30 s chunks, minimal
 * postprocessing). About 1 s per 30 s of song on the 11T. One song at a time (the model uses 4 cores already); the model is
 * loaded on first use and let go after [IDLE_MS] without work (~100 MB while loaded).
 */
@Singleton
class BeatThis @Inject constructor(
    @ApplicationContext private val context: Context,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val lock = Mutex()
    private var model: Loaded? = null
    private var idle: Job? = null

    private class Loaded(val model: CompiledModel, val inputs: List<TensorBuffer>, val outputs: List<TensorBuffer>)

    /** Beat times in frames (50 a second; fractional where two adjacent frames peaked) of a [frames] x 128 spectrogram. */
    suspend fun beatFrames(spect: FloatArray, frames: Int): FloatArray = lock.withLock {
        idle?.cancel()
        try {
            withContext(Dispatchers.Default) {
                val m = model ?: load().also { model = it }
                val started = System.nanoTime()
                var firstMs = -1L
                val logits = Frames.predict(spect, frames) { chunk ->
                    ensureActive()
                    m.inputs[0].writeFloat(chunk)
                    m.model.run(m.inputs, m.outputs)
                    if (firstMs < 0) firstMs = (System.nanoTime() - started) / 1_000_000
                    m.outputs[0].readFloat()
                }
                Log.i(TAG, "%d frames in %d ms (first chunk %d ms)".format(frames, (System.nanoTime() - started) / 1_000_000, firstMs))
                Frames.peaks(logits)
            }
        } finally {
            idle = scope.launch { delay(IDLE_MS); lock.withLock { model?.close(); model = null } }
        }
    }

    private fun load(): Loaded {
        val options = CompiledModel.Options(Accelerator.CPU).apply {
            cpuOptions = CompiledModel.CpuOptions(min(THREADS, Runtime.getRuntime().availableProcessors()), null, null)
        }
        val compiled = CompiledModel.create(context.assets, MODEL, options)
        return Loaded(compiled, compiled.createInputBuffers(), compiled.createOutputBuffers())
    }

    private fun Loaded.close() {
        inputs.forEach { it.close() }; outputs.forEach { it.close() }; model.close()
    }

    /** The model's input and output handling, as beat_this.inference and its "minimal" postprocessor do it. */
    internal object Frames {
        const val CHUNK = 1500
        const val BORDER = 6

        /**
         * split_piece: chunks of [CHUNK] frames overlapping by 2 x [BORDER] (whose predictions are dropped), the first padded
         * by [BORDER] silent frames before, the last moved back to end at the song's end. A song shorter than a chunk is one
         * chunk, padded with silence (the model takes exactly [CHUNK] frames).
         */
        fun starts(frames: Int): IntArray {
            val step = CHUNK - 2 * BORDER
            val starts = ArrayList<Int>()
            var s = -BORDER
            while (s < frames - BORDER) { starts += s; s += step }
            if (starts.isEmpty()) starts += -BORDER
            if (frames > step) starts[starts.size - 1] = frames - (CHUNK - BORDER)
            return starts.toIntArray()
        }

        /**
         * Each chunk's beat logits through [run] (chunk in: [CHUNK] x 128; out: [CHUNK] x 2, beat and downbeat), joined
         * "keep_first" (an earlier chunk's prediction wins in an overlap); frames no chunk covers are -1000.
         */
        inline fun predict(spect: FloatArray, frames: Int, run: (FloatArray) -> FloatArray): FloatArray {
            val bands = BeatThisInput.BANDS
            val beat = FloatArray(frames) { -1000f }
            val set = BooleanArray(frames)
            val chunk = FloatArray(CHUNK * bands)
            for (start in starts(frames)) {
                chunk.fill(0f)
                val from = max(0, start); val to = min(frames, start + CHUNK)
                if (to > from) System.arraycopy(spect, from * bands, chunk, (from - start) * bands, (to - from) * bands)
                val out = run(chunk)
                for (t in BORDER until CHUNK - BORDER) {
                    val f = start + t
                    if (f in 0 until frames && !set[f]) { beat[f] = out[t * 2]; set[f] = true }
                }
            }
            return beat
        }

        /**
         * Peaks: frames whose logit is the highest within ±3 frames (±60 ms) and above 0 (probability over 0.5); runs of
         * adjacent peak frames become their mean.
         */
        fun peaks(logits: FloatArray): FloatArray {
            val n = logits.size
            val out = ArrayList<Float>()
            var runStart = -1; var runSum = 0f; var runCount = 0
            for (t in 0 until n) {
                val v = logits[t]
                if (v <= 0f) continue
                var isMax = true
                for (u in max(0, t - 3)..min(n - 1, t + 3)) if (logits[u] > v) { isMax = false; break }
                if (!isMax) continue
                if (runStart >= 0 && t - runSum <= 1f) {
                    // deduplicate_peaks: within a frame of the group's running mean joins it.
                    runCount++; runSum += (t - runSum) / runCount
                } else {
                    if (runStart >= 0) out += runSum
                    runStart = t; runSum = t.toFloat(); runCount = 1
                }
            }
            if (runStart >= 0) out += runSum
            return out.toFloatArray()
        }
    }

    private companion object {
        const val TAG = "BeatThis"
        const val MODEL = "beatthis/small0.tflite"
        /** XNNPACK's default (fewer) threads took 2.5x as long on the 11T. */
        const val THREADS = 4
        const val IDLE_MS = 60_000L
    }
}
