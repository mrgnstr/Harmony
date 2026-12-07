package com.mrgnstr.harmony.core.playback.haptics

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.annotation.RequiresApi

/** What the vibration follows. */
enum class HapticsMode {
    /** A knock on every beat of the song's tempo analysis (core/tempo), a metronome; none until the song has been analysed. */
    Beat,
    /** The bass hits, as they come (gated, so a held bassline doesn't hum). */
    Bass,
}

/** How the vibration is made. */
enum class HapticsEngine {
    /** Android's HapticGenerator effect on the player's audio session (audio-coupled haptics; few devices have it). */
    System,
    /** Our analysis, played through RichTap with frequency as well as strength (some OEM builds, the 11T among them). */
    RichTap,
    /** Our analysis, played as vibrator amplitude: works on any phone with a vibrator. */
    App;

    fun available(): Boolean = when (this) {
        System -> systemHapticsAvailable()
        RichTap -> Build.VERSION.SDK_INT >= 26 && com.mrgnstr.harmony.core.playback.haptics.RichTap.available
        App -> Build.VERSION.SDK_INT >= 26
    }

    companion object {
        /** [preferred] if this phone has it, else the best one it has. */
        fun resolve(preferred: HapticsEngine?): HapticsEngine =
            preferred?.takeIf { it.available() } ?: entries.first { it.available() || it == App }
    }
}

/** The device can play music as vibration at all (API 26 for amplitude waveforms). */
fun hapticsSupported(context: Context): Boolean =
    Build.VERSION.SDK_INT >= 26 && vibrator(context).hasVibrator()

/** Android's own HapticGenerator works here: the audio HAL has a haptic output and the effect library is loaded. */
fun systemHapticsAvailable(): Boolean =
    Build.VERSION.SDK_INT >= 31 && runCatching { android.media.audiofx.HapticGenerator.isAvailable() }.getOrDefault(false)

internal fun vibrator(context: Context): Vibrator =
    if (Build.VERSION.SDK_INT >= 31) (context.getSystemService(VibratorManager::class.java)).defaultVibrator
    else @Suppress("DEPRECATION") (context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator)

/**
 * Plays [timeline] on the vibrator. Every [POLL_MS] it checks the clock; when what it last sent runs low it sends the next
 * stretch (as far as the analysis reaches, up to [CHUNK_MS]) as one amplitude waveform, which replaces the previous one. A pause,
 * seek or stall cancels it at once.
 */
@RequiresApi(26)
internal class HapticDriver(context: Context, private val timeline: HapticTimeline) {
    private val vibrator = vibrator(context)
    private val amplitudeControl = vibrator.hasAmplitudeControl()
    @Volatile var mode = HapticsMode.Beat
    /** [HapticsEngine.RichTap] or [HapticsEngine.App]. */
    @Volatile var engine = HapticsEngine.App
    @Volatile var intensity = 1f
    /** Bass mode: how much of the rumble comes through (see [HapticAnalyzer.rumbleLevel]); each engine has its own setting. */
    @Volatile var definition = HapticAnalyzer.DEFAULT_DEFINITION
    /** How much later than the sink's clock the sound is heard: Bluetooth headphones buffer more than they report. */
    @Volatile var delayMs = 0
    private var thread: Thread? = null

    /** Real time (nanos) until which the last waveform has content, and the generation it was made for. */
    private var sentUntil = 0L
    private var sentGeneration = -1
    private var vibrating = false
    /** The heard position (µs) and real time (nanos) the last waveform was built from, and the speed then. */
    private var anchorUs = 0L
    private var anchorNanos = 0L
    private var anchorSpeed = 1f
    /** The clock at the last tick (µs, [Long.MIN_VALUE] after a stop) and when (nanos), and when it last stepped. */
    private var lastTickUs = Long.MIN_VALUE
    private var lastTickNanos = 0L
    private var lastStepNanos = 0L

    val running: Boolean get() = thread != null

    fun start() {
        if (thread != null) return
        timeline.active = true
        thread = Thread({ loop() }, "HapticDriver").apply { priority = Thread.MAX_PRIORITY; isDaemon = true; start() }
    }

