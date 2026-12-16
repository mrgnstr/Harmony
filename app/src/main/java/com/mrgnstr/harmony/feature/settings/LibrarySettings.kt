package com.mrgnstr.harmony.feature.settings

import android.os.Build
import com.mrgnstr.harmony.core.designsystem.components.PageScaffold
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mrgnstr.harmony.BuildConfig
import com.mrgnstr.harmony.core.debug.DebugOptions
import com.mrgnstr.harmony.core.designsystem.LocalVisualTier
import com.mrgnstr.harmony.core.designsystem.icons.Symbols
import com.mrgnstr.harmony.core.model.DownloadQuality
import com.mrgnstr.harmony.core.model.LibrarySourceMode
import com.mrgnstr.harmony.core.model.StreamQuality
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

@Composable
internal fun LibrarySettings(viewModel: SettingsViewModel, onBack: () -> Unit) {
    val account by viewModel.activeAccount.collectAsStateWithLifecycle()
    val filters by viewModel.libraryFilters.collectAsStateWithLifecycle()
    val sourceMode by viewModel.sourceMode.collectAsStateWithLifecycle()
    val lastFmInfo by viewModel.lastFmInfo.collectAsStateWithLifecycle()
    val lastFmApiKey by viewModel.lastFmApiKey.collectAsStateWithLifecycle()
    var showFolders by remember { mutableStateOf(false) }

    PageScaffold(title = SettingsPage.Library.title, onBack = onBack) {
        if (account != null) {
            settingsGroup("source") {
                row {
                    DropdownSettingRow(
                        title = "Library Source",
                        subtitle = sourceMode.label,
                        options = LibrarySourceMode.entries,
                        selected = sourceMode,
                        optionLabel = { it.label },
                        onSelect = viewModel::setSourceMode,
                    )
                }
            }
        }
        // Local library filters (never touch Navidrome songs: LibrarySync only indexes serverId 0).
        settingsGroup("device", "On This Device") {
            row {
                ActionSettingRow(
                    title = "Music Folders",
                    subtitle = if (filters.excludedFolders.isEmpty()) "All folders on this device" else "${filters.excludedFolders.size} excluded",
                    onClick = { showFolders = true },
                )
            }
            // Saved on release: every change re-scans MediaStore.
            row {
                SliderSettingRow(
                    title = "Minimum Song Length",
                    value = (filters.minimumDurationMs / 1000L).toFloat().coerceIn(0f, 300f),
                    valueRange = 0f..300f,
                    step = 5f,
                    label = { if (it.roundToInt() == 0) "Off" else formatMinimumLength(it.roundToInt()) },
                    onCommit = { viewModel.setMinimumDuration(it.roundToInt() * 1000L) },
                    subtitle = "Shorter files (ringtones, voice notes) stay out of the library",
                )
            }
        }
        settingsGroup("tempo", "Tempo & Beats") {
            row { TempoAnalysisCard(viewModel) }
        }
        settingsGroup("backup", "Backup & Transfer") { row { BackupCard(viewModel) } }
        settingsGroup("info", "Artist & Album Info") {
            row {
                SwitchSettingRow(
                    title = "Fetch Info from Last.fm",
                    subtitle = "Biographies and album texts for music on this device. Artist and album names are sent to Last.fm",
                    checked = lastFmInfo,
                    onCheckedChange = viewModel::setLastFmInfo,
                )
            }
            if (lastFmInfo) row {
                val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
                var key by remember(lastFmApiKey) { mutableStateOf(lastFmApiKey) }
                Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedTextField(
                        value = key,
                        onValueChange = { key = it; viewModel.setLastFmApiKey(it) },
                        label = { Text("Last.fm API key") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "Last.fm only answers apps that have a key. A free personal one takes a minute to create.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = { runCatching { uriHandler.openUri("https://www.last.fm/api/account/create") } }) {
                        Text("Create an API key")
                    }
                }
            }
        }
    }

    if (showFolders) {
        LocalFoldersSheet(
            excluded = filters.excludedFolders,
            loadFolders = viewModel::localMusicFolders,
            onToggle = viewModel::setFolderExcluded,
            onDismiss = { showFolders = false },
        )
    }
}

