package com.mrgnstr.harmony.core.tempo

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.util.Log
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive

/** Thrown when the platform can't read or decode a file (no audio track, or a codec it lacks, such as Dolby Atmos). */
class UnreadableAudioException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Decodes a whole file with the platform's extractor and decoder (MediaCodec: FLAC, MP3, AAC, ALAC, Opus, Vorbis...) to mono at
 * 22.05 kHz, makes Beat This!'s spectrogram of it and finds its beats ([BeatThis], [BeatGrid]). Decoding on the 11T, 6
 * segments: MP3 3.6 s (one pass 23 s), FLAC 1.3 s (4.4), MP4 2.5 s (7.5), Ogg Opus 4.2 s (12); then ~1 s per 30 s of song for
 * the model. TempoBenchmarkDeviceTest checks the segmented result against one pass.
 *
 * Decoding is bound by MediaCodec's per-buffer round trips to the codec service (~1 ms each on the 11T, so a 3-minute MP3's 9,000
 * buffers took ~20 s; the decoding itself is quick), and several decoders at once each go about as fast as one. So a song can be
 * decoded in [segments]: each from a second before its start (to warm the decoder and the resampler up), placed on the song's
 * frame grid by the decoder's timestamps, and joined.
 */
object AudioFileTempo {
    suspend fun analyse(context: Context, uri: Uri, beatThis: BeatThis, segments: Int = 1): Tempo {
        val started = System.nanoTime()
        val (spect, frames, lags) = spectrogram(context, uri, segments)
        val decoded = System.nanoTime()
        val tempo = if (frames == 0) Tempo.NONE else BeatGrid.tempo(beatThis.beatFrames(spect, frames))
        Log.i(
            TAG, "decoded and spectrogram in %d ms (%d segments, placed %s ms off their timestamps), beats %d ms".format(
                (decoded - started) / 1_000_000, lags.size + 1, lags.joinToString("/") { (it * 1000 / RATE).toString() },
                (System.nanoTime() - decoded) / 1_000_000,
            ),
        )
        return tempo
    }

    /** The file's Beat This! spectrogram (frames x 128), its frame count, and how far each later segment was moved (samples). */
    internal suspend fun spectrogram(context: Context, uri: Uri, segments: Int): Triple<FloatArray, Int, List<Long>> = coroutineScope {
        val durationUs = probe(context, uri)
        val n = if (segments > 1 && durationUs in MIN_SEGMENT_US * segments..MAX_SEGMENTED_US) segments else 1
        val bounds = LongArray(n + 1) { k -> if (k == n) Long.MAX_VALUE else durationUs / n * k }
        val input = BeatThisInput(RATE)
        val lags: List<Long>
        if (n == 1) {
            // One pass: straight into the spectrogram, not held as audio (a long mix would be a hundred MB).
            var begun = false
            decodeSegment(context, uri, 0L, Long.MAX_VALUE, first = true) { start, chunk, count ->
                // Silence up to where the decoder's timestamps put its first sample (as the segments are placed).
                if (!begun && start > 0) { val zeros = FloatArray(start.toInt()); input.push(zeros, zeros.size) }
                begun = true
                input.push(chunk, count)
            }
            lags = emptyList()
        } else {
            val parts = (0 until n).map { k ->
                async(Dispatchers.IO) {
                    val held = Held()
                    val start = decodeSegment(context, uri, bounds[k], bounds[k + 1], first = k == 0) { _, chunk, count -> held.add(chunk, count) }
                    Pcm(held.data, held.size, start)
                }
            }.awaitAll()
            val (pcm, size, shifts) = stitch(parts, bounds)
            input.push(pcm, size)
            lags = shifts
        }
        input.finish()
        Triple(input.spectrogram(), input.frameCount, lags)
    }

