package com.mrgnstr.harmony.core.artwork

import android.content.Context
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Where a cover goes, for a picture of some aspect (width / height). Nothing is cropped: the picture is drawn whole, at its own shape.
 */
object CoverGeometry {
    private const val MinAspect = 0.2f
    private const val MaxAspect = 5f

    /** The aspect of [bitmap] (width / height), or square when there is none (or it is not a usable size). */
    fun aspectOf(bitmap: ImageBitmap?): Float = bitmap?.let { safe(it.width.toFloat() / it.height.toFloat()) } ?: 1f

    private val aspects = LruCache<String, Float>(256)

    /** The aspect (width / height) of an album's cover, read once (square when there is none). For pages that size their cover by it. */
    suspend fun artworkAspect(context: Context, songId: Long, albumId: Long): Float {
        val key = ArtworkKey(songId, albumId).cacheKey
        aspects.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            val small = ArtworkDecoder.decode(context, songId, albumId, 256) ?: return@withContext 1f
            safe(small.width.toFloat() / small.height).also { aspects.put(key, it) }
        }
    }

    /** [aspect] if it is a usable number, else square. */
    fun safe(aspect: Float): Float = if (aspect.isFinite() && aspect > 0f) aspect.coerceIn(MinAspect, MaxAspect) else 1f

    /**
     * Top (px) of a full-screen cover [width] wide for a picture of [aspect], between [topBound] (the status bar) and [controlsTop]
     * (the playback controls). It is centred in that room; when it does not fit there, it is pinned to the top of the screen with
     * no blur above it. One rule for every shape: a square is the same case as a tall picture, only with its own height.
     */
    fun fullTop(aspect: Float, width: Float, topBound: Float, controlsTop: Float): Float {
        val height = width / safe(aspect)
        return if (controlsTop - height < topBound) 0f else (topBound + controlsTop - height) / 2f
    }
}