    fun stop() {
        timeline.active = false
        thread?.interrupt()
        thread = null
    }

    private fun loop() {
        try {
            while (!Thread.currentThread().isInterrupted) {
                tick()
                Thread.sleep(POLL_MS)
            }
        } catch (_: InterruptedException) {
        } finally {
            RichTap.stop()
            vibrator.cancel()
        }
    }

    private fun silence() {
        if (vibrating) { RichTap.stop(); vibrator.cancel(); vibrating = false }
        sentUntil = 0L
        nextBeatsUs = Long.MIN_VALUE
    }

    /** Beat mode on RichTap: where the last pattern's beats ended (timeline µs), so the next one carries on from there. */
    private var nextBeatsUs = Long.MIN_VALUE

    private fun tick() {
        val nanos = System.nanoTime()
        val now = if (timeline.playing) timeline.nowUs(nanos) else null
        if (now == null) { silence(); lastTickUs = Long.MIN_VALUE; return }
        val generation = timeline.generation
        if (generation != sentGeneration) { silence(); sentGeneration = generation }
        val steady = clockSettled(now, nanos)
        // What was sent was laid out on the clock as it was then. If the clock has since moved away from where it should be
        // (Android corrects it now and then), the rest of that waveform is off by as much, for up to 2.4 s on RichTap: send it
        // again from the clock as it is now. After a start, pause or seek the clock settles for a moment, barely moving: then
        // wait for it to run before sending anything (resending each time it was 25 ms off made 4-9 felt taps on RichTap),
        // except that a big jump stops what is playing at once.
        if (sentUntil != 0L) {
            val off = now - (anchorUs + ((nanos - anchorNanos) / 1000 * anchorSpeed).toLong())
            if (kotlin.math.abs(off) > (if (steady) RESYNC_US else JUMP_US)) {
                android.util.Log.d("Haptics", "clock moved ${off / 1000} ms from the waveform's: ${if (steady) "resending" else "stopped until it runs"}")
                silence()
            }
        }
        if (!steady && sentUntil == 0L) return
        // RichTap: let each pattern play out (cutting one off mid-buzz is felt as a tap) and send the next as it ends.
        val refillMs = if (engine == HapticsEngine.RichTap) POLL_MS else REFILL_MS
        if (sentUntil - nanos > refillMs * 1_000_000L) return

        val speed = timeline.speed.coerceAtLeast(0.1f)
        // The motor takes a moment to spin up: aim each step a little early. A late output (Bluetooth) means looking further back.
        val startUs = now + ((LEAD_MS - delayMs) * 1000 * speed).toLong()
        val maxSteps = (if (engine == HapticsEngine.RichTap) RICHTAP_CHUNK_MS else CHUNK_MS) / STEP_MS.toInt()
        if (engine == HapticsEngine.RichTap && mode == HapticsMode.Beat) {
            // The song's beats are all known: no need to wait for the sink's audio (it comes in uneven bursts, ~0.9 s ahead on
            // the 11T, and waiting on it sent patterns hundreds of ms late, losing the beats between). Each pattern carries on
            // where the last one's beats ended, a beat up to [LATE_MS] overdue knocking at once; after a stall, from now.
            val from = nextBeatsUs.takeIf { it != Long.MIN_VALUE && startUs - it <= LATE_MS * 1000 * speed } ?: startUs
            val (he, covered) = RichTapPatterns.build(timeline, startUs, maxSteps, speed, mode, intensity, definition, beatsFromUs = minOf(from, startUs))
            if (he == null) silence() else vibrating = RichTap.play(he)
            sentUntil = nanos + covered * STEP_MS * 1_000_000L
            nextBeatsUs = startUs + (covered * STEP_MS * 1000 * speed).toLong()
            anchor(now, nanos, speed)
            return
        }
        val end = timeline.endUs() ?: run { silence(); return }
        val steps = (((end - startUs) / speed / 1000 / STEP_MS).toInt()).coerceAtMost(maxSteps)
        if (steps < 2) return
        if (engine == HapticsEngine.RichTap) {
            val (he, covered) = RichTapPatterns.build(timeline, startUs, steps, speed, mode, intensity, definition)
            if (he == null) silence() else vibrating = RichTap.play(he)
            sentUntil = nanos + covered * STEP_MS * 1_000_000L
            anchor(now, nanos, speed)
            return
        }
        val stepUs = STEP_MS * 1000 * speed
        val bass = if (mode == HapticsMode.Bass) timeline.rumbleLevels(startUs, steps, stepUs, definition) else null
        val amps = IntArray(steps) { i -> amplitude(bass?.get(i) ?: beatLevel(startUs + (i * stepUs).toLong())) }
        if (amps.all { it == 0 }) {
            silence()
        } else {
            vibrate(VibrationEffect.createWaveform(LongArray(steps) { STEP_MS }, amps, -1))
            vibrating = true
        }
        sentUntil = nanos + steps * STEP_MS * 1_000_000L
        anchor(now, nanos, speed)
    }

