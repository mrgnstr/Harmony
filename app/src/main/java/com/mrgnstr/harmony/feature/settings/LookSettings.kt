package com.mrgnstr.harmony.feature.settings

import android.os.Build
import com.mrgnstr.harmony.core.designsystem.components.PageScaffold
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mrgnstr.harmony.core.appicon.AppIcon
import com.mrgnstr.harmony.core.designsystem.LocalWindowLayout
import com.mrgnstr.harmony.core.model.AccentColor
import com.mrgnstr.harmony.core.model.BlurMode
import com.mrgnstr.harmony.core.model.LyricsPriority
import com.mrgnstr.harmony.core.model.TabBarSide
import com.mrgnstr.harmony.core.model.ThemeMode
import com.mrgnstr.harmony.core.playback.haptics.hapticsSupported
import kotlin.math.roundToInt

// Live blur of any kind needs Android 12 (API 31): below it the blur settings do nothing, so they are greyed out.
private val canBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

@Composable
internal fun AppearanceSettings(viewModel: SettingsViewModel, onBack: () -> Unit) {
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val accent by viewModel.accent.collectAsStateWithLifecycle()
    val glassBlur by viewModel.glassBlur.collectAsStateWithLifecycle()
    val coverBlur by viewModel.coverBlur.collectAsStateWithLifecycle()
    val collapseBars by viewModel.collapseBars.collectAsStateWithLifecycle()
    val tabBarSide by viewModel.tabBarSide.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var appIcon by remember { mutableStateOf(AppIcon.current(context)) }
    var showAppIconSheet by remember { mutableStateOf(false) }
    val tablet = LocalWindowLayout.current.isTablet

    PageScaffold(title = SettingsPage.Appearance.title, onBack = onBack) {
        settingsGroup("colour", "Colour") {
            row {
                DropdownSettingRow(
                    title = "Theme",
                    subtitle = themeMode.name,
                    options = ThemeMode.entries,
                    selected = themeMode,
                    optionLabel = { it.name },
                    onSelect = viewModel::setThemeMode,
                )
            }
            row {
                Column {
                    SettingsRow(
                        title = "Accent Colour",
                        subtitle = if (accent == AccentColor.Wallpaper) {
                            if (Build.VERSION.SDK_INT >= 31) "From your wallpaper" else "Default"
                        } else "${accent.displayLabel()}, on pages without a colour of their own",
                        onClick = null,
                    )
                    AccentSwatches(
                        selected = accent,
                        onSelect = viewModel::setAccent,
                        modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp),
                    )
                }
            }
            row {
                ActionSettingRow(
                    title = "App Icon",
                    subtitle = "${appIcon.shape.label}, ${appIcon.color.displayLabel()}",
                    leading = { AppIconImage(appIcon, Modifier.size(40.dp)) },
                    onClick = { showAppIconSheet = true },
                )
            }
        }
        settingsGroup("blur", "Blur") {
            row {
                DropdownSettingRow(
                    title = "Floating Chrome Blur",
                    subtitle = if (canBlur) "${glassBlur.name} · bars, mini player, back animation and lyrics" else "Needs Android 12 or newer",
                    options = BlurMode.entries,
                    selected = glassBlur,
                    optionLabel = { it.name },
                    onSelect = viewModel::setGlassBlur,
                    enabled = canBlur,
                )
            }
            row {
                DropdownSettingRow(
                    title = "Live Cover Blur",
                    subtitle = when {
                        !canBlur -> "Needs Android 12 or newer"
                        // The blur around the Now Playing cover and the artist image is a shader: Android 13.
                        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU -> "${coverBlur.name} · album covers and lyrics only on Android 12"
                        else -> "${coverBlur.name} · Now Playing, artist and album artwork"
                    },
                    options = BlurMode.entries,
                    selected = coverBlur,
                    optionLabel = { it.name },
                    onSelect = viewModel::setCoverBlur,
                    enabled = canBlur,
                )
            }
        }
        settingsGroup("chrome", "Tab Bar & Mini Player") {
            row {
                SwitchSettingRow(
                    title = "Collapse Bars on Scroll",
                    subtitle = "The tab bar and mini player shrink while a page scrolls down",
                    checked = collapseBars,
                    onCheckedChange = viewModel::setCollapseBars,
                )
            }
            // Only tablets choose; phones' bar is locked to their bottom edge.
            if (tablet) row {
                DropdownSettingRow(
                    title = "Tab Bar Position",
                    subtitle = tabBarSide.label,
                    options = TabBarSide.entries,
                    selected = tabBarSide,
                    optionLabel = { it.label },
                    onSelect = viewModel::setTabBarSide,
                )
            }
        }
    }

    if (showAppIconSheet) {
        AppIconSheet(
            current = appIcon,
            accent = accent,
            onApply = { AppIcon.select(context, it); appIcon = it },
            onDismiss = { showAppIconSheet = false },
        )
    }
}

