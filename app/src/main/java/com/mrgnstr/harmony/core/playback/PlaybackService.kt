package com.mrgnstr.harmony.core.playback

import android.app.PendingIntent
import android.content.Intent
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.media3.common.AudioAttributes
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import android.media.AudioManager
import android.os.Bundle
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.session.MediaSessionService
import com.mrgnstr.harmony.core.common.ApplicationScope
import com.mrgnstr.harmony.core.data.NavidromeRepository
import com.mrgnstr.harmony.core.database.HistoryDao
import com.mrgnstr.harmony.core.database.QueueDao
import com.mrgnstr.harmony.core.database.toModel
import com.mrgnstr.harmony.core.datastore.SettingsStore
import com.mrgnstr.harmony.core.model.ReplayGainMode
import com.mrgnstr.harmony.core.playback.haptics.HapticDriver
import com.mrgnstr.harmony.core.playback.haptics.HapticTapSink
import com.mrgnstr.harmony.core.playback.haptics.HapticTimeline
import com.mrgnstr.harmony.core.playback.haptics.HapticsEngine
import com.mrgnstr.harmony.core.playback.haptics.HapticsMode
import com.mrgnstr.harmony.core.playback.haptics.hapticsSupported
import com.mrgnstr.harmony.core.playback.haptics.systemHapticsAvailable
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope

/**
 * Owns the player and the MediaSession. The notification, lock screen, headset and Bluetooth
 * controls all come from the session; the UI only ever talks to it through [PlayerConnection].
 */
@AndroidEntryPoint
class PlaybackService : MediaSessionService() {
    @Inject lateinit var queueStore: QueueStore
    @Inject lateinit var queueDao: QueueDao
    @Inject lateinit var historyDao: HistoryDao
    @Inject lateinit var queueRestorer: QueueRestorer
    @Inject lateinit var navidrome: NavidromeRepository
    @Inject lateinit var settings: SettingsStore
    @Inject lateinit var tempoRepository: com.mrgnstr.harmony.core.tempo.TempoRepository
    @Inject lateinit var tempoIndexer: com.mrgnstr.harmony.core.tempo.TempoIndexer
    @Inject lateinit var beatThis: com.mrgnstr.harmony.core.tempo.BeatThis
    private var hapticMode = HapticsMode.Beat
    @Inject lateinit var transcodePolicy: com.mrgnstr.harmony.core.data.TranscodePolicy
    @Inject lateinit var songDao: com.mrgnstr.harmony.core.database.SongDao
    @Inject lateinit var network: com.mrgnstr.harmony.core.device.NetworkMonitor
    @Inject @ApplicationScope lateinit var appScope: CoroutineScope

    private var session: MediaSession? = null
    private var persister: QueuePersister? = null
    private var history: HistoryRecorder? = null
    private var recovery: ConnectionRecovery? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /** The saved queue has been (or is being) loaded into the player, by the launch restore or by [onPlaybackResumption]. */
    private var restoreHandled = false
    private var rgMode: ReplayGainMode = ReplayGainMode.Smart
    private var rgPreampDb: Float = 0f
    private val hapticTimeline = HapticTimeline()
    private var hapticDriver: HapticDriver? = null
    private var hapticDelayMs = 0
    private var hapticDefinition = com.mrgnstr.harmony.core.playback.haptics.HapticAnalyzer.DEFAULT_DEFINITION
    /** The android.media.audiofx.HapticGenerator (API 31), typed loosely so the class never loads on older systems. */
    private var systemHaptics: android.media.audiofx.AudioEffect? = null

