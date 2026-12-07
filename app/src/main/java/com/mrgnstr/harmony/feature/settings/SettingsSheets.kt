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
import com.mrgnstr.harmony.core.tempo.TempoIndexService
import com.mrgnstr.harmony.core.tempo.TempoIndexer
import com.mrgnstr.harmony.core.tempo.TempoRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** "Wallpaper" means nothing below API 31, where there are no wallpaper colours: the fixed palette is just the default. */
internal fun AccentColor.displayLabel() =
    if (this == AccentColor.Wallpaper && Build.VERSION.SDK_INT < 31) "Default" else label

/** The colour that stands for an accent in a swatch. */
@Composable
internal fun AccentColor.swatch(): Color = when {
    seed != null -> Color(seed!!)
    Build.VERSION.SDK_INT >= 31 -> colorResource(android.R.color.system_accent1_500)
    else -> FallbackSeed
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AccentSwatches(selected: AccentColor, onSelect: (AccentColor) -> Unit, modifier: Modifier = Modifier) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier,
    ) {
        AccentColor.entries.forEach { accent ->
            val on = accent == selected
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(accent.swatch())
                    .selectable(selected = on, role = Role.RadioButton) { onSelect(accent) }
                    .semantics { contentDescription = accent.displayLabel() },
            ) {
                when {
                    on -> SymbolIcon(Symbols.Check, null, tint = Color.White)
                    // The wallpaper swatch has no colour of its own to be told by.
                    accent == AccentColor.Wallpaper -> SymbolIcon(Symbols.Palette, null, tint = Color.White)
                }
            }
        }
    }
}

/** A launcher icon as the system draws it (adaptive mask; wallpaper colours for the wallpaper variant). */
@Composable
internal fun AppIconImage(icon: AppIcon, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val bitmap = remember(icon) {
        icon.resource(context).takeIf { it != 0 }
            ?.let { ContextCompat.getDrawable(context, it) }?.toBitmap(192, 192)?.asImageBitmap()
    }
    if (bitmap != null) Image(bitmap, contentDescription = null, modifier = modifier)
}

/** Shape and colour are chosen first and applied together: switching the launcher icon restarts the app. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AppIconSheet(
    current: AppIcon,
    accent: AccentColor,
    onApply: (AppIcon) -> Unit,
    onDismiss: () -> Unit,
) {
    var picked by remember { mutableStateOf(current) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            Text("App Icon", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                maxItemsInEachRow = 5,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            ) {
                AppIconShape.entries.forEach { shape ->
                    val on = shape == picked.shape
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = if (on) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                        contentColor = if (on) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.clip(RoundedCornerShape(20.dp)).clickable { picked = picked.copy(shape = shape) },
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.width(68.dp).padding(vertical = 8.dp),
                        ) {
                            AppIconImage(AppIcon(shape, picked.color), Modifier.size(52.dp))
                            Text(
                                shape.label,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                    }
                }
            }
            Text(
                "Colour",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(horizontal = 8.dp).padding(top = 16.dp, bottom = 8.dp),
            )
            AccentSwatches(
                selected = picked.color,
                onSelect = { picked = picked.copy(color = it) },
                modifier = Modifier.padding(horizontal = 8.dp),
            )
            if (accent != AccentColor.Wallpaper && picked.color != accent) {
                TextButton(onClick = { picked = picked.copy(color = accent) }, modifier = Modifier.padding(top = 4.dp)) {
                    Text("Match the accent colour (${accent.label})")
                }
            }
            Text(
                "The app restarts to change its icon. Your launcher may take a moment to show it, and may move it on the home screen.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp).padding(top = 12.dp, bottom = 12.dp),
            )
            Button(
                onClick = { onApply(picked) },
                enabled = picked != current,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            ) { Text("Apply") }
        }
    }
}

/**
 * The library's tempo analysis: how much of it is done, and the button that runs the rest in the background (TempoIndexService,
 * with its own notification), asking for the notification permission first where it isn't granted yet.
 */
