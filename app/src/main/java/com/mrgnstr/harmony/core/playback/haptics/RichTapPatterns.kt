package com.mrgnstr.harmony.core.playback.haptics

/** Builds the RichTap HE patterns [HapticDriver] plays, from [HapticTimeline]. Pure, so it can be tested. */
internal object RichTapPatterns {
    private const val STEP_MS = HapticDriver.STEP_MS
    private const val MIN_LEVEL = HapticDriver.MIN_LEVEL
    private val FADE_STEPS = (HapticDriver.FADE_MS / HapticDriver.STEP_MS).toInt()
    /** Stop adding points once every stretch's straight-line version is this close (in 0-1 strength). */
    private const val TOLERANCE = 0.03f

    /**
     * The next [steps] as a RichTap HE pattern (null when there is nothing to play), and how many steps it really covers (fewer
     * when it ended in a trough or ran into the event limit).
     * Bass: each stretch of bass as continuous events (see [fit]) following the level and the note's pitch. Beat: a
     * transient per beat, duller for a kick and sharper for a snare.
     *
     * The 11T's RichTap (HE v1) plays only the first 4 points of a curve (later ones are accepted and ignored) and nothing at all
     * from a pattern of more than 16 events; a pattern replaced while it plays, or a buzz starting or stopping at full strength,
     * is felt as a tap.
     */
    fun build(
        timeline: HapticTimeline, startUs: Long, steps: Int, speed: Float, mode: HapticsMode, intensity: Float,
        definition: Float = HapticAnalyzer.DEFAULT_DEFINITION,
        /** Beat mode: beats from here on (before [startUs]: overdue ones, which knock at the pattern's start). */
        beatsFromUs: Long = startUs,
    ): Pair<String?, Int> {
        val stepUs = STEP_MS * 1000 * speed
        fun timeAt(i: Int) = startUs + (i * stepUs).toLong()
        fun relMs(timeUs: Long) = ((timeUs - startUs) / speed / 1000).toInt().coerceAtLeast(0)
        val gain = intensity
        val events = ArrayList<Pair<Int, String>>()  // (relative ms, JSON)
        var covered = steps
        when (mode) {
            HapticsMode.Bass -> {
                // The rumble, lifted like the amplitude engine's levels so quiet bass is still felt.
                val levels = timeline.rumbleLevels(startUs, steps, stepUs, definition)
                for (k in 0 until steps) levels[k] = levels[k].let { l -> if (l < MIN_LEVEL) 0f else ((0.3f + 0.7f * l) * gain).coerceAtMost(1f) }
                // Every stop and start is felt, so a gap under 60 ms doesn't break a stretch.
                var k = 1
                while (k < steps) {
                    if (levels[k] == 0f && levels[k - 1] > 0f) {
                        var g = k
                        while (g < steps && levels[g] == 0f) g++
                        if (g < steps && g - k <= 6) for (x in k until g) levels[x] = levels[k - 1]
                        k = g
                    } else k++
                }
                // The pattern ends where the bass is quietest in its last 40%, so the fade between patterns falls in a trough.
                if (steps >= 20) {
                    val from = steps * 6 / 10
                    // The latest of the quietest, so steady rumble isn't cut short.
                    var quietest = from
                    for (x in from until steps) if (levels[x] <= levels[quietest]) quietest = x
                    var cut = quietest + 1
                    // Not just after a stretch starts (a 40 ms blip, then a fade, is a tap): end in the silence before it.
                    var runStart = cut - 1
                    while (runStart > 0 && levels[runStart - 1] > 0f) runStart--
                    if (levels[cut - 1] > 0f && runStart > 0 && cut - runStart < 15) cut = runStart
                    if (cut < steps) { covered = cut; for (x in cut until steps) levels[x] = 0f }
                }
                // The note's pitch, smoothed (zero crossings jitter), as RichTap frequency.
                val raw = FloatArray(steps) { timeline.pitchAt(timeAt(it)) }
                val freqs = IntArray(steps) { k -> frequencyFor((maxOf(0, k - 2)..minOf(steps - 1, k + 2)).map { raw[it] }.sorted().let { it[it.size / 2] }) }
                covered = minOf(covered, fit(levels, freqs, steps, events))
            }
            HapticsMode.Beat -> timeline.beats(beatsFromUs, timeAt(steps)).forEach { h ->
                events += relMs(h.timeUs) to transient(relMs(h.timeUs), h.strength * gain, (15 + 70 * h.sharpness).toInt())
            }
        }
        // Nothing to play: say how far that holds, so the driver comes back for what follows.
        if (events.isEmpty()) return null to covered
        events.sortBy { it.first }
        if (events.size > RichTap.MAX_EVENTS) covered = (events[RichTap.MAX_EVENTS].first / STEP_MS).toInt().coerceAtLeast(2)
        val kept = events.take(RichTap.MAX_EVENTS)
        return """{"Metadata":{"Version":1},"Pattern":[${kept.joinToString(",") { it.second }}]}""" to covered
    }

