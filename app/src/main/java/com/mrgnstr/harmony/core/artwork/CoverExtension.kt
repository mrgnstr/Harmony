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

/** The blur reaches this far into the cover (in all directions), growing from nothing. */
internal const val BlurInside = 0.10f
/** Its sigma at the cover's edge. */
internal const val BlurInsideSigma = 0.012f
/** How it grows over that zone: sigma = BlurInsideSigma * t^this (a slow start keeps the picture sharp longer). */
internal const val BlurInsideCurve = 1.5f
/**
 * Outside the cover the stretched row is blurred sideways: sigma = BlurEdgeSigma + BlurGrowth * t^BlurGrowthCurve (t = distance over
 * H), at most BlurMaxSigma (reached about 0.2 H out). Re-fitted 2026-12-12 with robust fits over 11 covers; the first fit (1.5% + 0.3 px
 * per px, up to 7%) was 1.3-1.4x too strong in the middle (covers Apple blurs in linear light fit badly in sRGB and pulled it up).
 * These are true sigmas: Android's blur takes a radius ([radiusOf]).
 */
internal const val BlurEdgeSigma = 0.014f
internal const val BlurGrowth = 0.49f
internal const val BlurGrowthCurve = 1.4f
internal const val BlurMaxSigma = 0.065f
/**
 * The streaks start this far inside the cover and fade in (t^[BlurStreakCurve]) over the blurred cover up to its edge, so a shape
 * crossing the edge hands over to its streak instead of stopping dead in a straight line. Apple's renders fade in over ~1.25% of H,
 * but their streaks keep a bright detail's brightness (they blur in linear light); ours, blurred in sRGB, dim in a bright detail's
 * column, and over 1.25% that drop was steep enough to read as a line (My Everything's stool legs: 2.4 per row inside against 0.4
 * outside). Over 4% the slope stays even across the edge.
 */
internal const val BlurStreakInto = 0.04f
internal const val BlurStreakCurve = 1.5f
/**
 * The least blur the 1/[LiveBlurDownscale] layer may show (low-res px): less, and its pixels show as 4 px blocks once it is scaled
 * up. The base level inside the cover has it, and the layer only replaces the sharp cover once the wanted blur passes it.
 */
internal const val LowResFloor = 0.8f
/** The blurred layer replaces the sharp cover once the blur passes this many screen px: [LowResFloor] in screen px. */
internal const val BlurShownFrom = LowResFloor * 4f
/** How much of the streak shows at [d] px from the edge (negative: inside) around a cover [size] px high; [into] is the zone. */
internal fun streakShare(d: Float, size: Float, into: Float = BlurStreakInto): Float = when {
    d > 0f -> 1f
    into <= 0f -> 0f
    else -> ((d + into * size) / (into * size)).coerceIn(0f, 1f).pow(BlurStreakCurve)
}

/** How many of the cover's edge rows (screen px) are stretched to fill the space beyond it. */
internal const val StretchRows = 3f
/** The live blur is computed at 1/this of the screen resolution in each direction. */
internal const val LiveBlurDownscale = 4f

