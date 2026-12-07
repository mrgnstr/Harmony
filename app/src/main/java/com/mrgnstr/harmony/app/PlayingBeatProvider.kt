package com.mrgnstr.harmony.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mrgnstr.harmony.core.datastore.SettingsStore
import com.mrgnstr.harmony.core.designsystem.icons.LocalPlayingBeat
import com.mrgnstr.harmony.core.designsystem.icons.PlayingBeat
import com.mrgnstr.harmony.core.playback.PlayerConnection
import com.mrgnstr.harmony.core.tempo.TempoRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

@HiltViewModel
class PlayingBeatViewModel @Inject constructor(player: PlayerConnection, tempo: TempoRepository, settings: SettingsStore) : ViewModel() {
    /** Whether it plays (waiting for data counts: it means to) and the song's beat in real time (nightcore plays the beats faster). */
    @OptIn(ExperimentalCoroutinesApi::class)
    val beat: StateFlow<PlayingBeat> = combine(
        player.state.map { it.isPlaying || it.isBuffering }.distinctUntilChanged(),
        player.state.map { it.songId }.distinctUntilChanged().flatMapLatest { id -> if (id != null) tempo.observe(id) else flowOf(null) },
        // The speed the service plays at (PlaybackService applies the same rule).
        combine(settings.nightcore, settings.nightcoreSpeed, settings.showNightcore) { on, speed, shown -> if (on && shown) speed else 1f },
    ) { playing, t, speed ->
        PlayingBeat(playing, t?.takeIf { it.isSteady }?.let { 60_000f / it.bpm / speed })
    }.distinctUntilChanged().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PlayingBeat())
}

/** Gives every [com.mrgnstr.harmony.core.designsystem.icons.PlayingBars] the playing song's beat (track lists, song rows' covers, queue). */
@Composable
fun ProvidePlayingBeat(content: @Composable () -> Unit) {
    val vm: PlayingBeatViewModel = hiltViewModel()
    CompositionLocalProvider(LocalPlayingBeat provides vm.beat.collectAsStateWithLifecycle().value, content = content)
}
