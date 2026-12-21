package com.mrgnstr.harmony.core.designsystem

import com.mrgnstr.harmony.core.artwork.ArtworkKey
import com.mrgnstr.harmony.core.designsystem.icons.SymbolIcon
import com.mrgnstr.harmony.core.designsystem.icons.Symbols
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.runtime.mutableFloatStateOf
import com.mrgnstr.harmony.core.artwork.CoverGeometry
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.crossfade

/** How long the cover (and the blur around it) takes to fade into the next song's cover. */
const val CoverFadeMs = 300

/**
 * Artwork with a note-icon placeholder behind it (shown while loading and when there is no art). The picture keeps its own shape: it is
 * fitted into [modifier]'s box (centred) and [shape] rounds the picture itself, not the box.
 * [placeholderOf] is the cover that was showing before this one: while the new art loads, that cover stays on screen
 * (read straight from Coil's memory cache) instead of flashing the note placeholder, and with [crossfadeMs] > 0 the
 * old cover fades into the new one.
 */
@Composable
fun ArtworkImage(
    songId: Long,
    albumId: Long,
    modifier: Modifier = Modifier,
    placeholderOf: ArtworkKey? = null,
    crossfadeMs: Int = 0,
    shape: Shape = RectangleShape,
    /** Drawn over the picture itself (its own box, not the whole square around it), e.g. the playing state's dimming. */
    overlay: (@Composable BoxScope.() -> Unit)? = null,
    /** Cropped to fill a square instead of fitted (artist pictures): the only place a picture is cut. */
    crop: Boolean = false,
) {
    val key = remember(songId, albumId) { ArtworkKey(songId, albumId) }
    val context = LocalPlatformContext.current
    val request = remember(key, placeholderOf, crossfadeMs, context) {
        ImageRequest.Builder(context).data(key).apply {
            // The same cover at another size (a tile opening into the album page) is in the memory cache under the same key: show it
            // while the new size loads, instead of the note placeholder.
            placeholderMemoryCacheKey(MemoryCache.Key((placeholderOf ?: key).cacheKey))
            if (crossfadeMs > 0) crossfade(crossfadeMs)
        }.build()
    }
    var loaded by remember(request) { mutableStateOf(false) }
    var aspect by remember(request) { mutableFloatStateOf(1f) }
    Box(modifier, contentAlignment = Alignment.Center) {
        // The picture's own box: as wide as its shape says, fitted inside the square given; the rounding is on this box.
        Box(Modifier.aspectRatio(if (crop) 1f else aspect).clip(shape)) {
            if (!loaded) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
                    SymbolIcon(Symbols.MusicNote, null, size = 40.dp, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f))
                }
            }
            AsyncImage(
                model = request, contentDescription = null, contentScale = if (crop) ContentScale.Crop else ContentScale.Fit, modifier = Modifier.fillMaxSize(),
                onSuccess = { success ->
                    val size = success.painter.intrinsicSize
                    if (size.width > 0f && size.height > 0f) aspect = CoverGeometry.safe(size.width / size.height)
                    loaded = true
                },
            )
            overlay?.invoke(this)
        }
    }
}
