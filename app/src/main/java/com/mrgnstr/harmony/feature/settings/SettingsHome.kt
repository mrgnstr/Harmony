@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.mrgnstr.harmony.feature.settings

import android.text.format.DateUtils
import com.mrgnstr.harmony.core.designsystem.components.PageScaffold
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mrgnstr.harmony.BuildConfig
import com.mrgnstr.harmony.core.data.SyncState
import com.mrgnstr.harmony.core.debug.DebugOptions
import com.mrgnstr.harmony.core.designsystem.components.NavidromeConnectSheet
import com.mrgnstr.harmony.core.designsystem.icons.SymbolIcon
import com.mrgnstr.harmony.core.designsystem.icons.Symbols
import com.mrgnstr.harmony.core.model.AccentColor
import com.mrgnstr.harmony.core.model.ReplayGainMode
import com.mrgnstr.harmony.core.model.ServerAccount
import com.mrgnstr.harmony.core.playback.haptics.hapticsSupported

/** The top page: the server card, then the categories in groups, like Android's own settings. */
@Composable
internal fun SettingsHome(viewModel: SettingsViewModel, onOpen: (SettingsPage) -> Unit, onBack: () -> Unit) {
    val account by viewModel.activeAccount.collectAsStateWithLifecycle()
    val syncState by viewModel.syncState.collectAsStateWithLifecycle()
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val accent by viewModel.accent.collectAsStateWithLifecycle()
    val classic by viewModel.classicNowPlaying.collectAsStateWithLifecycle()
    val flowBackground by viewModel.flowBackground.collectAsStateWithLifecycle()
    val lyricsPriority by viewModel.lyricsPriority.collectAsStateWithLifecycle()
    val lyricsOffset by viewModel.lyricsOffsetMs.collectAsStateWithLifecycle()
    val rgMode by viewModel.replayGainMode.collectAsStateWithLifecycle()
    val haptics by viewModel.haptics.collectAsStateWithLifecycle()
    val showHaptics by viewModel.showHaptics.collectAsStateWithLifecycle()
    val filters by viewModel.libraryFilters.collectAsStateWithLifecycle()
    val sourceMode by viewModel.sourceMode.collectAsStateWithLifecycle()
    val wifi by viewModel.wifiQuality.collectAsStateWithLifecycle()
    val mobile by viewModel.mobileQuality.collectAsStateWithLifecycle()
    var showConnectSheet by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val canVibrate = remember { hapticsSupported(context) }

    PageScaffold(title = SettingsPage.Home.title, onBack = onBack) {
        item(key = "server") {
            ServerCard(account, syncState, onOpen = { onOpen(SettingsPage.Server) }, onConnect = { showConnectSheet = true })
        }
        settingsGroup("looks") {
            row {
                CategoryRow(
                    Symbols.Palette, IconTone.Primary, SettingsPage.Appearance.title,
                    "${themeMode.name} theme · " + if (accent == AccentColor.Wallpaper) "wallpaper colours" else "${accent.label.lowercase()} accent",
                ) { onOpen(SettingsPage.Appearance) }
            }
            row {
                CategoryRow(
                    Symbols.PlayCircle, IconTone.Secondary, SettingsPage.NowPlaying.title,
                    listOfNotNull(if (classic) "Classic" else "Full cover", "animated".takeIf { flowBackground }).joinToString(" · "),
                ) { onOpen(SettingsPage.NowPlaying) }
            }
            row {
                CategoryRow(
                    Symbols.Lyrics, IconTone.Tertiary, SettingsPage.Lyrics.title,
                    lyricsPriority.label + if (lyricsOffset != 0) " · ${formatOffset(lyricsOffset)}" else "",
                ) { onOpen(SettingsPage.Lyrics) }
            }
        }
        settingsGroup("music") {
            row {
                CategoryRow(
                    Symbols.GraphicEq, IconTone.Primary, SettingsPage.Playback.title,
                    listOfNotNull(
                        if (rgMode == ReplayGainMode.Off) "No normalisation" else "ReplayGain: ${rgMode.label}",
                        "music vibration on".takeIf { canVibrate && haptics && showHaptics },
                    ).joinToString(" · "),
                ) { onOpen(SettingsPage.Playback) }
            }
            row {
                CategoryRow(
                    Symbols.Library, IconTone.Secondary, SettingsPage.Library.title,
                    listOfNotNull(
                        sourceMode.label.takeIf { account != null },
                        if (filters.excludedFolders.isEmpty()) "All folders" else "${filters.excludedFolders.size} folders excluded",
                    ).joinToString(" · "),
                ) { onOpen(SettingsPage.Library) }
            }
            row {
                CategoryRow(
                    Symbols.CloudDownload, IconTone.Tertiary, SettingsPage.Streaming.title,
                    if (account == null) "Needs a server" else "Wi-Fi: ${wifi.label.substringBefore(" (")} · Mobile: ${mobile.label.substringBefore(" (")}",
                ) { onOpen(SettingsPage.Streaming) }
            }
        }
        settingsGroup("app") {
            row {
                CategoryRow(Symbols.Info, IconTone.Secondary, SettingsPage.About.title, "Version ${BuildConfig.VERSION_NAME}") { onOpen(SettingsPage.About) }
            }
            if (DebugOptions.enabled) row {
                CategoryRow(Symbols.BugReport, IconTone.Tertiary, SettingsPage.Debug.title, "Design gallery and switches") { onOpen(SettingsPage.Debug) }
            }
        }
    }

    if (showConnectSheet) NavidromeConnectSheet(onDismiss = { showConnectSheet = false })
}

/**
 * The server at the top of Settings: which one, as whom, and how its library sync stands; it opens the server's page. Without
 * one, an invitation to connect.
 */
@Composable
private fun ServerCard(account: ServerAccount?, sync: SyncState, onOpen: () -> Unit, onConnect: () -> Unit) {
    val shape = RoundedCornerShape(28.dp)
    if (account == null) {
        Surface(
            shape = shape,
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 20.dp),
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ServerBadge(connected = false)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Not connected", style = MaterialTheme.typography.titleLargeEmphasized)
                        Text(
                            "Connect a Navidrome or OpenSubsonic server to stream your music and sync your libraries.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Button(onClick = onConnect, modifier = Modifier.fillMaxWidth()) {
                    SymbolIcon(Symbols.Cloud, null, size = 18.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("Connect to Navidrome")
                }
            }
        }
        return
    }
    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 20.dp).clip(shape).clickable(onClick = onOpen),
    ) {
        Row(Modifier.padding(start = 20.dp, end = 12.dp, top = 20.dp, bottom = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            ServerBadge(connected = true)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(account.name, style = MaterialTheme.typography.titleLargeEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${account.username} · ${account.normalizedBaseUrl.substringAfter("://").trimEnd('/')}",
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    when {
                        sync.syncing -> "Syncing library…"
                        sync.failed -> "Last sync failed"
                        account.lastSyncMs > System.currentTimeMillis() - DateUtils.MINUTE_IN_MILLIS -> "Synced just now"
                        account.lastSyncMs > 0 -> "Synced " + DateUtils.getRelativeTimeSpanString(account.lastSyncMs, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
                            .toString().replaceFirstChar { it.lowercase() }
                        else -> "Not synced yet"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            SymbolIcon(Symbols.ChevronRight, null)
        }
    }
}

@Composable
private fun ServerBadge(connected: Boolean) {
    val container = if (connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest
    val content = if (connected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
    Box(Modifier.size(56.dp).clip(CircleShape).background(container), contentAlignment = Alignment.Center) {
        SymbolIcon(if (connected) Symbols.Dns else Symbols.CloudOff, null, tint = content, size = 28.dp, fill = 1f)
    }
}

internal fun formatOffset(ms: Int): String = if (ms > 0) "+$ms ms" else if (ms < 0) "−${-ms} ms" else "0 ms"
