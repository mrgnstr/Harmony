package com.mrgnstr.harmony.core.artwork

import android.os.Environment
import java.io.File
import java.text.Normalizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Animated covers kept on the phone: videos in `Music/AnimatedCovers` (and one level of folders in it), named
 * `Artist - Album.mp4` or just `Album.mp4`. Names are matched loosely ([key]: case, accents, spaces and punctuation do not count,
 * so characters a file name cannot hold do not matter), first by artist and album, then by album alone if only one file has
 * that album name, then both again without trailing "(…)", "[…]" or " - Single"/" - EP". Reading the folder needs the same
 * all-files access as lyrics files.
 */
object LocalAnimatedCovers {
    val folder: File get() = File(Environment.getExternalStorageDirectory(), "Music/AnimatedCovers")

    private val Extensions = setOf("mp4", "m4v", "mov")

    private var index: Index<File>? = null
    private var indexStamp = Long.MIN_VALUE

    /** The video for this album, or null. */
    suspend fun find(album: String, artist: String?): File? = withContext(Dispatchers.IO) {
        index()?.find(album, artist)
    }

    @Synchronized
    private fun index(): Index<File>? {
        val dir = folder
        val dirs = listOf(dir) + (runCatching { dir.listFiles { f -> f.isDirectory }?.toList() }.getOrNull() ?: emptyList())
        // A folder's time changes when files are added, removed or renamed in it: the index is rebuilt then.
        val stamp = dirs.sumOf { it.lastModified() } + dirs.size
        if (stamp == indexStamp) return index
        val files = dirs.flatMap { d -> runCatching { d.listFiles()?.toList() }.getOrNull() ?: emptyList() }
            .filter { it.isFile && it.extension.lowercase() in Extensions }
        index = if (files.isEmpty()) null else Index(files.map { it.nameWithoutExtension to it })
        indexStamp = stamp
        return index
    }

    /** Matching of names to files, without the file system (see [LocalAnimatedCovers]). */
    internal class Index<T>(entries: List<Pair<String, T>>) {
        private val exact = HashMap<String, T>()
        private val byAlbum = HashMap<String, MutableList<T>>()
        private val looseExact = HashMap<String, T>()
        private val looseByAlbum = HashMap<String, MutableList<T>>()

        init {
            for ((name, value) in entries) {
                val dash = name.indexOf(" - ")
                val (artist, album) = if (dash > 0) name.substring(0, dash) to name.substring(dash + 3) else null to name
                if (artist != null) {
                    exact.putIfAbsent(key(artist) + "|" + key(album), value)
                    looseExact.putIfAbsent(key(artist) + "|" + key(strip(album)), value)
                }
                // A name without an artist, or one whose "artist" is really part of the album name, also counts as an album.
                byAlbum.getOrPut(key(album)) { mutableListOf() } += value
                byAlbum.getOrPut(key(name)) { mutableListOf() } += value
                looseByAlbum.getOrPut(key(strip(album))) { mutableListOf() } += value
            }
        }

        fun find(album: String, artist: String?): T? {
            val a = artist?.takeIf { it.isNotBlank() }?.let(::key)
            if (a != null) exact[a + "|" + key(album)]?.let { return it }
            byAlbum[key(album)]?.singleOrNull()?.let { return it }
            if (a != null) looseExact[a + "|" + key(strip(album))]?.let { return it }
            return looseByAlbum[key(strip(album))]?.distinct()?.singleOrNull()
        }
    }

    /** Lower case letters and digits only, accents dropped. */
    internal fun key(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFKD).lowercase().filter { it.isLetterOrDigit() }

    private val Trailing = Regex("""(\s*(\([^()]*\)|\[[^\[\]]*\]|-\s*(single|ep)))+\s*$""", RegexOption.IGNORE_CASE)

    /** The album name without trailing "(Deluxe)", "[Dolby Atmos]", " - Single" and the like. */
    internal fun strip(s: String): String = s.replace(Trailing, "").ifBlank { s }
}
