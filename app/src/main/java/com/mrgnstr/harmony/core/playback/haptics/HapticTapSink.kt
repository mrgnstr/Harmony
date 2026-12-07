package com.mrgnstr.harmony.core.playback.haptics

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import com.mrgnstr.harmony.core.tempo.BeatThisInput
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Listens in on the decoded PCM on its way into the real sink: fills [timeline] with haptic frames (while haptics are on), and
 * builds each song's Beat This! spectrogram ([BeatThisInput]) for its beats, handed to [onSongHeard] when the song's audio has all passed (on the
 * playback thread, ~2 s before the song ends audibly; a song that was seeked in or started part way is never handed over). The presentation times
 * the renderer passes here and the sink's own position are in the same (media) time base, speed changes included, so the driver
 * can line the vibration up with what is heard without knowing how far ahead the sink is buffered.
 */
@OptIn(UnstableApi::class)
internal class HapticTapSink(
    sink: AudioSink,
    private val timeline: HapticTimeline,
    private val onSongHeard: (BeatThisInput) -> Unit,
) : ForwardingAudioSink(sink) {
    private var analyzer: HapticAnalyzer? = null
    private var encoding = C.ENCODING_INVALID
    private var channels = 0
    private var lastBuffer: ByteBuffer? = null
    private var lastPts = C.TIME_UNSET
    private var sampleRate = 0
    /** The current song's spectrogram, from its first sample; null when it is not being heard from the start. */
    private var envelope: BeatThisInput? = null
    /** False after a seek or reset, until the next song starts. */
    private var hearing = true

    override fun configure(config: AudioSink.AudioSinkConfig) {
        val f = config.format
        val pcm = f.sampleMimeType == MimeTypes.AUDIO_RAW && f.pcmEncoding in SUPPORTED && f.channelCount > 0 && f.sampleRate > 0
        encoding = if (pcm) f.pcmEncoding else C.ENCODING_INVALID
        channels = f.channelCount
        // A new rate only comes with a new song, and this may run before its offset arrives: the last song is over.
        if (f.sampleRate != sampleRate) songEnded()
        sampleRate = f.sampleRate
        analyzer = if (pcm) analyzer?.takeIf { it.sampleRate == f.sampleRate } ?: HapticAnalyzer(f.sampleRate) else null
        super.configure(config)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        // A buffer the sink could not take in full comes back unchanged (same object, same time): analyse it only once.
        if (encoding != C.ENCODING_INVALID && !(buffer === lastBuffer && presentationTimeUs == lastPts)) analyze(buffer, presentationTimeUs)
        lastBuffer = buffer; lastPts = presentationTimeUs
        val handled = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        if (handled) lastBuffer = null
        return handled
    }

    private fun analyze(buffer: ByteBuffer, ptsUs: Long) {
        val a = analyzer?.takeIf { timeline.active }
        val env = if (hearing) envelope ?: BeatThisInput(sampleRate).also { envelope = it } else null
        if (a == null && env == null) return
        val b = buffer.duplicate().order(ByteOrder.nativeOrder())
        val bytes = when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
            else -> return
        }
        val frameBytes = bytes * channels
        var i = 0L
        val sr = sampleRate
        while (b.remaining() >= frameBytes) {
            var sum = 0f
            repeat(channels) {
                sum += when (encoding) {
                    C.ENCODING_PCM_16BIT -> b.short / 32768f
                    C.ENCODING_PCM_FLOAT -> b.float
                    C.ENCODING_PCM_32BIT -> b.int / 2147483648f
                    else -> ((b.get().toInt() and 0xff) or ((b.get().toInt() and 0xff) shl 8) or (b.get().toInt() shl 16)) / 8388608f
                }
            }
            val mono = sum / channels
            env?.push(mono)
            if (a != null && a.push(mono)) {
                // The frame that just ended started frameSamples - 1 samples before this one.
                val startUs = ptsUs + (i - a.frameSamples + 1) * 1_000_000L / sr
                timeline.add(startUs, a.rumbleDb, a.pitchHz)
            }
            i++
        }
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val p = super.getCurrentPositionUs(sourceEnded)
        if (p != AudioSink.CURRENT_POSITION_NOT_SET) timeline.setClock(p, System.nanoTime())
        return p
    }

    override fun play() { super.play(); timeline.playing = true }
    override fun pause() { super.pause(); timeline.playing = false }

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        super.setPlaybackParameters(playbackParameters)
        timeline.speed = playbackParameters.speed
    }

    /**
     * The renderer sets a new offset when the next item's audio starts arriving (gapless included), so this marks a new song at
     * the analysis's own position. A seek within the song keeps the offset, and its reference with it.
     */
    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        super.setOutputStreamOffsetUs(outputStreamOffsetUs)
        timeline.addSongStart(outputStreamOffsetUs)
        if (outputStreamOffsetUs != streamOffsetUs) {
            streamOffsetUs = outputStreamOffsetUs
            analyzer?.newSong()
            songEnded()
            hearing = true
        }
    }
    private var streamOffsetUs = C.TIME_UNSET

    override fun playToEndOfStream() {
        super.playToEndOfStream()
        songEnded()
        hearing = false
    }

    /** The current song's audio has all come through: hand its spectrogram over (once). */
    private fun songEnded() {
        envelope?.takeIf { hearing }?.let(onSongHeard)
        envelope = null
    }

    // A seek: the rest of this song isn't heard from the start, if any of it was heard (a song's start comes with a flush
    // too, right after its offset, which leaves it heard from wherever playback starts). The offset is forgotten, so that a new
    // queue whose first song reuses it still counts as a new song.
    override fun flush() {
        super.flush()
        timeline.clear(); analyzer?.reset(); lastBuffer = null
        if ((envelope?.samples ?: 0L) > 0L) hearing = false
        envelope = null; streamOffsetUs = C.TIME_UNSET
    }

    override fun reset() {
        super.reset()
        timeline.playing = false
        timeline.clear(); analyzer?.reset(); lastBuffer = null
        envelope = null; hearing = false; streamOffsetUs = C.TIME_UNSET
    }

    private companion object {
        val SUPPORTED = setOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT)
    }
}