    /**
     * The stretches of [levels] as continuous events, appended to [out]; returns how many steps that covers (less when there were
     * more stretches than events). A pattern holds 16 events of 4 points (3 straight segments) each, so the points go where the
     * envelope changes: each stretch starts as one event (a 20 ms fade in, its body, a 20 ms fade out), then the stretch that is
     * furthest from its straight-line version gets 3 more points at its worst places, until the 16 are used up or every stretch
     * is within [TOLERANCE]. Pitch counts towards the error too, at 0.01 per RichTap frequency unit.
     */
    private fun fit(levels: FloatArray, freqs: IntArray, steps: Int, out: MutableList<Pair<Int, String>>): Int {
        class Stretch(val from: Int, val to: Int) {
            val points = java.util.TreeSet<Int>()
            fun level(p: Int) = if (p == from || p == to) 0f else levels[p]
            fun freq(p: Int) = freqs[p.coerceAtMost(to - 1)]
            /** The worst free position and its error, or null when every position is a point. */
            fun worst(): Pair<Int, Float>? {
                var best: Pair<Int, Float>? = null
                for (p in from + 1 until to) {
                    if (p in points) continue
                    val l = points.lower(p)!!; val r = points.higher(p)!!
                    val x = (p - l).toFloat() / (r - l)
                    val e = kotlin.math.abs(level(p) - (level(l) + (level(r) - level(l)) * x)) +
                        0.01f * kotlin.math.abs(freq(p) - (freq(l) + (freq(r) - freq(l)) * x))
                    if (best == null || e > best.second) best = p to e
                }
                return best
            }
        }
        val stretches = ArrayList<Stretch>()
        var i = 0
        while (i < steps) {
            if (levels[i] == 0f) { i++; continue }
            var j = i
            while (j < steps && levels[j] > 0f) j++
            if (j - i < 3) {
                // Too short for 4 points: stretch it to 30 ms, or leave it to the next pattern when it is at the end.
                if (i + 3 > steps) return i
                for (x in j until i + 3) levels[x] = levels[i]
                j = i + 3
            }
            stretches += Stretch(i, j).apply { val f = minOf(FADE_STEPS, (j - i) / 3); points += listOf(i, i + f, j - f, j) }
            i = j
        }
        var covered = steps
        if (stretches.size > RichTap.MAX_EVENTS) {
            covered = stretches[RichTap.MAX_EVENTS].from
            while (stretches.size > RichTap.MAX_EVENTS) stretches.removeAt(stretches.size - 1)
        }
        var events = stretches.size
        while (events < RichTap.MAX_EVENTS) {
            val (target, error) = stretches.mapNotNull { s -> s.worst()?.let { s to it.second } }.maxByOrNull { it.second } ?: break
            if (error < TOLERANCE || target.to - target.from + 1 - target.points.size < 3) break
            repeat(3) { target.worst()?.let { target.points += it.first } }
            events++
        }
        for (s in stretches) {
            val pts = s.points.toList()
            for (e in 0 until (pts.size - 1) / 3) {
                val four = pts.subList(3 * e, 3 * e + 4)
                val base = four.map { s.freq(it) }.sorted()[1]
                val curve = four.joinToString(",") { p ->
                    """{"Time":${(p - four[0]) * STEP_MS},"Intensity":${"%.2f".format(java.util.Locale.ROOT, s.level(p))},"Frequency":${(s.freq(p) - base).coerceIn(-100, 100)}}"""
                }
                out += (four[0] * STEP_MS).toInt() to """{"Event":{"Type":"continuous","RelativeTime":${four[0] * STEP_MS},""" +
                    """"Duration":${(four[3] - four[0]) * STEP_MS},"Parameters":{"Intensity":100,"Frequency":$base,"Curve":[$curve]}}}"""
            }
        }
        return covered
    }

    private fun transient(relMs: Int, level: Float, frequency: Int) =
        """{"Event":{"Type":"transient","RelativeTime":$relMs,"Parameters":{"Intensity":${(level.coerceIn(0f, 1f) * 100).toInt()},"Frequency":$frequency}}}"""

    /** A bass note (30-160 Hz, log) as RichTap's 0-100 frequency, kept in the lower half so bass feels low. */
    private fun frequencyFor(hz: Float): Int {
        if (hz <= 0f) return 25
        val x = (kotlin.math.ln(hz / 30f) / kotlin.math.ln(160f / 30f)).coerceIn(0f, 1f)
        return (10 + 50 * x).toInt()
    }
}
