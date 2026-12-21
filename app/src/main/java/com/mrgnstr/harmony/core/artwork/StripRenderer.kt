package com.mrgnstr.harmony.core.artwork

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal class StripPixels(val pixels: IntArray, val width: Int, val height: Int)

/**
 * The live blur ([EdgeBlur] in CoverExtension.kt) on the CPU, for one strip on one side of the cover. Plain Kotlin (no Android
 * types) so it can be unit tested. It does what the live layer does, in the same units (a grid of [LiveBlurDownscale] screen px,
 * the cover's edge on a row boundary):
 *  - the scene is the cover (the whole picture, fitted to its box like the live one) with its last [StretchRows] screen px stretched over the space
 *    beyond the edge, sampled the way the mirrored copy is (an extension row at distance d shows the cover d+1 rows in, scaled);
 *  - every level of the live layer (the fixed gaussians inside and outside, then the far one) is a true gaussian of the scene,
 *    sideways, and vertically by the zone's sigma outside / the same sigma inside, clamped at the edges, as Android's blur;
 *  - they are stacked with the live masks ([levelAlphaAt], [farMaskAt] with its curve across the width), and the whole is shown
 *    over the sharp cover with the live alpha (mode 0 / 1 / 2 of [ShownAgsl]).
 * Colours are averaged in sRGB, as the GPU does. Rows are returned in screen order for the side (flipped for the top strip).
 */
internal object StripRenderer {
    private const val Planes = 3

