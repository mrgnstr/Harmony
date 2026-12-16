package com.mrgnstr.harmony.core.designsystem.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.tanh
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The Material 3 Expressive motion scheme's springs (the theme's `MotionScheme.expressive()`), for the places that cannot read the theme
 * (a plain object, a coroutine). Moving, resizing and reshaping things use the SPATIAL ones (a little bounce); fades, colours and blurs
 * the EFFECTS ones (none). Every transition that changes a layout uses [spatial], so the bar, the controls and the sheets move alike.
 */
object Expressive {
    fun <T> spatial(visibilityThreshold: T? = null): SpringSpec<T> = spring(0.8f, 380f, visibilityThreshold)
    fun <T> fastSpatial(visibilityThreshold: T? = null): SpringSpec<T> = spring(0.6f, 800f, visibilityThreshold)
    fun <T> slowSpatial(visibilityThreshold: T? = null): SpringSpec<T> = spring(0.8f, 200f, visibilityThreshold)

    /**
     * Between [spatial] (380) and [slowSpatial] (200): the default felt a little too quick for the big layout changes (the tab bar's minimize,
     * the lyrics controls'), with the same bounce. The one to tune for both.
     */
    fun <T> settling(visibilityThreshold: T? = null): SpringSpec<T> = spring(0.8f, 270f, visibilityThreshold)
    fun <T> effects(visibilityThreshold: T? = null): SpringSpec<T> = spring(1f, 1600f, visibilityThreshold)

    /**
     * No bounce, at the speed of the spatial springs ([stiffness], [settling]'s 270 for the big ones): for a move that ends against something
     * that cannot give (the top of the screen, the end of a pager, a progress that is clamped, a size that must not go negative): there a
     * bounce could not be shown, only cut off.
     */
    fun <T> landing(stiffness: Float = 270f, visibilityThreshold: T? = null): SpringSpec<T> = spring(1f, stiffness, visibilityThreshold)
}

/**
 * One transition value (0 = before, 1 = after, from a spring, so it may pass them a little) shaped for the part that moves, so the
 * parts do not all travel in a straight line together and do not run into each other: [size] is done early (a thing that has to be
 * small before another arrives), [move] last (a thing that travels through the room the first one gave up), [glide] a plain ease,
 * [fade] gone by 45% of the way. The overshoot is carried past 0..1 (linearly) so a bounce survives the shaping; clamp it where a
 * size or an alpha would break.
 */
object Phased {
    private val Out = androidx.compose.animation.core.CubicBezierEasing(0f, 0f, 0.2f, 1f)
    private val In = androidx.compose.animation.core.CubicBezierEasing(0.4f, 0f, 1f, 1f)

    private fun shaped(e: androidx.compose.animation.core.Easing, h: Float): Float {
        val c = h.coerceIn(0f, 1f)
        return e.transform(c) + (h - c)
    }

    /** [phased] false = no shaping (the transition value as it is): for a transition that something else is already driving along a path of its own. */
    fun size(h: Float, phased: Boolean = true): Float = if (phased) shaped(Out, h) else h
    fun move(h: Float, phased: Boolean = true): Float = if (phased) shaped(In, h) else h
    fun glide(h: Float): Float = shaped(androidx.compose.animation.core.FastOutSlowInEasing, h)
    fun fade(h: Float): Float = 1f - androidx.compose.animation.core.FastOutSlowInEasing.transform((h / 0.45f).coerceIn(0f, 1f))
}

/**
 * The app's springs. Bounce is chosen per motion: things that *land* (pages, sheets, indicators coming to rest) settle
 * without overshoot; things that are *thrown* or *pressed* may overshoot a little. Start every settle with the gesture's
 * velocity (`Animatable.animateTo(target, spec, initialVelocity = v)`), so a fling carries into the animation.
 */
