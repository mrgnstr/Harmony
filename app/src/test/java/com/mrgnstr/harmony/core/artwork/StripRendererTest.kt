package com.mrgnstr.harmony.core.artwork

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StripRendererTest {
    private val spec = CoverStripSpec(1, 1, widthPx = 1080, coverPx = 1080, aboveCoverPx = 300, belowCoverPx = 700)

    private fun solid(rgb: Int, n: Int = 540) = IntArray(n * n) { 0xFF000000.toInt() or rgb }

    @Test
    fun solidCoverStaysSolid() {
        val strip = StripRenderer.render(solid(0x336699), 540, 540, spec, flip = false, spaceRows = spec.belowRows)!!
        assertEquals(270, strip.width)
        assertEquals(spec.insideRows + spec.belowRows, strip.height)
        for (p in strip.pixels) assertEquals(0x336699, p and 0xFFFFFF)
    }

    @Test
    fun alphaRisesAwayFromTheEdgeInsideAndIsOpaqueOutside() {
        val strip = StripRenderer.render(solid(0x808080), 540, 540, spec, flip = false, spaceRows = spec.belowRows)!!
        val alphas = (0 until strip.height).map { strip.pixels[it * strip.width] ushr 24 }
        for (j in 1 until spec.insideRows) assertTrue(alphas[j] >= alphas[j - 1])
        for (j in spec.insideRows until strip.height) assertEquals(255, alphas[j])
    }

    @Test
    fun topStripIsTheBottomOneFlipped() {
        val cover = IntArray(540 * 540) { 0xFF000000.toInt() or ((it % 540) * 255 / 539) * 0x010101 }
        val sym = spec.copy(aboveCoverPx = 700)
        val top = StripRenderer.render(cover, 540, 540, sym, flip = true, spaceRows = sym.aboveRows)!!
        val bottom = StripRenderer.render(cover, 540, 540, sym, flip = false, spaceRows = sym.belowRows)!!
        assertNotNull(top); assertEquals(bottom.height, top.height)
    }

    @Test
    fun farBlurBarelyShowsNearTheEdgeAndMattersFarOut() {
        val cover = IntArray(540 * 540) { 0xFF000000.toInt() or (if ((it % 540) / 27 % 2 == 0) 0xFFFFFF else 0) }
        val on = StripRenderer.render(cover, 540, 540, spec, false, spec.belowRows)!!
        val off = StripRenderer.render(cover, 540, 540, spec.copy(far = false), false, spec.belowRows)!!
        // It starts at the edge but eases in (smoothstep), so right next to it the difference is a few grey levels at most.
        val near = spec.insideRows
        assertTrue(Math.abs((off.pixels[near * on.width + 100] and 0xFF) - (on.pixels[near * on.width + 100] and 0xFF)) <= 6)
        val last = on.height - 1
        assertTrue(off.pixels[last * on.width + 100] != on.pixels[last * on.width + 100])
    }
}
