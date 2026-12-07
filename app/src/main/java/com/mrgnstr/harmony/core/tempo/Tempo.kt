package com.mrgnstr.harmony.core.tempo

import kotlin.math.abs
import kotlin.math.roundToInt

/** A stretch of a song at one tempo, from [startMs] (the first section starts at 0). */
data class TempoSection(val startMs: Int, val bpm: Float)

/**
 * A song's tempo and beats. [beatsMs] is every beat as found: it follows the tempo through the song, changes included.
 * [sections] are the stretches at one tempo (one for a steady song; a gradual speed-up comes out as a few); [bpm] is the
 * longest one's, the tempo to sort or filter by. [bpm] 0 means the song was analysed and has no beat to speak of.
 */
class Tempo(val bpm: Float, val confidence: Float, val beatsMs: IntArray, val sections: List<TempoSection> = emptyList()) {
    val firstBeatMs: Int get() = beatsMs.firstOrNull() ?: 0

    /** The tempo at [ms] into the song. */
    fun bpmAt(ms: Int): Float = sections.lastOrNull { it.startMs <= ms }?.bpm ?: bpm

    /** Steady enough to keep time with: a beat, and at least half the gaps between beats even. */
    val isSteady: Boolean get() = bpm > 0f && confidence >= 0.5f

    /**
     * For an animation keeping time with the song: how many beats one of its cycles spans (½, 1, 2 or 4), the one closest to
     * [cycleMs], its untimed pace, so a fast song doesn't make it frantic nor a slow one sluggish. From the main tempo, so it
     * stays put through the song.
     */
    fun beatsPerCycle(cycleMs: Float): Float =
        listOf(0.5f, 1f, 2f, 4f).minBy { abs(kotlin.math.ln(60_000f / bpm * it / cycleMs)) }

    override fun toString() = "Tempo(%.1f BPM, confidence %.2f, %d beats from %d ms%s)".format(
        bpm, confidence, beatsMs.size, firstBeatMs,
        if (sections.size > 1) ", sections " + sections.joinToString { "%.1fs:%.1f".format(it.startMs / 1000f, it.bpm) } else "",
    )

    companion object {
        val NONE = Tempo(0f, 0f, IntArray(0))
    }
}

/**
 * Turns Beat This!'s beats into a [Tempo]. The beats are kept as the model placed them (they sound steady by ear), except for
 * its known slips, each corrected only where it can't be the music:
 * - [fixChunkOctaves]: the model sees a song 30 s at a time and each window picks its own level, so a whole window can come out
 *   at double or half the tempo of its neighbours (I Know Places: 158 then 79 BPM at 30 s). A real change to exactly double or
 *   half that starts and ends on those windows' edges is the only music it would touch;
 * - [removeSplits]: a stray beat halving one beat (never music);
 * - [fixHalfBeats]: a stretch half a beat out of phase that comes back, at one tempo throughout (Scheiße's intro, on its
 *   off-beats). A tempo change has different tempos either side; an odd bar (7/8) shifts the beat once, without coming back;
 * - [fillGaps]: a skipped beat or two (Happier Than Ever's quiet acoustic start).
 * Tempo sections and the BPM come from the gaps between beats.
 */
object BeatGrid {
    /** Bumped when the analysis changes enough that stored results should be redone (they count as missing until then). */
    const val VERSION = 5

    /** Gaps around a beat that its local period is the median of. */
    private const val NEIGHBOURS = 8
    /** A gap within this of 2 or 3 local periods is that many beats with the middle ones missing. */
    private const val FILL_TOLERANCE = 0.12f
    /** Local tempos within this ratio are one section. */
    private const val SECTION_TOLERANCE = 0.04f
    /** A shorter stretch at another tempo (a fill, a break) joins its neighbour. */
    private const val MIN_SECTION_MS = 8_000
    /** Sections whose tempos are this close are merged. */
    private const val SAME_TEMPO = 0.02f
    /** A gap within this of the local period counts as steady, for [Tempo.confidence]. */
    private const val STEADY = 0.1f

    /** [beatFrames]: beat times in Beat This!'s frames (50 a second). */
    fun tempo(beatFrames: FloatArray): Tempo {
        val found = FloatArray(beatFrames.size) { beatFrames[it] * 1000f / BeatThisInput.FPS }
        if (found.size < 4) return Tempo(0f, 0f, IntArray(found.size) { found[it].roundToInt() })
        val beats = fillGaps(fixHalfBeats(removeSplits(fixChunkOctaves(found))))
        val gaps = FloatArray(beats.size - 1) { beats[it + 1] - beats[it] }
        val local = localPeriods(gaps)
        val steady = gaps.indices.count { abs(gaps[it] / local[it] - 1f) <= STEADY }.toFloat() / gaps.size
        val sections = sections(beats, gaps, local)
        val longest = sections.maxBy { it.second }
        return Tempo(longest.first.bpm, steady, IntArray(beats.size) { beats[it].roundToInt() }.distinct().toIntArray(), sections.map { it.first })
    }

