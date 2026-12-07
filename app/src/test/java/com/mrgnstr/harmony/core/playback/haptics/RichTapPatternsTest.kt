package com.mrgnstr.harmony.core.playback.haptics

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RichTapPatternsTest {
    /** A timeline whose rumble follows [shape] (" .:-=+*#%@" from silent to full, 50 ms per character), with a steady 60 Hz note. */
    private fun timeline(shape: String) = HapticTimeline().apply {
        shape.forEachIndexed { c, ch ->
            // The character as dB below the peak: '@' 0 dB down to '.' about -21 dB, ' ' silent.
            val db = if (ch == ' ') HapticAnalyzer.SILENT_DB else -(9 - " .:-=+*#%@".indexOf(ch)) * 2.6f
            repeat(10) { f -> add((c * 10L + f) * HapticAnalyzer.FRAME_US, db, 60f) }
        }
    }

    private fun build(shape: String, steps: Int) =
        RichTapPatterns.build(timeline(shape), 0L, steps, 1f, HapticsMode.Bass, 1f).also { println("$shape -> covered ${it.second}: ${it.first}") }

    /** What the HAL needs: every curve 4 points, at most 16 events, a stretch's events back to back. */
    private fun checkRules(he: String) {
        val events = Regex("\\{\"Event\":\\{\"Type\":\"continuous\",\"RelativeTime\":(\\d+),\"Duration\":(\\d+).*?\"Curve\":\\[(.*?)\\]").findAll(he).toList()
        assertTrue("at most 16 events", events.size <= 16)
        events.forEach { assertTrue("4 points", Regex("\"Time\"").findAll(it.groupValues[3]).count() == 4) }
    }

    /** 2.4 s of steady rumble: one pattern, 16 events or fewer, joined end to start. */
    @Test fun longRumble() {
        val shape = "@".repeat(48)
        val r = build(shape, 240)
        checkRules(r.first!!)
        val starts = Regex("\"RelativeTime\":(\\d+),\"Duration\":(\\d+)").findAll(r.first!!).map { it.groupValues[1].toInt() to it.groupValues[2].toInt() }.toList()
        starts.zipWithNext { x, y -> assertTrue("back to back", x.first + x.second == y.first) }
        assertTrue("covers most of the window", r.second >= 150)
    }

    /** Kicks every 500 ms over a quieter bed: points land on the attacks, and everything stays within the HAL's rules. */
    @Test fun kicks() {
        val shape = "@%*+=-::::".repeat(5)  // 50 ms per character: a jump, then a decay, five times
        val r = build(shape, 240)
        checkRules(r.first!!)
        val times = Regex("\"RelativeTime\":(\\d+),\"Duration\":(\\d+),\"Parameters\":\\{[^\\[]*\\[(.*?)\\]").findAll(r.first!!).flatMap { m ->
            Regex("\"Time\":(\\d+)").findAll(m.groupValues[3]).map { m.groupValues[1].toInt() + it.groupValues[1].toInt() }
        }.toSortedSet()
        println("points at: $times")
        // Each attack (0, 500, 1000, ... ms) has a point within 20 ms after it.
        for (k in 1 until 4) assertTrue("point near the attack at ${k * 500} ms", times.any { it in k * 500..k * 500 + 20 })
    }

    @Test fun rumbleThroughout() {
        val r = build("@@@@%@@@@%%%##", 69)
        assertTrue(r.first!!.contains("continuous"))
        checkRules(r.first!!)
    }

    /** A stretch starting late in the window is left whole for the next pattern, not cut into a blip. */
    @Test fun rumbleAtTheEnd() {
        val r = build("         +#**#%#", 80)
        assertTrue(r.first?.contains("\"Duration\":40,") != true)
        assertTrue("stops before the stretch, so the next pattern starts with it", r.second <= 45)
    }

    @Test fun decaying() {
        assertNotNull(build("+===++====-=--", 69).first)
    }
}
