package com.mrgnstr.harmony.core.artwork

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.ImageFormat
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.hardware.HardwareBuffer
import android.media.Image
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File

/** One decoded frame of an animated cover: its picture, how long it shows, and whether the animation stops on it. */
internal class CoverFrame(val image: ImageBitmap, val durationMs: Double, val last: Boolean = false)

/**
 * The frames of an animated cover, decoded strictly in order, looping, on one thread at a time ([AnimatedCover] does that).
 * [next] writes into storage of its own for [slot] (0 until [AnimatedCover.Slots]); a slot is reused only once the frame in it
 * is long off screen.
 */
internal interface CoverFrames {
    val width: Int
    val height: Int

    /** The next frame, or null if there are no more (a broken file). */
    fun next(slot: Int): CoverFrame?

    fun release()
}

/** An animated WebP (Navidrome's animated covers): each frame is painted over the ones before it, then copied into its slot. */
internal class WebpFrames(private val anim: WebpAnimation) : CoverFrames {
    override val width = anim.width
    override val height = anim.height
    private val count = anim.frames.size
    private var seq = -1L
    private val slots = arrayOfNulls<Bitmap>(AnimatedCover.Slots)
    private val composite = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(composite)
    private var scratch: Bitmap? = null
    private val over = Paint(Paint.FILTER_BITMAP_FLAG)
    private val replace = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
    private val clear = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }

    override fun next(slot: Int): CoverFrame {
        seq++
        val index = (seq % count).toInt()
        val frame = anim.frames[index]
        if (index == 0) {
            canvas.drawColor(0, PorterDuff.Mode.CLEAR)
        } else {
            val prev = anim.frames[index - 1]
            if (prev.disposeToBackground) {
                canvas.drawRect(prev.x.toFloat(), prev.y.toFloat(), (prev.x + prev.width).toFloat(), (prev.y + prev.height).toFloat(), clear)
            }
        }
        decode(index)?.let { canvas.drawBitmap(it, frame.x.toFloat(), frame.y.toFloat(), if (frame.blend) over else replace) }
        val bitmap = slots[slot] ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { slots[slot] = it }
        Canvas(bitmap).drawBitmap(composite, 0f, 0f, replace)
        bitmap.prepareToDraw()
        // Browsers play a frame of 10 ms or less for 100 ms; so do we, or such a file would race.
        val ms = frame.durationMs.let { if (it <= 10) 100.0 else it.toDouble() }
        val last = anim.loopCount > 0 && seq == anim.loopCount.toLong() * count - 1
        return CoverFrame(bitmap.asImageBitmap(), ms, last)
    }

    private fun decode(index: Int): Bitmap? {
        val data = runCatching { anim.standalone(index) }.getOrNull() ?: return null
        val reuse = BitmapFactory.Options().apply { inMutable = true; inBitmap = scratch }
        val bitmap = try {
            BitmapFactory.decodeByteArray(data, 0, data.size, reuse)
        } catch (_: IllegalArgumentException) {
            // The reused bitmap did not fit (a frame bigger than any before): a fresh one, kept for next time.
            runCatching { BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inMutable = true }) }.getOrNull()
        }
        if (bitmap != null) scratch = bitmap
        return bitmap
    }

    override fun release() = Unit
}

/**
 * A video (Apple Music's animated covers are H.264/HEVC MP4s), decoded by the phone's video decoder straight into GPU buffers:
 * the decoder renders into an [ImageReader], and each frame's buffer is wrapped as a hardware bitmap, so no pixel passes through
 * the CPU. Silent and looping: at the end it seeks back to the start. Android 10+ (hardware bitmaps from buffers).
 */
