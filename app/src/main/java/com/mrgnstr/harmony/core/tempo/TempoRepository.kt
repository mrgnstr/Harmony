package com.mrgnstr.harmony.core.tempo

import com.mrgnstr.harmony.core.database.TempoCoverage
import com.mrgnstr.harmony.core.database.TempoDao
import com.mrgnstr.harmony.core.database.TempoEntity
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Where a song's tempo came from. */
enum class TempoSource(val key: String) {
    /** Heard in full while it played. */
    Playback("playback"),
    /** Decoded from a local or downloaded file. */
    File("file"),
    /** Decoded from the server's compressed copy (the library pass). */
    Stream("stream"),
    /** The file can't be decoded here (e.g. Dolby Atmos): stored so it isn't tried again. */
    Unreadable("unreadable"),
}

/** Analysed tempo and beats per song, for anything that wants them (sorting, smart playlists, Beat mode, animation). */
@Singleton
class TempoRepository @Inject constructor(private val dao: TempoDao) {
    /** The song's tempo, unless it has none or one from an older analysis (redone when next needed). */
    suspend fun get(songId: Long): Tempo? = dao.get(songId, BeatGrid.VERSION)?.toTempo()

    fun observe(songId: Long): Flow<Tempo?> = dao.observe(songId, BeatGrid.VERSION).map { it?.toTempo() }

    val coverage: Flow<TempoCoverage> = dao.observeCoverage(BeatGrid.VERSION)

    suspend fun save(songId: Long, tempo: Tempo, source: TempoSource) {
        val bytes = ByteBuffer.allocate(tempo.beatsMs.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        tempo.beatsMs.forEach { bytes.putInt(it) }
        val sections = ByteBuffer.allocate(tempo.sections.size * 8).order(ByteOrder.LITTLE_ENDIAN)
        tempo.sections.forEach { sections.putInt(it.startMs).putFloat(it.bpm) }
        dao.upsert(
            TempoEntity(
                songId = songId, bpm = tempo.bpm, confidence = tempo.confidence, firstBeatMs = tempo.firstBeatMs,
                beats = bytes.array(), sections = sections.array(), analyzedAtMs = System.currentTimeMillis(), source = source.key,
                version = BeatGrid.VERSION,
            ),
        )
    }

    private fun TempoEntity.toTempo(): Tempo {
        val b = ByteBuffer.wrap(beats).order(ByteOrder.LITTLE_ENDIAN)
        val s = ByteBuffer.wrap(sections).order(ByteOrder.LITTLE_ENDIAN)
        return Tempo(bpm, confidence, IntArray(beats.size / 4) { b.getInt() }, List(sections.size / 8) { TempoSection(s.getInt(), s.getFloat()) })
    }
}