    /** Each gap's local period: the median of the gaps around it. */
    private fun localPeriods(gaps: FloatArray): FloatArray = FloatArray(gaps.size) { i ->
        val from = maxOf(0, i - NEIGHBOURS); val to = minOf(gaps.size, i + NEIGHBOURS + 1)
        median(gaps, from, to)
    }

    /** Beat This!'s window: each 30 s stretch the model decided on its own (BeatThis.Frames keeps 1488 frames of each chunk). */
    private const val WINDOW_MS = (BeatThis.Frames.CHUNK - 2 * BeatThis.Frames.BORDER) * 1000f / BeatThisInput.FPS

    internal fun fixChunkOctaves(b: FloatArray): FloatArray {
        val windows = (b.last() / WINDOW_MS).toInt() + 1
        // Each window's period: the median gap between beats inside it, if it holds one level (80% of its gaps within 10%).
        val period = FloatArray(windows) { Float.NaN }
        for (w in 0 until windows) {
            val gaps = (0 until b.size - 1).filter { (b[it] / WINDOW_MS).toInt() == w && (b[it + 1] / WINDOW_MS).toInt() == w }
                .map { b[it + 1] - b[it] }.toFloatArray()
            if (gaps.size < 8) continue
            val m = median(gaps, 0, gaps.size)
            if (gaps.count { abs(it / m - 1f) <= 0.1f } >= gaps.size * 0.8f) period[w] = m
        }
        // The song's level: the period most windows share (within 8%).
        val known = period.filter { !it.isNaN() }
        if (known.size < 2) return b
        val main = known.maxBy { p -> known.count { abs(it / p - 1f) <= 0.08f } }.let { p -> known.filter { abs(it / p - 1f) <= 0.08f } }
            .let { median(it.toFloatArray(), 0, it.size) }
        fun level(w: Int) = if (w !in 0 until windows || period[w].isNaN()) Float.NaN else period[w] / main
        val out = b.toMutableList()
        for (w in 0 until windows) {
            val r = level(w)
            // Only a window at double or half whose neighbour is at the song's level.
            if (!(abs(r - 2f) <= 0.2f || abs(r - 0.5f) <= 0.05f)) continue
            if (!(abs(level(w - 1) - 1f) <= 0.08f || abs(level(w + 1) - 1f) <= 0.08f)) continue
            val inside = out.indices.filter { (out[it] / WINDOW_MS).toInt() == w }
            if (inside.isEmpty()) continue
            if (r > 1f) {
                // Half as many beats: the one between each pair (and across the window's edges).
                val add = ArrayList<Float>()
                for (i in maxOf(0, inside.first() - 1)..minOf(out.size - 2, inside.last())) {
                    val g = out[i + 1] - out[i]
                    val mid = (out[i] + out[i + 1]) / 2f
                    if (abs(g / (2f * main) - 1f) <= 0.25f && (mid / WINDOW_MS).toInt() == w) add += mid
                }
                out += add; out.sort()
            } else {
                // Twice as many: keep every other one, those on the grid of the beats just outside the window.
                val before = inside.first() - 1
                val after = inside.last() + 1
                val ref = when {
                    before >= 0 -> out[before]
                    after < out.size -> out[after]
                    else -> continue
                }
                fun miss(parity: Int) = inside.filterIndexed { k, _ -> k % 2 == parity }
                    .sumOf { i -> val x = (out[i] - ref) / main; abs(x - Math.round(x)).toDouble() }
                val drop = if (miss(0) <= miss(1)) 1 else 0
                val gone = inside.filterIndexed { k, _ -> k % 2 == drop }.toSet()
                val kept = out.filterIndexed { i, _ -> i !in gone }
                out.clear(); out += kept
            }
        }
        return out.toFloatArray()
    }

    internal fun removeSplits(b: FloatArray): FloatArray {
        if (b.size < 3) return b
        val gaps = FloatArray(b.size - 1) { b[it + 1] - b[it] }
        val local = localPeriods(gaps)
        val out = ArrayList<Float>(b.size)
        out += b[0]
        for (i in 1 until b.size - 1) {
            val p = local[i]
            val g1 = (b[i] - out.last()) / p
            val g2 = (b[i + 1] - b[i]) / p
            if (g1 in 0.3f..0.7f && g2 in 0.3f..0.7f && (g1 + g2) in 0.85f..1.15f) continue
            out += b[i]
        }
        out += b.last()
        return out.toFloatArray()
    }