    private fun anchor(now: Long, nanos: Long, speed: Float) { anchorUs = now; anchorNanos = nanos; anchorSpeed = speed }

    /**
     * Whether the clock has run smoothly (no step over [STEP_US] from where the last tick put it) for [SETTLED_MS]. After a
     * start, pause or seek it first barely moves, then Media3 catches it up in ~27 ms steps every ~270 ms for 1-2 s: each step
     * was a resend (a felt tap, sometimes a lost knock), and a rate check over 150 ms missed the steps.
     */
    private fun clockSettled(now: Long, nanos: Long): Boolean {
        if (lastTickUs == Long.MIN_VALUE) lastStepNanos = nanos
        else {
            val expected = lastTickUs + ((nanos - lastTickNanos) / 1000 * timeline.speed).toLong()
            if (kotlin.math.abs(now - expected) > STEP_US) {
                if (nanos - lastStepNanos >= SETTLED_MS * 1_000_000L) android.util.Log.d("Haptics", "clock stepped ${(now - expected) / 1000} ms: waiting for it to settle")
                lastStepNanos = nanos
            }
        }
        lastTickUs = now; lastTickNanos = nanos
        return nanos - lastStepNanos >= SETTLED_MS * 1_000_000L
    }

    /** Beat mode on the amplitude engine: full for the first 40 ms of a beat, then falling off (a knock rather than a buzz). */
    private fun beatLevel(timeUs: Long): Float = timeline.recentBeat(timeUs, BEAT_US)?.let { (strength, age) ->
        strength * if (age < 40_000) 1f else (1f - (age - 40_000) / (BEAT_US - 40_000f))
    } ?: 0f

    private fun amplitude(level: Float): Int {
        val v = (level * intensity).coerceIn(0f, 1f)
        if (!amplitudeControl) return if (v > 0.45f) 255 else 0
        // Below ~20% most motors barely move: lift the bottom of the range, and leave the faintest levels off so they don't buzz.
        return if (v < 0.1f) 0 else (50 + v * 205).toInt().coerceAtMost(255)
    }

    private fun vibrate(effect: VibrationEffect) {
        if (Build.VERSION.SDK_INT >= 33) {
            vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_MEDIA))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
        }
    }

    companion object {
        private const val POLL_MS = 15L
        const val STEP_MS = 10L
        private const val CHUNK_MS = 400
        private const val REFILL_MS = 120L
        private const val LEAD_MS = 20L
        /** A clock this far from where the last waveform expected it means the waveform is out of sync (felt from ~20 ms). */
        private const val RESYNC_US = 25_000L
        /** While the clock settles, only a jump this big stops what is playing. */
        private const val JUMP_US = 150_000L
        /** A clock this far from its own extrapolation between two ticks has stepped. */
        private const val STEP_US = 8_000L
        /** How long the clock must run without a step before anything is sent after it settles. */
        private const val SETTLED_MS = 700L
        /** A beat this overdue when its pattern goes out still knocks (at once); later ones are dropped. */
        private const val LATE_MS = 60L
        private const val BEAT_US = 100_000L
        const val MIN_LEVEL = 0.08f
        /** RichTap patterns play out in full, so they can be longer; the analysis rarely reaches further anyway. */
        private const val RICHTAP_CHUNK_MS = 2400
        const val FADE_MS = 20
    }
}
