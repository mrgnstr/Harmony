package com.mrgnstr.harmony.core.artwork

/**
 * The container of an animated WebP (what Navidrome's getCoverArt serves for an animated cover), read without decoding any pixels.
 * Each frame is only a rectangle painted over the frames before it (Navidrome's files update a strip at a time), so frames are
 * composed in order; [standalone] turns one frame's data into a still WebP the platform decoder can read.
 */
class WebpAnimation private constructor(
    private val bytes: ByteArray,
    val width: Int,
    val height: Int,
    /** 0 = forever. */
    val loopCount: Int,
    val frames: List<Frame>,
) {
    class Frame internal constructor(
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
        val durationMs: Int,
        /** Alpha-blended over what is there (else it replaces it). */
        val blend: Boolean,
        /** Its rectangle is cleared to transparent before the next frame. */
        val disposeToBackground: Boolean,
        internal val alpha: ChunkRef?,
        internal val image: ChunkRef,
    )

    /** A whole chunk (header, payload, padding) at [offset] in the file. */
    internal class ChunkRef(val offset: Int, val length: Int, val lossless: Boolean = false)

    /** Frame [index]'s data as a still WebP file. */
    fun standalone(index: Int): ByteArray {
        val f = frames[index]
        val vp8x = f.alpha != null && !f.image.lossless
        val bodyLength = 4 + (if (vp8x) 18 else 0) + (if (vp8x) f.alpha!!.length else 0) + f.image.length
        val out = ByteArray(8 + bodyLength)
        var p = 0
        fun put(s: String) { for (c in s) out[p++] = c.code.toByte() }
        fun le(v: Int, n: Int) { for (i in 0 until n) out[p++] = (v ushr (8 * i)).toByte() }
        put("RIFF"); le(bodyLength, 4); put("WEBP")
        if (vp8x) {
            // A lossy frame with its own alpha needs the extended header (alpha flag and canvas size) for the ALPH chunk to count.
            put("VP8X"); le(10, 4); le(0x10, 4); le(f.width - 1, 3); le(f.height - 1, 3)
            System.arraycopy(bytes, f.alpha!!.offset, out, p, f.alpha.length); p += f.alpha.length
        }
        System.arraycopy(bytes, f.image.offset, out, p, f.image.length)
        return out
    }

    companion object {
        private const val AnimationFlag = 0x02

        /** Whether [bytes] are an animated WebP (`RIFF`, `WEBP`, an extended header with the animation flag). */
        fun isAnimated(bytes: ByteArray): Boolean =
            bytes.size >= 21 && tag(bytes, 0) == "RIFF" && tag(bytes, 8) == "WEBP" && tag(bytes, 12) == "VP8X" &&
                (bytes[20].toInt() and AnimationFlag) != 0

        /** The animation in [bytes], or null if they are not an animated WebP or have no readable frames. */
        fun parse(bytes: ByteArray): WebpAnimation? {
            if (!isAnimated(bytes)) return null
            val end = minOf(bytes.size, 8 + u32(bytes, 4).coerceAtLeast(0))
            var width = 0
            var height = 0
            var loops = 0
            val frames = ArrayList<Frame>()
            var p = 12
            while (p + 8 <= end) {
                val tag = tag(bytes, p)
                val size = u32(bytes, p + 4)
                val payload = p + 8
                if (size < 0 || payload + size > end) break
                when (tag) {
                    "VP8X" -> if (size >= 10) {
                        width = u24(bytes, payload + 4) + 1
                        height = u24(bytes, payload + 7) + 1
                    }
                    "ANIM" -> if (size >= 6) loops = u16(bytes, payload + 4)
                    "ANMF" -> if (size >= 16) frame(bytes, payload, size)?.let(frames::add)
                }
                p = payload + size + (size and 1)
            }
            if (width <= 0 || height <= 0 || frames.isEmpty()) return null
            return WebpAnimation(bytes, width, height, loops, frames)
        }

        private fun frame(b: ByteArray, payload: Int, size: Int): Frame? {
            val flags = b[payload + 15].toInt()
            var alpha: ChunkRef? = null
            var image: ChunkRef? = null
            var p = payload + 16
            val end = payload + size
            while (p + 8 <= end && image == null) {
                val tag = tag(b, p)
                val n = u32(b, p + 4)
                if (n < 0 || p + 8 + n > end) break
                val whole = minOf(8 + n + (n and 1), end - p)
                when (tag) {
                    "ALPH" -> alpha = ChunkRef(p, whole)
                    "VP8 " -> image = ChunkRef(p, whole)
                    "VP8L" -> image = ChunkRef(p, whole, lossless = true)
                }
                p += 8 + n + (n and 1)
            }
            return Frame(
                x = u24(b, payload) * 2,
                y = u24(b, payload + 3) * 2,
                width = u24(b, payload + 6) + 1,
                height = u24(b, payload + 9) + 1,
                durationMs = u24(b, payload + 12),
                blend = flags and 0x02 == 0,
                disposeToBackground = flags and 0x01 != 0,
                alpha = alpha,
                image = image ?: return null,
            )
        }

        private fun tag(b: ByteArray, at: Int) = String(CharArray(4) { (b[at + it].toInt() and 0xFF).toChar() })
        private fun u16(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
        private fun u24(b: ByteArray, at: Int) = u16(b, at) or ((b[at + 2].toInt() and 0xFF) shl 16)
        private fun u32(b: ByteArray, at: Int) = u24(b, at) or ((b[at + 3].toInt() and 0xFF) shl 24)
    }
}
