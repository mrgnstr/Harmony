package com.mrgnstr.harmony.feature.nowplaying

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import com.mrgnstr.harmony.core.designsystem.blur.ChromeBlurState
import com.mrgnstr.harmony.core.designsystem.blur.liveChromeBlur
import com.mrgnstr.harmony.core.designsystem.motion.Springs
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeSourceSelection
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.hazeBlur
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import com.mrgnstr.harmony.core.playback.PlaybackSnapshot
import kotlinx.coroutines.delay

/** The views that replace the cover in Now Playing: the cover shrinks into a header and the view takes its place. */
enum class NowPlayingPanel { None, Lyrics, Queue }

/** Side of the small header cover. */
internal val PanelCoverSize = 96.dp
internal val PanelSide = 24.dp
/** The song title's size in a panel's header (the player's is 24 sp). */
private val PanelTitleSize = 22.sp
/** Gap between the status bar and the header. */
internal val PanelHeaderTop = PanelSide
internal val PanelHeaderGap = PanelSide / 2

/**
 * How the full controls turn into the minimized ones and back, as one number ([PanelState.controlsHidden], 0 = full, 1 = minimized) that
 * a spring drives (a little bounce, as the expressive motion scheme's spatial springs have) and each part shapes its own way, so they
 * do not all move in a straight line together. The seek bar narrows early (ease out) and goes down late (ease in), so it has become
 * narrow before it meets the play button's row; the play button's sideways move and shrink are early too, its rise is a plain ease.
 * What goes away is carried down with the seek bar and is gone before the others arrive. The shaped values go past 0..1 a little
 * where the spring does (the bounce): clamp them where that would break something (a width).
 */
internal object ControlsMotion {
    val Spring = spring<Float>(dampingRatio = 0.78f, stiffness = 380f, visibilityThreshold = 0.001f)
    private val Out = androidx.compose.animation.core.CubicBezierEasing(0f, 0f, 0.2f, 1f)
    private val In = androidx.compose.animation.core.CubicBezierEasing(0.4f, 0f, 1f, 1f)

    private fun shaped(e: androidx.compose.animation.core.Easing, h: Float): Float {
        val c = h.coerceIn(0f, 1f)
        return e.transform(c) + (h - c)
    }

    /** Width and sideways moves: done early. */
    fun size(h: Float): Float = shaped(Out, h)

    /** The seek bar's way down, and what goes with it: done last. */
    fun move(h: Float): Float = shaped(In, h)

    /** The play button's rise. */
    fun glide(h: Float): Float = shaped(androidx.compose.animation.core.FastOutSlowInEasing, h)

    /** What goes away: opaque at 0, gone by 45% of the way. */
    fun fade(h: Float): Float = 1f - androidx.compose.animation.core.FastOutSlowInEasing.transform((h / 0.45f).coerceIn(0f, 1f))
}

/** How long the controls stay after the last touch while a song plays in a panel. */
private const val ControlsHideDelayMs = 5_000L

/**
 * What the lyrics and queue views share: how far the panel is open ([q]), the controls that fade away over it, and where the
 * controls start (so the view can fade out above them). Opening is its own spring, on top of the sheet's.
 */
@Stable
class PanelState internal constructor(initial: NowPlayingPanel) {
    /** The panel asked for (changes at once; what is drawn follows [open]). */
    var panel by mutableStateOf(initial)
        private set

    /** 0 = the cover, 1 = the panel. */
    val open = Animatable(if (initial == NowPlayingPanel.None) 0f else 1f)

    /** 0 = full controls, 1 = minimized (the seek bar and the play button in one row at the bottom, the pill row over it; the rest gone). */
    val controlsHidden = Animatable(0f)

    /** Top of the seek bar (screen px): the lyrics fade out above it. */
    var controlsTop by mutableFloatStateOf(0f)

    /**
     * The controls' box, to take positions against. The controls, the lyrics and the title are on layers that ride the sheet (they move and
     * scale with it), so a position taken in screen terms already has the ride in it, and drawn on another such layer it would be moved by
     * it a second time (everything built from one would run ahead of the rest as the sheet closes). Against the controls' box, plus its
     * place on its layer, it is where the thing is on the layer, which is where the others draw it.
     */
    var controlsBox: androidx.compose.ui.layout.LayoutCoordinates? = null

    /** [c]'s rectangle on the sheet's layers (null while the controls are not placed). */
    fun layerRect(c: androidx.compose.ui.layout.LayoutCoordinates): androidx.compose.ui.geometry.Rect? {
        val b = controlsBox ?: return null
        if (!b.isAttached || !c.isAttached) return null
        val topLeft = b.positionInParent() + b.localPositionOf(c, androidx.compose.ui.geometry.Offset.Zero)
        return androidx.compose.ui.geometry.Rect(topLeft, androidx.compose.ui.geometry.Size(c.size.width.toFloat(), c.size.height.toFloat()))
    }

