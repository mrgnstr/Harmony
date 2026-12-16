@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
)

package com.mrgnstr.harmony.feature.settings

import android.content.Intent
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mrgnstr.harmony.core.appicon.AppIcon
import com.mrgnstr.harmony.core.appicon.AppIconShape
import com.mrgnstr.harmony.core.data.NavidromeRepository
import com.mrgnstr.harmony.core.data.SyncState
import com.mrgnstr.harmony.core.datastore.SettingsStore
import com.mrgnstr.harmony.core.debug.DebugOptions
import com.mrgnstr.harmony.core.designsystem.components.MediaRow
import com.mrgnstr.harmony.core.designsystem.components.NavidromeConnectSheet
import com.mrgnstr.harmony.core.designsystem.components.PageScaffold
import com.mrgnstr.harmony.core.designsystem.components.SectionHeading
import com.mrgnstr.harmony.core.designsystem.icons.SymbolIcon
import com.mrgnstr.harmony.core.designsystem.icons.Symbols
import com.mrgnstr.harmony.core.designsystem.theme.FallbackSeed
import com.mrgnstr.harmony.core.download.OfflineDownloadManager
import com.mrgnstr.harmony.core.model.AccentColor
import com.mrgnstr.harmony.core.model.BlurMode
import com.mrgnstr.harmony.core.model.TabBarSide
import com.mrgnstr.harmony.core.model.LibrarySourceMode
import com.mrgnstr.harmony.core.model.LyricsPriority
import com.mrgnstr.harmony.core.model.MissingFileItem
import com.mrgnstr.harmony.core.model.MusicFolder
import com.mrgnstr.harmony.core.model.ReplayGainMode
import com.mrgnstr.harmony.core.mediastore.MediaStoreScanner
import com.mrgnstr.harmony.core.model.LibraryFilters
import com.mrgnstr.harmony.core.model.ScanStatusInfo
import com.mrgnstr.harmony.core.model.ServerAccount
import com.mrgnstr.harmony.core.model.ShareLink
import com.mrgnstr.harmony.core.model.DownloadQuality
import com.mrgnstr.harmony.core.model.StreamQuality
import com.mrgnstr.harmony.core.model.ThemeMode
import com.mrgnstr.harmony.core.database.TempoCoverage
import com.mrgnstr.harmony.core.backup.BackupManager
import com.mrgnstr.harmony.core.backup.BackupReport
import com.mrgnstr.harmony.core.tempo.TempoIndexService
import com.mrgnstr.harmony.core.tempo.TempoIndexer
import com.mrgnstr.harmony.core.tempo.TempoRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.math.roundToInt
import com.mrgnstr.harmony.core.playback.haptics.HapticAnalyzer
import com.mrgnstr.harmony.core.playback.haptics.HapticsEngine
import com.mrgnstr.harmony.core.playback.haptics.HapticsMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class SettingsViewModel @Inject constructor(
    val settings: SettingsStore,
    val navidrome: NavidromeRepository,
    val downloads: OfflineDownloadManager,
    private val scanner: MediaStoreScanner,
    val tempoIndexer: TempoIndexer,
    tempoRepository: TempoRepository,
    private val backup: BackupManager,
) : ViewModel() {
    /** Backup & Transfer: a message while it runs and when it is done (null = idle, no message). */
    val backupStatus = kotlinx.coroutines.flow.MutableStateFlow<BackupStatus>(BackupStatus.Idle)

    fun exportBackup(uri: android.net.Uri) = runBackup("Exporting…") { backup.export(uri).let { "Exported " + describe(it) } }
    fun importBackup(uri: android.net.Uri) = runBackup("Importing…") { backup.import(uri).let { "Restored " + describe(it) + importNotes(it) } }

    private fun runBackup(working: String, block: suspend () -> String) {
        if (backupStatus.value is BackupStatus.Working) return
        backupStatus.value = BackupStatus.Working(working)
        viewModelScope.launch {
            backupStatus.value = try {
                BackupStatus.Done(block())
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                BackupStatus.Done(e.message?.takeIf { e is IllegalArgumentException } ?: "That did not work: ${e.javaClass.simpleName}")
            }
        }
    }

    private fun describe(r: BackupReport) = listOf(
        "${r.favouriteSongs} favourite songs", "${r.favouriteAlbums} albums", "${r.favouriteArtists} artists",
        "${r.playlists} playlists", "${r.tempos} tempo maps", "${r.playCounts} play counts", "${r.settings} settings", "${r.images} artist images",
    ).joinToString(", ")

    private fun importNotes(r: BackupReport) = buildString {
        if (r.skippedPlaylists > 0) append(". ${r.skippedPlaylists} playlists with a name you already have were left alone")
        if (r.missing > 0) append(". ${r.missing} items belong to songs not in this library (scan it first if it is still loading)")
    }

    /** Whether the stored settings have been read: until then every flow below holds its default, which pages must not show. */
    val ready: StateFlow<Boolean> = settings.themeMode.map { true }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val tempoCoverage: StateFlow<TempoCoverage> = tempoRepository.coverage
        .stateIn(viewModelScope, SharingStarted.Eagerly, TempoCoverage(0, 0))
    val libraryFilters: StateFlow<LibraryFilters> = settings.libraryFilters
        .stateIn(viewModelScope, SharingStarted.Eagerly, LibraryFilters())
    val collapseBars: StateFlow<Boolean> = settings.collapseBarsOnScroll
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)
    fun setCollapseBars(on: Boolean) { viewModelScope.launch { settings.setCollapseBarsOnScroll(on) } }
    val showAudioInfo: StateFlow<Boolean> = settings.showAudioInfo
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)
    fun setShowAudioInfo(on: Boolean) { viewModelScope.launch { settings.setShowAudioInfo(on) } }
    val showNightcore: StateFlow<Boolean> = settings.showNightcore
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    fun setShowNightcore(on: Boolean) { viewModelScope.launch { settings.setShowNightcore(on) } }
    val showHaptics: StateFlow<Boolean> = settings.showHaptics
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    fun setShowHaptics(on: Boolean) { viewModelScope.launch { settings.setShowHaptics(on) } }
    val alwaysDark: StateFlow<Boolean> = settings.nowPlayingAlwaysDark
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    fun setAlwaysDark(on: Boolean) { viewModelScope.launch { settings.setNowPlayingAlwaysDark(on) } }
    val blurIntoCover: StateFlow<Int> = settings.blurIntoCover
        .stateIn(viewModelScope, SharingStarted.Eagerly, 10)
    fun setBlurIntoCover(pct: Int) { viewModelScope.launch { settings.setBlurIntoCover(pct) } }

    val classicNowPlaying: StateFlow<Boolean> = settings.nowPlayingClassic
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val classicCoverRadius: StateFlow<Int> = settings.classicCoverRadius
        .stateIn(viewModelScope, SharingStarted.Eagerly, 15)
    fun setClassicCoverRadius(dp: Int) { viewModelScope.launch { settings.setClassicCoverRadius(dp) } }
    fun setClassicNowPlaying(on: Boolean) { viewModelScope.launch { settings.setNowPlayingClassic(on) } }
    val animatedCovers: StateFlow<Boolean> = settings.animatedCovers
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)
    fun setAnimatedCovers(on: Boolean) { viewModelScope.launch { settings.setAnimatedCovers(on) } }
    val flowBackground: StateFlow<Boolean> = settings.flowBackground
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    fun setFlowBackground(on: Boolean) { viewModelScope.launch { settings.setFlowBackground(on) } }
    fun setMinimumDuration(ms: Long) { viewModelScope.launch { settings.setMinimumDuration(ms) } }
    fun setFolderExcluded(path: String, excluded: Boolean) { viewModelScope.launch { settings.setFolderExcluded(path, excluded) } }
    suspend fun localMusicFolders(): List<String> = runCatching { scanner.musicFolders() }.getOrDefault(emptyList())
    val accounts: StateFlow<List<ServerAccount>> = navidrome.accounts
    val activeAccount: StateFlow<ServerAccount?> = navidrome.activeAccount
    val syncState: StateFlow<SyncState> = navidrome.syncState
    val scanStatus: StateFlow<ScanStatusInfo> = navidrome.scanStatus
    val musicFolders: StateFlow<List<MusicFolder>> = navidrome.musicFolders

    val themeMode: StateFlow<ThemeMode> = settings.themeMode
        .stateIn(viewModelScope, SharingStarted.Eagerly, ThemeMode.System)
    val glassBlur: StateFlow<BlurMode> = settings.glassBlur
        .stateIn(viewModelScope, SharingStarted.Eagerly, BlurMode.Auto)
    val coverBlur: StateFlow<BlurMode> = settings.coverBlur
        .stateIn(viewModelScope, SharingStarted.Eagerly, BlurMode.Auto)
    val accent: StateFlow<AccentColor> = settings.accent
        .stateIn(viewModelScope, SharingStarted.Eagerly, AccentColor.Wallpaper)
    val tabBarSide: StateFlow<TabBarSide> = settings.tabBarSide
        .stateIn(viewModelScope, SharingStarted.Eagerly, TabBarSide.Left)
    val lyricsPriority: StateFlow<LyricsPriority> = settings.lyricsPriority
        .stateIn(viewModelScope, SharingStarted.Eagerly, LyricsPriority.FilesFirst)
    val sourceMode: StateFlow<LibrarySourceMode> = settings.librarySourceMode
        .stateIn(viewModelScope, SharingStarted.Eagerly, LibrarySourceMode.All)
    val wifiQuality: StateFlow<StreamQuality> = settings.wifiStreamQuality
        .stateIn(viewModelScope, SharingStarted.Eagerly, StreamQuality.Lossless)
    val mobileQuality: StateFlow<StreamQuality> = settings.mobileStreamQuality
        .stateIn(viewModelScope, SharingStarted.Eagerly, StreamQuality.Balanced)
    val downloadQuality: StateFlow<DownloadQuality> = settings.downloadQuality
        .stateIn(viewModelScope, SharingStarted.Eagerly, DownloadQuality.Original)
    val transcodeFormats: StateFlow<Set<String>> = settings.transcodeAllowlist
        .stateIn(viewModelScope, SharingStarted.Eagerly, setOf("flac"))
    fun setDownloadQuality(quality: DownloadQuality) { viewModelScope.launch { settings.setDownloadQuality(quality) } }
    fun setTranscodeFormats(formats: Set<String>) { viewModelScope.launch { settings.setTranscodeAllowlist(formats) } }
    val allowlistEnabled: StateFlow<Boolean> = settings.transcodeAllowlistEnabled
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)
    fun setAllowlistEnabled(on: Boolean) { viewModelScope.launch { settings.setTranscodeAllowlistEnabled(on) } }

    val replayGainMode: StateFlow<ReplayGainMode> = settings.replayGainMode
        .stateIn(viewModelScope, SharingStarted.Eagerly, ReplayGainMode.Smart)
    val replayGainPreampDb: StateFlow<Float> = settings.replayGainPreampDb
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0f)
    val scrobbleToServer: StateFlow<Boolean> = settings.scrobbleToServer
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)
    val lastFmInfo: StateFlow<Boolean> = settings.lastFmInfo
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val lastFmApiKey: StateFlow<String> = settings.lastFmApiKey
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    fun syncServerNow() { viewModelScope.launch { navidrome.syncActiveServer() } }
    fun switchServer(id: Long) { viewModelScope.launch { navidrome.switchActiveAccount(id) } }
    fun removeServer(id: Long) { viewModelScope.launch { navidrome.removeAccount(id) } }

    fun toggleMusicFolder(folderId: Int) {
        val account = activeAccount.value ?: return
        val allIds = musicFolders.value.map { it.id }.toSet()
        val current = account.selectedMusicFolders.ifEmpty { allIds }
        val next = if (folderId in current) (current - folderId) else (current + folderId)
        viewModelScope.launch {
            navidrome.setSelectedMusicFolders(if (next.size == allIds.size) emptySet() else next)
        }
    }

    fun setThemeMode(mode: ThemeMode) { viewModelScope.launch { settings.setThemeMode(mode) } }
    fun setGlassBlur(mode: BlurMode) { viewModelScope.launch { settings.setGlassBlur(mode) } }
    fun setCoverBlur(mode: BlurMode) { viewModelScope.launch { settings.setCoverBlur(mode) } }
    fun setAccent(accent: AccentColor) { viewModelScope.launch { settings.setAccent(accent) } }
    fun setTabBarSide(side: TabBarSide) { viewModelScope.launch { settings.setTabBarSide(side) } }
    fun setLyricsPriority(priority: LyricsPriority) { viewModelScope.launch { settings.setLyricsPriority(priority) } }
    val lyricsOffsetMs: StateFlow<Int> = settings.lyricsOffsetMs
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    fun setLyricsOffsetMs(ms: Int) { viewModelScope.launch { settings.setLyricsOffsetMs(ms) } }
    fun setSourceMode(mode: LibrarySourceMode) { viewModelScope.launch { settings.setLibrarySourceMode(mode) } }
    fun setWifiQuality(quality: StreamQuality) { viewModelScope.launch { settings.setWifiStreamQuality(quality) } }
    fun setMobileQuality(quality: StreamQuality) { viewModelScope.launch { settings.setMobileStreamQuality(quality) } }
    fun setReplayGainMode(mode: ReplayGainMode) { viewModelScope.launch { settings.setReplayGainMode(mode) } }
    fun setReplayGainPreamp(db: Float) { viewModelScope.launch { settings.setReplayGainPreampDb(db) } }
    fun setScrobbleToServer(enabled: Boolean) { viewModelScope.launch { settings.setScrobbleToServer(enabled) } }
    fun setLastFmInfo(enabled: Boolean) { viewModelScope.launch { settings.setLastFmInfo(enabled) } }
    fun setLastFmApiKey(key: String) { viewModelScope.launch { settings.setLastFmApiKey(key) } }

    // Music vibration: the same settings as the long-press sheet of Now Playing's haptics button.
    val haptics: StateFlow<Boolean> = settings.haptics.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    fun setHaptics(on: Boolean) { viewModelScope.launch { settings.setHaptics(on) } }
    val hapticsIntensity: StateFlow<Float> = settings.hapticsIntensity.stateIn(viewModelScope, SharingStarted.Eagerly, 1f)
    fun setHapticsIntensity(v: Float) { viewModelScope.launch { settings.setHapticsIntensity(v) } }
    val hapticsMode: StateFlow<HapticsMode> = settings.hapticsMode.stateIn(viewModelScope, SharingStarted.Eagerly, HapticsMode.Beat)
    fun setHapticsMode(m: HapticsMode) { viewModelScope.launch { settings.setHapticsMode(m) } }
    /** The engine in use: the one picked, or the best this phone has. */
    val hapticsEngine: StateFlow<HapticsEngine> = settings.hapticsEngine.map { HapticsEngine.resolve(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, HapticsEngine.resolve(null))
    fun setHapticsEngine(e: HapticsEngine) { viewModelScope.launch { settings.setHapticsEngine(e) } }
    /** Bass mode's Definition for the engine in use. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val hapticsDefinition: StateFlow<Float> = hapticsEngine.flatMapLatest { settings.hapticsDefinition(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, HapticAnalyzer.DEFAULT_DEFINITION)
    fun setHapticsDefinition(v: Float) { viewModelScope.launch { settings.setHapticsDefinition(hapticsEngine.value, v) } }
    val hapticsDelays: StateFlow<Map<String, Int>> = settings.hapticsDelays.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    fun setHapticsDelay(output: String, ms: Int) { viewModelScope.launch { settings.setHapticsDelay(output, ms) } }

    fun triggerScan(fullScan: Boolean) { viewModelScope.launch { navidrome.triggerServerScan(fullScan) } }
    fun createRadioStation(name: String, url: String, homepage: String?) {
        viewModelScope.launch { navidrome.createRadioStation(name, url, homepage) }
    }
}

sealed interface BackupStatus {
    data object Idle : BackupStatus
    data class Working(val text: String) : BackupStatus
    data class Done(val text: String) : BackupStatus
}
