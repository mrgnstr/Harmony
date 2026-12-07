package com.mrgnstr.harmony.feature.settings

import androidx.compose.runtime.Composable
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel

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