@Composable
internal fun NowPlayingSettings(viewModel: SettingsViewModel, onBack: () -> Unit) {
    val classic by viewModel.classicNowPlaying.collectAsStateWithLifecycle()
    val coverRadius by viewModel.classicCoverRadius.collectAsStateWithLifecycle()
    val flowBackground by viewModel.flowBackground.collectAsStateWithLifecycle()
    val animatedCovers by viewModel.animatedCovers.collectAsStateWithLifecycle()
    val blurIntoCover by viewModel.blurIntoCover.collectAsStateWithLifecycle()
    val alwaysDark by viewModel.alwaysDark.collectAsStateWithLifecycle()
    val showAudioInfo by viewModel.showAudioInfo.collectAsStateWithLifecycle()
    val showNightcore by viewModel.showNightcore.collectAsStateWithLifecycle()
    val showHaptics by viewModel.showHaptics.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val canVibrate = remember { hapticsSupported(context) }
    var allFiles by remember { mutableStateOf(com.mrgnstr.harmony.core.device.AllFilesAccess.granted()) }
    // Back from Android's settings page: look again.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) allFiles = com.mrgnstr.harmony.core.device.AllFilesAccess.granted()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    PageScaffold(title = SettingsPage.NowPlaying.title, onBack = onBack) {
        settingsGroup("style", "Style") {
            row {
                SwitchSettingRow(
                    title = "Classic Now Playing",
                    subtitle = "A smaller cover on a plain surface, coloured from the cover like the album page",
                    checked = classic,
                    onCheckedChange = viewModel::setClassicNowPlaying,
                )
            }
            if (classic) row {
                SliderSettingRow(
                    title = "Cover Corner Radius",
                    value = coverRadius.toFloat(),
                    valueRange = 0f..48f,
                    step = 1f,
                    label = { "${it.roundToInt()} dp" },
                    onCommit = { viewModel.setClassicCoverRadius(it.roundToInt()) },
                )
            }
            row {
                SwitchSettingRow(
                    title = "Animated Covers",
                    subtitle = "Albums with a moving cover, from your Navidrome server or videos in Music/AnimatedCovers, play it here and on the album page",
                    checked = animatedCovers,
                    onCheckedChange = viewModel::setAnimatedCovers,
                )
            }
            // A reinstall resets the permission, and without it the cover videos are silently not found.
            if (animatedCovers && !allFiles) row {
                ActionSettingRow(
                    title = "Allow Access to Cover Videos",
                    subtitle = "Needs all files access to read the videos in Music/AnimatedCovers (and lyrics files beside your songs)",
                    onClick = { com.mrgnstr.harmony.core.device.AllFilesAccess.openSettings(context) },
                    chevron = true,
                )
            }
            // The blur around the cover only exists in the full-screen layout; classic uses its own flat cover.
            if (!classic) row {
                SliderSettingRow(
                    title = "Blur into Cover",
                    value = blurIntoCover.toFloat(),
                    valueRange = 0f..50f,
                    step = 1f,
                    label = { "${it.roundToInt()}%" },
                    onCommit = { viewModel.setBlurIntoCover(it.roundToInt()) },
                    resetTo = 10f,
                    subtitle = "How far the cover's blur reaches into it. 0% turns it off",
                )
            }
            row {
                SwitchSettingRow(
                    title = "Animated Background",
                    subtitle = "The cover's colours flowing behind the lyrics and queue, and behind the whole classic screen, like Apple Music",
                    checked = flowBackground,
                    onCheckedChange = viewModel::setFlowBackground,
                )
            }
            row {
                SwitchSettingRow(
                    title = "Always Dark",
                    subtitle = "Always light controls and a dimmed bottom, even on bright covers",
                    checked = alwaysDark,
                    onCheckedChange = viewModel::setAlwaysDark,
                )
            }
        }
        settingsGroup("buttons", "Buttons") {
            row {
                SwitchSettingRow(
                    title = "Audio Info",
                    subtitle = "The codec and quality pill above the seek bar",
                    checked = showAudioInfo,
                    onCheckedChange = viewModel::setShowAudioInfo,
                )
            }
            row {
                SwitchSettingRow(
                    title = "Nightcore",
                    subtitle = "Plays songs faster with a higher pitch, like a sped-up record. Long-press the button to set the speed",
                    checked = showNightcore,
                    onCheckedChange = viewModel::setShowNightcore,
                )
            }
            if (canVibrate) row {
                SwitchSettingRow(
                    title = "Haptics",
                    subtitle = "Feel the music as vibration. Long-press the button, or see Playback, for the mode and strength",
                    checked = showHaptics,
                    onCheckedChange = viewModel::setShowHaptics,
                )
            }
        }
    }
}

@Composable
internal fun LyricsSettings(viewModel: SettingsViewModel, onBack: () -> Unit) {
    val priority by viewModel.lyricsPriority.collectAsStateWithLifecycle()
    val offset by viewModel.lyricsOffsetMs.collectAsStateWithLifecycle()

    PageScaffold(title = SettingsPage.Lyrics.title, onBack = onBack) {
        settingsGroup("lyrics") {
            row {
                DropdownSettingRow(
                    title = "Lyrics Source",
                    subtitle = priority.description,
                    options = LyricsPriority.entries,
                    selected = priority,
                    optionLabel = { it.label },
                    onSelect = viewModel::setLyricsPriority,
                )
            }
            // Steps of 10 ms (no tick marks: 100 of them would be a dotted line); saved when the finger lets go.
            row {
                SliderSettingRow(
                    title = "Lyrics Timing",
                    value = offset.toFloat(),
                    valueRange = -500f..500f,
                    step = 10f,
                    label = { formatOffset(it.roundToInt()) },
                    onCommit = { viewModel.setLyricsOffsetMs(it.roundToInt()) },
                    resetTo = 0f,
                    subtitle = "Positive shows the lyrics earlier, negative later. One value for every output",
                )
            }
        }
    }
}