    /** The audio track's duration in µs (0 when unknown); throws [UnreadableAudioException] when there is no audio track. */
    private fun probe(context: Context, uri: Uri): Long {
        val extractor = MediaExtractor()
        try {
            open(context, uri, extractor)
            val format = extractor.getTrackFormat(extractor.sampleTrackIndex.takeIf { it >= 0 } ?: selectAudio(extractor, uri))
            return if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
        } finally {
            extractor.release()
        }
    }

    private fun open(context: Context, uri: Uri, extractor: MediaExtractor) {
        try {
            extractor.setDataSource(context, uri, null)
        } catch (e: Exception) {
            throw UnreadableAudioException("can't open $uri", e)
        }
        selectAudio(extractor, uri)
    }

    private fun selectAudio(extractor: MediaExtractor, uri: Uri): Int {
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: throw UnreadableAudioException("no audio track in $uri")
        extractor.selectTrack(track)
        return track
    }

    /** A segment's audio, mono at 22.05 kHz, and where its timestamps put its first sample (at 22.05 kHz). */
    private class Pcm(val data: FloatArray, val size: Int, val start: Long)

    /** A segment's audio as it is decoded. */
    private class Held {
        var data = FloatArray(1 shl 16); var size = 0
        fun add(chunk: FloatArray, count: Int) {
            if (size + count > data.size) data = data.copyOf(max(data.size * 2, size + count))
            System.arraycopy(chunk, 0, data, size, count); size += count
        }
    }

