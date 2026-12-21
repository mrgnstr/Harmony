package com.mrgnstr.harmony.core.artwork

import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.util.LruCache
import androidx.annotation.RequiresApi
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.mrgnstr.harmony.core.debug.DebugOptions
import com.mrgnstr.harmony.core.designsystem.CoverFadeMs
import com.mrgnstr.harmony.core.designsystem.alphaMask
import com.mrgnstr.harmony.core.designsystem.effectThenMask
import com.mrgnstr.harmony.core.designsystem.icons.SymbolIcon
import com.mrgnstr.harmony.core.designsystem.icons.Symbols
import com.mrgnstr.harmony.core.designsystem.realTimeBlur
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// The blur around the full-screen cover: the cover's last row stretched away from it, blurred the way Apple Music's own cover
// extension is (their image server's SHT.AMTPPS01 effect; measured 2026-12-12 on 11 covers at 600 and 1200 px and rebuilt within
// 4 grey levels on average; their darkening is left out, it is there for their text). Every number is a share of the cover's
// size H, so it looks the same at any size. Live: a few fixed gaussian levels faded in by distance (API 33+, see [EdgeBlur]);
// CoverStripCache builds the same on the CPU from these constants for everything else.

/** The blur reaches this far into the cover by default (in all directions), growing from nothing: the setting adjusts it. */
internal const val BlurInside = 0.10f
/** The most the blur-into-cover setting can reach, as a share of H (the setting's maximum). 0 turns the layer off. */
internal const val BlurInsideMax = 0.5f
/**
 * Its sigma at the cover's edge: the same as the sideways blur's there ([BlurEdgeSigma]). The two were fitted separately (1.2% and
 * 1.4%) and the switch between them sits in one row of the 1/4 layer, so a narrow bright detail stepped ~13% darker across that row
 * (My Everything's stool legs: a faint line along the edge that the streak fade-in, linear light and the vertical mix never fixed).
 */
internal const val BlurInsideSigma = 0.014f
/** How it grows over that zone: sigma = BlurInsideSigma * t^this (a slow start keeps the picture sharp longer). */
internal const val BlurInsideCurve = 1.5f
/**
 * Outside the cover the stretched row is blurred sideways: sigma = BlurEdgeSigma + BlurGrowth * t^BlurGrowthCurve (t = distance over
 * H), capped at BlurMaxSigma (Apple's cap, ~0.2 H out). Re-fitted 2026-12-12 with robust fits over 11 covers; the first fit
 * (1.5% + 0.3 px per px, up to 7%) was 1.3-1.4x too strong in the middle (covers Apple blurs in linear light fit badly in sRGB and
 * pulled it up). These are true sigmas: Android's blur takes a radius ([radiusOf]). Past these a stronger far gaussian fades in
 * (see [BlurFarSigma] and [farMaskAt]); it is the same sideways blur, the stretched field is vertically uniform.
 */
internal const val BlurEdgeSigma = 0.014f
internal const val BlurGrowth = 0.49f
internal const val BlurGrowthCurve = 1.4f
internal const val BlurMaxSigma = 0.065f
/**
 * The far gaussian (picked on the 11T, 2026-12-14; all shares of H): it starts fading in [BlurFarStart] out from the cover's edge,
 * takes [BlurFarRamp] to reach sigma [BlurFarSigma], and [BlurFarCurve] pulls its start closer to the cover towards the sides.
 */
internal const val BlurFarStart = 0f
internal const val BlurFarSigma = 0.30f
internal const val BlurFarRamp = 0.40f
internal const val BlurFarCurve = 0.05f
/**
 * The least blur the 1/[LiveBlurDownscale] layer may show (low-res px): less, and its pixels show as 4 px blocks once it is scaled
 * up. The base level inside the cover has it, and the layer only replaces the sharp cover once the wanted blur passes it.
 * 1.2 (4.8 screen px) hides the grid on detailed and animated covers; at 0.8 the blocks showed through the weak blur near the
 * cover's inner edge (the reason the inside was once split into its own full-resolution layer, which then left an edge seam).
 */
internal const val LowResFloor = 1.2f
/** The blurred layer replaces the sharp cover once the blur passes this many screen px: [LowResFloor] in screen px. */
internal const val BlurShownFrom = LowResFloor * 4f