    /** The panel's content is the source of the blur behind the codec pill and the translation button. */
    val frost = ChromeBlurState(HazeState())

    /** Where the pill and the button are on the screen: the sharp lyrics are cut out under them (the blurred ones show there). */
    var pillRect by mutableStateOf<androidx.compose.ui.geometry.Rect?>(null)
    var buttonRect by mutableStateOf<androidx.compose.ui.geometry.Rect?>(null)
    /** The heart's place in a panel (opposite the translation button, in the pill's row): cut out of the sharp lyrics like the others. */
    var heartRect by mutableStateOf<androidx.compose.ui.geometry.Rect?>(null)
    /** The vertical centre of the pill's row, from the top of the controls (px): where the heart goes. NaN until the controls are placed. */
    var pillRowCentreY by mutableFloatStateOf(Float.NaN)

    /** Counts every touch, to restart the hide timer. */
    var touchTick by mutableIntStateOf(0)
    internal var revealNext = false
    /** Set by a tap on an empty spot of the full controls: they minimize at once (instead of after the delay). */
    internal var hideNext = false

    /** The translation/pronunciation menu is open: the controls stay full while it is. */
    var menuOpen by mutableStateOf(false)

    var showTranslation by mutableStateOf(true)
    var showPronunciation by mutableStateOf(true)

    /** How far the panel is open. The sheet's collapse does not touch it: it stays open (and is remembered) down to the mini player. */
    fun q(): Float = open.value

    /** Composed while it is on screen or on its way. */
    val visible: Boolean get() = panel != NowPlayingPanel.None || open.value > 0f

    suspend fun toggle(target: NowPlayingPanel) {
        if (panel == target) {
            panel = NowPlayingPanel.None
            open.animateTo(0f, PanelSpring)
        } else {
            panel = target
            open.animateTo(1f, PanelSpring)
        }
    }

    suspend fun reset() {
        panel = NowPlayingPanel.None
        open.snapTo(0f)
        controlsHidden.snapTo(0f)
    }

    private companion object {
        val PanelSpring = Springs.land<Float>(stiffness = 260f, visibilityThreshold = 0.001f)
    }
}

@Composable
fun rememberPanelState(): PanelState = rememberSaveable(
    saver = Saver(save = { it.panel.ordinal }, restore = { PanelState(NowPlayingPanel.entries[it]) }),
) { PanelState(NowPlayingPanel.None) }

/**
 * Hides the controls [ControlsHideDelayMs] after the last touch while a song plays in the lyrics, and brings them back for any touch
 * in the bottom part of the screen (see [FullPlayerControls]'s tap area). Paused, they stay.
 */
@Composable
internal fun ControlsAutoHide(panel: PanelState, playing: Boolean) {
    val on = panel.panel == NowPlayingPanel.Lyrics
    LaunchedEffect(on, playing, panel.touchTick, panel.menuOpen) {
        val hidden = panel.controlsHidden
        if (panel.hideNext) {
            panel.hideNext = false
            if (on && playing) { hidden.animateTo(1f, ControlsMotion.Spring); return@LaunchedEffect }
        }
        val reveal = panel.revealNext || !on || !playing
        panel.revealNext = false
        val h = hidden.value
        if (reveal && h > 0f) hidden.animateTo(0f, ControlsMotion.Spring)
        else if (!reveal && h > 0f && h < 1f) hidden.animateTo(if (h < 0.5f) 0f else 1f, ControlsMotion.Spring)
        // Not while the translation menu is open (the timer starts again when it closes).
        if (on && playing && !panel.menuOpen) {
            delay(ControlsHideDelayMs)
            hidden.animateTo(1f, ControlsMotion.Spring)
        }
    }
}

/** Sees every touch first (without taking it) to restart the hide timer. Bringing the controls back is the minimized controls' own tap area. */
internal fun Modifier.panelTouches(panel: PanelState, zoneTop: () -> Float): Modifier = pointerInput(panel) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val down = event.changes.firstOrNull { it.changedToDown() } ?: continue
            if (panel.panel == NowPlayingPanel.None) continue
            panel.touchTick++
        }
    }
}

/** Height of the title row in the full player (title, artist and the heart); the controls keep this much room for it. */
internal val TitleRowHeight = 56.dp

