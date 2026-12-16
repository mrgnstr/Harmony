package com.mrgnstr.harmony.core.backup

/** The fields of a song that stay the same across devices (MediaStore ids do not). */
data class SongIdentity(
    val id: Long,
    val title: String,
    val artist: String,
    val albumArtist: String,
    val album: String,
    val albumId: Long,
    val durationMs: Long,
)

/**
 * Finds a song in this device's index from what a backup remembers of it: title, artist, album and length. A second or two of
 * length difference is tolerated (the same file can be measured differently), the closest wins, and a local song beats a server's.
 */
class SongMatcher(songs: List<SongIdentity>) {
    private val byKey = songs.groupBy { key(it.title, it.artist, it.album) }
    private val albums: Map<Pair<String, String>, Long> = buildMap {
        for (s in songs) putIfAbsent(norm(s.album) to norm(s.albumArtist.ifBlank { s.artist }), s.albumId)
    }

    fun song(title: String, artist: String, album: String, durationMs: Long): Long? =
        byKey[key(title, artist, album)].orEmpty()
            .filter { kotlin.math.abs(it.durationMs - durationMs) <= TOLERANCE_MS }
            .minWithOrNull(compareBy<SongIdentity>({ kotlin.math.abs(it.durationMs - durationMs) }, { it.id < 0 }, { it.id }))
            ?.id

    fun albumId(title: String, artist: String): Long? = albums[norm(title) to norm(artist)]

    companion object {
        const val TOLERANCE_MS = 2000L
        private fun norm(s: String) = s.trim().lowercase()
        private fun key(title: String, artist: String, album: String) = "${norm(title)}\u0000${norm(artist)}\u0000${norm(album)}"

        /** The artist an album is known by, as [albumId] looks it up. */
        fun albumArtistOf(s: SongIdentity) = s.albumArtist.ifBlank { s.artist }
    }
}
