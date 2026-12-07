package com.mrgnstr.harmony.core.playback.haptics

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Turns the decoded audio into Bass mode's haptic frames, one per [FRAME_US], on the playback thread.
 *
 * - [rumbleDb]: the bass band's (35-130 Hz) level in dB against the song's reference ([referenceDb]), with no release; both
 *   engines' Bass mode shapes it at playback time (see [rumbleLevel]). (Android's HapticGenerator is not ported: its output is a
 *   150 Hz waveform meant to drive the motor as audio; as an envelope it is a constant buzz.)
 * - [pitchHz]: the bass note, which RichTap plays as the motor's frequency.
 *
 * Beat mode's beats are not found here: they come from the song's tempo analysis (core/tempo, see HapticTimeline.songBeats).
 * A live beat tracker used to cover songs without one; it could not tell the beat from a strong off-beat for sure and jumped
 * between them (bad guy), so Beat mode now waits the second or few the analysis takes.
 */
internal class HapticAnalyzer(val sampleRate: Int) {
    private val sr = sampleRate.toFloat()
    private val bassHp = Biquad.hpf2(35f, sr)
    private val bassLp = Biquad.lpf2(130f, sr)

    val frameSamples = max(1, (sampleRate * FRAME_US / 1_000_000L).toInt())
    private var n = 0
    private var bassSq = 0f
    private var frame = 0L  // frames since reset

    /** Bass power averaged over ~30 ms (HapticGenerator's 5 Hz envelope): what is felt. */
    private var levelMs = 0f
    /** Bass power averaged over a few seconds: how bassy this part of the song is. */
    private var sectionMs = 0f
    /**
     * The song's reference bass level in dB: its bassiest sections so far. Rises quickly to a louder section and falls only
     * slowly, so a calm part reads as quieter than the song's drops instead of being turned up to match them (the old reference,
     * the peak of the last few seconds, did that, and cut the bass between kicks in the loud parts). Starts from a typical
     * level for each song ([newSong]), as the analysis only runs ~2 s ahead of what is heard.
     */
    var referenceDb = REFERENCE_PRIOR_DB; private set
    // Bass pitch from zero crossings of the band over the last 8 frames (40 ms: a 30 Hz note still crosses twice).
    private val crossings = IntArray(8)
    private var crossingsNow = 0
    private var lastB = 0f

    /**
     * The bass level in dB against [referenceDb] ([SILENT_DB] when there is none; above 0 in a part louder than the reference),
     * with no release: the release and the shaping into 0-1 ([rumbleLevel]) happen at playback time, so Definition acts at once.
     */
    var rumbleDb = SILENT_DB; private set
    /** The bass note's frequency in Hz, 0 when there is none. */
    var pitchHz = 0f; private set

    /** Feeds one mono sample; true when it completed a frame. */
    fun push(x: Float): Boolean {
        val b = bassLp.process(bassHp.process(x))
        if ((b >= 0f) != (lastB >= 0f)) crossingsNow++
        lastB = b
        bassSq += b * b
        if (++n < frameSamples) return false

        val ms = bassSq / n
        levelMs += (ms - levelMs) * LEVEL_K
        sectionMs += (ms - sectionMs) * SECTION_K
        val sectionDb = 10f * kotlin.math.log10(sectionMs + 1e-12f)
        referenceDb = if (sectionDb > referenceDb) referenceDb + (sectionDb - referenceDb) * RISE_K
        else max(sectionDb, referenceDb - FALL_DB_PER_FRAME).coerceAtLeast(REFERENCE_FLOOR_DB).coerceAtMost(referenceDb)
        // In dB, so the bass between the kicks still rumbles (on a linear scale it sat near zero and only the kicks came through).
        rumbleDb = if (levelMs < SILENT_MS) SILENT_DB else 10f * kotlin.math.log10(levelMs) - referenceDb - HEADROOM_DB
        val slot8 = (frame % 8).toInt()
        crossings[slot8] = crossingsNow; crossingsNow = 0
        pitchHz = if (rumbleDb > SILENT_DB) crossings.sum() / 2f / (8 * FRAME_US / 1_000_000f) else 0f
        frame++
        n = 0; bassSq = 0f
        return true
    }

