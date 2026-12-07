package com.mrgnstr.harmony.core.playback.haptics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HapticTimelineTest {
    /** 4 s of frames from timeline time [startUs]; the bass is silent from 2 s to 3 s into them. */
    private fun timeline(startUs: Long) = HapticTimeline().apply {
        var t = startUs
        while (t < startUs + 4_000_000) {
            val silent = t - startUs in 2_000_000 until 3_000_000
            add(t, if (silent) HapticAnalyzer.SILENT_DB else -3f, 60f)
            t += HapticAnalyzer.FRAME_US
        }
    }

    @Test
    fun storedBeatsMapToTimelineTime() {
        // The song's 0 ms is timeline time 10 s; its beats every 500 ms from 250 ms.
        val tl = timeline(10_000_000)
        tl.songBeats = HapticTimeline.SongBeats(1, IntArray(8) { 250 + it * 500 })
        tl.songOffsetUs = 10_000_000
        val beats = tl.beats(10_000_000, 14_000_000).map { it.timeUs }
        // Every beat, the ones in the bass's silent second too (a metronome), all alike.
        assertEquals(List(8) { 10_250_000L + it * 500_000L }, beats)
        assertTrue(tl.beats(10_000_000, 14_000_000).all { it.strength == HapticAnalyzer.BEAT_STRENGTH })
        // 100 ms after the beat at 1750 ms.
        assertEquals(100_000L, tl.recentBeat(11_850_000, 200_000)!!.second)
        assertNull(tl.recentBeat(12_000_000, 200_000))
    }

    @Test
    fun noBeatsWithoutTheSongsAnalysis() {
        val tl = timeline(0)
        // Not analysed yet (or a radio stream): no knocks at all.
        assertEquals(0, tl.beats(0, 4_000_000).size)
        // Analysed, but the song's place on the timeline isn't known yet: still none.
        tl.songBeats = HapticTimeline.SongBeats(1, intArrayOf(250, 750))
        assertEquals(0, tl.beats(0, 4_000_000).size)
        assertNull(tl.recentBeat(300_000, 200_000))
        tl.songOffsetUs = 0
        assertEquals(2, tl.beats(0, 4_000_000).size)
    }

    @Test
    fun songStartPickedByTheNoisyReading() {
        val tl = HapticTimeline()
        // Two songs on the sink's clock (renderer time runs on: the second starts where the first ended).
        tl.addSongStart(1_000_000_000_000L)
        tl.addSongStart(1_000_000_000_000L)  // the same offset again (a seek) is one start
        tl.addSongStart(1_000_180_000_000L)
        // A reading 150 ms off either way still names the exact start.
        assertEquals(1_000_180_000_000L, tl.songStartNear(1_000_180_150_000L))
        assertEquals(1_000_000_000_000L, tl.songStartNear(999_999_850_000L))
        // Nothing near: none (the caller falls back to the reading).
        assertNull(tl.songStartNear(1_000_090_000_000L))
    }
}