/** How many of the cover's edge rows (screen px) are stretched to fill the space beyond it. */
internal const val StretchRows = 3f
/** The live blur is computed at 1/this of the screen resolution in each direction. */
internal const val LiveBlurDownscale = 4f

/**
 * The sigma wanted at [d] px from the cover's edge (negative: inside the cover) around a cover [size] px high (any unit, the same
 * for all three). [inside] is the zone's share of H (0 = none, the layer off). This is the near blur only: the far gaussian is not
 * a wanted sigma but its own layer faded in by [farMaskAt].
 */
internal fun blurSigmaAt(d: Float, size: Float, inside: Float): Float {
    if (d <= 0f) {
        val zone = inside * size
        return if (zone <= 0f) 0f else {
            val t = ((d + zone) / zone).coerceIn(0f, 1f)
            BlurInsideSigma * size * t.pow(BlurInsideCurve)
        }
    }
    return minOf(BlurEdgeSigma * size + BlurGrowth * size * (d / size).pow(BlurGrowthCurve), BlurMaxSigma * size)
}

/** How much of the far gaussian shows [d] outside the edge, [xf] (0 at the middle, 1 at a side) across: the Kotlin twin of [LevelAgsl]. */
internal fun farMaskAt(d: Float, size: Float, xf: Float): Float {
    val start = BlurFarStart - BlurFarCurve * xf * xf
    val t = ((d / size - start) / BlurFarRamp.coerceAtLeast(0.001f)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/** The fixed sigmas (layer px) of the levels inside the cover, [insideSigma] being its widest; one level when the zone is off. */
internal fun insideLevels(insideSigma: Float, active: Boolean): List<Float> =
    if (active) listOf(LowResFloor, maxOf(insideSigma / 3f, LowResFloor + 0.3f), maxOf(insideSigma * 2f / 3f, LowResFloor + 0.6f), maxOf(insideSigma, LowResFloor + 0.9f))
    else listOf(LowResFloor)

/** The fixed sigmas (layer px) of the sideways levels outside it, for a cover [sizeLayer] high. */
internal fun outsideLevels(sizeLayer: Float, on: Boolean): List<Float> =
    if (on) listOf(BlurEdgeSigma, 0.025f, 0.04f, BlurMaxSigma).map { it * sizeLayer } else listOf(0f)

/** How much of level [k] (sigma [hi], the one below [lo]) shows where the wanted sigma is [want]: the Kotlin twin of [LevelAgsl]. */
internal fun levelAlphaAt(k: Int, lo: Float, hi: Float, want: Float): Float =
    if (k == 0) 1f else ((want - lo) / (hi - lo).coerceAtLeast(0.001f)).coerceIn(0f, 1f)

/**
 * The radius to give Android's blur for a wanted gaussian [sigma]: it turns a radius into sigma = 0.57735 * radius + 0.5 (hwui's
 * Blur::convertRadiusToSigma). Until 2026-12-12 the sigmas were passed as radii, so everything blurred ~0.6x as much as written.
 */
internal fun radiusOf(sigma: Float): Float = ((sigma - 0.5f) / 0.57735f).coerceAtLeast(0.01f)

private val CoverBitmapCache = LruCache<String, ImageBitmap>(6)

internal class LoadedCover(val key: String, val bitmap: ImageBitmap?) {
    /** This cover's animation, once loaded (see [CoverMotion]); drawn over [bitmap] wherever the cover is. */
    var motion by mutableStateOf<AnimatedCover?>(null)
}

/**
 * Holds the active cover and, while a song change is crossfading, the previous cover [from] and the shared [alpha]
 * (0..1 over [CoverFadeMs]). Both the sharp cover in the player sheet and the blur in [CoverExtension] (every copy of it) draw from
 * this state so they start and finish fading on the exact same frame.
 */
@Stable
class CoverTransition {
    internal var current by mutableStateOf<LoadedCover?>(null)
    internal var from by mutableStateOf<LoadedCover?>(null)
    internal val alpha = Animatable(1f)

    /** How much of the animation shows over the still cover (0..1), read in the draw phase; the player fades it as it collapses. */
    var motionMix: () -> Float = { 1f }
}

/**
 * Loads and plays the animated cover of the song [state] shows, while [enabled] (and drops it when not). [rate] is the speed
 * (see [AnimatedCover.run]); the outgoing cover of a song change keeps playing until it has faded out.
 */
@Composable
fun CoverMotion(state: CoverTransition, songId: Long, albumId: Long, album: String?, artist: String?, enabled: Boolean, rate: () -> Float) {
    val context = LocalContext.current
    val currentRate by rememberUpdatedState(rate)
    val current = state.current
    val key = remember(songId, albumId) { ArtworkKey(songId, albumId).cacheKey }
    LaunchedEffect(current, enabled, key) {
        if (current == null || current.key != key) return@LaunchedEffect
        if (!enabled) { current.motion = null; return@LaunchedEffect }
        if (current.motion == null) current.motion = AnimatedCovers.load(context, songId, albumId, album, artist)
    }
    current?.motion?.let { m -> LaunchedEffect(m) { m.run { currentRate() } } }
    state.from?.motion?.let { m -> LaunchedEffect(m) { m.run { currentRate() } } }
}

@Composable
internal fun rememberCoverTransition(songId: Long, albumId: Long, sizePx: Int): CoverTransition {
    val context = LocalContext.current
    val state = remember { CoverTransition() }
    val key = remember(songId, albumId) { ArtworkKey(songId, albumId) }
    val targetPx = sizePx.coerceIn(256, 2048)
    val cacheId = "${key.cacheKey}|$targetPx"
    LaunchedEffect(cacheId) {
        if (state.current?.key == key.cacheKey) return@LaunchedEffect
        val bitmap = CoverBitmapCache.get(cacheId) ?: withContext(Dispatchers.IO) {
            ArtworkDecoder.decode(context, key.songId, key.albumId, targetPx)?.asImageBitmap()
                ?.also { CoverBitmapCache.put(cacheId, it) }
        }
        val loaded = LoadedCover(key.cacheKey, bitmap)
        val prev = state.current
        if (prev == null) {
            state.current = loaded
        } else {
            state.from = prev
            state.current = loaded
            state.alpha.snapTo(0f)
            try {
                state.alpha.animateTo(1f, tween(CoverFadeMs))
            } finally {
                if (state.current === loaded) state.from = null
            }
        }
    }
    return state
}

/** Draws [state]'s cover, crossfading from the previous cover when [CoverTransition.from] is set. */
@Composable
internal fun CoverBox(state: CoverTransition, modifier: Modifier = Modifier, contentScale: ContentScale = ContentScale.Fit) {
    Box(modifier) {
        val prev = state.from
        val curr = state.current
        if (prev != null) {
            SingleCover(prev, state.motionMix, Modifier.fillMaxSize(), contentScale)
        }
        if (curr != null) {
            SingleCover(
                curr, state.motionMix,
                Modifier.fillMaxSize().then(if (prev != null) Modifier.graphicsLayer { alpha = state.alpha.value } else Modifier),
                contentScale,
            )
        } else {
            SingleCover(null, state.motionMix, Modifier.fillMaxSize(), contentScale)
        }
    }
}

@Composable
private fun SingleCover(cover: LoadedCover?, mix: () -> Float, modifier: Modifier, contentScale: ContentScale = ContentScale.Fit) {
    val bitmap = cover?.bitmap
    val motion = cover?.motion
    if (bitmap != null && motion != null) {
        // The still under the animation: shown while the first frame decodes, and through it as the player fades the motion out.
        Box(modifier) {
            Image(bitmap = bitmap, contentDescription = null, contentScale = contentScale, filterQuality = FilterQuality.Medium, modifier = Modifier.fillMaxSize())
            // Frames are read in the draw phase: a new one redraws every copy of the cover, never recomposes.
            Spacer(Modifier.fillMaxSize().drawBehind { motion.shown?.let { with(motion) { draw(it, mix().coerceIn(0f, 1f)) } } })
        }
    } else if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            contentScale = contentScale,
            filterQuality = FilterQuality.Medium,
            modifier = modifier,
        )
    } else {
        Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
            SymbolIcon(Symbols.MusicNote, null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f), size = 72.dp)
        }
    }
}