object Springs {
    /** Settles exactly, no overshoot: page moves, sheets, the tab indicator, colours. */
    fun <T> land(stiffness: Float = Spring.StiffnessMediumLow, visibilityThreshold: T? = null): SpringSpec<T> =
        spring(dampingRatio = 1f, stiffness = stiffness, visibilityThreshold = visibilityThreshold)

    /** A released or thrown object: carries the finger's speed and overshoots slightly. */
    fun <T> toss(stiffness: Float = Spring.StiffnessMediumLow, visibilityThreshold: T? = null): SpringSpec<T> =
        spring(dampingRatio = 0.75f, stiffness = stiffness, visibilityThreshold = visibilityThreshold)

    /** Pressed down: fast and firm. */
    fun <T> press(visibilityThreshold: T? = null): SpringSpec<T> =
        spring(dampingRatio = 0.9f, stiffness = 1400f, visibilityThreshold = visibilityThreshold)

    /** Let go: springs back with a visible bounce. */
    fun <T> release(visibilityThreshold: T? = null): SpringSpec<T> =
        spring(dampingRatio = 0.45f, stiffness = 600f, visibilityThreshold = visibilityThreshold)
}

/**
 * The element squishes while pressed and springs back with a bounce on release. [pressedScale] is how far it gives.
 * Reads [interactionSource], so it reacts to the same presses as the clickable using it.
 */
fun Modifier.pressResponse(interactionSource: InteractionSource, pressedScale: Float = 0.94f): Modifier = composed {
    val scale = remember { Animatable(1f) }
    LaunchedEffect(interactionSource) {
        interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is PressInteraction.Press -> launch { scale.animateTo(pressedScale, Springs.press(0.001f)) }
                is PressInteraction.Release, is PressInteraction.Cancel -> launch { scale.animateTo(1f, Springs.release(0.001f)) }
            }
        }
    }
    graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}

/**
 * Rubber-banding: how far something follows a finger dragged [overshoot] px past its limit. Follows almost 1:1 at first and
 * never exceeds [reach] px (tanh), like a stretched band.
 */
fun rubberBand(overshoot: Float, reach: Float, grip: Float = 0.55f): Float {
    if (reach <= 0f || overshoot == 0f) return 0f
    return sign(overshoot) * reach * tanh(abs(overshoot) * grip / reach)
}

/**
 * An interaction source whose press lasts at least [minPressMs]: the release is passed on late when the finger was quicker. Material's
 * button shapes (and ButtonGroup widths) are springs that start on the press and reverse on the release, so a quick tap barely moves
 * them; held for a beat, every tap shows the whole morph. Give it to a button as its `interactionSource`.
 */
@Composable
fun rememberTapInteractionSource(minPressMs: Long = 120): MutableInteractionSource {
    val scope = rememberCoroutineScope()
    return remember(scope, minPressMs) { TapInteractionSource(scope, minPressMs) }
}

private class TapInteractionSource(private val scope: CoroutineScope, private val minPressMs: Long) : MutableInteractionSource {
    private val inner = MutableInteractionSource()
    private val pressedAt = HashMap<PressInteraction.Press, Long>()
    override val interactions get() = inner.interactions

    override suspend fun emit(interaction: Interaction) {
        when (interaction) {
            is PressInteraction.Press -> pressedAt[interaction] = System.nanoTime()
            is PressInteraction.Release, is PressInteraction.Cancel -> {
                val press = (interaction as? PressInteraction.Release)?.press ?: (interaction as PressInteraction.Cancel).press
                val start = pressedAt.remove(press)
                if (start != null) {
                    val held = (System.nanoTime() - start) / 1_000_000
                    if (held < minPressMs) delay(minPressMs - held)
                }
            }
        }
        inner.emit(interaction)
    }

    // The delay must not hold up the gesture that reports the release, so it runs on its own coroutine.
    override fun tryEmit(interaction: Interaction): Boolean {
        scope.launch { emit(interaction) }
        return true
    }
}