    internal fun fixHalfBeats(b: FloatArray): FloatArray {
        if (b.size < 12) return b
        val gaps = FloatArray(b.size - 1) { b[it + 1] - b[it] }
        // A half gap: a whole number of beats and a half, at the same tempo before and after it (within 5%: the model's beats
        // sit on 20 ms frames, so 460 and 480 ms gaps are one tempo).
        val half = ArrayList<Int>()
        for (i in gaps.indices) {
            if (i < 3 || i > gaps.size - 4) continue
            val pb = periodOf(gaps, maxOf(0, i - NEIGHBOURS), i)
            val pa = periodOf(gaps, i + 1, minOf(gaps.size, i + 1 + NEIGHBOURS))
            if (abs(pa / pb - 1f) > 0.05f) continue
            val r = gaps[i] / ((pa + pb) / 2f)
            val frac = r - r.toInt()
            if (r >= 0.4f && frac in 0.4f..0.6f) half += i
        }
        if (half.size < 2) return b
        // The beats between half gaps alternate between two phases; the one holding most of the song is the beat. Stretches
        // in the other one shift by half a beat, if half gaps bound them on both sides.
        val segments = ArrayList<IntRange>()
        var start = 0
        for (i in half) { segments += start..i; start = i + 1 }
        segments += start until b.size
        val durations = DoubleArray(2)
        segments.forEachIndexed { k, r -> durations[k % 2] += (b[r.last] - b[r.first]).toDouble() }
        val main = if (durations[0] >= durations[1]) 0 else 1
        val out = b.copyOf()
        for (k in 1 until segments.size - 1) {
            if (k % 2 == main) continue
            val r = segments[k]
            val p = median(gaps, r.first, r.last).takeIf { r.last > r.first } ?: continue
            val gIn = b[r.first] - b[r.first - 1]
            val gOut = b[r.last + 1] - b[r.last]
            // Either way lands on the beat; take the one that leaves no beat closer than 3/4 of one to its neighbour.
            val d = listOf(-p / 2f, p / 2f).firstOrNull { gIn + it >= 0.75f * p && gOut - it >= 0.75f * p } ?: continue
            for (i in r) out[i] = b[i] + d
        }
        return out
    }

    /**
     * The beat period over gaps[from, to): their median, with a gap of 2 or 3 beats (one the model skipped, not yet filled in)
     * counted per beat. Scheiße's intro has one right before its half gap, which a plain median of 3 gaps took as a tempo change.
     */
    private fun periodOf(gaps: FloatArray, from: Int, to: Int): Float {
        val m = median(gaps, from, to)
        val perBeat = (from until to).mapNotNull { i ->
            val k = (gaps[i] / m).roundToInt()
            if (k in 1..3 && abs(gaps[i] / k / m - 1f) <= 0.15f) gaps[i] / k else null
        }.toFloatArray()
        return if (perBeat.isEmpty()) m else median(perBeat, 0, perBeat.size)
    }

    private fun fillGaps(beats: FloatArray): FloatArray {
        val gaps = FloatArray(beats.size - 1) { beats[it + 1] - beats[it] }
        val local = localPeriods(gaps)
        val out = ArrayList<Float>(beats.size + 16)
        out += beats[0]
        for (i in gaps.indices) {
            val p = local[i]
            val k = (gaps[i] / p).roundToInt()
            if (k in 2..3 && abs(gaps[i] / k / p - 1f) <= FILL_TOLERANCE) {
                for (j in 1 until k) out += beats[i] + gaps[i] * j / k
            }
            out += beats[i + 1]
        }
        return out.toFloatArray()
    }

    /** The stretches at one tempo, each with its length in ms (to pick the longest). */
    private fun sections(beats: FloatArray, gaps: FloatArray, local: FloatArray): List<Pair<TempoSection, Int>> {
        // Cut where the local period moves more than [SECTION_TOLERANCE] from the section's first: beat indices of the cuts.
        val cuts = arrayListOf(0)
        var ref = local[0]
        for (i in gaps.indices) {
            if (abs(local[i] / ref - 1f) > SECTION_TOLERANCE) { cuts += i; ref = local[i] }
        }
        cuts += beats.size - 1
        // As (first beat, last beat) index ranges; short ones join the neighbour nearer in tempo, then like tempos merge.
        val ranges = cuts.zipWithNext().filter { it.second > it.first }.map { it.first to it.second }.toMutableList()
        fun bpm(r: Pair<Int, Int>) = 60_000f / median(gaps, r.first, r.second)
        fun length(r: Pair<Int, Int>) = beats[r.second] - beats[r.first]
        while (ranges.size > 1) {
            val i = ranges.indices.minBy { length(ranges[it]) }
            if (length(ranges[i]) >= MIN_SECTION_MS) break
            val j = when (i) {
                0 -> 1
                ranges.size - 1 -> i - 1
                else -> if (abs(bpm(ranges[i - 1]) - bpm(ranges[i])) <= abs(bpm(ranges[i + 1]) - bpm(ranges[i]))) i - 1 else i + 1
            }
            val a = minOf(i, j)
            ranges[a] = ranges[a].first to ranges[a + 1].second
            ranges.removeAt(a + 1)
        }
        var k = 0
        while (k < ranges.size - 1) {
            if (abs(bpm(ranges[k]) / bpm(ranges[k + 1]) - 1f) <= SAME_TEMPO) {
                ranges[k] = ranges[k].first to ranges[k + 1].second; ranges.removeAt(k + 1)
            } else k++
        }
        return ranges.mapIndexed { i, r ->
            TempoSection(if (i == 0) 0 else beats[r.first].roundToInt(), bpm(r)) to length(r).roundToInt()
        }
    }

    private fun median(a: FloatArray, from: Int, to: Int): Float {
        val s = a.copyOfRange(from, to).also { it.sort() }
        return if (s.isEmpty()) 0f else s[s.size / 2]
    }
}
