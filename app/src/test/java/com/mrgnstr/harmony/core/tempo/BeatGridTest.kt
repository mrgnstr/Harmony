package com.mrgnstr.harmony.core.tempo

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BeatGridTest {
    /** Beats every [periodMs] from [fromMs] to [toMs], as Beat This! frames. */
    private fun beats(periodMs: Float, fromMs: Float, toMs: Float): List<Float> =
        generateSequence(fromMs) { it + periodMs }.takeWhile { it < toMs }.map { it / 20f }.toList()

    @Test
    fun steadySong() {
        val t = BeatGrid.tempo(beats(500f, 300f, 120_000f).toFloatArray())
        assertEquals(120f, t.bpm, 0.5f)
        assertEquals(1, t.sections.size)
        assertEquals(1f, t.confidence, 0.01f)
        assertEquals(300, t.firstBeatMs)
    }

    @Test
    fun skippedBeatsAreFilled() {
        val all = beats(500f, 0f, 60_000f)
        // One beat missing at 10 s, two in a row at 20 s.
        val found = all.filterNot { it * 20f in listOf(10_000f, 20_000f, 20_500f) }
        val t = BeatGrid.tempo(found.toFloatArray())
        assertArrayEquals(all.map { Math.round(it * 20f) }.toIntArray(), t.beatsMs)
    }

    @Test
    fun aBreakIsNotFilled() {
        // 5 s without beats (a break, 10 periods): left empty.
        val found = beats(500f, 0f, 30_000f) + beats(500f, 35_000f, 60_000f)
        val t = BeatGrid.tempo(found.toFloatArray())
        assertEquals(found.size, t.beatsMs.size)
    }

    @Test
    fun tempoChangeMakesSections() {
        val found = beats(600f, 0f, 60_000f) + beats(60_000f / 140f, 60_000f, 120_000f)
        val t = BeatGrid.tempo(found.toFloatArray())
        assertEquals(2, t.sections.size)
        assertEquals(100f, t.sections[0].bpm, 1f)
        assertEquals(140f, t.sections[1].bpm, 1f)
        assertEquals(60_000f, t.sections[1].startMs.toFloat(), 700f)
        assertEquals(100f, t.bpmAt(30_000), 1f)
    }

    @Test
    fun tooFewBeatsHaveNoTempo() {
        assertEquals(0f, BeatGrid.tempo(floatArrayOf(10f, 35f, 60f)).bpm)
    }

    @Test
    fun chunkStartsAsBeatThis() {
        // split_piece on bad guy (9705 frames): numpy gave these.
        assertArrayEquals(intArrayOf(-6, 1482, 2970, 4458, 5946, 7434, 8211), BeatThis.Frames.starts(9705))
        assertArrayEquals(intArrayOf(-6), BeatThis.Frames.starts(1000))
    }

    @Test
    fun predictKeepsFirstAndDropsBorders() {
        // Each chunk answers with its own start as the beat logit: an overlap must hold the earlier chunk's.
        val frames = 3000
        val spect = FloatArray(frames * BeatThisInput.BANDS)
        var call = 0
        val starts = BeatThis.Frames.starts(frames)
        val logits = BeatThis.Frames.predict(spect, frames) { FloatArray(BeatThis.Frames.CHUNK * 2) { (call).toFloat() }.also { call++ } }
        assertEquals(starts.size, call)
        // Chunk 0 (start -6) keeps frames 0-1487 after its 6-frame borders; chunk 1 (start 1482) takes over at 1488.
        assertEquals(0f, logits[0])
        assertEquals(0f, logits[1487])
        assertEquals(1f, logits[1488])
        assertTrue(logits.none { it == -1000f })
    }

    @Test
    fun peaksAsTheMinimalPostprocessor() {
        val l = FloatArray(40) { -5f }
        l[5] = 2f                       // a peak
        l[8] = 1f                       // within 3 frames of a higher one: not a peak
        l[20] = 3f; l[21] = 3f          // two adjacent equal maxima: one beat between them
        l[30] = -0.5f                   // a maximum below 0: not a beat
        assertArrayEquals(floatArrayOf(5f, 20.5f), BeatThis.Frames.peaks(l), 1e-6f)
    }

    private fun ms(t: Tempo) = t.beatsMs.toList()
    private fun rounded(beats: List<Float>) = beats.map { Math.round(it * 20f) }

    @Test
    fun halfBeatStretchIsMovedBack() {
        val grid = beats(500f, 0f, 60_000f)
        // 10-20 s on the off-beats (Scheiße's intro), back on the beat after.
        val found = grid.map { if (it * 20f in 10_000f..19_999f) it + 12.5f else it }
        assertEquals(rounded(grid), ms(BeatGrid.tempo(found.toFloatArray())))
    }

    @Test
    fun oneOddBarIsLeftAlone() {
        // A 7/8 bar at 30 s: every beat after it half a beat later, for good. Music, not a slip.
        val found = beats(500f, 0f, 30_000f) + beats(500f, 30_250f, 60_000f)
        assertEquals(rounded(found), ms(BeatGrid.tempo(found.toFloatArray())))
    }

    @Test
    fun tempoChangesAreLeftAlone() {
        val abrupt = beats(600f, 0f, 60_000f) + beats(60_000f / 140f, 60_000f, 120_000f)
        assertEquals(rounded(abrupt), ms(BeatGrid.tempo(abrupt.toFloatArray())))
        // A gradual speed-up, 100 to 130 BPM over two minutes.
        val ramp = ArrayList<Float>(); var t = 0f
        while (t < 120_000f) { ramp += t / 20f; t += 60_000f / (100f + 30f * t / 120_000f) }
        assertEquals(rounded(ramp), ms(BeatGrid.tempo(ramp.toFloatArray())))
    }

    @Test
    fun strayBeatIsRemoved() {
        val grid = beats(500f, 0f, 30_000f)
        val found = (grid + listOf((13_000f + 250f) / 20f)).sorted()
        assertEquals(rounded(grid), ms(BeatGrid.tempo(found.toFloatArray())))
    }

    @Test
    fun windowAtHalfTempoIsFilledIn() {
        // The model's first 30 s window at half the song's tempo (every other beat), the rest right.
        val grid = beats(500f, 0f, 90_000f)
        val found = grid.filterIndexed { i, f -> f * 20f >= 29_760f || i % 2 == 0 }
        assertEquals(rounded(grid), ms(BeatGrid.tempo(found.toFloatArray())))
    }

    @Test
    fun windowAtDoubleTempoIsThinned() {
        // The second window (29.76-59.52 s) at double the tempo, with the song's beats among its own.
        val grid = beats(500f, 0f, 90_000f)
        val found = (grid + grid.filter { it * 20f in 29_760f..59_000f }.map { it + 12.5f }).sorted()
        assertEquals(rounded(grid), ms(BeatGrid.tempo(found.toFloatArray())))
    }

    @Test
    fun halfTimeInsideAWindowIsLeftAlone() {
        // A real half-time stretch from 40 to 70 s (not on the model's windows): the middle of it stays at half time.
        val found = beats(500f, 0f, 40_000f) + beats(1000f, 40_000f, 70_000f) + beats(500f, 70_000f, 100_000f)
        val got = BeatGrid.tempo(found.toFloatArray()).beatsMs.filter { it in 45_000..65_000 }
        assertEquals(rounded(found).filter { it in 45_000..65_000 }, got)
    }

    /** Scheiße's first 40 s as the 11T stored them (v4): 4.64-15.2 s on the off-beats, entered by a 4.5-beat gap, left by a half one. */
    @Test
    fun scheisseIntroComesBackOnTheBeat() {
        val ms = intArrayOf(
            220, 700, 1173, 1647, 2120, 2560, 4640, 5140, 5590, 6040, 6500, 6980, 7440, 7900, 8340, 8820, 9260, 9700, 10160, 10620,
            11080, 11540, 11980, 12460, 12920, 13380, 13840, 14320, 14760, 15200, 15420, 15900, 16340, 16800, 17240, 17700, 18180,
            18640, 19100, 19540, 20020, 20480, 20940, 21400, 21860, 22300, 22760, 23220, 23680, 24120, 24580, 25020, 25500, 25960,
            26420, 26880, 27340, 27800, 28260, 28720, 29200, 29640, 30100, 30540, 31000, 31460, 31920, 32380, 32840, 33300, 33760,
            34240, 34700, 35140, 35600, 36060, 36520, 36980, 37440, 37900, 38360, 38820, 39260, 39740,
        )
        // As stored, and as the model gave them (1173 and 1647 were filled in: it skipped two beats there).
        for (input in listOf(ms, ms.filter { it != 1173 && it != 1647 }.toIntArray())) {
            val got = BeatGrid.tempo(FloatArray(input.size) { input[it] / 20f }).beatsMs
            // Every beat from 4 s on within 100 ms of the grid the song keeps from 15.4 s (460 ms from 15420).
            val off = got.filter { it > 4_000 }.filter { t -> val x = (t - 15_420) / 460.0; kotlin.math.abs(x - Math.round(x)) * 460 > 100 }
            assertEquals(emptyList<Int>(), off)
        }
    }
}
