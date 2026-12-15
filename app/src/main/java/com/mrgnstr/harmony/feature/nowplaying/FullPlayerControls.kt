package com.mrgnstr.harmony.feature.nowplaying

import androidx.compose.foundation.basicMarquee
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DropdownMenuItem
import com.mrgnstr.harmony.core.designsystem.motion.rememberTapInteractionSource
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import kotlinx.coroutines.launch
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.runtime.withFrameNanos
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import com.mrgnstr.harmony.core.model.FormatTag
import com.mrgnstr.harmony.core.designsystem.components.FormatGlyph
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mrgnstr.harmony.core.designsystem.icons.AnimatedSymbolIcon
import com.mrgnstr.harmony.core.designsystem.icons.SymbolIcon
import com.mrgnstr.harmony.core.designsystem.icons.Symbols
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt
import com.mrgnstr.harmony.core.playback.NightcoreSpeed
import com.mrgnstr.harmony.core.playback.PlaybackProgress
import com.mrgnstr.harmony.core.playback.PlaybackSnapshot
import com.mrgnstr.harmony.core.playback.QueueState
import com.mrgnstr.harmony.core.playback.RepeatMode


/** The controls' own height, title row to the shuffle/repeat row (what is between them is spread evenly); the cover is centred above it. */
internal val FullControlsHeight = 360.dp
/** The row of the codec pill above the seek bar (the pill and the gap under it): the controls are this much shorter without the pill. */
private val AudioInfoRowHeight = 30.dp
/** How far the codec pill is moved (up, negative) from its row's place, so its gap to the title row equals its gap to the seek bar. */
private val PillCentringShift = (-11).dp
/** How far above the pill's row the controls' fading layer reaches, for the pill's shift (and a little more). */
private val PillRoom = 16.dp

/** The controls' height; with the audio info off the row is gone, and the title, cover and everything above move down to fill it. */
internal fun fullControlsHeight(showAudioInfo: Boolean) = if (showAudioInfo) FullControlsHeight else FullControlsHeight - AudioInfoRowHeight

