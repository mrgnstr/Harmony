package com.mrgnstr.harmony.core.database

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * A song's analysed tempo (see core/tempo). Its own table, not columns on `songs`: library sync rewrites song rows, and an
 * analysis is expensive to redo. Rows of songs that are gone are harmless (ids are not reused).
 */
@Entity(tableName = "song_tempo")
data class TempoEntity(
    @PrimaryKey val songId: Long,
    /** 0 when the song was analysed and has no steady beat. */
    val bpm: Float,
    val confidence: Float,
    val firstBeatMs: Int,
    /** Every beat's time in ms, as little-endian 32-bit ints. */
    val beats: ByteArray,
    /** The stretches at one tempo: start ms (int) and BPM (float) pairs, little-endian. */
    val sections: ByteArray,
    val analyzedAtMs: Long,
    /** "playback", "file" (local or downloaded) or "stream" (the server's compressed copy). */
    val source: String,
    /**
     * BeatGrid.VERSION it was made with; older ones are redone (v1: beats followed each window's tempo and wobbled; v2: Harmony's
     * own tempogram estimator; v3: Beat This!).
     */
    @androidx.room.ColumnInfo(defaultValue = "1") val version: Int,
) {
    override fun equals(other: Any?) = other is TempoEntity && other.songId == songId && other.analyzedAtMs == analyzedAtMs
    override fun hashCode() = songId.hashCode()
}

/** A song still to analyse. */
data class TempoCandidate(
    val id: Long,
    val title: String,
    val serverId: Long,
    val remoteId: String?,
    val downloadedPath: String?,
    val durationMs: Long,
)

/** How much of the library has a tempo. */
data class TempoCoverage(val analysed: Int, val total: Int)

@Dao
interface TempoDao {
    @Upsert
    suspend fun upsert(tempo: TempoEntity)

    @Query("SELECT * FROM song_tempo WHERE songId = :songId AND version >= :version")
    suspend fun get(songId: Long, version: Int): TempoEntity?

    @Query("SELECT * FROM song_tempo WHERE songId = :songId AND version >= :version")
    fun observe(songId: Long, version: Int): Flow<TempoEntity?>

    /** Downloaded and local (MediaStore) songs without a tempo: analysed from the file, no network needed. */
    @Query(
        """SELECT s.id, s.title, s.serverId, s.remoteId, s.downloadedPath, s.durationMs FROM songs s
           LEFT JOIN song_tempo t ON t.songId = s.id AND t.version >= :version
           WHERE t.songId IS NULL AND (s.downloadedPath IS NOT NULL OR s.serverId = 0)""",
    )
    suspend fun filesWithoutTempo(version: Int): List<TempoCandidate>

    /** Every song without a tempo (the library pass): files first, then the server's songs. */
    @Query(
        """SELECT s.id, s.title, s.serverId, s.remoteId, s.downloadedPath, s.durationMs FROM songs s
           LEFT JOIN song_tempo t ON t.songId = s.id AND t.version >= :version
           WHERE t.songId IS NULL
           ORDER BY (s.downloadedPath IS NULL AND s.serverId > 0), s.id""",
    )
    suspend fun allWithoutTempo(version: Int): List<TempoCandidate>

    @Query("SELECT id, title, serverId, remoteId, downloadedPath, durationMs FROM songs WHERE id = :songId")
    suspend fun candidate(songId: Long): TempoCandidate?

    @Query(
        """SELECT (SELECT COUNT(*) FROM songs s JOIN song_tempo t ON t.songId = s.id AND t.version >= :version) AS analysed,
           (SELECT COUNT(*) FROM songs) AS total""",
    )
    fun observeCoverage(version: Int): Flow<TempoCoverage>
}