    fun render(src: IntArray, bw: Int, bh: Int, spec: CoverStripSpec, flip: Boolean, spaceRows: Int): StripPixels? {
        if (spaceRows < 1 || bw < 1 || bh < 1) return null
        val q = LiveBlurDownscale
        val w = ceil(spec.widthPx / q).toInt().coerceAtLeast(2)
        val colPx = spec.widthPx.toFloat() / w
        // The blur's sizes are shares of the cover's width (the full-screen cover spans the screen), as in the live layer.
        val sizeL = spec.widthPx / q
        val insideRows = spec.insideRows
        val insideActive = spec.inside && spec.insideShare > 0f
        val insideSigma = BlurInsideSigma * sizeL
        val coverLayerRows = max(1, ceil(spec.coverPx / q).toInt())
        val padRows = ceil(3f * insideSigma).toInt().coerceIn(0, max(0, coverLayerRows - insideRows))
        val coverRows = insideRows + padRows
        val rows = coverRows + spaceRows
        val outRows = insideRows + spaceRows
        val spaceL = (if (flip) spec.aboveCoverPx else spec.belowCoverPx) / q + 1f

        // Centre crop of the picture over the cover (ContentScale.Crop), in source px.
        val sc = max(spec.widthPx.toFloat() / bw, spec.coverPx.toFloat() / bh)
        val vw = spec.widthPx / sc
        val vh = spec.coverPx / sc
        val sx0 = (bw - vw) / 2f
        val sy0 = (bh - vh) / 2f
        val tmp3 = FloatArray(Planes)

        // The scene, oriented as if the strip hangs below the cover: [rows] rows of [w] columns, top to bottom.
        val scene = Array(Planes) { FloatArray(w * rows) }
        for (r in 0 until coverRows) {
            val depth = (coverRows - 1 - r) * q / sc
            val y1 = if (flip) sy0 + depth + q / sc else sy0 + vh - depth
            val y0 = if (flip) sy0 + depth else y1 - q / sc
            for (c in 0 until w) {
                box(src, bw, bh, sx0 + c * colPx / sc, sx0 + (c + 1) * colPx / sc, y0, y1, tmp3)
                for (p in 0 until Planes) scene[p][r * w + c] = tmp3[p]
            }
        }
        // The cover's last source rows, averaged over each column: what the stretched copy is made of.
        val knots = (ceil(StretchRows / sc).toInt() + 2).coerceIn(2, 8).coerceAtMost(max(2, bh))
        val edgeRow = if (flip) sy0.roundToInt().coerceIn(0, bh - 1) else (sy0 + vh).roundToInt().coerceIn(1, bh) - 1
        val knot = Array(knots) { i ->
            val row = (if (flip) edgeRow + i else edgeRow - i).coerceIn(0, bh - 1)
            Array(Planes) { FloatArray(w) }.also { t ->
                for (c in 0 until w) {
                    box(src, bw, bh, sx0 + c * colPx / sc, sx0 + (c + 1) * colPx / sc, row.toFloat(), row + 1f, tmp3)
                    for (p in 0 until Planes) t[p][c] = tmp3[p]
                }
            }
        }
        for (r in coverRows until rows) {
            val e = (r - coverRows + 0.5f) + 1f
            val pos = (StretchRows * e / spaceL / sc - 0.5f).coerceAtLeast(0f)
            val i0 = floor(pos).toInt().coerceIn(0, knots - 2)
            val f = (pos - i0).coerceIn(0f, 1f)
            for (p in 0 until Planes) for (c in 0 until w) scene[p][r * w + c] = knot[i0][p][c] + (knot[i0 + 1][p][c] - knot[i0][p][c]) * f
        }

        // One gaussian pass along a line: out[i] for i in [i0, i1) from src, edge pixels repeated.
        fun conv(from: FloatArray, to: FloatArray, start: Int, stride: Int, len: Int, i0: Int, i1: Int, k: FloatArray) {
            val rad = (k.size - 1) / 2
            for (i in i0 until i1) {
                var s = 0f
                if (i - rad >= 0 && i + rad < len) {
                    var at = start + (i - rad) * stride
                    for (t in k.indices) { s += from[at] * k[t]; at += stride }
                } else {
                    for (t in k.indices) s += from[start + (i + t - rad).coerceIn(0, len - 1) * stride] * k[t]
                }
                to[start + i * stride] = s
            }
        }
        // Vertical then sideways, over scene rows [r0, r1); a sigma is turned into the one Android's blur actually applies.
        fun vertical(from: Array<FloatArray>, sigma: Float, r0: Int, r1: Int): Array<FloatArray> {
            val k = kernel(androidSigma(sigma))
            return Array(Planes) { p -> FloatArray(w * rows).also { to -> for (c in 0 until w) conv(from[p], to, c, w, rows, r0, r1, k) } }
        }
        fun sideways(from: Array<FloatArray>, sigma: Float, r0: Int, r1: Int): Array<FloatArray> {
            val k = kernel(androidSigma(sigma))
            return Array(Planes) { p -> FloatArray(w * rows).also { to -> for (r in r0 until r1) conv(from[p], to, r * w, 1, w, 0, w, k) } }
        }

        val acc = Array(Planes) { FloatArray(w * outRows) }
        // Stacks level [lv] (scene rows from [r0]) onto the output rows [j0, j1): over what is there by [alpha] (1 = replaces it).
        fun stack(lv: Array<FloatArray>, r0: Int, j0: Int, j1: Int, alpha: (j: Int, c: Int) -> Float) {
            for (j in j0 until j1) for (c in 0 until w) {
                val a = alpha(j, c)
                if (a <= 0f) continue
                for (p in 0 until Planes) {
                    val v = lv[p][(r0 + j - j0) * w + c]
                    acc[p][j * w + c] = if (a >= 1f) v else acc[p][j * w + c] * (1f - a) + v * a
                }
            }
        }

        // Inside the cover: every level blurs in both directions by its own sigma.
        val inSet = insideLevels(insideSigma, insideActive)
        for (k in inSet.indices) {
            val sigma = inSet[k].coerceAtLeast(0.01f)
            val lv = sideways(vertical(scene, sigma, padRows, coverRows), sigma, padRows, coverRows)
            val lo = if (k == 0) -1f else inSet[k - 1]
            stack(lv, padRows, 0, insideRows) { j, _ ->
                val d = -(insideRows - j - 0.5f)
                levelAlphaAt(k, lo, inSet[k], blurSigmaAt(d, sizeL, spec.insideShare))
            }
        }
        // Outside: sideways by the level's sigma, vertically only by the zone's (or next to nothing when that is off).
        val vSigma = (if (spec.edgeVertical) insideSigma else 0f).coerceAtLeast(0.01f)
        val vScene = vertical(scene, vSigma, coverRows, rows)
        val outSet = outsideLevels(sizeL, spec.outside)
        for (k in outSet.indices) {
            val lv = sideways(vScene, outSet[k].coerceAtLeast(0.01f), coverRows, rows)
            val lo = if (k == 0) -1f else outSet[k - 1]
            stack(lv, coverRows, insideRows, outRows) { j, _ ->
                levelAlphaAt(k, lo, outSet[k], blurSigmaAt(j - insideRows + 0.5f, sizeL, spec.insideShare))
            }
        }
        if (spec.outside && spec.far) {
            val lv = sideways(vScene, BlurFarSigma * sizeL, coverRows, rows)
            val half = w / 2f
            stack(lv, coverRows, insideRows, outRows) { j, c ->
                farMaskAt(j - insideRows + 0.5f, sizeL, abs(c + 0.5f - half) / max(half, 1f))
            }
        }

        // Shown over the sharp cover (ShownAgsl): everywhere outside; inside by mode.
        val out = IntArray(w * outRows)
        for (j in 0 until outRows) {
            val alpha = if (j >= insideRows) 1f else {
                val d = -(insideRows - j - 0.5f)
                when {
                    !insideActive -> if (d > -1f) 1f else 0f
                    !spec.sharpCover -> if (d > -spec.insideShare * sizeL) 1f else 0f
                    else -> (blurSigmaAt(d, sizeL, spec.insideShare) / (BlurShownFrom / q)).coerceIn(0f, 1f)
                }
            }
            val a = (alpha * 255f).roundToInt()
            val dst = (if (flip) outRows - 1 - j else j) * w
            for (c in 0 until w) {
                fun ch(p: Int) = acc[p][j * w + c].roundToInt().coerceIn(0, 255)
                out[dst + c] = (a shl 24) or (ch(0) shl 16) or (ch(1) shl 8) or ch(2)
            }
        }
        return StripPixels(out, w, outRows)
    }