/**
 * The cover's surroundings, drawn over the sharp cover.
 *
 * Android 13+ (not LOW tier, Live Cover Blur on): blurred live, so it follows animated covers. Everything else: the same look
 * precomputed once per cover on a background thread by [load] as two bitmaps, so nothing is blurred per frame.
 */
@Composable
fun CoverExtension(
    songId: Long,
    albumId: Long,
    cover: CoverTransition,
    coverTopPx: Float,
    /** The cover's width: the screen's, full-screen. The blur's sizes are shares of it. */
    coverWidthPx: Float,
    coverHeightPx: Float,
    blurInside: Float,
    load: suspend (CoverStripSpec) -> CoverStrips?,
    modifier: Modifier = Modifier,
    ready: (CoverStripSpec) -> CoverStrips? = { null },
) {
    val live = realTimeBlur()
    BoxWithConstraints(modifier.fillMaxSize()) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val coverBottom = coverTopPx + coverHeightPx
        if (live) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // The box on each side reaches into the cover by the blur's zone plus room for its kernel.
                val reach = (blurInside + 3f * BlurInsideSigma) * coverWidthPx + 2f * LiveBlurDownscale
                if (coverBottom < h - 1f) {
                    val y0 = (coverBottom - reach).coerceAtLeast(0f)
                    EdgeBlur(cover, coverTopPx, coverWidthPx, coverHeightPx, w, y0, h, coverBottom, below = true, blurInside = blurInside)
                }
                if (coverTopPx > 1f) {
                    val y1 = (coverTopPx + reach).coerceAtMost(h)
                    EdgeBlur(cover, coverTopPx, coverWidthPx, coverHeightPx, w, 0f, y1, coverTopPx, below = false, blurInside = blurInside)
                }
            }
        } else {
            PrecomputedExtension(songId, albumId, coverTopPx, coverBottom, w, h, blurInside, load, ready)
        }
    }
}

