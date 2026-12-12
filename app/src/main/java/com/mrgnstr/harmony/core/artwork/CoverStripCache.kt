package com.mrgnstr.harmony.core.artwork

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.ceil
import kotlin.math.floor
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
    val streaks: Boolean = true,
    val sharpCover: Boolean = true,
) {
    /** How far into the cover each strip reaches (the blur's zone inside it). */
    val insidePx: Int get() = ceil(BlurInside * coverPx).toInt()
}

/**
 * Two bitmaps drawn at full width: [top] spans screen y [0, coverTop + insidePx] and [bottom] spans
 * [coverBottom - insidePx, screen height]. Either is null when there is no room on that side.
 */
class CoverStrips(val top: Bitmap?, val bottom: Bitmap?)

/**
 * The blur around the full-screen cover, computed once per cover instead of every frame: the live blur's recipe (the Blur*
 * constants and [blurSigmaAt] in CoverExtension.kt) on the CPU, at low resolution, so it works on every API level and costs
 * nothing per frame afterwards. Inside the cover the same fixed levels as the live blur are blended by distance; outside, every
 * stretched row is the same, so each output row is just the (vertically mixed) edge rows blurred sideways by its own sigma.
 */
@Singleton
class CoverStripCache @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val cache = LruCache<String, CoverStrips>(8)

    private fun keyOf(spec: CoverStripSpec) = with(spec) {
        "${ArtworkKey(songId, albumId).cacheKey}|$widthPx|$coverPx|$aboveCoverPx|$belowCoverPx|$inside|$outside|$edgeVertical|$streaks|$sharpCover"
    }

    fun peek(spec: CoverStripSpec): CoverStrips? = cache.get(keyOf(spec))

    suspend fun get(spec: CoverStripSpec): CoverStrips? {
        val key = keyOf(spec)
        cache.get(key)?.let { return it }
        return withContext(Dispatchers.Default) {
            val decoded = ArtworkDecoder.decode(context, spec.songId, spec.albumId, min(spec.widthPx, MAX_WIDTH))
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
            val w = min(spec.widthPx, MAX_WIDTH).coerceAtLeast(8)
            val scale = w.toFloat() / spec.widthPx
            // The cover is as wide as the strips; normally square, but a wider-than-tall picture keeps its shape.
            val h = (w * bitmap.height / bitmap.width.toFloat()).roundToInt().coerceAtLeast(1)
            val square = Bitmap.createScaledBitmap(bitmap, w, h, true)
            val cover = IntArray(w * h).also { square.getPixels(it, 0, w, 0, 0, w, h) }
            return CoverStrips(
                top = buildStrip(cover, w, h, true, spec.aboveCoverPx, spec, scale),
                bottom = buildStrip(cover, w, h, false, spec.belowCoverPx, spec, scale),
            )
        }

        /**
         * [flip] = false: the strip hangs below the cover's bottom edge. true: above its top edge (built as if below, then flipped).
         * Distances and sigmas are in screen px until multiplied by [scale] (the working resolution over the screen's).
         */
        private fun buildStrip(
            cover: IntArray,
            w: Int,
            h: Int,
            flip: Boolean,
            spacePx: Int,
            spec: CoverStripSpec,
            scale: Float,
        ): Bitmap? {
            if (spacePx < 1) return null
            val size = spec.coverPx.toFloat()
            val insideSigma = BlurInsideSigma * size
            val insideRows = (spec.insidePx * scale).roundToInt().coerceIn(1, h / 2)
            val padRows = ceil(3f * insideSigma * scale).toInt().coerceIn(0, h - insideRows)
            val belowRows = (spacePx * scale).roundToInt().coerceAtLeast(1)
            val coverRows = insideRows + padRows
            val rows = coverRows + belowRows

            // Scene, oriented as if the strip hangs below the cover: the cover's edge rows, then its last row repeated.
            val scene = IntArray(w * rows)
            for (r in 0 until coverRows) {
                val srcRow = if (flip) coverRows - 1 - r else h - coverRows + r
                System.arraycopy(cover, srcRow * w, scene, r * w, w)
            }
            val edgeRow = (coverRows - 1) * w
            for (r in coverRows until rows) System.arraycopy(scene, edgeRow, scene, r * w, w)
            val tmp = IntArray(maxOf(w, rows))
            fun blurred(sigmaX: Float, sigmaY: Float): IntArray = scene.copyOf().also { a ->
                if (sigmaX > 0f) for (r in 0 until rows) Gaussian.line(a, r * w, 1, w, sigmaX * scale, tmp)
                if (sigmaY > 0f) for (c in 0 until w) Gaussian.line(a, c, w, rows, sigmaY * scale, tmp)
            }

            // Inside the cover: the live blur's levels (in screen px), blended by the sigma wanted at each row.
            val levelSigmas = floatArrayOf(0f, insideSigma / 3f, insideSigma * 2f / 3f, insideSigma)
            val levels = if (spec.inside) levelSigmas.map { if (it == 0f) scene else blurred(it, it) } else emptyList()
            // Outside: the scene mixed vertically as much as the inside blur is at the edge, then each row blurred sideways.
            val mixed = if (spec.edgeVertical) blurred(0f, insideSigma) else scene

            // The streak at the edge (the last row blurred sideways by the edge's sigma), faded in over the cover's last rows.
            val streakInto = if (spec.streaks) BlurStreakInto else 0f
            val streak = IntArray(w).also {
                System.arraycopy(scene, edgeRow, it, 0, w)
                if (spec.outside) Gaussian.line(it, 0, 1, w, blurSigmaAt(0.0001f, size) * scale, tmp)
            }

            val outRows = insideRows + belowRows
            val out = IntArray(w * outRows)
            val line = IntArray(w)
            for (j in 0 until outRows) {
                val dstBase = (if (flip) outRows - 1 - j else j) * w
                val srcRow = padRows + j
                val alpha: Int
                if (j < insideRows) {
                    val d = -(insideRows - j - 0.5f) / scale
                    val want = blurSigmaAt(d, size)
                    val share = streakShare(d, size, streakInto)
                    alpha = when {
                        !spec.inside -> if (share > 0f) 255 else 0
                        !spec.sharpCover -> 255
                        else -> ((want / BlurShownFrom).coerceIn(0f, 1f) * 255f).roundToInt()
                    }
                    if (levels.isEmpty()) {
                        System.arraycopy(scene, srcRow * w, line, 0, w)
                    } else {
                        var k = 0
                        while (k < levelSigmas.size - 2 && want > levelSigmas[k + 1]) k++
                        val f = ((want - levelSigmas[k]) / (levelSigmas[k + 1] - levelSigmas[k])).coerceIn(0f, 1f)
                        mix(levels[k], levels[k + 1], srcRow * w, f, line)
                    }
                    if (share > 0f) mix(line, streak, 0, share, line)
                } else {
                    alpha = 255
                    System.arraycopy(mixed, srcRow * w, line, 0, w)
                    if (spec.outside) {
                        val d = (j - insideRows + 0.5f) / scale
                        Gaussian.line(line, 0, 1, w, blurSigmaAt(d, size) * scale, tmp)
                    }
                }
                for (x in 0 until w) out[dstBase + x] = (alpha shl 24) or (line[x] and 0xFFFFFF)
            }
            return Bitmap.createBitmap(out, w, outRows, Bitmap.Config.ARGB_8888)
        }

        /** Row at [base] of [a] and [b], mixed by [f] (0 = a), into [out]. */
        private fun mix(a: IntArray, b: IntArray, base: Int, f: Float, out: IntArray) {
            for (x in out.indices) {
                val p = a[base + x]
                val q = b[base + x]
                fun ch(shift: Int): Int {
                    val c0 = (p shr shift) and 0xFF
                    return (c0 + (((q shr shift) and 0xFF) - c0) * f).roundToInt().coerceIn(0, 255)
                }
                out[x] = (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
            }
        }

        /** Working width; the result is drawn upscaled, which is fine for something this blurred. */
        private const val MAX_WIDTH = 360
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