/** Space under the controls, above the navigation bar. */
internal val FullControlsBottomGap = 24.dp

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun FullPlayerControls(
    snap: PlaybackSnapshot,
    progress: PlaybackProgress,
    queue: QueueState,
    favourite: Boolean,
    vm: NowPlayingViewModel,
    panel: PanelState,
    modifier: Modifier = Modifier,
) {
    // The controls' own box: the pill row's place is taken against it (see [PanelState.pillRowCentreY]).
    var box by remember { mutableStateOf<androidx.compose.ui.layout.LayoutCoordinates?>(null) }
    Column(modifier.onGloballyPositioned { box = it; panel.controlsBox = it }.fillMaxWidth().padding(horizontal = 24.dp), verticalArrangement = Arrangement.SpaceBetween) {
        val c = LocalCoverColors.current
        var showQueue by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        val lyrics by vm.lyrics.collectAsStateWithLifecycle()
        // In a panel the title row lives in the panel's header, and the rows from the seek bar down fade away after a while.
        val controlsShown = remember(panel) { derivedStateOf { panel.controlsHidden.value < 0.98f } }
        val away = with(androidx.compose.ui.platform.LocalDensity.current) { 48.dp.toPx() }
        val hide = Modifier
            .graphicsLayer {
                val h = panel.controlsHidden.value
                alpha = 1f - h
                translationY = h * away
            }
            .placedWhen(controlsShown)

        // The title block is drawn by the sheet ([PlayingTitle]), which slides it into the panels' header; this keeps its room.
        Spacer(Modifier.height(TitleRowHeight))

        // The pill sits above its row's top (see [PillCentringShift]), and a layer with an alpha below 1 cuts what lies outside its bounds:
        // the top of the pill was cut off as the controls went. So the layer reaches up [PillRoom] past the row: the room is added inside it
        // and taken off again outside, which leaves everything where it was.
        val room = with(androidx.compose.ui.platform.LocalDensity.current) { PillRoom.roundToPx() }
        Column(
            Modifier
                .layout { m, c -> val placed = m.measure(c); layout(placed.width, placed.height - room) { placed.place(0, -room) } }
                .then(hide)
                .padding(top = PillRoom),
        ) {
            val format by vm.format.collectAsStateWithLifecycle()
            val showAudioInfo by vm.showAudioInfo.collectAsStateWithLifecycle()
            val hasLyricsOptions = lyrics?.hasTranslations == true || lyrics?.hasPronunciations == true
            // Without the pill the row has no height, except as far as a lyrics panel needs it for its translation button.
            val rowModifier = if (showAudioInfo) Modifier.padding(bottom = 4.dp) else Modifier.layout { m, c ->
                val p = m.measure(c)
                // In a panel the row holds the heart (and the translation button), so it keeps their height.
                val h = (maxOf(p.height, 40.dp.roundToPx()) * panel.q()).roundToInt()
                layout(p.width, h) { p.place(0, 0) }
            }
            // The row's 4 dp gap puts the pill close under the seek bar's handle but ~30 dp from the title, so it is moved up to sit
            // evenly between the two (an offset: the layout, and with it the controls' spread, stays as it was).
            Box(
                Modifier.fillMaxWidth().offset(y = if (showAudioInfo) PillCentringShift else 0.dp).then(rowModifier)
                    .onGloballyPositioned { row ->
                        // Against the controls' box, not the screen: the heart is drawn in another layer that rides the sheet like this one, so a
                        // screen position (which already has the ride in it) would be moved by it a second time.
                        val b = box
                        if (b != null && b.isAttached && row.isAttached) panel.pillRowCentreY = b.localPositionOf(row, androidx.compose.ui.geometry.Offset(0f, row.size.height / 2f)).y
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (showAudioInfo) format?.let { FormatPill(it, panel) }
                // Translations and pronunciations: only over lyrics that have them.
                if (hasLyricsOptions) {
                    LyricsOptions(
                        lyrics?.hasTranslations == true, lyrics?.hasPronunciations == true, panel,
                        Modifier
                            .align(Alignment.CenterStart)
                            .graphicsLayer { alpha = panel.q() }
                            .placedWhen(remember(panel) { derivedStateOf { panel.q() > 0.5f } }),
                    )
                }
            }
            val tempo by vm.tempo.collectAsStateWithLifecycle()
            Box(Modifier.onGloballyPositioned { panel.controlsTop = panel.layerRect(it)?.top ?: it.positionInRoot().y }) { SeekBar(progress, tempo, snap.isPlaying, vm::seekTo) }
        }

        // Transport
        val prevKick = rememberSkipKick(next = false)
        val nextKick = rememberSkipKick(next = true)
        // As in the album's ButtonGroup, a pressed skip button widens by ButtonGroupDefaults.ExpandedRatio with the fast spatial spring, but
        // outwards only: Play is a circle, so it neither widens nor moves (the group's fixed-size children would not widen at all).
        val prevInteraction = rememberTapInteractionSource()
        val nextInteraction = rememberTapInteractionSource()
        val prevPressed by prevInteraction.collectIsPressedAsState()
        val nextPressed by nextInteraction.collectIsPressedAsState()
        val skipMotion = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
        val prevGrow by animateFloatAsState(if (prevPressed) 1f else 0f, skipMotion, label = "prev-width")
        val nextGrow by animateFloatAsState(if (nextPressed) 1f else 0f, skipMotion, label = "next-width")
        Row(hide.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(width = 84.dp, height = 64.dp), contentAlignment = Alignment.CenterEnd) {
                FilledTonalIconButton(
                    onClick = { prevKick.kick(); vm.previous() }, enabled = snap.hasPrevious || progress.positionMs > 3_000, shapes = IconButtonDefaults.shapes(),
                    interactionSource = prevInteraction,
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = c.tonal, contentColor = c.text, disabledContainerColor = c.tonal, disabledContentColor = c.text.copy(alpha = 0.38f),
                    ),
                    modifier = Modifier.requiredSize(width = 84.dp * (1f + ButtonGroupDefaults.ExpandedRatio * prevGrow), height = 64.dp),
                ) { SkipIcon(Symbols.SkipPrevious, "Previous", prevKick, size = 32.dp) }
            }
            // The glyph is cut out of the white button (an offscreen layer lets it clear the container), so the cover shows through.
            PlayButton(snap.isPlaying, vm::togglePlayPause, buffering = snap.isBuffering)
            Box(Modifier.size(width = 84.dp, height = 64.dp), contentAlignment = Alignment.CenterStart) {
                FilledTonalIconButton(
                    onClick = { nextKick.kick(); vm.next() }, enabled = snap.hasNext, shapes = IconButtonDefaults.shapes(),
                    interactionSource = nextInteraction,
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = c.tonal, contentColor = c.text, disabledContainerColor = c.tonal, disabledContentColor = c.text.copy(alpha = 0.38f),
                    ),
                    modifier = Modifier.requiredSize(width = 84.dp * (1f + ButtonGroupDefaults.ExpandedRatio * nextGrow), height = 64.dp),
                ) { SkipIcon(Symbols.SkipNext, "Next", nextKick, size = 32.dp) }
            }
        }

        // Modes & overlays: Lyrics, Queue, Shuffle, Repeat, then the optional Nightcore and Haptics.
        val shuffleFlip = rememberFlourish(bounce = 0.8f)
        val nightcore by vm.nightcore.collectAsStateWithLifecycle()
        val showNightcore by vm.showNightcore.collectAsStateWithLifecycle()
        var showSpeed by remember { mutableStateOf(false) }
        val context = androidx.compose.ui.platform.LocalContext.current
        val hapticsSupported = remember { com.mrgnstr.harmony.core.playback.haptics.hapticsSupported(context) }
        val showHapticsButton = hapticsSupported && vm.showHaptics.collectAsStateWithLifecycle().value
        var showHaptics by remember { mutableStateOf(false) }
        val buttons = 4 + (if (showNightcore) 1 else 0) + (if (showHapticsButton) 1 else 0)
        BoxWithConstraints(hide.fillMaxWidth()) {
            // A row that never squishes its buttons: the gaps give way first (14 dp down to 4), then the buttons drop their
            // 48 dp touch frame and stand at their own 40 dp.
            val gap = ((maxWidth - ModeButtonFrame * buttons) / (buttons - 1)).coerceIn(ModeGapMin, ModeGapMax)
            val compact = ModeButtonFrame * buttons + ModeGapMin * (buttons - 1) > maxWidth
            CompositionLocalProvider(
                androidx.compose.material3.LocalMinimumInteractiveComponentSize provides
                    if (compact) 0.dp else androidx.compose.material3.LocalMinimumInteractiveComponentSize.current,
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap, Alignment.CenterHorizontally)) {
                    val lyricsKick = rememberLyricsKick()
                    ModeToggle(panel.panel == NowPlayingPanel.Lyrics, { lyricsKick.play(); scope.launch { panel.toggle(NowPlayingPanel.Lyrics) } }) { blend, tint ->
                        LyricsIcon(blend, tint, filled = panel.panel == NowPlayingPanel.Lyrics, kick = lyricsKick)
                    }
                    val queueKick = rememberQueueKick()
                    ModeToggle(showQueue, { queueKick.play(); showQueue = true }) { blend, tint ->
                        QueueIcon(blend, tint, queueKick)
                    }
                    ModeToggle(queue.shuffled, { shuffleFlip.play(); vm.toggleShuffle() }) { blend, tint ->
                        // The crossing arrows flip over like a card.
                        SymbolIcon(
                            Symbols.Shuffle, "Shuffle", tint = tint, blendMode = blend, weight = if (queue.shuffled) 600 else 400,
                            modifier = Modifier.graphicsLayer { rotationX = 360f * shuffleFlip.value.value; cameraDistance = 12f * density },
                        )
                    }
                    val repeatKick = rememberRepeatKick()
                    ModeToggle(queue.repeat != RepeatMode.Off, {
                        // Off -> all -> one -> off: the arrows swing round and trade places on the way on, and switching off is quiet.
                        if (queue.repeat != RepeatMode.One) repeatKick.play()
                        vm.cycleRepeat()
                    }) { blend, tint ->
                        RepeatIcon(blend, tint, weight = if (queue.repeat != RepeatMode.Off) 600 else 400, mode = queue.repeat, kick = repeatKick)
                    }
                    if (showNightcore) Box {
                        val kick = rememberNightcoreKick()
                        ModeToggle(nightcore, { kick.play(); vm.toggleNightcore() }, Modifier.onLongPress { showSpeed = true }) { blend, tint ->
                            NightcoreIcon(blend, tint, weight = if (nightcore) 600 else 400, filled = nightcore, kick = kick)
                        }
                    }
                    // Music as vibration; long-press for the engine, mode and strength.
                    if (showHapticsButton) {
                        val haptics by vm.haptics.collectAsStateWithLifecycle()
                        val pulse = rememberFlourish(bounce = 0.3f)
                        ModeToggle(haptics, { pulse.play(); vm.toggleHaptics() }, Modifier.onLongPress { showHaptics = true }) { blend, tint ->
                            // The phone shakes side to side once.
                            SymbolIcon(
                                Symbols.Vibration, "Haptics", tint = tint, blendMode = blend, weight = if (haptics) 600 else 400,
                                modifier = Modifier.graphicsLayer { rotationZ = 12f * kotlin.math.sin(pulse.value.value * 3f * Math.PI.toFloat()) },
                            )
                        }
                    }
                }
            }
        }
        if (showNightcore && showSpeed) {
            val speed by vm.nightcoreSpeed.collectAsStateWithLifecycle()
            NightcoreSheet(speed, vm::setNightcoreSpeed, onDismiss = { showSpeed = false })
        }
        if (showHapticsButton && showHaptics) HapticsSheet(vm, onDismiss = { showHaptics = false })
        if (showQueue) NowPlayingPopupTheme {
            QueueModalSheet(
                queue = queue,
                onSkipToIndex = vm::skipToQueueIndex,
                onRemoveIndex = vm::removeQueueItem,
                onMove = vm::moveQueueItem,
                onDismiss = { showQueue = false },
            )
        }
    }
}