/**
 * Title, artist and heart: in the full player where the controls start, and in a panel beside the small cover. [q] moves it between
 * the two (the sheet puts it at the controls' top, [headerCenterY] is where the row's centre goes in a panel); the text shrinks
 * to the panel's sizes and its room narrows as it moves right, so nothing overlaps on the way.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PlayingTitle(
    snap: PlaybackSnapshot,
    favourite: Boolean,
    onFavourite: () -> Unit,
    panel: PanelState,
    headerShift: Float,
    /** Where the text goes between the panel and the mini player: how far the sheet is open, and the offset (px) from the panel's place to the pill's at 0. */
    sheetProgress: () -> Float,
    miniShift: androidx.compose.ui.geometry.Offset,
    /** The width (px) the mini player gives its text; the title's room narrows to it on the way, so the scrolling box does not jump at the hand-over. */
    miniTextWidth: () -> Float,
    miniTitleSize: androidx.compose.ui.unit.TextUnit,
    miniArtistSize: androidx.compose.ui.unit.TextUnit,
    artists: List<String>,
    /** The heart lives in the pill's row (see [PlayingFavourite]), so this row keeps no room for it. */
    heartInPillRow: Boolean,
    onOpenAlbum: () -> Unit,
    onOpenArtist: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalCoverColors.current
    val big = MaterialTheme.typography.headlineSmallEmphasized
    val sub = MaterialTheme.typography.titleMedium
    // The text is as big in a panel as in the player, so it only changes size on its way into the mini player (as the sheet closes with
    // a panel open). Keyed to that alone: a style that changed with the panel's own animation was laid out again on every frame of it,
    // and its last frames (as the spring ended) drew the letters a hair closer together before they went back.
    val away = (1f - sheetProgress()) * panel.q()
    val title = big.copy(
        fontWeight = FontWeight.Bold,
        fontSize = lerp(big.fontSize, miniTitleSize, away), lineHeight = lerp(big.lineHeight, miniTitleSize * 1.3f, away),
    )
    val artist = sub.copy(fontSize = lerp(sub.fontSize, miniArtistSize, away), lineHeight = lerp(sub.lineHeight, miniArtistSize * 1.375f, away))
    Row(
        modifier
            .fillMaxWidth()
            .height(TitleRowHeight)
            .graphicsLayer {
                val q = panel.q()
                val away = (1f - sheetProgress()) * q
                translationY = headerShift * titleLag(q) - away * miniShift.y
                translationX = -away * miniShift.x
            }
            .padding(horizontal = PanelSide),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Room for the small cover grows as the panel opens.
        Spacer(Modifier.layout { _, _ -> layout(((PanelCoverSize + PanelHeaderGap).roundToPx() * titleLag(panel.q())).roundToInt(), 0) {} })
        Column(
            Modifier.weight(1f).layout { measurable, constraints ->
                val away = (1f - sheetProgress()) * panel.q()
                val w = androidx.compose.ui.util.lerp(constraints.maxWidth.toFloat(), miniTextWidth(), away).roundToInt().coerceIn(0, constraints.maxWidth)
                val placeable = measurable.measure(Constraints(minWidth = w, maxWidth = w, maxHeight = constraints.maxHeight))
                layout(constraints.maxWidth, placeable.height) { placeable.place(0, 0) }
            },
        ) {
            // The title opens the album; the artist opens the artist, or a menu to pick one when the credit names several.
            // In a panel the title is [PanelTitleSize] instead of the player's size. It is scaled (about its bottom left, so it keeps its gap to
            // the artist) rather than given another font size: a style that changed with the panel's own animation was laid out again on every
            // frame (see [away]). The scale is gone again as the title goes into the mini player, whose sizes the text then has.
            Box(
                Modifier
                    .graphicsLayer {
                        val s = 1f - (1f - PanelTitleSize.value / big.fontSize.value) * panel.q() * sheetProgress()
                        scaleX = s; scaleY = s
                        transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 1f)
                    }
                    .clickable(interactionSource = null, indication = null) { onOpenAlbum() },
            ) { MarqueeText(snap.title, title, c.text) }
            var picking by remember { mutableStateOf(false) }
            Box(
                Modifier.clickable(interactionSource = null, indication = null) {
                    if (artists.size > 1) picking = true else onOpenArtist(artists.firstOrNull() ?: snap.artist)
                },
            ) {
                MarqueeText(snap.artist, artist, c.textSoft)
                NowPlayingPopupTheme {
                    DropdownMenu(picking, { picking = false }) {
                        artists.forEach { name -> DropdownMenuItem(text = { Text(name) }, onClick = { picking = false; onOpenArtist(name) }) }
                    }
                }
            }
        }
        // The heart is drawn by [PlayingFavourite] (in the pill's row, or, without the pill, it leaves this row for it in a panel, where
        // this row could not be touched); its room here is what it has not left, so the title gets the width.
        Spacer(Modifier.layout { _, _ -> layout((HeartFrame.roundToPx() * (if (heartInPillRow) 0f else 1f - panel.q())).roundToInt(), 0) {} })
    }
}