/**
 * The spec [PrecomputedExtension] asks for, for a screen of [widthPx] x [heightPx] with the cover's top and bottom edges at
 * [topPx] / [bottomPx]. The player builds the same one for the songs coming up, so their bitmaps are in the cache beforehand.
 */
@Composable
fun rememberCoverStripSpecFactory(blurInside: Float): (Long, Long, Int, Int, Int, Int) -> CoverStripSpec {
    val inside = DebugOptions.blurInside.on
    val outside = DebugOptions.blurOutside.on
    val edgeVertical = DebugOptions.blurEdgeVertical.on
    val sharpCover = DebugOptions.blurSharpCover.on
    val far = DebugOptions.blurFar.on
    return remember(inside, outside, edgeVertical, sharpCover, far, blurInside) {
        { songId, albumId, width, height, top, bottom ->
            CoverStripSpec(
                songId, albumId, width, coverPx = bottom - top,
                aboveCoverPx = top.coerceAtLeast(0), belowCoverPx = (height - bottom).coerceAtLeast(0),
                inside = inside, outside = outside, edgeVertical = edgeVertical, sharpCover = sharpCover, far = far,
                insideShare = blurInside,
            )
        }
    }
}

/** The two pre-blurred bitmaps built by [load]; used where the live blur isn't available. */
@Composable
private fun PrecomputedExtension(
    songId: Long,
    albumId: Long,
    coverTopPx: Float,
    coverBottom: Float,
    w: Float,
    h: Float,
    blurInside: Float,
    load: suspend (CoverStripSpec) -> CoverStrips?,
    ready: (CoverStripSpec) -> CoverStrips?,
) {
    val density = LocalDensity.current
    val top = coverTopPx.roundToInt()
    val bottom = coverBottom.roundToInt()
    val width = w.roundToInt()
    val height = h.roundToInt()
    // The debug switches apply here too (inside the factory), so the two paths can be compared layer by layer.
    val specOf = rememberCoverStripSpecFactory(blurInside)
    val spec = remember(specOf, songId, albumId, width, height, top, bottom) { specOf(songId, albumId, width, height, top, bottom) }
    val insidePx = spec.insidePx
    val abovePx = spec.aboveRows * LiveBlurDownscale.toInt()
    // Starts with the bitmaps if they were built in advance, so there is nothing to fade in.
    var strips by remember { mutableStateOf(ready(spec)) }
    LaunchedEffect(spec) {
        strips = ready(spec) ?: load(spec)
    }

    // The old strips stay until the new ones are ready, then fade across, so a song change never shows a gap or a mismatch.
    Crossfade(targetState = strips, animationSpec = tween(CoverFadeMs), label = "cover-strips") { st ->
        if (st == null) return@Crossfade
        Box(Modifier.fillMaxSize()) {
            st.top?.let { bmp ->
                val image = remember(bmp) { bmp.asImageBitmap() }
                Image(
                    bitmap = image, contentDescription = null, contentScale = ContentScale.FillBounds, filterQuality = FilterQuality.Medium,
                    modifier = Modifier.offset { IntOffset(0, top - abovePx) }
                        .size(with(density) { width.toDp() }, with(density) { (abovePx + insidePx).toDp() }),
                )
            }
            st.bottom?.let { bmp ->
                val image = remember(bmp) { bmp.asImageBitmap() }
                val y = bottom - insidePx
                Image(
                    bitmap = image, contentDescription = null, contentScale = ContentScale.FillBounds, filterQuality = FilterQuality.Medium,
                    modifier = Modifier.offset { IntOffset(0, y) }
                        .size(with(density) { width.toDp() }, with(density) { (insidePx + spec.belowRows * LiveBlurDownscale.toInt()).toDp() }),
                )
            }
        }
    }
}

