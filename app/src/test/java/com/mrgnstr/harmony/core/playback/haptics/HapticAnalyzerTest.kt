package com.mrgnstr.harmony.core.playback.haptics

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Runs the analyzer (Bass mode's levels) over real songs: point HAPTIC_SONGS at a directory of 48 kHz mono f32le .raw files
 * (ffmpeg -i song -ac 1 -ar 48000 -f f32le song.raw). Writes a report next to them; skipped without it.
 */
class HapticAnalyzerTest {
    @Test
    fun songs() {
        val dir = System.getenv("HAPTIC_SONGS")?.let(::File)
        assumeTrue(dir != null && dir.isDirectory)
        val report = StringBuilder()
        dir!!.listFiles { f -> f.extension == "raw" }!!.sorted().forEach { file ->
            val buf = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            val a = HapticAnalyzer(48_000)
            var frames = 0L
            var bassOn = 0L
            var bassSum = 0.0
            val refs = ArrayList<String>()
            val strip = StringBuilder()
            // The whole song, one character per second: the mean Bass level on each engine's default Definition.
            val profileAmp = StringBuilder(); val profileRt = StringBuilder()
            var secAmp = 0f; var secRt = 0f
            // Lengths of the stretches the bass level stays above the RichTap floor (with gaps under 60 ms bridged).
            val runs = ArrayList<Int>()
            var run = 0; var gap = 0
            while (buf.hasRemaining()) {
                if (a.push(buf.get())) {
                    frames++
                    val amp = HapticAnalyzer.rumbleLevel(a.rumbleDb, HapticAnalyzer.DEFAULT_AMPLITUDE_DEFINITION)
                    if (amp > 0.1f) bassOn++
                    secAmp += amp; secRt += HapticAnalyzer.rumbleLevel(a.rumbleDb, HapticAnalyzer.DEFAULT_DEFINITION)
                    if (frames % 200 == 0L) {
                        profileAmp.append(" .:-=+*#%@"[(secAmp / 200 * 9.99f).toInt()]); profileRt.append(" .:-=+*#%@"[(secRt / 200 * 9.99f).toInt()])
                        secAmp = 0f; secRt = 0f
                    }
                    if (frames in 6000L until 6800L && frames % 10 == 0L) strip.append(" .:-=+*#%@"[(HapticAnalyzer.rumbleLevel(a.rumbleDb, HapticAnalyzer.DEFAULT_DEFINITION) * 9.99f).toInt()])
                    if (HapticAnalyzer.rumbleLevel(a.rumbleDb, HapticAnalyzer.DEFAULT_DEFINITION) >= 0.08f) { run += gap + 1; gap = 0 } else if (run > 0) { gap++; if (gap > 12) { runs += run; run = 0; gap = 0 } }
                    bassSum += amp
                    if (frames % 2000 == 0L) refs += "%.0f".format(a.referenceDb)
                }
            }
            report.appendLine("${file.name}: bass active %.0f%%, mean %.2f".format(100.0 * bassOn / frames, bassSum / frames))
            report.appendLine("  rumble 30-34 s (50 ms/char): [$strip]")
            report.appendLine("  amplitude, 1 s/char: [$profileAmp]")
            report.appendLine("  richtap,   1 s/char: [$profileRt]")
            runs.sort()
            if (runs.isNotEmpty()) report.appendLine("  bass stretches: %d, median %d ms, p90 %d ms, %d%% under 100 ms".format(
                runs.size, runs[runs.size / 2] * 5, runs[runs.size * 9 / 10] * 5, 100 * runs.count { it * 5 < 100 } / runs.size))
            report.appendLine("  reference dB every 10s: ${refs.joinToString(" ")}")
        }
        File(dir, "report.txt").writeText(report.toString())
    }
}