    /** The sigma Android's blur ends up with for the one asked of it ([radiusOf]: a radius goes in, so tiny ones still blur a little). */
    private fun androidSigma(sigma: Float): Float = 0.57735f * radiusOf(sigma) + 0.5f

    /** A gaussian's weights out to 3 sigma, summing to 1. */
    private fun kernel(sigma: Float): FloatArray {
        val rad = ceil(3f * sigma).toInt().coerceAtLeast(1)
        val k = FloatArray(2 * rad + 1) { exp(-((it - rad) * (it - rad)).toFloat() / (2f * sigma * sigma)) }
        val sum = k.sum()
        for (i in k.indices) k[i] /= sum
        return k
    }

    /** The mean colour of the source over the box [x0, x1) x [y0, y1) (source px, fractional edges weighted), into [out] as r, g, b. */
    private fun box(src: IntArray, bw: Int, bh: Int, x0: Float, x1: Float, y0: Float, y1: Float, out: FloatArray) {
        val xa = x0.coerceIn(0f, bw.toFloat())
        val xb = x1.coerceIn(0f, bw.toFloat())
        val ya = y0.coerceIn(0f, bh.toFloat())
        val yb = y1.coerceIn(0f, bh.toFloat())
        var r = 0f; var g = 0f; var b = 0f; var sum = 0f
        for (iy in floor(ya).toInt() until min(bh, ceil(yb).toInt())) {
            val wy = min(iy + 1f, yb) - max(iy.toFloat(), ya)
            if (wy <= 0f) continue
            for (ix in floor(xa).toInt() until min(bw, ceil(xb).toInt())) {
                val wx = min(ix + 1f, xb) - max(ix.toFloat(), xa)
                if (wx <= 0f) continue
                val wt = wx * wy
                val p = src[iy * bw + ix]
                r += ((p shr 16) and 0xFF) * wt; g += ((p shr 8) and 0xFF) * wt; b += (p and 0xFF) * wt
                sum += wt
            }
        }
        if (sum <= 0f) {
            val p = src[((ya.toInt()).coerceIn(0, bh - 1)) * bw + (xa.toInt()).coerceIn(0, bw - 1)]
            out[0] = ((p shr 16) and 0xFF).toFloat(); out[1] = ((p shr 8) and 0xFF).toFloat(); out[2] = (p and 0xFF).toFloat()
        } else {
            out[0] = r / sum; out[1] = g / sum; out[2] = b / sum
        }
    }
}