    /** A new song starts: its bass is measured against a typical level until its own sections set the reference. */
    fun newSong() {
        referenceDb = REFERENCE_PRIOR_DB
        sectionMs = 0f
    }

    /** After a seek: the audio jumps, so the filters and the level start again (the song's reference is kept). */
    fun reset() {
        bassHp.clear(); bassLp.clear()
        n = 0; bassSq = 0f; levelMs = 0f
        crossings.fill(0); crossingsNow = 0
        frame = 0L
    }

    companion object {
        const val FRAME_US = 5_000L
        const val SILENT_DB = -100f
        /** The Definition setting's defaults, tuned by feel on the 11T: RichTap 24 dB / 1.5 / 155 ms; amplitude close to its old
         * "hits" level (narrow, steep, short). */
        const val DEFAULT_DEFINITION = 0.375f
        const val DEFAULT_AMPLITUDE_DEFINITION = 1f

        /**
         * The rumble at [db] (against the song's reference) as 0-1. [definition] 0-1 narrows the range that counts (30 to 14 dB: quieter
         * bass drops out) and steepens the curve (1 to 2.5: the swells stand out from what is between them) together.
         */
        fun rumbleLevel(db: Float, definition: Float): Float {
            if (db <= SILENT_DB) return 0f
            val range = 30f - 16f * definition
            return (1f + db / range).coerceIn(0f, 1f).pow(1f + 1.5f * definition)
        }
        private val LEVEL_K = 1f - exp(-FRAME_US / 30_000f)
        private val SECTION_K = 1f - exp(-FRAME_US / 3_000_000f)
        /** The reference catches up with a louder section in ~2 s... */
        private val RISE_K = 1f - exp(-FRAME_US / 2_000_000f)
        /** ...and lets go of it at this rate, so it holds for a song (a calm minute drifts up only a little). */
        private const val FALL_DB_PER_FRAME = 0.1f * FRAME_US / 1_000_000f
        /** A typical bassy section's level (bass power in dB), where each song's reference starts. */
        const val REFERENCE_PRIOR_DB = -13f
        private const val REFERENCE_FLOOR_DB = -60f
        /** How far above the reference full strength is: the reference is an average, and the hits stand above it. */
        const val HEADROOM_DB = 6f
        private const val SILENT_MS = 0.002f * 0.002f
        /** Every beat's knock in Beat mode (before the Strength setting): leaves room for Strength above 100%. */
        const val BEAT_STRENGTH = 0.8f
        /** One knock for every beat: on RichTap, a mid frequency (0 dull, 1 sharp). */
        const val BEAT_SHARPNESS = 0.3f
    }
}

/** audio_utils' BiquadFilter: y = b0 x + b1 x1 + b2 x2 - a1 y1 - a2 y2, with HapticGenerator's coefficient builders. */
internal class Biquad(private val b0: Float, private val b1: Float, private val b2: Float, private val a1: Float, private val a2: Float) {
    private var x1 = 0f; private var x2 = 0f; private var y1 = 0f; private var y2 = 0f

    fun process(x: Float): Float {
        var y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        if (abs(y) < 1e-25f) y = 0f  // no denormals
        x2 = x1; x1 = x; y2 = y1; y1 = y
        return y
    }

    fun clear() { x1 = 0f; x2 = 0f; y1 = 0f; y2 = 0f }

    companion object {
        private fun realPole(corner: Float, sr: Float) = exp(-2.0 * PI * corner / sr).toFloat()

        /** Two first-order sections (b0 b1 0 a1 0) as one biquad. */
        private fun cascade(b0: Float, b1: Float, a1: Float) = Biquad(b0 * b0, 2 * b0 * b1, b1 * b1, 2 * a1, a1 * a1)

        fun lpf2(corner: Float, sr: Float): Biquad {
            val p = realPole(corner, sr); val b = 0.5f * (1 - p)
            return cascade(b, b, -p)
        }

        fun hpf2(corner: Float, sr: Float): Biquad {
            val p = realPole(corner, sr); val b = 0.5f * (1 + p)
            return cascade(b, -b, -p)
        }
    }
}