/**
 * One side of the cover, live (API 33+): [StretchedCover] blurred by a few fixed gaussian levels, each faded in where
 * [blurSigmaAt] has reached it ([LevelAgsl]): inside the cover in all directions, outside sideways (and vertically only as much
 * as at the edge, which mixes in the cover's last rows there just as the inside blur does: without it the first row outside was
 * the bare last row and the last row inside an average of several, a visible seam). Over the sharp cover the whole layer only
 * shows once the blur is past [BlurShownFrom] ([ShownAgsl]). At 1/[LiveBlurDownscale] resolution, scaled up.
 * The inside and outside regions share ONE layer, so their complementary masks meet inside it with no seam. Splitting the inside
 * into its own full-resolution layer looked crisper but left a one-pixel line where the two composited layers met; the pixelation
 * it fixed is gone instead by keeping the low-resolution base blur ([LowResFloor]) wide enough to hide the upscaled grid.
 * The box spans screen y [boxTopPx]..[boxBottomPx]; [edgeScreenPx] is the cover's edge in screen coordinates.
 * Debug switches: Blur into cover, Sideways blur, Vertical blur at edge, Sharp cover first.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun EdgeBlur(
    cover: CoverTransition,
    coverTopPx: Float,
    coverWidthPx: Float,
    coverHeightPx: Float,
    widthPx: Float,
    boxTopPx: Float,
    boxBottomPx: Float,
    edgeScreenPx: Float,
    below: Boolean,
    blurInside: Float,
) {
    val density = LocalDensity.current
    val q = LiveBlurDownscale
    val layerW = widthPx / q
    val layerH = (boxBottomPx - boxTopPx) / q
    val sizeLayer = coverWidthPx / q
    val heightLayer = coverHeightPx / q
    val edgeY = (edgeScreenPx - boxTopPx) / q
    val inside = DebugOptions.blurInside.on
    val outside = DebugOptions.blurOutside.on
    val edgeVertical = DebugOptions.blurEdgeVertical.on
    val sharpCover = DebugOptions.blurSharpCover.on
    // The setting reaches into the cover unless it is 0, and the debug switch can force the layer off.
    val insideActive = inside && blurInside > 0f
    val farOn = outside && DebugOptions.blurFar.on
    val levels = remember(sizeLayer, edgeY, below, insideActive, outside, edgeVertical, blurInside, farOn) {
        // Sigmas in layer px. The first level of each set is its base (opaque wherever its region is).
        val insideSigma = BlurInsideSigma * sizeLayer
        // Without the blur into the cover its base level stays (a little blurred), so the layer has no transparent gap at the edge.
        // CoverStripCache builds the same levels (these helpers are shared) so the two paths stay one look.
        val insideSet = insideLevels(insideSigma, insideActive)
        val outsideSet = outsideLevels(sizeLayer, outside)
        val vertical = if (edgeVertical) insideSigma else 0f
        fun level(region: Int, set: List<Float>, k: Int, far: Boolean = false): Pair<androidx.compose.ui.graphics.RenderEffect, Brush> {
            val sigma = set[k].coerceAtLeast(0.01f)
            val sigmaY = if (region == 0) sigma else vertical.coerceAtLeast(0.01f)
            val effect = android.graphics.RenderEffect.createBlurEffect(radiusOf(sigma), radiusOf(sigmaY), Shader.TileMode.CLAMP).asComposeRenderEffect()
            val mask = RuntimeShader(LevelAgsl).apply {
                setWantUniforms(edgeY, below, sizeLayer, blurInside)
                setFloatUniform("region", region.toFloat())
                setFloatUniform("lo", if (k == 0) -1f else set[k - 1])
                setFloatUniform("hi", set[k])
                setFloatUniform("far", if (far) 1f else 0f)
                setFloatUniform("farFrom", BlurFarStart)
                setFloatUniform("farRamp", BlurFarRamp)
                setFloatUniform("farCurve", BlurFarCurve)
                setFloatUniform("halfW", layerW / 2f)
            }
            return effect to ShaderBrush(mask)
        }
        val near = insideSet.indices.map { level(0, insideSet, it) } + outsideSet.indices.map { level(1, outsideSet, it) }
        // The far gaussian fades in by distance (share of H), not by the wanted sigma, so its start and ramp are independent.
        val far = if (farOn) listOf(level(1, listOf(BlurFarSigma * sizeLayer), 0, far = true)) else emptyList()
        near + far
    }
    val shown = remember(sizeLayer, edgeY, below, insideActive, sharpCover, blurInside) {
        ShaderBrush(RuntimeShader(ShownAgsl).apply {
            setWantUniforms(edgeY, below, sizeLayer, blurInside)
            setFloatUniform("mode", if (!insideActive) 1f else if (!sharpCover) 2f else 0f)
            setFloatUniform("shownFrom", BlurShownFrom / q)
        })
    }
    Box(
        Modifier
            .offset { IntOffset(0, boxTopPx.roundToInt()) }
            .size(with(density) { widthPx.toDp() }, with(density) { (boxBottomPx - boxTopPx).toDp() })
            .clipToBounds(),
    ) {
        Box(
            Modifier
                .wrapContentSize(Alignment.TopStart, unbounded = true)
                .size(with(density) { layerW.toDp() }, with(density) { layerH.toDp() })
                .graphicsLayer {
                    scaleX = q; scaleY = q
                    transformOrigin = TransformOrigin(0f, 0f)
                }
                .alphaMask(shown),
        ) {
            levels.forEach { (effect, mask) ->
                Box(Modifier.fillMaxSize().effectThenMask(effect, mask)) {
                    StretchedCover(cover, coverTopPx / q, heightLayer, boxTopPx / q, boxBottomPx / q, layerW, below, q)
                }
            }
        }
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun RuntimeShader.setWantUniforms(edgeY: Float, below: Boolean, size: Float, insideShare: Float) {
    setFloatUniform("edgeY", edgeY)
    setFloatUniform("dir", if (below) 1f else -1f)
    setFloatUniform("size", size)
    setFloatUniform("inside", insideShare)
    setFloatUniform("insideSigma", BlurInsideSigma)
    setFloatUniform("insideCurve", BlurInsideCurve)
    setFloatUniform("edgeSigma", BlurEdgeSigma)
    setFloatUniform("growth", BlurGrowth)
    setFloatUniform("growthCurve", BlurGrowthCurve)
    setFloatUniform("maxSigma", BlurMaxSigma)
}

/**
 * The cover at its exact place and size, with its last row ([StretchRows] screen px) stretched over the space beyond the edge on
 * this side ([y1] below, [y0] above). All in the layer's pixels, [q] screen px each.
 */
