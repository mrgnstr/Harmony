package com.mrgnstr.harmony.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import com.mrgnstr.harmony.core.backup.SongIdentity

/** Bulk reads and writes for core/backup. Never used by the UI. */
@Dao
abstract class BackupDao {
    @Query("SELECT id, title, artist, albumArtist, album, albumId, durationMs FROM songs")
    abstract suspend fun identities(): List<SongIdentity>

    @Query("SELECT * FROM favourite_songs") abstract suspend fun favouriteSongs(): List<FavouriteSongEntity>
    @Query("SELECT * FROM favourite_albums") abstract suspend fun favouriteAlbums(): List<FavouriteAlbumEntity>
    @Query("SELECT * FROM favourite_artists") abstract suspend fun favouriteArtists(): List<FavouriteArtistEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract suspend fun addFavouriteSongs(rows: List<FavouriteSongEntity>)
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract suspend fun addFavouriteAlbums(rows: List<FavouriteAlbumEntity>)
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract suspend fun addFavouriteArtists(rows: List<FavouriteArtistEntity>)

    @Query("SELECT * FROM playlists WHERE serverId = 0") abstract suspend fun localPlaylists(): List<PlaylistEntity>
    @Query("SELECT * FROM playlist_songs WHERE playlistId = :id ORDER BY position, id")
    abstract suspend fun playlistSongs(id: Long): List<PlaylistSongEntity>
    @Insert abstract suspend fun insertPlaylist(playlist: PlaylistEntity): Long
    @Insert abstract suspend fun insertPlaylistSongs(rows: List<PlaylistSongEntity>)

    @Query("SELECT * FROM play_counts") abstract suspend fun playCounts(): List<PlayCountEntity>
    @Upsert abstract suspend fun upsertPlayCounts(rows: List<PlayCountEntity>)

    /** One page of tempo rows: the blobs are big, so they are never all in memory at once. */
    @Query("SELECT * FROM song_tempo ORDER BY songId LIMIT :limit OFFSET :offset")
    abstract suspend fun tempoPage(limit: Int, offset: Int): List<TempoEntity>
    @Query("SELECT songId, version FROM song_tempo") abstract suspend fun tempoVersions(): List<TempoVersion>
    @Upsert abstract suspend fun upsertTempo(rows: List<TempoEntity>)
}

data class TempoVersion(val songId: Long, val version: Int)
