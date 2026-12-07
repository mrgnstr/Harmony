package com.mrgnstr.harmony.core.tempo

import android.content.Context
import android.net.Uri
import android.os.Process
import android.util.Log
import com.mrgnstr.harmony.core.common.ApplicationScope
import com.mrgnstr.harmony.core.database.NavidromeDao
import com.mrgnstr.harmony.core.database.TempoCandidate
import com.mrgnstr.harmony.core.database.TempoDao
import com.mrgnstr.harmony.core.database.toModel
import com.mrgnstr.harmony.core.network.NavidromeHttpClient
import com.mrgnstr.harmony.core.network.SubsonicApiClient
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Finds the tempo of songs that haven't been heard in full yet (songs that have are analysed as they play, see PlaybackService):
 * - [analyseFiles]: downloaded and local songs, from their files, quietly in the background (no network);
 * - [indexLibrary]: every song, the server's ones through a small Opus copy (~2 MB a song instead of the original's ~30),
 *   run by [TempoIndexService] so it carries on with the app in the background.
 * The quiet file pass decodes on one low-priority thread; a song wanted now ([analyseNow]) and the library pass, which the user
 * is waiting on, at normal priority, the library pass [WORKERS] songs at a time. The beats themselves ([BeatThis]) are found
 * one song at a time, on 4 cores.
 */
