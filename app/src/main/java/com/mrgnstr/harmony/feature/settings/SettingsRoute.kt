package com.mrgnstr.harmony.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** The pages of Settings: the top page lists the categories, each opens its own page (Music Vibration from Playback). */
enum class SettingsPage(val title: String) {
    Home("Settings"),
    Server("Server"),
    Appearance("Appearance"),
    NowPlaying("Now Playing"),
    Lyrics("Lyrics"),
    Playback("Playback"),
    Vibration("Music Vibration"),
    Library("Library"),
    Streaming("Streaming & Downloads"),
    About("About"),
    Debug("Debug"),
}

/**
 * One page of Settings. The pages share one [SettingsViewModel]: the settings layer that shows them has no per-page view model
 * stores, so it is the activity's.
 */
@Composable
fun SettingsRoute(
    page: SettingsPage,
    onOpen: (SettingsPage) -> Unit,
    onBack: () -> Unit,
    onOpenGallery: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    // Before the stored values arrive the flows hold their defaults (a cold start with Settings opened at once): show nothing
    // rather than switches and summaries that then jump to the real values (an empty page, not a see-through one).
    if (!viewModel.ready.collectAsStateWithLifecycle().value) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface))
        return
    }
    when (page) {
        SettingsPage.Home -> SettingsHome(viewModel, onOpen, onBack)
        SettingsPage.Server -> ServerSettings(viewModel, onBack)
        SettingsPage.Appearance -> AppearanceSettings(viewModel, onBack)
        SettingsPage.NowPlaying -> NowPlayingSettings(viewModel, onBack)
        SettingsPage.Lyrics -> LyricsSettings(viewModel, onBack)
        SettingsPage.Playback -> PlaybackSettings(viewModel, onOpen, onBack)
        SettingsPage.Vibration -> VibrationSettings(viewModel, onBack)
        SettingsPage.Library -> LibrarySettings(viewModel, onBack)
        SettingsPage.Streaming -> StreamingSettings(viewModel, onBack)
        SettingsPage.About -> AboutSettings(onBack)
        SettingsPage.Debug -> DebugSettings(onOpenGallery, onBack)
    }
}
