package com.mrgnstr.harmony.core.artwork

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mrgnstr.harmony.core.debug.DebugOptions
import com.mrgnstr.harmony.core.designsystem.LocalCoverBlurMode
import com.mrgnstr.harmony.core.designsystem.LocalVisualTier
import com.mrgnstr.harmony.core.device.VisualTier
import com.mrgnstr.harmony.core.model.BlurMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** The switches every animated cover reads, and loading one. */
object AnimatedCovers {
    /** The "Animated Covers" setting (Settings > Now Playing), mirrored here by MainActivity. */
    var enabled by mutableStateOf(true)

    /** Now Playing is fully open: covers on the page under it stop. Set by the player sheet. */
    var playerOpen by mutableStateOf(false)

    /**
     * The animated cover of an album, ready to play, or null if it has none (or it cannot be read): a video in the phone's
     * animated covers folder ([LocalAnimatedCovers], matched by [artist] and [album]) first, else Navidrome's animated cover.
     */
    suspend fun load(context: Context, songId: Long, albumId: Long, album: String?, artist: String?): AnimatedCover? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !album.isNullOrBlank()) {
            LocalAnimatedCovers.find(album, artist)?.let { file ->
                withContext(Dispatchers.IO) { VideoFrames.open(file) }?.let { return AnimatedCover(it) }
            }
        }
        val file = ArtworkDecoder.animatedFile(context, songId, albumId) ?: return null
        return withContext(Dispatchers.IO) {
            runCatching { WebpAnimation.parse(file.readBytes())?.let { AnimatedCover(WebpFrames(it)) } }.getOrNull()
        }
    }
}

/**
 * Whether covers may move at all: the setting, Android 9+ (older ones are left still: the J3 cannot spare it), not Android's
 * "Remove animations", and not the LOW tier unless its cover blur was turned on by hand.
 */
@Composable
fun animatedCoversAllowed(): Boolean {
    val context = LocalContext.current
    val animatorsOff = remember(context) {
        runCatching { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)
    }
    val lowTier = LocalVisualTier.current == VisualTier.LOW && LocalCoverBlurMode.current != BlurMode.On
    return AnimatedCovers.enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && !animatorsOff && !lowTier
}

/**
 * One animated cover playing. Its [CoverFrames] are decoded in order on a background thread a couple ahead of the clock ([run]),
 * which moves through them at a rate the owner sets (1 = as authored, 0 = held), so a pause can slow it to a stop. Between two
 * frames it crossfades by how far the clock is into the frame, weighted by how slow it is going: at full speed frames simply
 * switch (so the blur around the Now Playing cover redraws no more often than the file's frame rate); slowing down, the frames
 * melt into each other instead of stepping. It fades in over the still cover when its first frame arrives (a video's first frame
 * need not be the still picture). One instance is drawn wherever the cover is ([draw]).
 */
@Stable
class AnimatedCover internal constructor(private val frames: CoverFrames) {
    /** What is on screen: [frame], with [next] over it at [mix] (0..1), all of it at [appear]. */
    class Shown internal constructor(val seq: Long, val frame: ImageBitmap, val next: ImageBitmap?, val mix: Float, val appear: Float)

    // A ring of [Slots]: the frame on screen, the next, the one being written and the one shown before (the render thread may
    // still be drawing it). A frame is only decoded two ahead of the one shown, so the one it overwrites is long off screen.
    private val images = arrayOfNulls<ImageBitmap>(Slots)
    private val starts = DoubleArray(Slots)
    private val durations = DoubleArray(Slots)
    @Volatile private var lastSeq = Long.MAX_VALUE

    // One thread at a time, also across runs: a cancelled run's frame in progress finishes before the next run decodes.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val decoding = Dispatchers.Default.limitedParallelism(1)

    @Volatile private var decoded = -1L
    private val wanted = MutableStateFlow(1L)
    private var position = 0.0
    private var firstShownAt = -1L
    private var runs = 0
    @Volatile private var released = false

    /** Null until the first frame is ready. Read it in the draw phase only. */
    var shown by mutableStateOf<Shown?>(null)
        private set

    /**
     * Plays the cover until cancelled, at [rate] (read every frame; 0 holds it, and then nothing runs until it rises again).
     * The position is kept, so a later [run] carries on where this one stopped. A few seconds after the last run ends, the
     * decoder is released (a video holds a hardware decoder) and this cover is done.
     */
    suspend fun run(rate: () -> Float) {
        if (released) return
        runs++
        try {
            coroutineScope {
                launch(decoding) {
                    wanted.collect { target ->
                        while (decoded < target && decoded < lastSeq) {
                            ensureActive()
                            if (!decodeNext()) break
                        }
                    }
                }
                clock(rate)
            }
        } finally {
            runs--
            if (runs == 0) releaseLater()
        }
    }

    private suspend fun clock(rate: () -> Float) {
        var last = -1L
        while (true) {
            val r = if (DebugOptions.freezeCovers.on) 0f else rate().coerceIn(0f, 1f)
            val appeared = shown?.appear == 1f
            if (r <= 0f && appeared) {
                publish(0f, 0L)
                last = -1L
                snapshotFlow { if (DebugOptions.freezeCovers.on) 0f else rate() }.first { it > 0f }
                continue
            }
            withFrameNanos { t ->
                if (last >= 0L && shown != null) advance((t - last) / 1_000_000.0 * r)
                last = t
                publish(r, t)
            }
        }
    }