@Composable
private fun StretchedCover(cover: CoverTransition, coverTop: Float, coverHeight: Float, y0: Float, y1: Float, width: Float, below: Boolean, q: Float) {
    val density = LocalDensity.current
    val tile = Modifier
        .wrapContentSize(Alignment.TopStart, unbounded = true)
        .size(with(density) { width.toDp() }, with(density) { coverHeight.toDp() })
    val space = (if (below) y1 - (coverTop + coverHeight) else coverTop - y0) + 1f
    val rows = StretchRows / q
    // More than the 1 px guard means there is real room beyond the edge to stretch into (an inside-cover layer has none: it stops
    // at the edge).
    if (space > 1f) {
        // Mirrored about a line one pixel inside the cover, under it: where the edge falls between two pixels, the cover and an
        // extension meeting exactly at the edge each half-cover the pixel on it, and the gap shows as a thin line across the screen.
        CoverBox(
            state = cover,
            contentScale = ContentScale.FillBounds,
            modifier = tile.graphicsLayer {
                translationY = coverTop - y0 + if (below) -1f else 1f
                transformOrigin = TransformOrigin(0.5f, if (below) 1f else 0f)
                scaleY = -(space / rows)
            },
        )
    }
    CoverBox(state = cover, modifier = tile.graphicsLayer { translationY = coverTop - y0 }, contentScale = ContentScale.FillBounds)
}