    /**
     * Decodes [startUs, endUs) of the song ([endUs] = MAX_VALUE: to the end) to mono at 22.05 kHz, handed to [sink] (where the
     * timestamps put the first sample, chunk, count) as it comes, from [PREROLL_US] before its start to [OVERLAP_US] after its
     * end, so neighbouring segments overlap enough to be lined up. Returns where the timestamps put the first sample (at 22.05 kHz).
     */
    private suspend fun decodeSegment(
        context: Context, uri: Uri, startUs: Long, endUs: Long, first: Boolean, sink: (Long, FloatArray, Int) -> Unit,
    ): Long {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            open(context, uri, extractor)
            val format = extractor.getTrackFormat(extractor.sampleTrackIndex)
            if (!first) extractor.seekTo(max(0L, startUs - PREROLL_US), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            codec = try {
                MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).also { it.configure(format, null, null, 0); it.start() }
            } catch (e: Exception) {
                throw UnreadableAudioException("no decoder for ${format.getString(MediaFormat.KEY_MIME)}", e)
            }
            val stopUs = if (endUs == Long.MAX_VALUE) Long.MAX_VALUE else endUs + OVERLAP_US
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var encoding = AudioFormat.ENCODING_PCM_16BIT
            var resampler: Resampler? = null
            var resampledFor = 0
            var out = FloatArray(4096)
            var outSize = 0
            val collect: (Float) -> Unit = { x -> if (outSize == out.size) out = out.copyOf(out.size * 2); out[outSize++] = x }
            var start = -1L
            var total = 0L
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var shorts = ShortArray(0)
            var floats = FloatArray(0)
            while (true) {
                coroutineContext.ensureActive()
                // Feed without waiting, and only wait for output when there was nothing to feed.
                var fed = false
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(0)
                    if (i >= 0) {
                        fed = true
                        val n = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, if (fed) 0L else TIMEOUT_US)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = codec.outputFormat
                    channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    sampleRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    encoding = if (Build.VERSION.SDK_INT >= 24 && f.containsKey(MediaFormat.KEY_PCM_ENCODING)) f.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    else AudioFormat.ENCODING_PCM_16BIT
                    continue
                }
                if (o < 0) continue
                if (start < 0) start = (info.presentationTimeUs * RATE / 1_000_000.0).roundToLong()
                if (resampledFor != sampleRate) {
                    resampler?.finish()
                    resampler = Resampler(sampleRate, RATE, collect); resampledFor = sampleRate
                }
                val buf = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                buf.position(info.offset); buf.limit(info.offset + info.size)
                val float = encoding == AudioFormat.ENCODING_PCM_FLOAT
                val count = if (float) buf.asFloatBuffer().remaining() else buf.asShortBuffer().remaining()
                if (float) {
                    if (floats.size < count) floats = FloatArray(count)
                    buf.asFloatBuffer().get(floats, 0, count)
                } else {
                    if (shorts.size < count) shorts = ShortArray(count)
                    buf.asShortBuffer().get(shorts, 0, count)
                }
                codec.releaseOutputBuffer(o, false)
                // Downmix (the mean of the channels, as Beat This! does) and resample.
                val scale = if (float) 1f / channels else 1f / (32768f * channels)
                val r = resampler!!
                var i = 0
                while (i + channels <= count) {
                    var sum = 0f
                    for (c in 0 until channels) sum += if (float) floats[i + c] else shorts[i + c].toFloat()
                    i += channels
                    r.push(sum * scale)
                }
                val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0 || info.presentationTimeUs >= stopUs
                if (end) r.finish()
                sink(max(0L, start), out, outSize)
                total += outSize
                outSize = 0
                if (end || total > MAX_SAMPLES) break
            }
            return max(0L, start)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }
    }

    /**
     * Joins the segments into one stretch of audio. A segment's timestamps are only as good as the format's seeking: exact for
     * FLAC and MP4, but hundreds of ms off for MP3 (seeking estimates from the bitrate) and Ogg. So each one is placed by its
     * audio: in the overlap with what is already joined, the offset where the two decodes match best (first on a coarse
     * loudness outline, then sample by sample), searched within [MAX_SHIFT_US] of where its timestamps put it. Returns the
     * audio, its length, and each segment's shift from its timestamps (in samples).
     */
    private fun stitch(parts: List<Pcm>, bounds: LongArray): Triple<FloatArray, Int, List<Long>> {
        val rate = RATE
        val total = parts.last().let { it.start + it.size }.toInt() + rate
        var joined = FloatArray(max(total, parts[0].size + parts[0].start.toInt()))
        var size = 0
        fun place(p: Pcm, at: Long) {
            // Keep what is joined (the earlier segment's audio, past its settling); add what comes after it.
            val needed = (at + p.size).toInt()
            if (needed > joined.size) joined = joined.copyOf(needed)
            if (needed > size) {
                val from = max(size.toLong(), at).toInt()
                java.util.Arrays.fill(joined, size, from, 0f)
                System.arraycopy(p.data, (from - at).toInt(), joined, from, needed - from)
                size = needed
            }
        }
        place(parts[0], parts[0].start)
        val lags = ArrayList<Long>()
        for (k in 1 until parts.size) {
            val p = parts[k]
            val boundary = bounds[k] * rate / 1_000_000
            // A second of audio from just before the boundary, inside both the joined audio and this segment's settled part.
            val w0 = (boundary - WINDOW_BEFORE_US * rate / 1_000_000).toInt()
            val w1 = min(size, (boundary + WINDOW_AFTER_US * rate / 1_000_000).toInt())
            val shift = if (w0 < 0 || w1 - w0 < rate / 4) 0L else align(joined, w0, w1, p, (MAX_SHIFT_US * rate / 1_000_000).toInt())
            lags += shift
            place(p, p.start + shift)
        }
        return Triple(joined, size, lags)
    }

    /** The shift (samples) of segment [p] from its timestamps that best matches the joined audio over [w0, w1). */
    private fun align(joined: FloatArray, w0: Int, w1: Int, p: Pcm, maxShift: Int): Long {
        // Coarse: mean absolute level per block of [BLOCK] samples.
        fun level(a: FloatArray, size: Int, from: Long, blocks: Int): FloatArray = FloatArray(blocks) { b ->
            var s = 0f
            for (i in 0 until BLOCK) { val x = from + b * BLOCK + i; if (x >= 0 && x < size) s += abs(a[x.toInt()]) }
            s
        }
        val blocks = (w1 - w0) / BLOCK
        val ref = level(joined, w1, w0.toLong(), blocks)
        val refMean = ref.average().toFloat()
        if (refMean < 1e-4f) return 0L  // silence: nothing to line up on
        val maxBlocks = maxShift / BLOCK
        val coarse = FloatArray(2 * maxBlocks + 1)
        // The segment's outline once, over every block any shift reaches: joined[w0 + x] lines up with segment sample
        // w0 + x - start - shift, so shift sb blocks reads it from block (maxBlocks - sb).
        val segAll = level(p.data, p.size, w0 - p.start - maxBlocks * BLOCK, blocks + 2 * maxBlocks)
        for (sb in -maxBlocks..maxBlocks) {
            val off = maxBlocks - sb
            var segMean = 0f
            for (i in 0 until blocks) segMean += segAll[off + i]
            segMean /= blocks
            var num = 0f; var da = 0f; var db = 0f
            for (i in 0 until blocks) { val a = ref[i] - refMean; val b = segAll[off + i] - segMean; num += a * b; da += a * a; db += b * b }
            coarse[sb + maxBlocks] = if (da > 0f && db > 0f) num / sqrt(da * db) else -1f
        }
        // Music repeats (half a beat on, the outline looks much the same), so the best few coarse peaks are all tried on the
        // samples themselves, where two decodes of the same audio match almost exactly and a repetition doesn't.
        val peaks = coarse.indices.filter { i -> (i == 0 || coarse[i] >= coarse[i - 1]) && (i == coarse.size - 1 || coarse[i] >= coarse[i + 1]) }
            .sortedByDescending { coarse[it] }.take(CANDIDATES)
        var fine = 0; var fineScore = Float.NEGATIVE_INFINITY
        for (peak in peaks) for (shift in (peak - maxBlocks) * BLOCK - BLOCK..(peak - maxBlocks) * BLOCK + BLOCK) {
            var num = 0.0; var da = 0.0; var db = 0.0
            for (x in w0 until w1) {
                val j = x - p.start - shift
                if (j < 0 || j >= p.size) continue
                val a = joined[x].toDouble(); val b = p.data[j.toInt()].toDouble()
                num += a * b; da += a * a; db += b * b
            }
            val score = if (da > 0 && db > 0) (num / kotlin.math.sqrt(da * db)).toFloat() else Float.NEGATIVE_INFINITY
            if (score > fineScore) { fineScore = score; fine = shift }
        }
        return fine.toLong()
    }

    private const val TAG = "Tempo"
    private const val RATE = BeatThisInput.RATE
    private const val TIMEOUT_US = 10_000L
    /** Each segment after the first starts decoding this much early: decoders (MP3's bit reservoir, Opus) need it to settle. */
    private const val PREROLL_US = 2_000_000L
    /** ...and each but the last decodes this far past its end, for the next one to be lined up against. */
    private const val OVERLAP_US = 2_000_000L
    /** How far a segment's timestamps may be off (MP3 seeking by bitrate was ~300 ms off on the 11T). */
    private const val MAX_SHIFT_US = 1_000_000L
    /** The stretch lined up: this much before a boundary to this much after it (inside the overlap, past the settling). */
    private const val WINDOW_BEFORE_US = 300_000L
    private const val WINDOW_AFTER_US = 700_000L
    private const val BLOCK = 32
    private const val CANDIDATES = 6
    /** Shorter segments than this aren't worth a decoder of their own. */
    private const val MIN_SEGMENT_US = 20_000_000L
    /** Longer songs (DJ mixes) are decoded in one pass, straight into the spectrogram, not held as audio. */
    private const val MAX_SEGMENTED_US = 15 * 60_000_000L
    /** A segment stops after this much audio (the spectrogram stops at 20 minutes anyway). */
    private const val MAX_SAMPLES = 20 * 60 * RATE.toLong()
}