@Composable
internal fun TempoAnalysisCard(viewModel: SettingsViewModel) {
    val coverage by viewModel.tempoCoverage.collectAsStateWithLifecycle()
    val state by viewModel.tempoIndexer.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val start = { TempoIndexService.start(context) }
    val askThenStart = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { start() }
    Column(Modifier.padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Analyse Library", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (state.running) {
                        if (state.total == 0) "Finding songs…" else "${state.done} of ${state.total}" + (state.current?.let { " · $it" } ?: "")
                    } else {
                        "${coverage.analysed} of ${coverage.total} songs analysed"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(12.dp))
            if (state.running) {
                OutlinedButton(onClick = { TempoIndexService.stop(context) }) { Text("Stop") }
            } else {
                FilledTonalButton(
                    enabled = coverage.analysed < coverage.total,
                    onClick = {
                        if (Build.VERSION.SDK_INT >= 33 &&
                            ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
                        ) askThenStart.launch(android.Manifest.permission.POST_NOTIFICATIONS) else start()
                    },
                ) { Text(if (coverage.analysed > 0 && coverage.analysed < coverage.total) "Continue" else "Start") }
            }
        }
        if (state.running) {
            Spacer(Modifier.height(12.dp))
            if (state.total == 0) LinearProgressIndicator(Modifier.fillMaxWidth())
            else LinearProgressIndicator(progress = { state.done / state.total.toFloat() }, modifier = Modifier.fillMaxWidth())
        }
        Spacer(Modifier.height(12.dp))
        Text(
            state.error?.let { "Stopped: $it. " }.orEmpty() +
                "Songs are analysed as they play, and downloaded ones from their files. This finds the rest in the background " +
                "(you can leave the app); server songs are fetched as small Opus copies, about 2 MB each.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** The formats the server really has (scanned the first time), each with a tick for "convert on download". */
@Composable
internal fun TranscodeFormatsDialog(
    scan: OfflineDownloadManager,
    selected: Set<String>,
    onChange: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val formats by scan.formats.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { scan.scanFormats() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Transcoding Allowlist") },
        text = {
            Column {
                Text(
                    "Songs in a ticked format are converted when streamed or downloaded (see the quality settings); every other format is sent as it is.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (formats == null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 16.dp))
                    Text("Checking the library's formats…", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
                }
                formats?.forEach { (name, count) ->
                    val key = name.lowercase()
                    MediaRow(
                        title = name,
                        subtitle = "$count ${if (count == 1) "song" else "songs"}",
                        onClick = { onChange(if (key in selected) selected - key else selected + key) },
                        trailing = { Checkbox(checked = key in selected, onCheckedChange = { onChange(if (it) selected + key else selected - key) }) },
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

@Composable
internal fun QuickConnectAuthorizeDialog(
    onDismiss: () -> Unit,
    onAuthorize: suspend (String) -> Any,
) {
    var code by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Approve Quick Connect") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Enter the 6-digit code shown on the other device:")
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it.take(10); status = null },
                    label = { Text("6-Digit Code") },
                    singleLine = true,
                )
                status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    scope.launch {
                        runCatching { onAuthorize(code) }
                            .onSuccess { onDismiss() }
                            .onFailure { status = it.message ?: "Invalid code" }
                    }
                },
                enabled = code.isNotBlank(),
            ) { Text("Approve") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun AddRadioStationDialog(
    onDismiss: () -> Unit,
    onSave: (name: String, streamUrl: String, homePageUrl: String?) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var streamUrl by remember { mutableStateOf("") }
    var homepage by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New Internet Radio Station") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Station Name") }, singleLine = true)
                OutlinedTextField(value = streamUrl, onValueChange = { streamUrl = it }, label = { Text("Stream URL (http/https)") }, singleLine = true)
                OutlinedTextField(value = homepage, onValueChange = { homepage = it }, label = { Text("Homepage URL (optional)") }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(name.trim(), streamUrl.trim(), homepage.trim().takeIf { it.isNotEmpty() }) },
                enabled = name.isNotBlank() && streamUrl.isNotBlank(),
            ) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun ManageSharesSheet(
    navidrome: NavidromeRepository,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var shares by remember { mutableStateOf<List<ShareLink>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        shares = navidrome.getShares()
        loaded = true
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Public Shares", style = MaterialTheme.typography.titleLargeEmphasized)
            if (loaded && shares.isEmpty()) {
                Text("No active public shares.", Modifier.padding(vertical = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = 400.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(shares, key = { it.id }) { share ->
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(share.description.ifBlank { share.id }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${share.visitCount} visits · ${share.url}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                IconButton(
                                    onClick = {
                                        val send = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_TEXT, share.url)
                                        }
                                        context.startActivity(Intent.createChooser(send, "Share link"))
                                    },
                                ) {
                                    SymbolIcon(Symbols.Share, "Share URL")
                                }
                                IconButton(
                                    onClick = {
                                        scope.launch {
                                            navidrome.deleteShare(share.id)
                                            shares = shares.filterNot { it.id == share.id }
                                        }
                                    },
                                ) {
                                    SymbolIcon(Symbols.Delete, "Delete share")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun MissingFilesSheet(
    navidrome: NavidromeRepository,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var missing by remember { mutableStateOf<List<MissingFileItem>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        missing = navidrome.getMissingFiles()
        loaded = true
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Missing Files (${missing.size})", style = MaterialTheme.typography.titleLargeEmphasized)
                if (missing.isNotEmpty()) {
                    FilledTonalButton(
                        onClick = {
                            scope.launch {
                                if (navidrome.purgeMissingFiles()) missing = emptyList()
                            }
                        },
                    ) {
                        Text("Purge All")
                    }
                }
            }
            if (loaded && missing.isEmpty()) {
                Text("No missing files on the server.", Modifier.padding(vertical = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = 400.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(missing, key = { it.id }) { item ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Text("${item.artist} - ${item.title}", style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(item.path, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun formatMinimumLength(seconds: Int): String =
    if (seconds < 60) "$seconds s" else "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')} min"

/** Every folder MediaStore has music in (plus excluded ones that have since gone), each with a switch. */
@Composable
internal fun LocalFoldersSheet(
    excluded: Set<String>,
    loadFolders: suspend () -> List<String>,
    onToggle: (String, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var found by remember { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(Unit) { found = loadFolders() }
    var query by remember { mutableStateOf("") }
    val folders = found?.let { all ->
        (all + excluded).distinct().sorted().filter { query.isBlank() || it.removePrefix("/storage/emulated/0/").contains(query.trim(), ignoreCase = true) }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Music Folders", style = MaterialTheme.typography.titleLargeEmphasized)
            Text(
                "Turn off folders to hide their songs from the local library. Files are never deleted.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search folders") },
                leadingIcon = { SymbolIcon(Symbols.Search, null) },
                singleLine = true,
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            when {
                folders == null -> Text("Loading…", Modifier.padding(vertical = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                folders.isEmpty() -> Text(if (query.isBlank()) "No music folders found." else "No folders match.", Modifier.padding(vertical = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
                    items(folders, key = { it }) { path ->
                        val enabled = path !in excluded
                        MediaRow(
                            title = path.substringAfterLast('/'),
                            subtitle = path.removePrefix("/storage/emulated/0/").removePrefix("/sdcard/"),
                            onClick = { onToggle(path, enabled) },
                            trailing = { Switch(checked = enabled, onCheckedChange = { onToggle(path, enabled) }, modifier = Modifier.padding(end = 12.dp)) },
                        )
                    }
                }
            }
        }
    }
}