@Singleton
class TempoIndexer @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: TempoDao,
    private val repository: TempoRepository,
    private val beatThis: BeatThis,
    private val navidromeDao: NavidromeDao,
    private val subsonic: SubsonicApiClient,
    private val http: NavidromeHttpClient,
    @ApplicationScope private val scope: CoroutineScope,
) {
    /** Progress of the library pass. */
    data class State(
        val running: Boolean = false,
        val done: Int = 0,
        val total: Int = 0,
        val failed: Int = 0,
        val current: String? = null,
        /** Why the last pass stopped early, if it did. */
        val error: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** The quiet background pass: one low-priority thread. */
    private val background = Executors.newSingleThreadExecutor { r ->
        Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "TempoAnalysis")
    }.asCoroutineDispatcher()
    private val quiet = Pace(background, segments = 1)
    /** A song wanted now (Beat mode is waiting): as many decoders on it as are worth it. */
    private val now = Pace(Dispatchers.Default, segments = 6)
    /** The library pass: [WORKERS] songs at a time, 3 decoders each (decoders mostly wait on the codec service). */
    private val library = Pace(Dispatchers.Default, segments = 3)

    private var filesJob: Job? = null

    /**
     * Analyses downloaded and local songs that have no tempo yet, after [delayMs] (at launch, so it doesn't compete with the
     * first screens); does nothing if a pass is already running.
     */
    fun analyseFiles(delayMs: Long = 0L) {
        if (filesJob?.isActive == true || _state.value.running) return
        filesJob = scope.launch {
            kotlinx.coroutines.delay(delayMs)
            for (song in dao.filesWithoutTempo(BeatGrid.VERSION)) {
                if (_state.value.running) break  // the library pass covers them
                // A file this phone can't decode (ALAC, Dolby Atmos) of a server song is left for the library pass, which uses
                // the server's Opus copy; a local one is marked so it isn't tried again.
                if (analyseFile(song, quiet) == Outcome.Unreadable && song.serverId == 0L) repository.save(song.id, Tempo.NONE, TempoSource.Unreadable)
            }
        }
    }

    /** The library pass, run by [TempoIndexService]: returns when every song has a tempo, or on cancellation. */
    suspend fun indexLibrary() {
        filesJob?.cancel()
        val songs = dao.allWithoutTempo(BeatGrid.VERSION)
        _state.value = State(running = true, total = songs.size)
        val failedInARow = AtomicInteger()
        val queue = Channel<TempoCandidate>(Channel.UNLIMITED).apply { songs.forEach { trySend(it) }; close() }
        try {
            coroutineScope {
                val pass = this
                // [WORKERS] songs at a time, each fetching (a server song) and analysing: downloads overlap with analysis.
                repeat(WORKERS) {
                    launch {
                        for (song in queue) {
                            _state.update { it.copy(current = song.title) }
                            val ok = indexOne(song)
                            if (ok) failedInARow.set(0)
                            else if (song.localUri() == null && failedInARow.incrementAndGet() >= MAX_FAILURES_IN_A_ROW) {
                                _state.update { it.copy(error = "Couldn't reach the server") }
                                pass.cancel()
                            }
                            _state.update { it.copy(done = it.done + 1, failed = it.failed + if (ok) 0 else 1) }
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            if (_state.value.error == null) throw e  // stopped: not an error
        } finally {
            _state.update { it.copy(running = false, current = null) }
            cacheDir().listFiles()?.forEach { it.delete() }
        }
    }

    /** One song of the library pass: its file, else (or when this phone can't decode the file) the server's Opus copy. */
    private suspend fun indexOne(song: TempoCandidate): Boolean {
        var outcome = if (song.localUri() != null) analyseFile(song, library) else Outcome.Unreadable
        if (outcome == Outcome.Unreadable && song.remoteId != null) {
            val file = runCatching { fetch(song) }.onFailure {
                if (it is CancellationException) throw it
                Log.w(TAG, "fetching ${song.title} failed", it)
            }.getOrNull() ?: return false
            outcome = try { analyseFetched(song, file, library) } finally { file.delete() }
        }
        if (outcome == Outcome.Unreadable) repository.save(song.id, Tempo.NONE, TempoSource.Unreadable)
        return outcome != Outcome.Failed
    }

    /**
     * The tempo of one song (one that just started playing), analysed now if it has none: from its file, or with [fetch] the
     * server's Opus copy (~2 MB). Null when it can't be had (yet). Queued on the analysis thread with the background passes,
     * one song apart.
     */
    suspend fun analyseNow(songId: Long, fetch: Boolean): Tempo? {
        repository.get(songId)?.let { return it }
        val song = dao.candidate(songId) ?: return null
        val local = song.localUri() != null
        if (!local && !fetch) return null
        var outcome = if (local) analyseFile(song, now) else Outcome.Unreadable
        if (outcome == Outcome.Unreadable && fetch && song.remoteId != null) {
            outcome = runCatching { fetch(song) }.onFailure { if (it is CancellationException) throw it }.getOrNull()
                ?.let { f -> try { analyseFetched(song, f, now) } finally { f.delete() } } ?: Outcome.Failed
        }
        if (outcome == Outcome.Unreadable && (fetch || song.remoteId == null)) repository.save(song.id, Tempo.NONE, TempoSource.Unreadable)
        return repository.get(songId)
    }

    private fun TempoCandidate.localUri(): Uri? = when {
        downloadedPath != null -> File(downloadedPath.removePrefix("file://")).takeIf { it.exists() }?.let(Uri::fromFile)
        serverId == 0L -> Uri.parse("content://media/external/audio/media/$id")
        else -> null
    }

    private enum class Outcome {
        /** The tempo is saved. */
        Done,
        /** This phone can't decode it; nothing saved (the caller decides). */
        Unreadable,
        /** Something went wrong that may not next time; nothing saved. */
        Failed,
    }

    /** How a song is analysed: on which threads, and in how many segments decoded side by side (see AudioFileTempo). */
    private class Pace(val on: kotlinx.coroutines.CoroutineDispatcher, val segments: Int)

    private suspend fun analyseFile(song: TempoCandidate, pace: Pace): Outcome {
        val uri = song.localUri() ?: return Outcome.Failed
        return analyse(song, uri, TempoSource.File, pace)
    }

    private suspend fun analyseFetched(song: TempoCandidate, file: File, pace: Pace): Outcome =
        analyse(song, Uri.fromFile(file), TempoSource.Stream, pace)

    private suspend fun analyse(song: TempoCandidate, uri: Uri, source: TempoSource, pace: Pace): Outcome = withContext(pace.on) {
        try {
            val started = System.nanoTime()
            val tempo = AudioFileTempo.analyse(context, uri, beatThis, pace.segments)
            repository.save(song.id, tempo, source)
            Log.i(TAG, "${song.title}: $tempo ($source, ${(System.nanoTime() - started) / 1_000_000} ms)")
            Outcome.Done
        } catch (e: UnreadableAudioException) {
            Log.w(TAG, "${song.title}: ${e.message}")
            Outcome.Unreadable
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A decoder that fails part way (a truncated download): tried again next time.
            Log.w(TAG, "${song.title}: analysis failed", e)
            Outcome.Failed
        }
    }

    /** The server's Opus copy of [song] in the cache, or null. */
    private suspend fun fetch(song: TempoCandidate): File? = withContext(Dispatchers.IO) {
        val remoteId = song.remoteId ?: return@withContext null
        val account = navidromeDao.accountById(song.serverId)?.toModel() ?: return@withContext null
        // The download endpoint when allowed (it doesn't count as playing), else a stream; both converted by the server.
        val url = if (account.downloadRole) subsonic.buildDownloadUrl(account, remoteId, format = "opus", bitrateKbps = OPUS_KBPS)
        else subsonic.buildStreamUrl(account, remoteId, maxBitRateKbps = OPUS_KBPS, format = "opus")
        val file = File(cacheDir(), "${-song.id}.audio")
        http.streamTo(account, url) { input, _, _ -> file.outputStream().use { input.copyTo(it, 64 * 1024) } }
        file.takeIf { it.length() > 0 }
    }

    private fun cacheDir() = File(context.cacheDir, "tempo").apply { mkdirs() }

    private companion object {
        const val TAG = "Tempo"
        /** Plenty for finding beats; ~2 MB for a 4-minute song. */
        const val OPUS_KBPS = 64
        const val MAX_FAILURES_IN_A_ROW = 5
        /** Songs analysed at once by the library pass: while one is in the model, the others are fetched and decoded. */
        const val WORKERS = 3
    }
}
