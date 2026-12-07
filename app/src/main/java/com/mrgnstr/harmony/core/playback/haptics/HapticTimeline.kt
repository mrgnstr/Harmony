package com.mrgnstr.harmony.core.playback.haptics

/**
 * The haptic frames of the audio the sink has been handed (it runs a few hundred ms ahead of what is heard), keyed by
 * presentation time, and the sink's clock in the same time base. [HapticTapSink] writes both on the playback thread;
 * [HapticDriver] reads them on its own.
 */
internal class HapticTimeline {
    private val times = LongArray(CAPACITY)
    private val pitch = FloatArray(CAPACITY)
    private val rumbleDb = FloatArray(CAPACITY)
    private var head = 0  // next slot
    private var size = 0

    /** Analysis runs only while this is on. */
    @Volatile var active = false
    @Volatile var playing = false
    @Volatile var speed = 1f
    /** Bumped on every flush (seek, new item after a discontinuity), so the driver drops what it already sent. */
    @Volatile var generation = 0; private set

    private var clockUs = Long.MIN_VALUE
    private var clockNanos = 0L

    @Synchronized fun add(timeUs: Long, rumbleDecibels: Float, pitchHz: Float) {
        // Times only go forward between flushes: drop a frame that doesn't (wiping everything here made the driver go quiet).
        if (size > 0 && timeUs <= times[(head - 1 + CAPACITY) % CAPACITY]) return
        times[head] = timeUs; pitch[head] = pitchHz; rumbleDb[head] = rumbleDecibels
        head = (head + 1) % CAPACITY
        if (size < CAPACITY) size++
    }

    @Synchronized fun clear() { size = 0; clockUs = Long.MIN_VALUE; generation++ }

    @Synchronized fun setClock(positionUs: Long, nanos: Long) { clockUs = positionUs; clockNanos = nanos }

    /** The position being heard now, extrapolated from the sink's last report; null when it has not reported lately (stalled). */
    @Synchronized fun nowUs(nanos: Long): Long? {
        if (clockUs == Long.MIN_VALUE || nanos - clockNanos > 250_000_000L) return null
        return clockUs + ((nanos - clockNanos) / 1000 * speed).toLong()
    }

    /** The newest analysed time, or null. */
    @Synchronized fun endUs(): Long? = if (size == 0) null else times[(head - 1 + CAPACITY) % CAPACITY] + HapticAnalyzer.FRAME_US