@Composable
internal fun StreamingSettings(viewModel: SettingsViewModel, onBack: () -> Unit) {
    val account by viewModel.activeAccount.collectAsStateWithLifecycle()
    val wifi by viewModel.wifiQuality.collectAsStateWithLifecycle()
    val mobile by viewModel.mobileQuality.collectAsStateWithLifecycle()
    val download by viewModel.downloadQuality.collectAsStateWithLifecycle()
    val formats by viewModel.transcodeFormats.collectAsStateWithLifecycle()
    val allowlistEnabled by viewModel.allowlistEnabled.collectAsStateWithLifecycle()
    val queue by viewModel.downloads.queue.collectAsStateWithLifecycle()
    val scrobble by viewModel.scrobbleToServer.collectAsStateWithLifecycle()
    var showFormats by remember { mutableStateOf(false) }
    var downloadedBytes by remember { mutableLongStateOf(0L) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(queue.done, queue.total) { downloadedBytes = viewModel.downloads.totalDownloadedBytes() }

    PageScaffold(title = SettingsPage.Streaming.title, onBack = onBack) {
        if (account == null) settingsNote("no-server", "These apply to songs from a Navidrome or OpenSubsonic server. Connect one at the top of Settings.")
        settingsGroup("streaming", "Streaming") {
            row {
                DropdownSettingRow(
                    title = "Wi-Fi Quality",
                    subtitle = wifi.label,
                    options = StreamQuality.entries,
                    selected = wifi,
                    optionLabel = { it.label },
                    onSelect = viewModel::setWifiQuality,
                )
            }
            row {
                DropdownSettingRow(
                    title = "Mobile Data Quality",
                    subtitle = mobile.label,
                    options = StreamQuality.entries,
                    selected = mobile,
                    optionLabel = { it.label },
                    onSelect = viewModel::setMobileQuality,
                )
            }
            if (download != DownloadQuality.Original || wifi.maxBitRateKbps > 0 || mobile.maxBitRateKbps > 0) row {
                // Tapping the row picks the formats; the switch on its own side of the divider turns the allowlist off.
                SettingsRow(
                    title = "Transcoding Allowlist",
                    subtitle = if (allowlistEnabled) {
                        formats.takeIf { it.isNotEmpty() }
                            ?.joinToString(", ") { if (it == "dolby atmos") "Dolby Atmos" else it.uppercase() }
                            ?.let { "Converted: $it" }
                            ?: "No formats: everything stays as it is"
                    } else "All songs are converted",
                    onClick = { showFormats = true },
                    trailing = {
                        VerticalDivider(Modifier.height(32.dp))
                        Switch(checked = allowlistEnabled, onCheckedChange = viewModel::setAllowlistEnabled, modifier = Modifier.padding(horizontal = 12.dp))
                    },
                )
            }
        }
        settingsGroup("downloads", "Downloads") {
            row {
                DropdownSettingRow(
                    title = "Download Quality",
                    subtitle = download.label,
                    options = DownloadQuality.entries,
                    selected = download,
                    optionLabel = { it.label },
                    onSelect = viewModel::setDownloadQuality,
                )
            }
            row {
                ActionSettingRow(
                    title = "Clear Offline Downloads",
                    subtitle = if (queue.total > 0) "Downloading ${queue.done + 1} of ${queue.total}" else "${downloadedBytes / (1024 * 1024)} MB used on this device",
                    onClick = { scope.launch { viewModel.downloads.clearAllDownloads(); downloadedBytes = 0L } },
                    enabled = downloadedBytes > 0 && queue.total == 0,
                )
            }
        }
        settingsGroup("listening", "Listening History") {
            row {
                SwitchSettingRow(
                    title = "Scrobble & Report Playback",
                    subtitle = "Updates Now Playing, play counts, Last.fm and ListenBrainz on the server",
                    checked = scrobble,
                    onCheckedChange = viewModel::setScrobbleToServer,
                )
            }
        }
    }

    if (showFormats) {
        TranscodeFormatsDialog(
            scan = viewModel.downloads,
            selected = formats,
            onChange = viewModel::setTranscodeFormats,
            onDismiss = { showFormats = false },
        )
    }
}

@Composable
internal fun AboutSettings(onBack: () -> Unit) {
    val tier = LocalVisualTier.current
    PageScaffold(title = SettingsPage.About.title, onBack = onBack) {
        settingsGroup("app") {
            row {
                SettingsRow(
                    title = "Harmony",
                    subtitle = "Version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})" +
                        if (BuildConfig.DEBUG) " · debug build" else if (DebugOptions.enabled) " · with debug options" else "",
                    onClick = null,
                )
            }
            row {
                SettingsRow(
                    title = "This Device",
                    subtitle = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n" +
                        "Effects tier: ${tier.name.lowercase()}",
                    onClick = null,
                )
            }
        }
    }
}

@Composable
internal fun DebugSettings(onOpenGallery: () -> Unit, onBack: () -> Unit) {
    PageScaffold(title = SettingsPage.Debug.title, onBack = onBack) {
        settingsGroup("gallery") {
            row {
                ActionSettingRow(
                    title = "Design Gallery",
                    subtitle = "Colour engine, motion and components (M2)",
                    onClick = onOpenGallery,
                    chevron = true,
                )
            }
            row {
                SwitchSettingRow(
                    title = "Switches over the cover",
                    subtitle = "Now Playing; swipe sideways on the cover to hide or show them",
                    checked = DebugOptions.overlayVisible,
                    onCheckedChange = { DebugOptions.overlayVisible = it },
                )
            }
        }
        settingsGroup("flags", "Switches") {
            DebugOptions.all.forEach { flag ->
                row {
                    SwitchSettingRow(
                        title = flag.label,
                        subtitle = null,
                        checked = flag.on,
                        onCheckedChange = { flag.on = it },
                    )
                }
            }
        }
    }
}

/** Export everything made in the app to one file, or restore from one (a new phone, a reinstall). */
@Composable
private fun BackupCard(viewModel: SettingsViewModel) {
    val status by viewModel.backupStatus.collectAsStateWithLifecycle()
    var confirmImport by remember { mutableStateOf<android.net.Uri?>(null) }
    val export = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri -> if (uri != null) viewModel.exportBackup(uri) }
    val import = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri -> if (uri != null) confirmImport = uri }
    val busy = status is BackupStatus.Working
    Column {
        ActionSettingRow(
            title = "Export Backup",
            subtitle = "Favourites, playlists, play counts, tempo and beat maps, artist images and settings. Not logins or downloads",
            enabled = !busy,
            onClick = {
                val stamp = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
                export.launch("harmony-$stamp.harmonybackup")
            },
        )
        ActionSettingRow(
            title = "Restore Backup",
            subtitle = "Adds to what is here. Do it after the library has finished scanning",
            enabled = !busy,
            onClick = { import.launch(arrayOf("*/*")) },
        )
        when (val s = status) {
            is BackupStatus.Working -> Text(s.text, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
            is BackupStatus.Done -> Text(s.text, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            BackupStatus.Idle -> {}
        }
    }
    confirmImport?.let { uri ->
        AlertDialog(
            onDismissRequest = { confirmImport = null },
            title = { Text("Restore this backup?") },
            text = { Text("Favourites, playlists, play counts and tempo maps are added to yours. Your settings are replaced by the backup's.") },
            confirmButton = { TextButton(onClick = { confirmImport = null; viewModel.importBackup(uri) }) { Text("Restore") } },
            dismissButton = { TextButton(onClick = { confirmImport = null }) { Text("Cancel") } },
        )
    }
}
