@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.mrgnstr.harmony.feature.settings

import androidx.compose.foundation.layout.Column
import com.mrgnstr.harmony.core.designsystem.components.PageScaffold
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mrgnstr.harmony.core.model.ReplayGainMode
import com.mrgnstr.harmony.core.playback.haptics.HapticsEngine
import com.mrgnstr.harmony.core.playback.haptics.HapticsMode
import com.mrgnstr.harmony.core.playback.haptics.currentHapticsOutput
import com.mrgnstr.harmony.core.playback.haptics.hapticsOutputFlow
import com.mrgnstr.harmony.core.playback.haptics.hapticsSupported
import kotlin.math.roundToInt

@Composable
internal fun PlaybackSettings(viewModel: SettingsViewModel, onOpen: (SettingsPage) -> Unit, onBack: () -> Unit) {
    val rgMode by viewModel.replayGainMode.collectAsStateWithLifecycle()
    val rgPreamp by viewModel.replayGainPreampDb.collectAsStateWithLifecycle()
    val haptics by viewModel.haptics.collectAsStateWithLifecycle()
    val showHaptics by viewModel.showHaptics.collectAsStateWithLifecycle()
    val hapticsMode by viewModel.hapticsMode.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val canVibrate = remember { hapticsSupported(context) }

    PageScaffold(title = SettingsPage.Playback.title, onBack = onBack) {
        settingsGroup("volume", "Volume") {
            row {
                DropdownSettingRow(
                    title = "ReplayGain Normalisation",
                    subtitle = rgMode.label,
                    options = ReplayGainMode.entries,
                    selected = rgMode,
                    optionLabel = { it.label },
                    onSelect = viewModel::setReplayGainMode,
                )
            }
            if (rgMode != ReplayGainMode.Off) row {
                SliderSettingRow(
                    title = "Preamp",
                    value = rgPreamp,
                    valueRange = -12f..12f,
                    step = 1f,
                    label = { "${if (it >= 0) "+" else "−"}${kotlin.math.abs(it.roundToInt())} dB" },
                    onCommit = viewModel::setReplayGainPreamp,
                    resetTo = 0f,
                )
            }
        }
        if (canVibrate) {
            settingsGroup("vibration") {
                row {
                    ActionSettingRow(
                        title = SettingsPage.Vibration.title,
                        subtitle = when {
                            !showHaptics -> "Off · the Haptics button is hidden"
                            haptics -> "On · following the ${if (hapticsMode == HapticsMode.Beat) "beat" else "bass"}"
                            else -> "Off"
                        },
                        onClick = { onOpen(SettingsPage.Vibration) },
                        chevron = true,
                    )
                }
            }
        }
    }
}

/** The haptics button's long-press sheet as a page: on/off, the engine, what it follows, how hard, and the delay per output. */
@Composable
internal fun VibrationSettings(viewModel: SettingsViewModel, onBack: () -> Unit) {
    val on by viewModel.haptics.collectAsStateWithLifecycle()
    val shown by viewModel.showHaptics.collectAsStateWithLifecycle()
    val mode by viewModel.hapticsMode.collectAsStateWithLifecycle()
    val engine by viewModel.hapticsEngine.collectAsStateWithLifecycle()
    val intensity by viewModel.hapticsIntensity.collectAsStateWithLifecycle()
    val definition by viewModel.hapticsDefinition.collectAsStateWithLifecycle()
    val delays by viewModel.hapticsDelays.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val output by remember(context) { hapticsOutputFlow(context) }.collectAsStateWithLifecycle(currentHapticsOutput(context))
    val available = remember { HapticsEngine.entries.associateWith { it.available() } }
    val usingSystem = engine == HapticsEngine.System

    PageScaffold(title = SettingsPage.Vibration.title, onBack = onBack) {
        settingsGroup("switch") {
            // Vibration only plays while the button is shown (so it cannot stay on unseen): showing it is the way in from here.
            if (!shown) row {
                SwitchSettingRow(
                    title = "Haptics Button in Now Playing",
                    subtitle = "Music vibration is turned on and off with this button",
                    checked = false,
                    onCheckedChange = viewModel::setShowHaptics,
                )
            }
            row {
                SwitchSettingRow(
                    title = "Music Vibration",
                    subtitle = "Feel the music through the phone's vibration motor",
                    checked = on && shown,
                    onCheckedChange = viewModel::setHaptics,
                    enabled = shown,
                )
            }
        }
        settingsGroup("engine", "Engine") {
            row {
                Column(Modifier.padding(16.dp)) {
                    Choice(HapticsEngine.entries, engine, viewModel::setHapticsEngine, enabled = { available[it] == true }) {
                        when (it) {
                            HapticsEngine.System -> "Android"
                            HapticsEngine.RichTap -> "RichTap"
                            HapticsEngine.App -> "Amplitude"
                        }
                    }
                    Text(
                        when (engine) {
                            HapticsEngine.System ->
                                "Android's HapticGenerator turns the audio itself into vibration, in step with the speaker (not over Bluetooth). Its strength follows the system's media vibration setting."
                            HapticsEngine.RichTap ->
                                "The app follows the beat and the bass, and RichTap plays them with the motor's frequency following the bass notes."
                            HapticsEngine.App ->
                                "The app follows the beat and the bass and plays them as vibration strength alone."
                        } + buildString {
                            if (available[HapticsEngine.System] != true) append(" This phone has no audio-coupled haptics for the Android engine.")
                            if (available[HapticsEngine.RichTap] != true) append(" It has no RichTap.")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            }
        }
        if (!usingSystem) {
            settingsGroup("feel", "Feel") {
                row {
                    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp)) {
                        Text("Follow", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(bottom = 8.dp))
                        Choice(HapticsMode.entries, mode, viewModel::setHapticsMode) { if (it == HapticsMode.Beat) "Beat" else "Bass" }
                    }
                }
                row {
                    SliderSettingRow(
                        title = "Strength",
                        value = intensity,
                        valueRange = 0.25f..2f,
                        label = { "${(it * 100).roundToInt()}%" },
                        onCommit = viewModel::setHapticsIntensity,
                    )
                }
                // Bass: how much of the rumble comes through, from smooth and dense to only the swells (per engine).
                if (mode == HapticsMode.Bass) row {
                    SliderSettingRow(
                        title = "Definition",
                        value = definition,
                        valueRange = 0f..1f,
                        label = { "${(it * 100).roundToInt()}%" },
                        onCommit = viewModel::setHapticsDefinition,
                        subtitle = "From all the rumble to only the swells",
                    )
                }
                // How late the sound is heard on this output (Bluetooth headphones buffer more than they report).
                row {
                    SliderSettingRow(
                        title = if (output.bluetooth) "Delay for ${output.label}" else "Delay",
                        value = (delays[output.key] ?: output.defaultDelayMs).toFloat(),
                        valueRange = 0f..500f,
                        step = 10f,
                        label = { "${it.roundToInt()} ms" },
                        onCommit = { viewModel.setHapticsDelay(output.key, it.roundToInt()) },
                        subtitle = "Set by ear for each pair of headphones; saved for the output playing now",
                    )
                }
            }
        }
    }
}

@Composable
private fun <T> Choice(options: List<T>, selected: T, onSelect: (T) -> Unit, enabled: (T) -> Boolean = { true }, label: (T) -> String) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { i, option ->
            SegmentedButton(
                selected = option == selected, onClick = { onSelect(option) }, enabled = enabled(option),
                shape = SegmentedButtonDefaults.itemShape(i, options.size),
            ) { Text(label(option)) }
        }
    }
}
