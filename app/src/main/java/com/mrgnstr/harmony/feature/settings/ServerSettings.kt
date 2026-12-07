@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.mrgnstr.harmony.feature.settings

import androidx.compose.foundation.layout.Arrangement
import com.mrgnstr.harmony.core.designsystem.components.PageScaffold
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mrgnstr.harmony.core.designsystem.components.NavidromeConnectSheet
import com.mrgnstr.harmony.core.designsystem.icons.SymbolIcon
import com.mrgnstr.harmony.core.designsystem.icons.Symbols

/** Everything that belongs to the connected server: the account, its libraries, what is kept on it and (admins) its upkeep. */
@Composable
internal fun ServerSettings(viewModel: SettingsViewModel, onBack: () -> Unit) {
    val activeAccount by viewModel.activeAccount.collectAsStateWithLifecycle()
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val syncState by viewModel.syncState.collectAsStateWithLifecycle()
    val scanStatus by viewModel.scanStatus.collectAsStateWithLifecycle()
    val musicFolders by viewModel.musicFolders.collectAsStateWithLifecycle()
    var showConnectSheet by remember { mutableStateOf(false) }
    var showQuickConnect by remember { mutableStateOf(false) }
    var showAddRadio by remember { mutableStateOf(false) }
    var showShares by remember { mutableStateOf(false) }
    var showMissing by remember { mutableStateOf(false) }
    var confirmDisconnect by remember { mutableStateOf(false) }

    LaunchedEffect(activeAccount?.id) { if (activeAccount != null) viewModel.navidrome.refreshScanStatus() }
    // Disconnected from here (the last server): nothing left to show.
    val account = activeAccount
    LaunchedEffect(account == null) { if (account == null) onBack() }

    PageScaffold(title = account?.name ?: SettingsPage.Server.title, onBack = onBack) {
        if (account == null) return@PageScaffold
        settingsGroup("account") {
            row {
                SettingsRow(
                    title = account.username,
                    subtitle = account.normalizedBaseUrl + "\n" +
                        listOfNotNull(
                            // The version may carry its own tag in brackets ("0.64.2 (v0.64.2)").
                            account.serverType.replaceFirstChar { it.uppercase() } + account.serverVersion.substringBefore(" (").takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty(),
                            "OpenSubsonic, ${account.extensions.size} extensions".takeIf { account.openSubsonic },
                            "admin".takeIf { account.isAdmin },
                        ).joinToString(" · "),
                    onClick = null,
                )
            }
            row {
                ActionSettingRow(
                    title = if (syncState.syncing) "Syncing…" else "Sync Library",
                    subtitle = if (syncState.failed) "The last sync failed" else "Fetch what changed on the server",
                    onClick = viewModel::syncServerNow,
                    enabled = !syncState.syncing,
                )
            }
            row {
                ActionSettingRow(
                    title = "Approve Quick Connect",
                    subtitle = "Sign in another device with its 6-digit code",
                    onClick = { showQuickConnect = true },
                )
            }
        }

        if (musicFolders.size > 1) {
            settingsGroup("libraries", "Music Libraries") {
                row {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        musicFolders.forEach { folder ->
                            FilterChip(
                                selected = account.selectedMusicFolders.isEmpty() || folder.id in account.selectedMusicFolders,
                                onClick = { viewModel.toggleMusicFolder(folder.id) },
                                label = { Text(folder.name) },
                            )
                        }
                    }
                }
            }
        }

        settingsGroup("content", "On This Server") {
            row {
                ActionSettingRow(
                    title = "Add Internet Radio Station",
                    subtitle = "Save a live stream URL to the server",
                    onClick = { showAddRadio = true },
                )
            }
            row {
                ActionSettingRow(
                    title = "Manage Public Shares",
                    subtitle = "Visit counts, or revoke shared links",
                    onClick = { showShares = true },
                )
            }
        }

        if (account.isAdmin) {
            settingsGroup("admin", "Administration") {
                row {
                    SettingsRow(
                        title = if (scanStatus.scanning) "Scanning…" else "Library Scanner",
                        subtitle = (if (scanStatus.scanning) "${scanStatus.count} files so far" else "Idle, ${scanStatus.count} files indexed") +
                            (scanStatus.error?.takeIf { it.isNotBlank() }?.let { "\n$it" } ?: ""),
                        onClick = null,
                    )
                    }
                row {
                    Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { viewModel.triggerScan(fullScan = false) }, enabled = !scanStatus.scanning, modifier = Modifier.weight(1f)) {
                            Text("Quick Scan")
                        }
                        OutlinedButton(onClick = { viewModel.triggerScan(fullScan = true) }, enabled = !scanStatus.scanning, modifier = Modifier.weight(1f)) {
                            Text("Full Scan")
                        }
                    }
                }
                row {
                    ActionSettingRow(
                        title = "Missing Files",
                        subtitle = "Songs the server can no longer find on disk",
                        onClick = { showMissing = true },
                    )
                }
            }
        }

        settingsGroup("servers", "Servers") {
            accounts.forEach { acc ->
                row {
                    SettingsRow(
                        title = acc.name,
                        subtitle = acc.normalizedBaseUrl.substringAfter("://").trimEnd('/'),
                        onClick = { if (!acc.active) viewModel.switchServer(acc.id) },
                        trailing = {
                            if (acc.active) SymbolIcon(Symbols.Check, "Active", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(end = 12.dp))
                        },
                    )
                }
            }
            row {
                ActionSettingRow(
                    title = "Add Server",
                    subtitle = null,
                    onClick = { showConnectSheet = true },
                )
            }
        }

        settingsGroup("disconnect") {
            row {
                ActionSettingRow(
                    title = "Disconnect",
                    subtitle = "Remove ${account.name} and its songs from this app",
                    onClick = { confirmDisconnect = true },
                    titleColor = MaterialTheme.colorScheme.error,
                )
            }
        }
    }

    if (confirmDisconnect && account != null) {
        // It used to be one tap, with the whole server's index (and playlists, radio, pending changes) gone behind it.
        AlertDialog(
            onDismissRequest = { confirmDisconnect = false },
            title = { Text("Disconnect ${account.name}?") },
            text = { Text("Its songs, playlists and radio stations leave the app. Connecting again brings them back.") },
            confirmButton = {
                TextButton(onClick = { confirmDisconnect = false; viewModel.removeServer(account.id) }) {
                    Text("Disconnect", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDisconnect = false }) { Text("Cancel") } },
        )
    }
    if (showConnectSheet) NavidromeConnectSheet(onDismiss = { showConnectSheet = false })
    if (showQuickConnect) {
        QuickConnectAuthorizeDialog(
            onDismiss = { showQuickConnect = false },
            onAuthorize = { code -> viewModel.navidrome.authorizeQuickConnectCode(code) },
        )
    }
    if (showAddRadio) {
        AddRadioStationDialog(
            onDismiss = { showAddRadio = false },
            onSave = { name, url, home -> showAddRadio = false; viewModel.createRadioStation(name, url, home) },
        )
    }
    if (showShares) ManageSharesSheet(navidrome = viewModel.navidrome, onDismiss = { showShares = false })
    if (showMissing) MissingFilesSheet(navidrome = viewModel.navidrome, onDismiss = { showMissing = false })
}
