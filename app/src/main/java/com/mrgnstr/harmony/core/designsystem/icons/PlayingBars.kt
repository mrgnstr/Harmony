package com.mrgnstr.harmony.core.designsystem.icons

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.random.Random
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Each bar wanders on its own: it eases to a new random height, then picks another. The range and the size of one move are limited and
// there is no bounce, so it reads as lively rather than jittery.
private val Start = floatArrayOf(0.42f, 0.66f, 0.9f, 0.66f, 0.42f)
private const val Bars = 5
private const val MinHeight = 0.24f
private const val MaxHeight = 0.92f
private const val MinMove = 0.18f
private const val MaxMove = 0.45f
private const val MinMs = 480
private const val MaxMs = 860

/** A bar's height when paused: as long as it is thick, so it draws as a dot. */
private const val DotHeight = 0.1f

/**
 * The player as the playing bars see it: whether it is playing (paused, they settle into dots) and the song's beat in real time
 * (they move on each one; null when it has no steady tempo yet). Provided at the app level, so every [PlayingBars] follows it
 * without being handed it.
 */
@androidx.compose.runtime.Immutable
data class PlayingBeat(val playing: Boolean = true, val beatMs: Float? = null)

val LocalPlayingBeat = compositionLocalOf { PlayingBeat() }

/**
 * The mark for the song that is playing (album track list, queue): five bars drawn like the equaliser glyph it replaces, each moving
 * to random heights. Paused, they settle into dots. With the song's tempo ([LocalPlayingBeat]) each glides smoothly through a new height on every beat; without, each wanders at its own pace. The heights are read while drawing, so the animation never recomposes anything.
 */
@Composable
fun PlayingBars(modifier: Modifier = Modifier, size: Dp = 24.dp, tint: Color = LocalContentColor.current) {
    val heights = remember { List(Bars) { Animatable(Start[it]) } }
    val beat = LocalPlayingBeat.current
    val beatMs = beat.beatMs
    val moveMs by rememberUpdatedState(beatMs)
    LaunchedEffect(beat.playing, beatMs != null) {
        if (!beat.playing) {
            // Paused: every bar eases down into a dot, one after another from the left; playing again, they set off from there.
            heights.forEachIndexed { i, bar -> launch { delay(i * 40L); bar.animateTo(DotHeight, tween(420, easing = FastOutSlowInEasing)) } }
        } else if (beatMs != null) {
            // Each bar glides through a new random height on every beat, along a curve (Catmull-Rom) whose speed carries on
            // through each beat: never still, never a jump. Eased moves stopped on every beat (move, pause), ease-outs snapped.
            // A new tempo just changes how fast the curve is followed.
            val points = Array(Bars) { i -> FloatArray(4).also { p -> p[1] = heights[i].value; p[0] = p[1]; p[2] = nextHeight(p[1]); p[3] = nextHeight(p[2]) } }
            var t = 0f
            var last = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                val ms = (moveMs ?: break).coerceAtLeast(160f)
                t += (now - last) / 1_000_000f / ms
                last = now
                while (t >= 1f) {
                    t -= 1f
                    points.forEach { p -> p[0] = p[1]; p[1] = p[2]; p[2] = p[3]; p[3] = nextHeight(p[2]) }
                }
                heights.forEachIndexed { i, bar -> bar.snapTo(catmullRom(points[i], t).coerceIn(DotHeight, 1f)) }
            }
        } else {
            heights.forEachIndexed { i, bar ->
                launch {
                    delay(i * 110L)
                    while (true) bar.animateTo(nextHeight(bar.value), tween(Random.nextInt(MinMs, MaxMs), easing = FastOutSlowInEasing))
                }
            }
        }
    }
    Canvas(modifier.size(size).semantics { contentDescription = "Playing" }) {
        val margin = this.size.width * 0.14f
        val thickness = this.size.width * 0.1f
        val step = (this.size.width - 2 * margin) / (Bars - 1)
        val middle = this.size.height / 2f
        heights.forEachIndexed { i, h ->
            val x = margin + step * i
            // At least a hair long: a zero-length line may not draw its round caps.
            val half = (this.size.height * h.value / 2f - thickness / 2f).coerceAtLeast(0.01f)
            drawLine(tint, Offset(x, middle - half), Offset(x, middle + half), thickness, StrokeCap.Round)
        }
    }
}

/** A new random height a limited move away from [from]: lively rather than jittery. */
private fun nextHeight(from: Float): Float {
    repeat(6) {
        val t = Random.nextFloat() * (MaxHeight - MinHeight) + MinHeight
        if (abs(t - from) in MinMove..MaxMove) return t
    }
    return (if (from > 0.58f) from - MinMove else from + MinMove).coerceIn(MinHeight, MaxHeight)
}

/** The curve through [p] from p[1] (t = 0) to p[2] (t = 1), its slope at each point set by the points either side. */
private fun catmullRom(p: FloatArray, t: Float): Float {
    val t2 = t * t
    val t3 = t2 * t
    return 0.5f * (2 * p[1] + (p[2] - p[0]) * t + (2 * p[0] - 5 * p[1] + 4 * p[2] - p[3]) * t2 + (3 * p[1] - p[0] - 3 * p[2] + p[3]) * t3)
}