/** The sigma wanted at [d] px from the cover's edge (negative: inside the cover) around a cover [size] px high. */
internal fun blurSigmaAt(d: Float, size: Float): Float = if (d <= 0f) {
    val t = ((d + BlurInside * size) / (BlurInside * size)).coerceIn(0f, 1f)
    BlurInsideSigma * size * t.pow(BlurInsideCurve)
} else {
    minOf(BlurEdgeSigma * size + BlurGrowth * size * (d / size).pow(BlurGrowthCurve), BlurMaxSigma * size)
}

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
internal fun CoverBox(state: CoverTransition, modifier: Modifier = Modifier) {
    Box(modifier) {
        val prev = state.from
        val curr = state.current
        if (prev != null) {
            SingleCover(prev, state.motionMix, Modifier.fillMaxSize())
        }
        if (curr != null) {
            SingleCover(
                curr, state.motionMix,
                Modifier.fillMaxSize().then(if (prev != null) Modifier.graphicsLayer { alpha = state.alpha.value } else Modifier),
            )
        } else {
            SingleCover(null, state.motionMix, Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun SingleCover(cover: LoadedCover?, mix: () -> Float, modifier: Modifier) {
    val bitmap = cover?.bitmap
    val motion = cover?.motion
    if (bitmap != null && motion != null) {
        // The still under the animation: shown while the first frame decodes, and through it as the player fades the motion out.
        Box(modifier) {
            Image(bitmap = bitmap, contentDescription = null, contentScale = ContentScale.Crop, filterQuality = FilterQuality.Medium, modifier = Modifier.fillMaxSize())
            // Frames are read in the draw phase: a new one redraws every copy of the cover, never recomposes.
            Spacer(Modifier.fillMaxSize().drawBehind { motion.shown?.let { with(motion) { draw(it, mix().coerceIn(0f, 1f)) } } })
        }
    } else if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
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
    coverSizePx: Float,
    load: suspend (CoverStripSpec) -> CoverStrips?,
    modifier: Modifier = Modifier,
    ready: (CoverStripSpec) -> CoverStrips? = { null },
) {
    val live = realTimeBlur()
    BoxWithConstraints(modifier.fillMaxSize()) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val coverBottom = coverTopPx + coverSizePx
        if (live) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // The box on each side reaches into the cover by the blur's zone plus room for its kernel.
                val reach = (BlurInside + 3f * BlurInsideSigma) * coverSizePx + 2f * LiveBlurDownscale
                if (coverBottom < h - 1f) {
                    val y0 = (coverBottom - reach).coerceAtLeast(0f)
                    EdgeBlur(cover, coverTopPx, coverSizePx, w, y0, h, coverBottom - y0, below = true)
                }
                if (coverTopPx > 1f) {
                    val y1 = (coverTopPx + reach).coerceAtMost(h)
                    EdgeBlur(cover, coverTopPx, coverSizePx, w, 0f, y1, coverTopPx, below = false)
                }
            }
        } else {
            PrecomputedExtension(songId, albumId, coverTopPx, coverBottom, w, h, load, ready)
        }
    }
}

/**
 * The spec [PrecomputedExtension] asks for, for a screen of [widthPx] x [heightPx] with the cover's top and bottom edges at
 * [topPx] / [bottomPx]. The player builds the same one for the songs coming up, so their bitmaps are in the cache beforehand.
 */
@Composable
fun rememberCoverStripSpecFactory(): (Long, Long, Int, Int, Int, Int) -> CoverStripSpec {
    val inside = DebugOptions.blurInside.on
    val outside = DebugOptions.blurOutside.on
    val edgeVertical = DebugOptions.blurEdgeVertical.on
    val streaks = DebugOptions.blurStreaks.on
    val sharpCover = DebugOptions.blurSharpCover.on
    return remember(inside, outside, edgeVertical, streaks, sharpCover) {
        { songId, albumId, width, height, top, bottom ->
            CoverStripSpec(
                songId, albumId, width, coverPx = bottom - top,
                aboveCoverPx = top.coerceAtLeast(0), belowCoverPx = (height - bottom).coerceAtLeast(0),
                inside = inside, outside = outside, edgeVertical = edgeVertical, streaks = streaks, sharpCover = sharpCover,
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
    load: suspend (CoverStripSpec) -> CoverStrips?,
    ready: (CoverStripSpec) -> CoverStrips?,
) {
    val density = LocalDensity.current
    val top = coverTopPx.roundToInt()
    val bottom = coverBottom.roundToInt()
    val width = w.roundToInt()
    val height = h.roundToInt()
    // The debug switches apply here too (inside the factory), so the two paths can be compared layer by layer.
    val specOf = rememberCoverStripSpecFactory()
    val spec = remember(specOf, songId, albumId, width, height, top, bottom) { specOf(songId, albumId, width, height, top, bottom) }
    val insidePx = spec.insidePx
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
                    modifier = Modifier.size(with(density) { width.toDp() }, with(density) { (top + insidePx).toDp() }),
                )
            }
            st.bottom?.let { bmp ->
                val image = remember(bmp) { bmp.asImageBitmap() }
                val y = bottom - insidePx
                Image(
                    bitmap = image, contentDescription = null, contentScale = ContentScale.FillBounds, filterQuality = FilterQuality.Medium,
                    modifier = Modifier.offset { IntOffset(0, y) }
                        .size(with(density) { width.toDp() }, with(density) { (height - y).toDp() }),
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
 * The box spans screen y [y0]..[y1]; [edgeY] is the cover's edge in the box's own coordinates.
 * The streak layer starts [BlurStreakInto] inside the cover and fades in up to its edge (see [streakShare]).
 * Debug switches: Blur into cover, Sideways blur, Vertical blur at edge, Streaks into cover, Sharp cover first.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun EdgeBlur(
    cover: CoverTransition,
    coverTopPx: Float,
    coverSizePx: Float,
    widthPx: Float,
    y0: Float,
    y1: Float,
    edgeY: Float,
    below: Boolean,
) {
    val density = LocalDensity.current
    val q = LiveBlurDownscale
    val boxHeightPx = y1 - y0
    val lowW = widthPx / q
    val lowH = boxHeightPx / q
    val sizeLow = coverSizePx / q
    val inside = DebugOptions.blurInside.on
    val outside = DebugOptions.blurOutside.on
    val edgeVertical = DebugOptions.blurEdgeVertical.on
    val sharpCover = DebugOptions.blurSharpCover.on
    val streakLow = if (DebugOptions.blurStreaks.on) BlurStreakInto * sizeLow else 0f
    val levels = remember(sizeLow, edgeY, below, inside, outside, edgeVertical, streakLow) {
        // Sigmas in low-res px. The first level of each set is its base (opaque wherever its region is).
        val insideSigma = BlurInsideSigma * sizeLow
        // Without the blur into the cover its base level stays (unblurred), so the layer has no transparent gap at the edge.
        val insideSet = if (inside) {
            listOf(LowResFloor, maxOf(insideSigma / 3f, LowResFloor + 0.3f), maxOf(insideSigma * 2f / 3f, LowResFloor + 0.6f), maxOf(insideSigma, LowResFloor + 0.9f))
        } else {
            listOf(LowResFloor)
        }
        val outsideSet = if (outside) listOf(BlurEdgeSigma, 0.025f, 0.04f, BlurMaxSigma).map { it * sizeLow } else listOf(0f)
        val vertical = if (edgeVertical) insideSigma else 0f
        fun level(region: Int, set: List<Float>, k: Int): Pair<androidx.compose.ui.graphics.RenderEffect, Brush> {
            val sigma = set[k].coerceAtLeast(0.01f)
            val sigmaY = if (region == 0) sigma else vertical.coerceAtLeast(0.01f)
            val effect = android.graphics.RenderEffect.createBlurEffect(radiusOf(sigma), radiusOf(sigmaY), Shader.TileMode.CLAMP).asComposeRenderEffect()
            val mask = RuntimeShader(LevelAgsl).apply {
                setWantUniforms(edgeY / q, below, sizeLow)
                setFloatUniform("region", region.toFloat())
                setFloatUniform("lo", if (k == 0) -1f else set[k - 1])
                setFloatUniform("hi", set[k])
                setFloatUniform("streak", streakLow)
                setFloatUniform("streakCurve", BlurStreakCurve)
            }
            return effect to ShaderBrush(mask)
        }
        insideSet.indices.map { level(0, insideSet, it) } + outsideSet.indices.map { level(1, outsideSet, it) }
    }
    val shown = remember(sizeLow, edgeY, below, inside, sharpCover, streakLow) {
        ShaderBrush(RuntimeShader(ShownAgsl).apply {
            setWantUniforms(edgeY / q, below, sizeLow)
            setFloatUniform("mode", if (!inside) 1f else if (!sharpCover) 2f else 0f)
            setFloatUniform("shownFrom", BlurShownFrom / q)
            setFloatUniform("streak", streakLow)
        })
    }
    Box(
        Modifier
            .offset { IntOffset(0, y0.roundToInt()) }
            .size(with(density) { widthPx.toDp() }, with(density) { boxHeightPx.toDp() })
            .clipToBounds(),
    ) {
        Box(
            Modifier
                .wrapContentSize(Alignment.TopStart, unbounded = true)
                .size(with(density) { lowW.toDp() }, with(density) { lowH.toDp() })
                .graphicsLayer {
                    scaleX = q; scaleY = q
                    transformOrigin = TransformOrigin(0f, 0f)
                }
                .alphaMask(shown),
        ) {
            val insideCount = levels.size - (if (outside) 4 else 1)
            levels.forEachIndexed { i, (effect, mask) ->
                Box(Modifier.fillMaxSize().effectThenMask(effect, mask)) {
                    // The outside levels' extension starts where the streaks start, inside the cover.
                    val outsideLevel = i >= insideCount
                    StretchedCover(
                        cover, coverTopPx / q, sizeLow, y0 / q, y1 / q, lowW, below,
                        inset = if (outsideLevel) 1f + streakLow else 1f, extensionOnTop = outsideLevel,
                    )
                }
            }
        }
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun RuntimeShader.setWantUniforms(edgeY: Float, below: Boolean, size: Float) {
    setFloatUniform("edgeY", edgeY)
    setFloatUniform("dir", if (below) 1f else -1f)
    setFloatUniform("size", size)
    setFloatUniform("inside", BlurInside)
    setFloatUniform("insideSigma", BlurInsideSigma)
    setFloatUniform("insideCurve", BlurInsideCurve)
    setFloatUniform("edgeSigma", BlurEdgeSigma)
    setFloatUniform("growth", BlurGrowth)
    setFloatUniform("growthCurve", BlurGrowthCurve)
    setFloatUniform("maxSigma", BlurMaxSigma)
}

/**
 * The cover at its exact place and size, with its last row ([StretchRows] screen px) stretched over the space beyond the edge on
 * this side ([y1] below, [y0] above), starting [inset] px inside the cover: under the cover ([extensionOnTop] false, the inside
 * levels) or over it from there (the outside levels, whose streaks start inside the cover). All in the low-res layer's pixels.
 */
@Composable
private fun StretchedCover(
    cover: CoverTransition,
    coverTop: Float,
    coverSize: Float,
    y0: Float,
    y1: Float,
    width: Float,
    below: Boolean,
    inset: Float,
    extensionOnTop: Boolean,
) {
    val density = LocalDensity.current
    val tile = Modifier
        .wrapContentSize(Alignment.TopStart, unbounded = true)
        .size(with(density) { width.toDp() }, with(density) { coverSize.toDp() })
    val space = (if (below) y1 - (coverTop + coverSize) else coverTop - y0) + inset
    val rows = StretchRows / LiveBlurDownscale
    if (extensionOnTop) CoverBox(state = cover, modifier = tile.graphicsLayer { translationY = coverTop - y0 })
    if (space > 0f) {
        // Mirrored about a line [inset] px inside the cover, under it (at least one: where the edge falls between two pixels, the
        // cover and an extension meeting exactly at the edge each half-cover the pixel on it, and the gap shows as a thin line).
        CoverBox(
            state = cover,
            modifier = tile.graphicsLayer {
                translationY = coverTop - y0 + if (below) -inset else inset
                transformOrigin = TransformOrigin(0.5f, if (below) 1f else 0f)
                scaleY = -(space / rows)
            },
        )
    }
    if (!extensionOnTop) CoverBox(state = cover, modifier = tile.graphicsLayer { translationY = coverTop - y0 })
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
        float t = clamp((d + inside * size) / (inside * size), 0.0, 1.0);
        return insideSigma * size * pow(t, insideCurve);
    }
    return min(edgeSigma * size + growth * size * pow(d / size, growthCurve), maxSigma * size);
}
"""

// Alpha of one blur level: inside the cover for region 0, outside it (and fading in over the streak zone inside) for region 1; a
// region's first level (lo < 0) everywhere in it, each one after faded in as the wanted sigma goes from the level below (lo) to it (hi).
private const val LevelAgsl = WantAgsl + """
uniform float region;
uniform float lo;
uniform float hi;
uniform float streak;
uniform float streakCurve;

half4 main(float2 p) {
    float d = s(p);
    if (region < 0.5) {
        if (d > 0.0) { return half4(0.0); }
        float a = lo < 0.0 ? 1.0 : clamp((want(d) - lo) / max(hi - lo, 0.001), 0.0, 1.0);
        return half4(0.0, 0.0, 0.0, a);
    }
    // Outside, and fading in over the last `streak` px inside (over the inside levels), with the edge's sigma there.
    float share = d > 0.0 ? 1.0 : (streak > 0.0 ? pow(clamp((d + streak) / streak, 0.0, 1.0), streakCurve) : 0.0);
    if (share <= 0.0) { return half4(0.0); }
    float a = lo < 0.0 ? 1.0 : clamp((want(max(d, 0.0001)) - lo) / max(hi - lo, 0.001), 0.0, 1.0);
    return half4(0.0, 0.0, 0.0, a * share);
}
"""

// Alpha of the whole blurred layer over the sharp cover: 1 outside; inside, once the wanted sigma passes shownFrom (mode 0),
// only over the streak zone and one more pixel (mode 1: no blur into the cover), or over the whole inside zone (mode 2: the
// 1/4-resolution copy from its start).
private const val ShownAgsl = WantAgsl + """
uniform float mode;
uniform float shownFrom;
uniform float streak;

half4 main(float2 p) {
    float d = s(p);
    if (d > 0.0) { return half4(0.0, 0.0, 0.0, 1.0); }
    if (mode > 1.5) { return half4(0.0, 0.0, 0.0, d > -inside * size ? 1.0 : 0.0); }
    if (mode > 0.5) { return half4(0.0, 0.0, 0.0, d > -(streak + 1.0) ? 1.0 : 0.0); }
    return half4(0.0, 0.0, 0.0, clamp(want(d) / shownFrom, 0.0, 1.0));
}
"""
