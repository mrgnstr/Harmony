package com.mrgnstr.harmony.core.debug

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mrgnstr.harmony.BuildConfig

/**
 * Every debug switch in one place. [enabled] comes from the build (always in debug builds; in release only when built with
 * `-PdebugOptions=true`), and while it is off every [DebugFlag] reads as its default, so a release build behaves as if no
 * switch existed and R8 can drop the debug UI. The values are not saved: a forgotten switch never outlives the app.
 *
 * To add a switch: add a flag here (it joins [all], so Settings and the cover overlay list it) and read `flag.on` where it matters.
 */
object DebugOptions {
    const val enabled: Boolean = BuildConfig.DEBUG_OPTIONS

    private val registry = ArrayList<DebugFlag>()
    private fun flag(label: String, default: Boolean = true) = DebugFlag(label, default).also { registry += it }

    /** The Now Playing cover's switches panel (swipe sideways on the cover to hide it). */
    var overlayVisible by mutableStateOf(true)

    /**
     * Temporary far-blur tuning, edited by the sliders at the top of the cover overlay (not the Settings list) and not saved.
     * Start, strength and ramp are shares of the cover's height H: where the far gaussian begins fading in, how soft it gets, and
     * how far the fade takes. Once the values are picked they get hardcoded into CoverExtension and this goes away.
     */
    var farBlurOn by mutableStateOf(true)
    var farBlurStart by mutableStateOf(0.12f)
    var farBlurSigma by mutableStateOf(0.14f)
    var farBlurRamp by mutableStateOf(0.12f)
    /** How much the far blur's start curves across the screen: positive comes in higher at the sides, negative higher in the middle. */
    var farBlurCurve by mutableStateOf(0f)

    // The blur around the Now Playing cover (CoverExtension / CoverStripCache). Off = what is left without that layer
    // (all off: the cover with its last row stretched, unblurred).
    val blurInside = flag("Blur into cover")
    val blurOutside = flag("Sideways blur")
    val blurEdgeVertical = flag("Vertical blur at edge")
    val blurSharpCover = flag("Sharp cover first")
    val scrim = flag("Darkening")

    /** The animated background in 16-bit floats, upscaled and dithered in one pass (off = the old 8-bit path). */
    val flowFloat = flag("Float background")

    /** About one level of noise over the blurred background (see Modifier.dither), against banding on dark covers. */
    val dither = flag("Dither")

    /** Holds animated covers on the frame they are on (to compare the blur around a cover frame by frame). */
    val freezeCovers = flag("Freeze animated covers", default = false)

    /** Greys out what can't be played offline (see OfflineDim) without touching the network, so it can be checked over wireless adb. */
    val offline = flag("Pretend to be offline", default = false)

    val all: List<DebugFlag> get() = registry
}

class DebugFlag internal constructor(val label: String, private val default: Boolean) {
    private var state by mutableStateOf(default)

    /** The value to act on: the switch while debug options are enabled, the default otherwise. */
    var on: Boolean
        get() = if (DebugOptions.enabled) state else default
        set(value) { state = value }
}