@RequiresApi(Build.VERSION_CODES.Q)
internal class VideoFrames private constructor(
    private val extractor: MediaExtractor,
    private val codec: MediaCodec,
    private val reader: ImageReader,
    override val width: Int,
    override val height: Int,
    private val durationUs: Long,
    private val frameUs: Long,
) : CoverFrames {
    private val images = arrayOfNulls<Image>(AnimatedCover.Slots)
    private val buffers = arrayOfNulls<HardwareBuffer>(AnimatedCover.Slots)
    private val info = MediaCodec.BufferInfo()
    private var inputDone = false
    // The decoded frame waiting to be shown: knowing its time gives the one before it its duration.
    private var pendingIndex = -1
    private var pendingPtsUs = 0L
    private var released = false

    override fun next(slot: Int): CoverFrame? {
        if (released) return null
        if (pendingIndex < 0 && !pump()) return null
        val pts = pendingPtsUs
        // The slot's previous frame is long off screen: its buffer goes back to the decoder before a new one is taken.
        images[slot]?.close(); images[slot] = null
        buffers[slot]?.close(); buffers[slot] = null
        codec.releaseOutputBuffer(pendingIndex, true)
        pendingIndex = -1
        val image = awaitImage() ?: return null
        val buffer = image.hardwareBuffer
        val bitmap = buffer?.let { runCatching { Bitmap.wrapHardwareBuffer(it, ColorSpace.get(ColorSpace.Named.SRGB)) }.getOrNull() }
        if (bitmap == null) {
            Log.w(TAG, "Cannot wrap a decoded frame (format ${image.format}); the cover stays still")
            buffer?.close(); image.close()
            return null
        }
        images[slot] = image
        buffers[slot] = buffer
        val nextPts = if (pump()) pendingPtsUs else null
        val durUs = when {
            nextPts != null && nextPts > pts -> nextPts - pts
            // The next frame starts the loop again: this one lasts until the end of the video.
            nextPts != null -> (durationUs - pts).takeIf { it in 1..1_000_000 } ?: frameUs
            else -> frameUs
        }
        return CoverFrame(bitmap.asImageBitmap(), durUs / 1000.0)
    }

    /** Decodes until a frame is ready to show (looping at the end); false if the decoder gives nothing. */
    private fun pump(): Boolean {
        var tries = 0
        while (tries++ < MaxTries) {
            if (!inputDone) feed()
            val index = codec.dequeueOutputBuffer(info, 5_000)
            if (index < 0) continue
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                codec.releaseOutputBuffer(index, false)
                codec.flush()
                extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                inputDone = false
                continue
            }
            pendingIndex = index
            pendingPtsUs = info.presentationTimeUs
            return true
        }
        return false
    }

    private fun feed() {
        while (true) {
            val index = codec.dequeueInputBuffer(0)
            if (index < 0) return
            val buffer = codec.getInputBuffer(index) ?: return
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) {
                codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                inputDone = true
                return
            }
            codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
            extractor.advance()
        }
    }

    private fun awaitImage(): Image? {
        repeat(250) {
            runCatching { reader.acquireNextImage() }.getOrNull()?.let { return it }
            Thread.sleep(2)
        }
        return null
    }

    override fun release() {
        if (released) return
        released = true
        images.forEach { runCatching { it?.close() } }
        buffers.forEach { runCatching { it?.close() } }
        runCatching { codec.stop() }
        runCatching { codec.release() }
        runCatching { extractor.release() }
        runCatching { reader.close() }
    }

    companion object {
        private const val TAG = "VideoFrames"
        private const val MaxTries = 400

        /** The video in [file], ready to decode, or null if it has no video track or the phone cannot decode it. */
        fun open(file: File): VideoFrames? {
            val extractor = MediaExtractor()
            var codec: MediaCodec? = null
            var reader: ImageReader? = null
            return try {
                extractor.setDataSource(file.path)
                val track = (0 until extractor.trackCount).firstOrNull {
                    extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
                } ?: run { extractor.release(); return null }
                extractor.selectTrack(track)
                val format = extractor.getTrackFormat(track)
                val mime = format.getString(MediaFormat.KEY_MIME)!!
                val w = format.getInteger(MediaFormat.KEY_WIDTH)
                val h = format.getInteger(MediaFormat.KEY_HEIGHT)
                val duration = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
                val fps = if (format.containsKey(MediaFormat.KEY_FRAME_RATE)) runCatching { format.getInteger(MediaFormat.KEY_FRAME_RATE) }.getOrDefault(30) else 30
                // Every slot holds a frame, plus one being written and one in flight to the reader.
                reader = ImageReader.newInstance(w, h, ImageFormat.PRIVATE, AnimatedCover.Slots + 2, HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE)
                codec = MediaCodec.createDecoderByType(mime).apply {
                    configure(format, reader.surface, null, 0)
                    start()
                }
                VideoFrames(extractor, codec, reader, w, h, duration, 1_000_000L / fps.coerceIn(1, 120))
            } catch (e: Exception) {
                Log.w(TAG, "Cannot play ${file.name}", e)
                runCatching { codec?.release() }
                runCatching { reader?.close() }
                runCatching { extractor.release() }
                null
            }
        }
    }
}