// [blurSigmaAt] in AGSL (everything in low-res px): s(p) is the distance outside the cover's edge (negative inside).
private const val WantAgsl = """
uniform float edgeY;
uniform float dir;
uniform float size;
uniform float inside;
uniform float insideSigma;
uniform float insideCurve;
uniform float edgeSigma;
uniform float growth;
uniform float growthCurve;
uniform float maxSigma;

float s(float2 p) { return (p.y - edgeY) * dir; }
float want(float d) {
    if (d <= 0.0) {
        float zone = max(inside * size, 0.001);
        float t = clamp((d + inside * size) / zone, 0.0, 1.0);
        return insideSigma * size * pow(t, insideCurve);
    }
    return min(edgeSigma * size + growth * size * pow(d / size, growthCurve), maxSigma * size);
}
"""

// Alpha of one blur level: only inside the cover for region 0, only outside it for region 1; a region's first level (lo < 0)
// everywhere in it, each one after faded in as the wanted sigma goes from the level below (lo) to it (hi). The far gaussian
// ([far] > 0.5) instead fades in by distance: [farFrom] (share of H) where it starts, over [farRamp] to full.
private const val LevelAgsl = WantAgsl + """
uniform float region;
uniform float lo;
uniform float hi;
uniform float far;
uniform float farFrom;
uniform float farRamp;
uniform float farCurve;
uniform float halfW;

half4 main(float2 p) {
    float d = s(p);
    if ((region < 0.5) != (d <= 0.0)) { return half4(0.0); }
    float a;
    if (far > 0.5) {
        // The transition curves across the screen: [farCurve] raises where it starts (closer to the cover) towards the sides,
        // xf^2 keeping the middle flat; negative lowers the sides instead.
        float xf = abs(p.x - halfW) / max(halfW, 1.0);
        float start = farFrom - farCurve * xf * xf;
        float t = clamp((d / size - start) / max(farRamp, 0.001), 0.0, 1.0);
        a = t * t * (3.0 - 2.0 * t);
    } else {
        a = lo < 0.0 ? 1.0 : clamp((want(d) - lo) / max(hi - lo, 0.001), 0.0, 1.0);
    }
    return half4(0.0, 0.0, 0.0, a);
}
"""

// Alpha of the whole blurred layer over the sharp cover: 1 outside; inside, once the wanted sigma passes shownFrom (mode 0),
// only one pixel in (mode 1: no blur into the cover; the pixel on a fractional edge, or it shows as a thin dark bar), or over the
// whole inside zone (mode 2: the low-resolution copy from its start).
private const val ShownAgsl = WantAgsl + """
uniform float mode;
uniform float shownFrom;

half4 main(float2 p) {
    float d = s(p);
    if (d > 0.0) { return half4(0.0, 0.0, 0.0, 1.0); }
    if (mode > 1.5) { return half4(0.0, 0.0, 0.0, d > -inside * size ? 1.0 : 0.0); }
    if (mode > 0.5) { return half4(0.0, 0.0, 0.0, d > -1.0 ? 1.0 : 0.0); }
    return half4(0.0, 0.0, 0.0, clamp(want(d) / shownFrom, 0.0, 1.0));
}
"""