    /** Index (0 = oldest) of the frame containing [timeUs], or -1. Caller holds the lock. */
    private fun find(timeUs: Long): Int {
        var lo = 0; var hi = size - 1; var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (times[slot(mid)] <= timeUs) { found = mid; lo = mid + 1 } else hi = mid - 1
        }
        if (found < 0 || timeUs - times[slot(found)] >= HapticAnalyzer.FRAME_US * 2) return -1
        return found
    }

    private fun slot(i: Int) = (head - size + i + CAPACITY) % CAPACITY

    /** The raw rumble level at [timeUs], in dB against the song's reference. */
    @Synchronized fun rumbleDbAt(timeUs: Long): Float = find(timeUs).let { if (it < 0) HapticAnalyzer.SILENT_DB else rumbleDb[slot(it)] }

    /**
     * Bass mode's level for [steps] steps of [stepUs] from [startUs], 0-1: the rumble with a release of 200 ms (Definition 0)
     * down to 80 ms (1), then shaped by [definition] ([HapticAnalyzer.rumbleLevel]). The release runs from 0.5 s before, so a
     * stretch continues where the last one sent left off.
     */
    fun rumbleLevels(startUs: Long, steps: Int, stepUs: Float, definition: Float): FloatArray {
        val dropPerFrame = 8.686f * (HapticAnalyzer.FRAME_US / 1000f) / (200f - 120f * definition)  // dB per frame, exponential
        val out = FloatArray(steps)
        var env = HapticAnalyzer.SILENT_DB
        var t = startUs - 500_000L
        var next = 0
        while (next < steps) {
            env = maxOf(rumbleDbAt(t), env - dropPerFrame)
            while (next < steps && startUs + (next * stepUs).toLong() <= t) out[next++] = HapticAnalyzer.rumbleLevel(env, definition)
            t += HapticAnalyzer.FRAME_US
        }
        return out
    }

    @Synchronized fun pitchAt(timeUs: Long): Float = find(timeUs).let { if (it < 0) 0f else pitch[slot(it)] }

    data class Beat(val timeUs: Long, val strength: Float, val sharpness: Float)

    /** The playing song's beats from its tempo analysis (core/tempo), in ms into the song. */
    class SongBeats(val songId: Long, val beatsMs: IntArray)

    /**
     * Beat mode knocks on these, every one alike (a metronome), once [songOffsetUs] is known; with none (the song is still
     * being analysed, or is a radio stream) it doesn't knock. The analysis saw the whole song, so they are on the beat from the
     * first second and follow its tempo changes. Set by PlaybackService.
     */
    @Volatile var songBeats: SongBeats? = null
    /** This timeline's time minus the song's position (µs); [Long.MIN_VALUE] while not known. */
    @Volatile var songOffsetUs: Long = Long.MIN_VALUE

    /**
     * Where recent songs start on this timeline: the sink's stream offsets. The renderer's time runs on across songs and a
     * song's sample at position p has presentation time p + its offset, so the offset is exactly its [songOffsetUs].
     */
    private val songStarts = LongArray(8)
    private var songStartCount = 0

    @Synchronized fun addSongStart(offsetUs: Long) {
        if (songStartCount > 0 && songStarts[(songStartCount - 1) % songStarts.size] == offsetUs) return
        songStarts[songStartCount % songStarts.size] = offsetUs
        songStartCount++
    }

    /**
     * The recorded song start nearest [estimateUs] (the sink's clock less the player's position: right to ~200 ms, while songs
     * start minutes apart), or null if none is within a second of it.
     */
    @Synchronized fun songStartNear(estimateUs: Long): Long? {
        var best: Long? = null
        for (i in 0 until minOf(songStartCount, songStarts.size)) {
            val s = songStarts[i]
            if (kotlin.math.abs(s - estimateUs) <= 1_000_000L && (best == null || kotlin.math.abs(s - estimateUs) < kotlin.math.abs(best - estimateUs))) best = s
        }
        return best
    }

    /** The song's beats in [fromUs, toUs) as timeline times (none while there are none to use). */
    private fun songBeatTimes(fromUs: Long, toUs: Long): List<Long> {
        val beats = songBeats?.beatsMs ?: return emptyList()
        val offset = songOffsetUs.takeIf { it != Long.MIN_VALUE } ?: return emptyList()
        val out = ArrayList<Long>()
        var i = java.util.Arrays.binarySearch(beats, ((fromUs - offset) / 1000).toInt()).let { if (it < 0) -it - 1 else it }
        while (i < beats.size) {
            val t = beats[i] * 1000L + offset
            if (t >= toUs) break
            if (t >= fromUs) out += t
            i++
        }
        return out
    }

    /** Beats starting in [fromUs, toUs). */
    fun beats(fromUs: Long, toUs: Long): List<Beat> =
        songBeatTimes(fromUs, toUs).map { t -> Beat(t, HapticAnalyzer.BEAT_STRENGTH, HapticAnalyzer.BEAT_SHARPNESS) }

    /** The latest beat that started within [windowUs] before [timeUs], with the time since it, as (strength, ageUs). */
    fun recentBeat(timeUs: Long, windowUs: Long): Pair<Float, Long>? =
        songBeatTimes(timeUs - windowUs, timeUs + 1).lastOrNull()?.let { HapticAnalyzer.BEAT_STRENGTH to timeUs - it }

    companion object {
        /** 5 s of frames: far more than the sink ever runs ahead. */
        private const val CAPACITY = 1024
    }
}