    override fun onCreate() {
        super.onCreate()
        // Streams of a remote song are asked for in the Wi-Fi / Mobile quality unless the song's format must stay as it is (see TranscodePolicy).
        // Underneath, the stream cache (see StreamCache): the quality is resolved first, so it is part of the cache key. Streams of unknown
        // length (converted ones, live radio) are never cached.
        val cached = StreamCache.dataSourceFactory(StreamCache.get(this))
        val dataSources = androidx.media3.datasource.DefaultDataSource.Factory(
            this,
            androidx.media3.datasource.ResolvingDataSource.Factory(cached) { original ->
                val uri = original.uri
                val spec = StreamCache.skipIfLengthUnknown(original)
                val id = uri.getQueryParameter("id")
                if (uri.scheme?.startsWith("http") != true || uri.path?.endsWith("/rest/stream") != true || id == null ||
                    uri.getQueryParameter("maxBitRate") != null || uri.getQueryParameter("format") != null
                ) return@Factory spec
                val quality = kotlinx.coroutines.runBlocking { transcodePolicy.streamQuality(id) } ?: return@Factory spec
                spec.withUri(
                    uri.buildUpon()
                        .appendQueryParameter("maxBitRate", quality.maxBitRateKbps.toString())
                        .appendQueryParameter("format", quality.preferredFormat)
                        .build(),
                )
            },
        )
        // Streams: keep downloading well past the default 50 s (the current song finishes early, and only then does the next one
        // start loading) and don't let the byte target cap hi-res files before the time target.
        val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(/* min */ 60_000, /* max */ 180_000, /* forPlayback */ 1_000, /* afterRebuffer */ 3_000)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        // The decoded audio passes HapticTapSink on its way out, for music-as-vibration (only analysed while that is on) and each
        // song's tempo (see onSongHeard).
        val renderers = object : androidx.media3.exoplayer.DefaultRenderersFactory(this) {
            override fun buildAudioSink(context: android.content.Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean) =
                HapticTapSink(
                    androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                        .setEnableFloatOutput(enableFloatOutput)
                        .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
                        // ~2 s of audio in the AudioTrack (default ~0.25-0.75 s): the haptics analysis runs that far ahead of what
                        // is heard, so a RichTap pattern can cover ~2 s and the motor restarts (felt as taps) that much less often.
                        // Pause, seek and volume stay immediate; a speed change takes this long to be heard.
                        .setAudioTrackBufferSizeProvider(
                            androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider.Builder()
                                .setMinPcmBufferDurationUs(2_000_000)
                                .setMaxPcmBufferDurationUs(2_500_000)
                                .build(),
                        )
                        .build(),
                    hapticTimeline,
                    ::onSongHeard,
                )
        }
        val player = ExoPlayer.Builder(this, renderers)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(dataSources))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            // NETWORK also holds a Wi-Fi lock: with the screen off, Wi-Fi power save delays the request for the next song.
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        // Start loading the next queue item (10 s of it) as soon as the current one is buffered, not when it has ended.
        player.preloadConfiguration = ExoPlayer.PreloadConfiguration(10_000_000L)
        // Tapping the notification (or lock-screen player) opens Now Playing.
        val open = PendingIntent.getActivity(
            this, 0,
            // MainActivity by name (core never imports the app layer). Not the launcher intent: for a MAIN/LAUNCHER intent that matches
            // the running task's root Android only brings the task forward and drops the extra, so Now Playing never opened.
            Intent().setClassName(packageName, "com.mrgnstr.harmony.app.MainActivity")
                .putExtra(EXTRA_OPEN_PLAYER, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        livePlayer = player
        session = MediaSession.Builder(this, player).setBitmapLoader(RemoteCoverBitmapLoader(this)).setCallback(ResumptionCallback()).setSessionActivity(open).build()
        // A streamed song that has a download switches to the file when the connection goes, and a stopped stream resumes when it is back.
        val recovery = ConnectionRecovery(
            player, network.online, scope,
            localCopy = { id ->
                songDao.getById(id)?.toModel()
                    ?.takeIf { it.isDownloaded && java.io.File(it.downloadedPath!!.removePrefix("file://")).exists() }
                    ?.toMediaItem()
            },
        ).also { this.recovery = it; it.start() }
        history = HistoryRecorder(player, historyDao, appScope, isMuted = { recovery.swapping }) { songId, playedAtMs ->
            navidrome.reportScrobble(songId, playedAtMs, submission = true)
        }
        val persister = QueuePersister(player, queueStore, queueDao, appScope).also { persister = it }

        // ReplayGain and live playback reporting to Navidrome
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                loadSongBeats(player)
                applyReplayGain(player, mediaItem)
                prewarmNextQuality(player)
                val songId = mediaItem?.mediaId?.toLongOrNull() ?: return
                if (player.isPlaying && songId < 0L) {
                    appScope.launch {
                        navidrome.reportScrobble(songId, System.currentTimeMillis(), submission = false, positionMs = 0L, state = "playing")
                    }
                }
            }

            /**
             * Swiping the notification away makes Media3 stop the player (IDLE, not playing). Take the service down with it so the
             * notification stays gone instead of being re-posted by the next metadata or volume update; the queue is saved, and the
             * app (or a media button) brings the service back and restores it.
             */
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_IDLE && !player.playWhenReady && player.playerError == null && player.mediaItemCount > 0) {
                    persister.flush()
                    pauseAllPlayersAndStopSelf()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                val item = player.currentMediaItem ?: return
                val songId = item.mediaId.toLongOrNull() ?: return
                if (songId < 0L) {
                    val pos = player.currentPosition.coerceAtLeast(0L)
                    val st = if (isPlaying) "playing" else "paused"
                    appScope.launch {
                        navidrome.reportScrobble(songId, System.currentTimeMillis(), submission = false, positionMs = pos, state = st)
                    }
                }
            }
        })
        scope.launch {
            combine(settings.replayGainMode, settings.replayGainPreampDb) { mode, preamp -> mode to preamp }
                .collect { (mode, preamp) ->
                    rgMode = mode
                    rgPreampDb = preamp
                    applyReplayGain(player, player.currentMediaItem)
                }
        }

        // Nightcore: speed and pitch are one factor, so Sonic resamples (speed / pitch = 1 means no time-stretching, just the
        // turntable effect). The setting is applied here, so the notification and Bluetooth controls play the same thing.
        scope.launch {
            combine(settings.nightcore, settings.nightcoreSpeed, settings.showNightcore) { on, speed, shown -> if (on && shown) speed else 1f }.collect { speed ->
                player.playbackParameters = PlaybackParameters(speed, speed)
            }
        }

        scope.launch {
            // A hidden haptics button switches haptics off too (as nightcore), so they can't stay on with no way to stop them.
            combine(settings.haptics, settings.showHaptics, settings.hapticsEngine, settings.hapticsMode, settings.hapticsIntensity) { on, shown, engine, mode, gain ->
                HapticsConfig(on && shown, engine, mode, gain)
            }
                .collect { applyHaptics(player, it) }
        }
        // Definition for the engine in use (each has its own).
        scope.launch {
            settings.hapticsEngine.flatMapLatest { settings.hapticsDefinition(HapticsEngine.resolve(it)) }
                .collect { hapticDefinition = it; if (Build.VERSION.SDK_INT >= 26) hapticDriver?.definition = it }
        }
        // The delay for wherever the music is heard now.
        scope.launch {
            combine(settings.hapticsDelays, com.mrgnstr.harmony.core.playback.haptics.hapticsOutputFlow(this@PlaybackService)) { delays, output ->
                delays[output.key] ?: output.defaultDelayMs
            }.collect { hapticDelayMs = it; if (Build.VERSION.SDK_INT >= 26) hapticDriver?.delayMs = it }
        }

        // Back to where playback stopped, paused. Saving only starts afterwards, so the empty player cannot overwrite the queue.
        scope.launch {
            val saved = loadSavedQueue()
            // The user may have started something before the read finished (or resumption got there first): that wins.
            if (saved != null && !restoreHandled && player.mediaItemCount == 0) {
                restoreHandled = true
                applySaved(saved)
                player.repeatMode = saved.repeatMode
                player.setMediaItems(saved.items, saved.index, saved.positionMs)
                player.prepare()
            }
            persister.arm()
        }
    }

    private data class HapticsConfig(
        val on: Boolean, val engine: HapticsEngine?, val mode: HapticsMode, val intensity: Float,
    )

    /**
     * Music as vibration. Android's HapticGenerator where the device has it: it must be on the session before the AudioTrack is
     * made (audio policy only routes a track to the haptic output for a session that already has the effect), so it goes on a
     * new session id, which makes ExoPlayer build a new track. Elsewhere our port of it, through [HapticDriver].
     */
    private fun applyHaptics(player: ExoPlayer, config: HapticsConfig) {
        val engine = HapticsEngine.resolve(config.engine)
        val modeChanged = config.mode != hapticMode
        hapticMode = config.mode
        val useSystem = config.on && engine == HapticsEngine.System
        val useApp = config.on && !useSystem && hapticsSupported(this)
        if (useSystem && systemHaptics == null && Build.VERSION.SDK_INT >= 31) {
            val audio = getSystemService(AUDIO_SERVICE) as AudioManager
            val id = audio.generateAudioSessionId()
            systemHaptics = runCatching {
                android.media.audiofx.HapticGenerator.create(id).also { it.enabled = true }
            }.onFailure { android.util.Log.w("Haptics", "HapticGenerator failed", it) }.getOrNull()
            if (systemHaptics != null) player.setAudioSessionId(id)
        } else if (!useSystem && systemHaptics != null) {
            releaseSystemHaptics()
            // A new session again, so the track leaves the haptic output.
            player.setAudioSessionId((getSystemService(AUDIO_SERVICE) as AudioManager).generateAudioSessionId())
        }
        if (Build.VERSION.SDK_INT >= 26) {
            if (useApp) {
                val driver = hapticDriver ?: HapticDriver(this, hapticTimeline).also { hapticDriver = it }
                val reload = !driver.running || modeChanged
                if (songOffsetJob?.isActive != true) songOffsetJob = scope.launch {
                    while (true) {
                        if (hapticTimeline.songBeats != null) syncSongOffset(player)
                        kotlinx.coroutines.delay(if (hapticTimeline.songOffsetUs == Long.MIN_VALUE) 100 else 2_000)
                    }
                }
                driver.engine = engine
                driver.mode = config.mode
                driver.intensity = config.intensity
                driver.delayMs = hapticDelayMs
                driver.definition = hapticDefinition
                driver.start()
                if (reload) loadSongBeats(player)
            } else {
                hapticDriver?.stop()
                songOffsetJob?.cancel()
            }
        }
    }

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var songBeatsJob: kotlinx.coroutines.Job? = null
    private var songOffsetJob: kotlinx.coroutines.Job? = null

    /**
     * The song that just started gets its tempo now if it has none, so anything that needs it has it within a second or few:
     * a local or downloaded file is always analysed (it costs only a moment of the CPU); a streamed song (the server's ~2 MB Opus
     * copy) on an unmetered network, or when Beat mode needs it now; otherwise (mobile data) it is analysed as it plays through
     * (onSongHeard), at no cost. Beat mode then knocks on its beats, and doesn't knock until they are there; the Now Playing wave
     * keeps time with them.
     */
    private fun loadSongBeats(player: ExoPlayer) {
        hapticTimeline.songBeats = null
        hapticTimeline.songOffsetUs = Long.MIN_VALUE
        songBeatsJob?.cancel()
        val item = player.currentMediaItem ?: return
        val songId = item.mediaId.toLongOrNull() ?: return
        val beatMode = hapticDriver?.running == true && hapticMode == HapticsMode.Beat
        songBeatsJob = scope.launch {
            val tempo = tempoIndexer.analyseNow(songId, fetch = beatMode || network.isUnmetered()) ?: return@launch
            if (tempo.bpm <= 0f || player.currentMediaItem?.mediaId != item.mediaId || hapticDriver?.running != true) return@launch
            hapticTimeline.songBeats = com.mrgnstr.harmony.core.playback.haptics.HapticTimeline.SongBeats(songId, tempo.beatsMs)
            syncSongOffset(player)
            android.util.Log.d("Haptics", "Beat mode on the analysed beats ($tempo)")
        }
    }

    /**
     * The analysed beats are in song time and the timeline in the sink's: the difference is the song's start on the sink's
     * clock, which the sink was given exactly (its stream offset, see HapticTimeline.songStartNear). The sink's clock less the
     * player's position only picks which recorded start: that reading moved by 40-200 ms every time on the 11T
     * (currentPosition advances in uneven steps), and used as the offset itself it shifted every knock that much every 2 s:
     * skipped and double taps, never in sync.
     */
    private fun syncSongOffset(player: ExoPlayer) {
        val now = hapticTimeline.nowUs(System.nanoTime()) ?: return
        if (!player.isPlaying) return
        val measured = now - player.currentPosition * 1000
        val exact = hapticTimeline.songStartNear(measured)
        val old = hapticTimeline.songOffsetUs
        hapticTimeline.songOffsetUs = exact ?: measured
        if (exact != old) {
            android.util.Log.d("Haptics", if (exact == null) "song start not found (measured %d): using the reading".format(measured)
                else "song start %d (the reading was %+.1f ms off)".format(exact, (measured - exact) / 1000f))
        }
    }

    /**
     * A song's audio has all been decoded (on the playback thread, ~2 s before it ends audibly, so the player still has it as its
     * current item): its beats are found off the main thread and saved, unless what was heard doesn't match the song in length
     * (it was started part way, or it is a stream without one), or it already has them (a file analysed when it started).
     */
    private fun onSongHeard(input: com.mrgnstr.harmony.core.tempo.BeatThisInput) {
        mainHandler.post {
            val player = livePlayer ?: return@post
            val songId = player.currentMediaItem?.mediaId?.toLongOrNull() ?: return@post
            val duration = player.duration
            if (duration == C.TIME_UNSET || kotlin.math.abs(input.durationMs - duration) > 1_500) return@post
            appScope.launch(Dispatchers.Default) {
                if (tempoRepository.get(songId) != null) return@launch
                input.finish()
                val tempo = runCatching {
                    com.mrgnstr.harmony.core.tempo.BeatGrid.tempo(beatThis.beatFrames(input.spectrogram(), input.frameCount))
                }.onFailure { android.util.Log.w("Tempo", "heard $songId: analysis failed", it) }.getOrNull() ?: return@launch
                tempoRepository.save(songId, tempo, com.mrgnstr.harmony.core.tempo.TempoSource.Playback)
                android.util.Log.i("Tempo", "heard $songId: $tempo")
            }
        }
    }

    private fun releaseSystemHaptics() {
        if (Build.VERSION.SDK_INT >= 31) systemHaptics?.let { runCatching { it.release() } }
        systemHaptics = null
    }

    /** The stream resolver asks TranscodePolicy (a format probe for some files) on the loader thread: do it for the next item ahead of time. */
    private fun prewarmNextQuality(player: ExoPlayer) {
        val next = player.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET } ?: return
        val uri = player.getMediaItemAt(next).localConfiguration?.uri ?: return
        val id = uri.getQueryParameter("id")
        if (uri.scheme?.startsWith("http") != true || id == null) return
        appScope.launch { runCatching { transcodePolicy.streamQuality(id) } }
    }

    private fun applyReplayGain(player: ExoPlayer, item: androidx.media3.common.MediaItem?) {
        val rg = item?.replayGainInfo()
        if (rg == null || rgMode == ReplayGainMode.Off) {
            player.volume = 1f
            return
        }
        val albumTitle = item.mediaMetadata.albumTitle?.toString()
        val isAlbumSource = !albumTitle.isNullOrBlank() && queueStore.source == albumTitle
        player.volume = rg.computeGainFactor(rgMode, isAlbumSource, rgPreampDb, preventClipping = true).coerceIn(0.05f, 1.0f)
    }

    private fun applySaved(saved: SavedQueue) {
        queueStore.source = saved.source
        queueStore.sourceKind = saved.sourceKind
        queueStore.unshuffled = saved.unshuffled
    }

    /** The system (media button after a reboot, Bluetooth play, resumption UI) asks what to play: the saved queue. */
    private inner class ResumptionCallback : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
            MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(
                    MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                        .add(SessionCommand(SET_OUTPUT_ACTION, Bundle.EMPTY))
                        .build(),
                )
                .build()

        /** The output picker: pin playback to one device, or (id -1) back to whatever the system picks. */
        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                SET_OUTPUT_ACTION -> Unit
                else -> return super.onCustomCommand(session, controller, customCommand, args)
            }
            val id = args.getInt(EXTRA_OUTPUT_ID, -1)
            val audio = getSystemService(AUDIO_SERVICE) as AudioManager
            val device = if (id < 0) null else audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.id == id }
            (session.player as? ExoPlayer)?.setPreferredAudioDevice(device)
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val player = mediaSession.player
            if (player.mediaItemCount > 0) {
                restoreHandled = true
                return Futures.immediateFuture(
                    MediaSession.MediaItemsWithStartPosition(
                        List(player.mediaItemCount) { player.getMediaItemAt(it) }, player.currentMediaItemIndex, player.currentPosition.coerceAtLeast(0),
                    ),
                )
            }
            val result = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            scope.launch {
                val saved = loadSavedQueue()
                if (saved == null) {
                    result.setException(UnsupportedOperationException("no saved queue"))
                    if (isForPlayback) satisfyForegroundStart()
                } else {
                    restoreHandled = true
                    applySaved(saved)
                    player.repeatMode = saved.repeatMode
                    result.set(MediaSession.MediaItemsWithStartPosition(saved.items, saved.index, saved.positionMs))
                }
            }
            return result
        }
    }

    /** The saved queue, if this install can play anything at all: local audio permission or a Navidrome account (the DAO, not the cold StateFlow). */
    private suspend fun loadSavedQueue(): SavedQueue? =
        if (hasAudioPermission() || navidrome.hasActiveAccount()) runCatching { queueRestorer.load() }.getOrNull() else null

    /**
     * A media button cold-starts this service with startForegroundService; with nothing to resume the player stays idle and
     * Media3 never calls startForeground, which is an ANR after 30 s. Honour the contract with a notification that is
     * removed straight away, then stop.
     */
    private fun satisfyForegroundStart() {
        if (session?.player?.mediaItemCount?.let { it > 0 } == true) return
        runCatching {
            val nm = getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(android.app.NotificationChannel(FALLBACK_CHANNEL, "Playback", android.app.NotificationManager.IMPORTANCE_MIN))
            val notification = androidx.core.app.NotificationCompat.Builder(this, FALLBACK_CHANNEL)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("Harmony")
                .setSilent(true)
                .build()
            androidx.core.app.ServiceCompat.startForeground(
                this, FALLBACK_NOTIFICATION_ID, notification,
                if (Build.VERSION.SDK_INT >= 29) android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0,
            )
            androidx.core.app.ServiceCompat.stopForeground(this, androidx.core.app.ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
        pauseAllPlayersAndStopSelf()
    }

    private fun hasAudioPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    @OptIn(UnstableApi::class)
    override fun onTaskRemoved(rootIntent: android.content.Intent?) {
        // Swiped away while paused: nothing left to keep alive.
        persister?.flush()
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) pauseAllPlayersAndStopSelf()
    }

    companion object {
        private const val FALLBACK_CHANNEL = "playback_idle"
        private const val FALLBACK_NOTIFICATION_ID = 0x4841
        /**
         * The player itself (the service runs in the app's process), for what must be exact on every frame: the position the lyrics
         * are drawn at. Through the session the controller's position is extrapolated and corrected every 3 s, by up to ~130 ms.
         * Main thread only.
         */
        @Volatile var livePlayer: androidx.media3.common.Player? = null
    }

    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= 26) hapticDriver?.stop()
        releaseSystemHaptics()
        persister?.run { flush(); release() }
        persister = null
        history?.release()
        history = null
        recovery?.release()
        recovery = null
        scope.cancel()
        session?.run {
            player.release()
            release()
        }
        session = null
        livePlayer = null
        super.onDestroy()
    }
}

/** Extra on the intent that the notification and lock-screen player launch the app with: open Now Playing. */
const val EXTRA_OPEN_PLAYER = "open_player"
