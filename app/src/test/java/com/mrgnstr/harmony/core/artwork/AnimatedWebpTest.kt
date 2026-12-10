package com.mrgnstr.harmony.core.artwork

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The container reader, on hand-made files shaped like Navidrome's (partial frames, blending, alpha); pixels are never decoded here. */
class AnimatedWebpTest {
    private fun le(v: Int, n: Int) = ByteArray(n) { (v ushr (8 * it)).toByte() }

    private fun chunk(tag: String, payload: ByteArray): ByteArray = ByteArrayOutputStream().apply {
        write(tag.toByteArray(Charsets.ISO_8859_1)); write(le(payload.size, 4)); write(payload)
        if (payload.size % 2 == 1) write(0)
    }.toByteArray()

    private fun riff(vararg chunks: ByteArray): ByteArray {
        val body = ByteArrayOutputStream().apply { write("WEBP".toByteArray()); chunks.forEach { write(it) } }.toByteArray()
        return "RIFF".toByteArray() + le(body.size, 4) + body
    }

    private fun vp8x(flags: Int, w: Int, h: Int) = chunk("VP8X", le(flags, 4) + le(w - 1, 3) + le(h - 1, 3))

    private fun anmf(x: Int, y: Int, w: Int, h: Int, ms: Int, flags: Int, vararg data: ByteArray) =
        chunk("ANMF", le(x / 2, 3) + le(y / 2, 3) + le(w - 1, 3) + le(h - 1, 3) + le(ms, 3) + byteArrayOf(flags.toByte()) + data.fold(ByteArray(0)) { a, b -> a + b })

    private val alph = chunk("ALPH", byteArrayOf(0, 1, 2)) // odd: padded
    private val vp8 = chunk("VP8 ", byteArrayOf(9, 8, 7, 6))
    private val vp8l = chunk("VP8L", byteArrayOf(5, 5, 5))

    private val file = riff(
        vp8x(0x12, 540, 540),
        chunk("ANIM", le(-1, 4) + le(0, 2)),
        anmf(0, 0, 540, 540, 50, 0x02, alph, vp8),
        anmf(0, 6, 540, 534, 50, 0x00, alph, vp8),
        anmf(10, 20, 100, 50, 0, 0x01, vp8l),
    )

    @Test fun detectsAnimation() {
        assertTrue(WebpAnimation.isAnimated(file))
        assertFalse(WebpAnimation.isAnimated(riff(vp8x(0x10, 10, 10), vp8)))
        assertFalse(WebpAnimation.isAnimated(byteArrayOf(-1, -40, -1, -32) + ByteArray(30))) // a JPEG
        assertFalse(WebpAnimation.isAnimated(ByteArray(5)))
    }

    @Test fun readsCanvasLoopAndFrames() {
        val a = WebpAnimation.parse(file)
        assertNotNull(a)
        a!!
        assertEquals(540, a.width)
        assertEquals(540, a.height)
        assertEquals(0, a.loopCount)
        assertEquals(3, a.frames.size)
        val f0 = a.frames[0]
        assertEquals(listOf(0, 0, 540, 540, 50), listOf(f0.x, f0.y, f0.width, f0.height, f0.durationMs))
        assertFalse(f0.blend)
        val f1 = a.frames[1]
        assertEquals(6, f1.y)
        assertEquals(534, f1.height)
        assertTrue(f1.blend)
        assertFalse(f1.disposeToBackground)
        val f2 = a.frames[2]
        assertEquals(listOf(10, 20, 100, 50, 0), listOf(f2.x, f2.y, f2.width, f2.height, f2.durationMs))
        assertTrue(f2.disposeToBackground)
    }

    @Test fun lossyFrameWithAlphaGetsExtendedHeader() {
        val still = WebpAnimation.parse(file)!!.standalone(1)
        val expected = riff(vp8x(0x10, 540, 534), alph, vp8)
        assertArrayEquals(expected, still)
        assertFalse(WebpAnimation.isAnimated(still))
    }

    @Test fun losslessFrameIsItsOwnChunk() {
        assertArrayEquals(riff(vp8l), WebpAnimation.parse(file)!!.standalone(2))
    }

    @Test fun rejectsBrokenFiles() {
        assertNull(WebpAnimation.parse(riff(vp8x(0x12, 10, 10)))) // no frames
        assertNull(WebpAnimation.parse(file.copyOf(40))) // cut off before any frame
        // Cut inside the last frame: the frames before it are still read.
        assertEquals(2, WebpAnimation.parse(file.copyOf(file.size - 4))!!.frames.size)
    }
}
