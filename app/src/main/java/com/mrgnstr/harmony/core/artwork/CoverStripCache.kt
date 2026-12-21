package com.mrgnstr.harmony.core.artwork

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What to build for the full-screen player's cover surroundings, all in screen pixels: a screen [widthPx] wide, a cover [coverPx]
 * high, [aboveCoverPx] / [belowCoverPx] of free space above and below it. The flags are the debug switches, which the strips follow
 * so the two paths can be compared layer by layer.
 */
data class CoverStripSpec(
    val songId: Long,
    val albumId: Long,
    val widthPx: Int,
    val coverPx: Int,
    val aboveCoverPx: Int,
    val belowCoverPx: Int,
    val inside: Boolean = true,
    val outside: Boolean = true,
    val edgeVertical: Boolean = true,
    val sharpCover: Boolean = true,
    val far: Boolean = true,
    /** How far the blur reaches into the cover, as a share of the cover's width (the setting; 0 = off). */
    val insideShare: Float = BlurInside,
) {
    // The strips are built on the live blur's grid (one row or column per LiveBlurDownscale screen px) with the cover's edge on a
    // row boundary, and drawn scaled up by exactly that.
    /** How many grid rows each strip reaches into the cover (the blur's zone inside it; at least the one the layer always shows). */
    val insideRows: Int get() = ceil(insideShare * widthPx / Q).toInt().coerceIn(1, max(1, coverPx / (2 * Q)))
    val aboveRows: Int get() = ceil(aboveCoverPx / Q.toFloat()).toInt()
    val belowRows: Int get() = ceil(belowCoverPx / Q.toFloat()).toInt()
    /** Screen px the strips reach into the cover. */
    val insidePx: Int get() = insideRows * Q

    private companion object { val Q = LiveBlurDownscale.toInt() }
}

/**
 * Two bitmaps drawn at full width: [top] spans screen y [coverTop - aboveRows * 4, coverTop + insidePx] and [bottom] spans
 * [coverBottom - insidePx, coverBottom + belowRows * 4]. Either is null when there is no room on that side.
 */
class CoverStrips(val top: Bitmap?, val bottom: Bitmap?)

/**
 * The blur around the full-screen cover, computed once per cover instead of every frame: the live blur's recipe on the CPU, so it
 * works on every API level and costs nothing per frame afterwards. It follows [EdgeBlur] step by step (see [StripRenderer]): the
 * same grid, the same fixed levels with the same masks (the helpers in CoverExtension.kt), true gaussians, the far layer faded in
 * with its curve, and the same alpha over the sharp cover.
 */
@Singleton
class CoverStripCache @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val cache = LruCache<String, CoverStrips>(8)

    private fun keyOf(spec: CoverStripSpec) = with(spec) {
        "${ArtworkKey(songId, albumId).cacheKey}|$widthPx|$coverPx|$aboveCoverPx|$belowCoverPx|$inside|$outside|$edgeVertical|$sharpCover|$far|$insideShare"
    }

    fun peek(spec: CoverStripSpec): CoverStrips? = cache.get(keyOf(spec))

    private val aspects = LruCache<String, Float>(64)

    /** The picture's aspect (width / height) before its strips are built, so the cover's place can be worked out for songs ahead. */
    suspend fun aspectOf(songId: Long, albumId: Long): Float {
        val key = ArtworkKey(songId, albumId).cacheKey
        aspects.get(key)?.let { return it }
        return withContext(Dispatchers.Default) {
            val small = ArtworkDecoder.decode(context, songId, albumId, 256) ?: return@withContext 1f
            CoverGeometry.safe(small.width.toFloat() / small.height).also { aspects.put(key, it) }
        }
    }

    suspend fun get(spec: CoverStripSpec): CoverStrips? {
        val key = keyOf(spec)
        cache.get(key)?.let { return it }
        return withContext(Dispatchers.Default) {
            // The same size the live blur decodes its cover at.
            val decoded = ArtworkDecoder.decode(context, spec.songId, spec.albumId, maxOf(spec.widthPx, spec.coverPx).coerceIn(256, 2048))
                ?: return@withContext null
            val strips = build(decoded, spec)
            cache.put(key, strips)
            strips
        }
    }

    companion object {
        /** The same fallback for custom images and covers, with the caller owning the decoded bitmap. */
        suspend fun fromBitmap(bitmap: Bitmap, spec: CoverStripSpec): CoverStrips = withContext(Dispatchers.Default) {
            build(bitmap, spec)
        }

        private fun build(bitmap: Bitmap, spec: CoverStripSpec): CoverStrips {
            val px = IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
            fun strip(flip: Boolean, rows: Int) = if (rows < 1) null else
                StripRenderer.render(px, bitmap.width, bitmap.height, spec, flip, rows)?.let { Bitmap.createBitmap(it.pixels, it.width, it.height, Bitmap.Config.ARGB_8888) }
            return CoverStrips(top = strip(true, spec.aboveRows), bottom = strip(false, spec.belowRows))
        }
    }
}

/** Gaussian blur as three box passes with replicated edges, along one line of an ARGB array (alpha untouched, treated opaque). */
internal object Gaussian {
    fun line(px: IntArray, start: Int, stride: Int, len: Int, sigma: Float, tmp: IntArray) {
        if (sigma < 0.3f || len < 2) return
        for (size in boxSizes(sigma)) box(px, start, stride, len, ((size - 1) / 2).coerceAtMost(3 * len), tmp)
    }

    private fun boxSizes(sigma: Float): IntArray {
        val n = 3
        val ideal = sqrt(12f * sigma * sigma / n + 1f)
        var wl = floor(ideal).toInt()
        if (wl % 2 == 0) wl--
        wl = wl.coerceAtLeast(1)
        val wu = wl + 2
        val m = ((12f * sigma * sigma - n * wl * wl - 4 * n * wl - 3 * n) / (-4f * wl - 4f)).roundToInt().coerceIn(0, n)
        return IntArray(n) { if (it < m) wl else wu }
    }

    private fun box(px: IntArray, start: Int, stride: Int, len: Int, r: Int, tmp: IntArray) {
        val window = 2 * r + 1
        val half = window / 2
        var sr = 0; var sg = 0; var sb = 0
        for (i in -r..r) {
            val p = px[start + i.coerceIn(0, len - 1) * stride]
            sr += (p shr 16) and 0xFF; sg += (p shr 8) and 0xFF; sb += p and 0xFF
        }
        for (i in 0 until len) {
            tmp[i] = (0xFF shl 24) or (((sr + half) / window) shl 16) or (((sg + half) / window) shl 8) or ((sb + half) / window)
            val add = px[start + (i + r + 1).coerceIn(0, len - 1) * stride]
            val sub = px[start + (i - r).coerceIn(0, len - 1) * stride]
            sr += ((add shr 16) and 0xFF) - ((sub shr 16) and 0xFF)
            sg += ((add shr 8) and 0xFF) - ((sub shr 8) and 0xFF)
            sb += (add and 0xFF) - (sub and 0xFF)
        }
        for (i in 0 until len) px[start + i * stride] = tmp[i]
    }
}