    private fun releaseLater() {
        ReleaseScope.launch {
            delay(ReleaseAfterMs)
            withContext(Dispatchers.Main) {
                if (runs > 0 || released) return@withContext
                released = true
                withContext(NonCancellable + decoding) { frames.release() }
            }
        }
    }

    /** Draws the cover over [size], whole and centred (fitted, never cropped), with [alpha] for the whole of it. */
    fun DrawScope.draw(shown: Shown, alpha: Float, size: Size = this.size) {
        val a = alpha * shown.appear
        if (a <= 0f) return
        val src = IntSize(shown.frame.width, shown.frame.height)
        val scale = minOf(size.width / src.width, size.height / src.height)
        val dw = (src.width * scale).roundToInt().coerceAtLeast(1)
        val dh = (src.height * scale).roundToInt().coerceAtLeast(1)
        val dstOffset = IntOffset(((size.width - dw) / 2f).roundToInt(), ((size.height - dh) / 2f).roundToInt())
        val dst = IntSize(dw, dh)
        drawImage(shown.frame, IntOffset.Zero, src, dstOffset = dstOffset, dstSize = dst, alpha = a, filterQuality = FilterQuality.Medium)
        val next = shown.next
        if (next != null && shown.mix > 0f) {
            drawImage(next, IntOffset.Zero, IntSize(next.width, next.height), dstOffset = dstOffset, dstSize = dst, alpha = a * shown.mix, filterQuality = FilterQuality.Medium)
        }
    }

    private fun slot(seq: Long) = (seq % Slots).toInt()
    private fun endOf(seq: Long) = starts[slot(seq)] + durations[slot(seq)]

    /** The decoded frame the clock is in: the newest whose start it has passed (only the last few are kept, and needed). */
    private fun seqAt(pos: Double, newest: Long): Long {
        var seq = maxOf(shown?.seq ?: 0L, newest - (Slots - 2)).coerceAtMost(newest)
        while (seq < newest && starts[slot(seq + 1)] <= pos) seq++
        return seq
    }

    private fun advance(ms: Double) {
        val newest = decoded
        if (newest < 0L) return
        // Never ahead of what is decoded: held at the end of the newest frame until the next one is ready (and on the last
        // frame of a file that loops a set number of times).
        position = maxOf(position, minOf(position + ms, endOf(newest) - 0.001))
    }

    private fun publish(rate: Float, nanos: Long) {
        val newest = decoded
        if (newest < 0L) return
        val seq = seqAt(position, newest)
        val frame = images[slot(seq)] ?: return
        val frac = ((position - starts[slot(seq)]) / durations[slot(seq)]).toFloat().coerceIn(0f, 1f)
        val mix = if (seq + 1 <= newest) ((frac * (1f - rate)) * 255f).toInt() / 255f else 0f
        if (firstShownAt < 0L && nanos > 0L) firstShownAt = nanos
        // [nanos] is 0 when published without a frame time (held): the fade stays where it was.
        val appear = if (nanos == 0L) shown?.appear ?: 0f else ((nanos - firstShownAt) / (AppearMs * 1_000_000f)).coerceIn(0f, 1f)
        val current = shown
        if (current == null || current.seq != seq || current.mix != mix || current.appear != appear) {
            shown = Shown(seq, frame, if (mix > 0f) images[slot(seq + 1)] else null, mix, appear)
        }
        if (wanted.value < seq + 2) wanted.value = seq + 2
    }

    /** Decodes the next frame into its slot. Runs on the decoding thread only; false when the frames have run out for good. */
    private fun decodeNext(): Boolean {
        if (released) return false
        val seq = decoded + 1
        val frame = runCatching { frames.next(slot(seq)) }.getOrNull()
        if (frame == null) {
            lastSeq = decoded
            return false
        }
        starts[slot(seq)] = if (seq == 0L) 0.0 else endOf(seq - 1)
        durations[slot(seq)] = frame.durationMs.coerceAtLeast(1.0)
        images[slot(seq)] = frame.image
        if (frame.last) lastSeq = seq
        decoded = seq
        return true
    }

    internal companion object {
        const val Slots = 4
        private const val AppearMs = 400f
        private const val ReleaseAfterMs = 3_000L
        private val ReleaseScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
}

/**
 * A page's animated cover, drawn over its still one (put it in the same box): it fades in while [active], back to the still one
 * when not (before the page's back transition, so the cover flies back still), and only plays while it shows. Albums without
 * one draw nothing.
 */
@Composable
fun AnimatedCoverOverlay(songId: Long, albumId: Long, album: String?, artist: String?, active: Boolean, modifier: Modifier = Modifier) {
    if (!animatedCoversAllowed()) return
    val context = LocalContext.current
    val cover by produceState<AnimatedCover?>(null, songId, albumId, album, artist) {
        value = AnimatedCovers.load(context, songId, albumId, album, artist)
    }
    val playing = cover ?: return
    val isActive by rememberUpdatedState(active)
    val mix = remember { Animatable(0f) }
    LaunchedEffect(active) { mix.animateTo(if (active) 1f else 0f, tween(if (active) 400 else 200)) }
    val lifecycleState = LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    LaunchedEffect(playing) {
        playing.run {
            val resumed = lifecycleState.value.isAtLeast(Lifecycle.State.RESUMED)
            if (resumed && (isActive || mix.value > 0f)) 1f else 0f
        }
    }
    Spacer(modifier.drawBehind { playing.shown?.let { with(playing) { draw(it, mix.value) } } })
}