/**
 * How far the title has travelled between the player and a panel's header, for a panel that is [q] open. It lags behind the panel
 * (the title must stay clear of the cover's bottom edge, which it runs ahead of on the way down and behind on the way up), but only
 * a little: the squared curve it was had the text most of the way there in the first tenth of a second and settling long before the cover.
 */
private fun titleLag(q: Float): Float = q * kotlin.math.sqrt(q)

/** The heart's touch frame (the title row keeps this much room for it). */
private val HeartFrame = 48.dp

/**
 * The favourite button: in the pill's row, opposite the translation button, in the player and in a panel alike, and it fades away
 * with the controls there. It fades in the mini player, which has no heart. With no pill ([inPillRow] false) that row has no room
 * for it: it ends the title row ([restCentreY] is that row's centre) and moves to the pill's row as a panel opens.
 */
@Composable
internal fun PlayingFavourite(
    favourite: Boolean,
    onFavourite: () -> Unit,
    panel: PanelState,
    sheetProgress: () -> Float,
    screenW: Float,
    restCentreY: Float,
    inPillRow: Boolean,
    modifier: Modifier = Modifier,
) {
    val frame = with(androidx.compose.ui.platform.LocalDensity.current) { HeartFrame.toPx() }
    val side = with(androidx.compose.ui.platform.LocalDensity.current) { PanelSide.toPx() }
    val titleHalf = with(androidx.compose.ui.platform.LocalDensity.current) { TitleRowHeight.toPx() / 2f }
    DisposableEffect(panel) { onDispose { panel.heartRect = null } }
    Box(
        // The offset comes first, then the caller's alpha layer: a layer drawn before it would have its bounds where the heart is not (at
        // the top left), and, as soon as its alpha is below 1 (it is offscreen then), cut the heart off: it went out during the transitions.
        Modifier
            .offset {
                val q = if (inPillRow) 1f else panel.q()
                val target = panel.pillRowCentreY.takeUnless { it.isNaN() }?.let { restCentreY - titleHalf + it } ?: restCentreY
                // Minimized, it moves in so its centre is over the play button's (which is smaller and further in than the heart's rest place). On the same curve as the pill row's way down, so it travels in a straight line.
                val inward = (FullPlayButtonSize.toPx() * MiniPlayScale / 2f - frame / 2f) * ControlsMotion.move(panel.controlsHidden.value)
                IntOffset((screenW - side - frame - inward).roundToInt(), (androidx.compose.ui.util.lerp(restCentreY, target, q) - frame / 2f).roundToInt())
            }
            .then(modifier)
            .size(HeartFrame)
            .graphicsLayer {
                val q = panel.q()
                // None in the mini player; it stays when the controls minimize (as the pill and the translation button do).
                alpha = (1f - (1f - sheetProgress()) * q * 2f).coerceIn(0f, 1f)
            },
        contentAlignment = Alignment.Center,
    ) {
        // As the translation button: a blur of the lyrics under it, which the sharp ones are cut out for.
        Box(
            Modifier.size(40.dp).onGloballyPositioned { c ->
                // On the layer (see [PanelState.controlsBox]): this box is in the heart's, which is placed on the title's layer.
                val outer = c.parentLayoutCoordinates
                panel.heartRect = if (outer != null) androidx.compose.ui.geometry.Rect(outer.positionInParent() + c.positionInParent(), androidx.compose.ui.geometry.Size(c.size.width.toFloat(), c.size.height.toFloat())) else null
            },
        ) {
            FrostLayer(panel, Modifier.matchParentSize().clip(CircleShape))
            FavouriteToggle(favourite, onFavourite)
        }
    }
}

/** Placed (drawn, touchable) only while [shown]; still measured, so it keeps its space and stays composed. Read at placement time. */
internal fun Modifier.placedWhen(shown: androidx.compose.runtime.State<Boolean>): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height) { if (shown.value) placeable.place(0, 0) }
}

/**
 * Under the codec pill and the translation button, while a panel is open: a blur of the panel's content (the lyrics behind them),
 * with nothing under it, so where there is no text it is just the button's own tint. Only where live blur is on; elsewhere the
 * lyrics are simply not cut out and show behind.
 */
@Composable
internal fun FrostLayer(panel: PanelState, modifier: Modifier = Modifier) {
    if (!liveChromeBlur(panel.frost)) return
    androidx.compose.foundation.layout.Box(
        modifier.graphicsLayer { alpha = panel.q() }.hazeBlur(
            input = HazeInput.Sources(panel.frost.haze, selection = HazeSourceSelection.All),
            style = HazeBlurStyle {
                blurEnabled(true)
                backgroundColor(Color.Transparent)
                blurRadius(18.dp)
                noiseFactor(0f)
            },
            performanceMode = HazePerformanceMode.Performance,
        ),
    )
}