/** The heart: pops when switched. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun FavouriteToggle(favourite: Boolean, onToggle: () -> Unit) {
    val pop = rememberFlourish(bounce = 0.45f)
    ModeToggle(favourite, { pop.play(); onToggle() }) { blend, tint ->
        AnimatedSymbolIcon(
            Symbols.Favorite, if (favourite) "Unfavourite" else "Favourite", filled = favourite, tint = tint, blendMode = blend,
            modifier = Modifier.graphicsLayer { (0.5f + 0.5f * pop.value.value).let { scaleX = it; scaleY = it } },
        )
    }
}

/** The small button over the seek bar in the lyrics: a menu to switch translations and pronunciations on and off, each on its own. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LyricsOptions(hasTranslations: Boolean, hasPronunciations: Boolean, panel: PanelState, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        DisposableEffect(panel) { onDispose { panel.buttonRect = null } }
        // Only the frost is clipped to a circle: clipping the button too would cut off its corner morph.
        Box(Modifier.size(40.dp).onGloballyPositioned { panel.buttonRect = panel.layerRect(it) ?: it.boundsInRoot() }) {
            FrostLayer(panel, Modifier.matchParentSize().clip(CircleShape))
            // Lit while either translations or pronunciations are showing; the tap opens the menu that switches them.
            ModeToggle(panel.showTranslation && hasTranslations || panel.showPronunciation && hasPronunciations, { open = true }, Modifier.size(40.dp)) { blend, tint ->
                SymbolIcon(Symbols.Translate, "Translations and pronunciation", size = 20.dp, tint = tint, blendMode = blend)
            }
        }
        NowPlayingPopupTheme {
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                if (hasTranslations) {
                    DropdownMenuItem(
                        text = { Text("Translation") },
                        onClick = { panel.showTranslation = !panel.showTranslation },
                        trailingIcon = { if (panel.showTranslation) SymbolIcon(Symbols.Check, null, size = 20.dp) },
                    )
                }
                if (hasPronunciations) {
                    DropdownMenuItem(
                        text = { Text("Pronunciation") },
                        onClick = { panel.showPronunciation = !panel.showPronunciation },
                        trailingIcon = { if (panel.showPronunciation) SymbolIcon(Symbols.Check, null, size = 20.dp) },
                    )
                }
            }
        }
    }
}

/**
 * A tonal toggle in the favourite button's shape. Off: white glyph on translucent white. On: a white button with the glyph
 * cut out of it (an offscreen layer lets it clear the container), like the play button.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ModeToggle(checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier, content: @Composable (BlendMode, Color) -> Unit) {
    val c = LocalCoverColors.current
    FilledTonalIconToggleButton(
        checked = checked,
        onCheckedChange = onCheckedChange,
        shapes = IconButtonDefaults.toggleableShapes(),
        interactionSource = rememberTapInteractionSource(),
        colors = IconButtonDefaults.filledTonalIconToggleButtonColors(
            containerColor = c.tonal, contentColor = c.text, checkedContainerColor = c.accent, checkedContentColor = c.onAccent,
        ),
        modifier = modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen },
    ) { content(if (checked) BlendMode.Clear else BlendMode.SrcOver, if (checked) c.onAccent else c.text) }
}

/**
 * Long press that the button underneath does not also take as a click: it watches first (initial pass) and, once the press has
 * lasted, consumes the rest of the gesture, which cancels the button's press.
 */
private fun Modifier.onLongPress(onLongPress: () -> Unit): Modifier = composed {
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation(PointerEventPass.Initial) }
            if (up == null) {
                haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                onLongPress()
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            }
        }
    }
}

/**
 * The nightcore speed sheet: playback speed with the pitch following it (as on a turntable). The thumb's value is kept here and
 * is the only truth while the sheet is open (the stored setting lags a drag, and following it made the thumb jump back).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun NightcoreSheet(stored: Float, onSpeed: (Float) -> Unit, onDismiss: () -> Unit) = NowPlayingPopupTheme {
    var value by remember { mutableFloatStateOf(stored) }
    var sent by remember { mutableFloatStateOf(stored) }
    fun apply(v: Float) {
        value = v
        val rounded = (v * 100f).roundToInt() / 100f
        if (rounded != sent) { sent = rounded; onSpeed(rounded) }
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 24.dp).padding(bottom = 8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                SymbolIcon(Symbols.Nightlight, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Text("Nightcore", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text("%.2f×".format(value), style = MaterialTheme.typography.headlineMedium)
            }
            androidx.compose.material3.Slider(value = value, onValueChange = ::apply, valueRange = SpeedRange)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Speed and pitch, %+.1f semitones".format(12f * kotlin.math.log2(value)),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                androidx.compose.material3.TextButton(onClick = { apply(NightcoreSpeed) }) { Text("Reset") }
            }
        }
    }
}

private val SpeedRange = 0.5f..2f

/** Haptics options: which engine (all three listed, those the phone lacks greyed out), what it follows, how hard, and the delay. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun HapticsSheet(vm: NowPlayingViewModel, onDismiss: () -> Unit) = NowPlayingPopupTheme {
    val on by vm.haptics.collectAsStateWithLifecycle()
    val mode by vm.hapticsMode.collectAsStateWithLifecycle()
    val engine by vm.hapticsEngine.collectAsStateWithLifecycle()
    val stored by vm.hapticsIntensity.collectAsStateWithLifecycle()
    var intensity by remember { mutableFloatStateOf(stored) }
    val engines = com.mrgnstr.harmony.core.playback.haptics.HapticsEngine.entries
    val available = remember { engines.associateWith { it.available() } }
    val usingSystem = engine == com.mrgnstr.harmony.core.playback.haptics.HapticsEngine.System
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 24.dp).padding(bottom = 8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                SymbolIcon(Symbols.Vibration, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Text("Haptics", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                androidx.compose.material3.Switch(checked = on, onCheckedChange = { vm.toggleHaptics() })
            }
            Spacer(Modifier.height(12.dp))
            Text("Engine", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            Choice(engines, engine, vm::setHapticsEngine, enabled = { available[it] == true }) {
                when (it) {
                    com.mrgnstr.harmony.core.playback.haptics.HapticsEngine.System -> "Android"
                    com.mrgnstr.harmony.core.playback.haptics.HapticsEngine.RichTap -> "RichTap"
                    com.mrgnstr.harmony.core.playback.haptics.HapticsEngine.App -> "Amplitude"
                }
            }
            Spacer(Modifier.height(12.dp))
            if (!usingSystem) {
                Text("Follow", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                Choice(com.mrgnstr.harmony.core.playback.haptics.HapticsMode.entries, mode, vm::setHapticsMode) {
                    if (it == com.mrgnstr.harmony.core.playback.haptics.HapticsMode.Beat) "Beat" else "Bass"
                }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Strength", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    Text("%d%%".format((intensity * 100).roundToInt()), style = MaterialTheme.typography.labelLarge)
                }
                androidx.compose.material3.Slider(
                    value = intensity, onValueChange = { intensity = it }, onValueChangeFinished = { vm.setHapticsIntensity(intensity) },
                    valueRange = 0.25f..2f,
                )
                // Bass: how much of the rumble comes through, from smooth and dense to only the swells (per engine).
                if (mode == com.mrgnstr.harmony.core.playback.haptics.HapticsMode.Bass) {
                    val storedDefinition by vm.hapticsDefinition.collectAsStateWithLifecycle()
                    var definition by remember(storedDefinition) { mutableFloatStateOf(storedDefinition) }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Definition", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        Text("%d%%".format((definition * 100).roundToInt()), style = MaterialTheme.typography.labelLarge)
                    }
                    androidx.compose.material3.Slider(
                        value = definition, onValueChange = { definition = it }, onValueChangeFinished = { vm.setHapticsDefinition(definition) },
                    )
                    Row(Modifier.fillMaxWidth()) {
                        Text("All the rumble", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        Text("Only the swells", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
            // Sync: how late the sound is heard on this output (Bluetooth headphones buffer more than they report). The Android engine
            // plays in the audio stream itself, so it needs none.
            if (!usingSystem) {
                            val context = androidx.compose.ui.platform.LocalContext.current
                val output by remember(context) { com.mrgnstr.harmony.core.playback.haptics.hapticsOutputFlow(context) }
                    .collectAsStateWithLifecycle(com.mrgnstr.harmony.core.playback.haptics.currentHapticsOutput(context))
                val delays by vm.hapticsDelays.collectAsStateWithLifecycle()
                val storedDelay = delays[output.key] ?: output.defaultDelayMs
                var delay by remember(output.key, storedDelay) { mutableFloatStateOf(storedDelay.toFloat()) }
                Spacer(Modifier.height(4.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (output.bluetooth) "Delay for ${output.label}" else "Delay",
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f),
                        maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                    Text("%d ms".format((delay / 10).roundToInt() * 10), style = MaterialTheme.typography.labelLarge)
                }
                androidx.compose.material3.Slider(
                    value = delay, onValueChange = { delay = it }, onValueChangeFinished = { vm.setHapticsDelay(output.key, (delay / 10).roundToInt() * 10) },
                    valueRange = 0f..500f,
                )
            }
            Text(
                when (engine) {
                    com.mrgnstr.harmony.core.playback.haptics.HapticsEngine.System ->
                        "Android's HapticGenerator turns the audio itself into vibration, in step with the speaker (not over Bluetooth). Its strength follows the system's media vibration setting."
                    com.mrgnstr.harmony.core.playback.haptics.HapticsEngine.RichTap ->
                        "The app follows the beat and the bass, and RichTap plays them with the motor's frequency following the bass notes."
                    com.mrgnstr.harmony.core.playback.haptics.HapticsEngine.App ->
                        "The app follows the beat and the bass and plays them as vibration strength alone."
                } + buildString {
                    if (available[com.mrgnstr.harmony.core.playback.haptics.HapticsEngine.System] != true) append(" This phone has no audio-coupled haptics for the Android engine.")
                    if (available[com.mrgnstr.harmony.core.playback.haptics.HapticsEngine.RichTap] != true) append(" It has no RichTap.")
                    if (!usingSystem) append(" Set the delay by ear for each pair of headphones.")
                },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun <T> Choice(options: List<T>, selected: T, onSelect: (T) -> Unit, enabled: (T) -> Boolean = { true }, label: (T) -> String) {
    androidx.compose.material3.SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { i, option ->
            SegmentedButton(
                selected = option == selected, onClick = { onSelect(option) }, enabled = enabled(option),
                shape = androidx.compose.material3.SegmentedButtonDefaults.itemShape(i, options.size),
            ) { Text(label(option)) }
        }
    }
}

/** Codec, layout and quality of the playing file, on a translucent pill over the blurred cover. */
@Composable
private fun FormatPill(tag: FormatTag, panel: PanelState, modifier: Modifier = Modifier) {
    val c = LocalCoverColors.current
    DisposableEffect(panel) { onDispose { panel.pillRect = null } }
    Box(modifier.clip(CircleShape).onGloballyPositioned { panel.pillRect = panel.layerRect(it) ?: it.boundsInRoot() }) {
        // Over the lyrics the pill sits on a blur of them.
        FrostLayer(panel, Modifier.matchParentSize())
        Row(
            Modifier.background(c.tonal).padding(start = 10.dp, end = 12.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FormatGlyph(tag.icon, Modifier.padding(end = 6.dp), tint = c.textSoft)
            Text(tag.text, style = MaterialTheme.typography.labelMedium, color = c.textSoft, maxLines = 1)
        }
    }
}

/**
 * A wavy progress bar in Material's expressive style, with a handle on the join (no gap between the parts): the wave ripples
 * while the song plays and eases flat when it is paused or being dragged. Tap or drag anywhere on it to seek.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SeekBar(progress: PlaybackProgress, tempo: com.mrgnstr.harmony.core.tempo.Tempo?, playing: Boolean, onSeek: (Long) -> Unit) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    val duration = progress.durationMs.coerceAtLeast(1L)
    val fraction = dragging ?: (progress.positionMs.toFloat() / duration).coerceIn(0f, 1f)
    // The player reports its position a few times a second; between reports the bar moves on the frame clock, so it glides
    // instead of stepping (a step is a visible jump on a short song). A new report only corrects it when it has drifted
    // (a seek, a new song, a stall), so the ordinary report neither jerks it nor sets it back.
    val smooth = remember { mutableFloatStateOf(0f) }
    val speed = progress.speed
    LaunchedEffect(progress.positionMs, duration, playing, speed) {
        val reported = progress.positionMs
        val shownMs = smooth.floatValue * duration
        val startMs = if (playing && kotlin.math.abs(reported - shownMs) < 400f) shownMs else reported.toFloat()
        smooth.floatValue = (startMs / duration).coerceIn(0f, 1f)
        if (!playing) return@LaunchedEffect
        val t0 = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            smooth.floatValue = ((startMs + (now - t0) / 1_000_000f * speed) / duration).coerceIn(0f, 1f)
        }
    }
    val grip = animateFloatAsState(if (dragging != null) 1f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "grip")
    val amplitude = animateFloatAsState(if (playing && dragging == null) 1f else 0f, MaterialTheme.motionScheme.slowEffectsSpec(), label = "wave")
    // Eased, so a new song or a tempo change speeds the wave up or slows it down instead of switching.
    val waveSpeed = animateFloatAsState(waveSpeedDp(tempo, progress.positionMs, speed), MaterialTheme.motionScheme.slowEffectsSpec(), label = "waveSpeed")
    Column {
        Box(
            Modifier
                .fillMaxWidth()
                .height(40.dp)
                .pointerInput(duration) {
                    detectTapGestures { offset -> onSeek((offset.x / size.width).coerceIn(0f, 1f).times(duration).toLong()) }
                }
                .pointerInput(duration) {
                    detectHorizontalDragGestures(
                        onDragStart = { dragging = (it.x / size.width).coerceIn(0f, 1f) },
                        onDragEnd = { dragging?.let { f -> onSeek((f * duration).toLong()) }; dragging = null },
                        onDragCancel = { dragging = null },
                    ) { change, _ -> change.consume(); dragging = (change.position.x / size.width).coerceIn(0f, 1f) }
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            WaveTrack({ dragging ?: smooth.floatValue }, amplitude, waveSpeed, grip, LocalCoverColors.current, Modifier.matchParentSize())
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(clock((fraction * duration / speed).toLong()), style = MaterialTheme.typography.labelMedium, color = LocalCoverColors.current.textSoft)
            Text("-" + clock(((duration - (fraction * duration).toLong()) / speed).toLong()), style = MaterialTheme.typography.labelMedium, color = LocalCoverColors.current.textSoft)
        }
    }
}

private fun clock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

/** Drawn by hand, not with [androidx.compose.material3.LinearWavyProgressIndicator]: that does not redraw when only its amplitude changes, so the wave could not ease out. */
@Composable
private fun WaveTrack(fraction: () -> Float, amplitude: State<Float>, speedDp: State<Float>, grip: State<Float>, colors: CoverColors, modifier: Modifier) {
    val phase = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        snapshotFlow { amplitude.value > 0.001f }.collectLatest { active ->
            if (!active) return@collectLatest
            var last = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                phase.floatValue += (now - last) / 1_000_000_000f * speedDp.value
                last = now
            }
        }
    }
    val path = remember { Path() }
    val track = remember { Path() }
    Canvas(modifier) {
        val stroke = 6.dp.toPx()
        val wavelength = WavelengthDp.dp.toPx()
        val cy = size.height / 2f
        val x = (fraction() * size.width).coerceIn(0f, size.width)
        // One bar made of overlapping pieces, with the handle on top hiding every join: the inactive track runs from the handle's
        // centre (a plain rectangle there, so it has no curved start) to a rounded end, and the wave starts at the left end and
        // stops at the handle's right edge (its round cap ends flush with it), so no curved start or end shows beside the handle.
        val w = 4.dp.toPx() + 2.dp.toPx() * grip.value
        val h = 32.dp.toPx() + 6.dp.toPx() * grip.value
        val hx = x.coerceIn(w / 2, size.width - w / 2)
        val left = stroke / 2
        val right = size.width - stroke / 2
        // One shape (the track is translucent, so overlapping pieces would show), square at the handle and round at the far end.
        track.reset()
        track.addRoundRect(
            RoundRect(
                left = hx, top = cy - stroke / 2, right = size.width, bottom = cy + stroke / 2,
                topLeftCornerRadius = CornerRadius.Zero, topRightCornerRadius = CornerRadius(stroke / 2),
                bottomRightCornerRadius = CornerRadius(stroke / 2), bottomLeftCornerRadius = CornerRadius.Zero,
            ),
        )
        drawPath(track, colors.tonal)
        val activeEnd = hx + w / 2 - stroke / 2
        // The active part spans from the bar's left end to the handle's right edge. While that is shorter than the bar is thick
        // (the first moments of a song) it is a pill whose width grows from nothing, hidden behind the handle; from then on it is
        // the wave, so the active part never pops in.
        val length = hx + w / 2
        if (length < stroke) {
            drawRoundRect(colors.accent, Offset(0f, cy - stroke / 2), Size(length, stroke), CornerRadius(minOf(length, stroke) / 2))
        } else {
            val amp = amplitude.value * 3.dp.toPx() * (x / wavelength).coerceIn(0f, 1f)
            path.reset()
            val shift = phase.floatValue * density
            var px = left
            path.moveTo(left, cy + amp * sin((left - shift) * 2f * PI.toFloat() / wavelength))
            // do-while: at the very switch-over the wave has no length yet, and a lone point still draws its round cap.
            do {
                px = (px + 3f).coerceAtMost(activeEnd)
                path.lineTo(px, cy + amp * sin((px - shift) * 2f * PI.toFloat() / wavelength))
            } while (px < activeEnd)
            drawPath(path, colors.accent, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        drawRoundRect(colors.accent, Offset(hx - w / 2, (size.height - h) / 2), Size(w, h), CornerRadius(w / 2))
    }
}

/** The mode buttons' room each: 40 dp, framed to a 48 dp touch target. */
private val ModeButtonFrame = 48.dp
private val ModeGapMax = 14.dp
private val ModeGapMin = 4.dp

/** How fast the wave travels, in dp per second, for a song with no tempo (not analysed yet, or no steady beat). */
private const val WaveSpeedDp = 36f
private const val WavelengthDp = 40f
/**
 * The wave keeps time with the song: a whole number of beats per wave (or two waves a beat, see [Tempo.beatsPerCycle]); the
 * speed follows the tempo section playing and the playback speed (nightcore).
 */
private fun waveSpeedDp(tempo: com.mrgnstr.harmony.core.tempo.Tempo?, positionMs: Long, playbackSpeed: Float): Float {
    if (tempo == null || !tempo.isSteady) return WaveSpeedDp
    val beatsPerWave = tempo.beatsPerCycle(WavelengthDp / WaveSpeedDp * 1000f)
    return tempo.bpmAt(positionMs.toInt()) / beatsPerWave / 60f * WavelengthDp * playbackSpeed
}

/**
 * One line that scrolls when it does not fit, fading out at both ends where it is cut off (only when it overflows). The text
 * carries a leading gap as wide as the left fade, and the whole thing is shifted back by it, so at rest the first letters sit
 * clear of the fade and scrolled text still melts into it.
 */
@Composable
internal fun MarqueeText(text: String, style: TextStyle, color: Color) {
    val measurer = rememberTextMeasurer()
    // The left fade is no wider than the 12 dp gap every caller leaves between a cover and its text: a wider one ran over the cover's edge,
    // and scrolled letters showed faintly on it.
    val fade = 12.dp
    BoxWithConstraints(
        Modifier.fillMaxWidth().layout { measurable, constraints ->
            val gap = fade.roundToPx()
            val placeable = measurable.measure(constraints.copy(minWidth = constraints.minWidth + gap, maxWidth = constraints.maxWidth + gap))
            layout(constraints.maxWidth, placeable.height) { placeable.placeRelative(-gap, 0) }
        },
    ) {
        val room = constraints.maxWidth - with(LocalDensity.current) { fade.roundToPx() }
        val overflows = measurer.measure(text, style, maxLines = 1, softWrap = false).size.width > room
        Text(
            text, style = style, color = color, maxLines = 1,
            modifier = Modifier
                .then(if (overflows) Modifier.fadeEdges(fade, 24.dp) else Modifier)
                .basicMarquee()
                .padding(start = fade),
        )
    }
}

/** Fades the first [start] and the last [end] of this node to transparent. */
private fun Modifier.fadeEdges(start: Dp, end: Dp): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val a = (start.toPx() / size.width).coerceIn(0f, 0.5f)
        val b = (end.toPx() / size.width).coerceIn(0f, 0.5f)
        drawRect(
            Brush.horizontalGradient(0f to Color.Transparent, a to Color.Black, (1f - b) to Color.Black, 1f to Color.Transparent),
            blendMode = BlendMode.DstIn,
        )
    }
