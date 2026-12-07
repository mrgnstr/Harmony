package com.mrgnstr.harmony.app

import android.os.SystemClock
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.rememberNavigationEventDispatcherOwner
import com.mrgnstr.harmony.core.designsystem.LocalBottomBarInset
import com.mrgnstr.harmony.core.designsystem.LocalSideInsets
import com.mrgnstr.harmony.core.designsystem.SideInsets
import com.mrgnstr.harmony.feature.settings.SettingsPage
import com.mrgnstr.harmony.feature.settings.SettingsRoute

/** The bottom of the settings layer's back stack: nothing, so the app shows through while Settings is closed. */
private data object Underneath

/** Its own scope, so the state it reads recomposes only this box. */
@Composable
private fun Backdrop(visible: () -> Boolean) {
    if (visible()) Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface))
}

/**
 * Settings over the whole app, like a system settings screen: its pages push and go back among themselves, and going back from the
 * first one uncovers the app exactly as it was (the tab bar and the mini player never move). The bottom of its back stack is an
 * empty page ([Underneath]), so opening and closing are the same push and back motions as everywhere else, predictive back included.
 *
 * Pages wear the app's own colours (no page claims one here) and keep clear of nothing but the system bars. The pages share the
 * activity's [com.mrgnstr.harmony.feature.settings.SettingsViewModel] (no per-entry view model stores).
 */
@Composable
internal fun SettingsLayer(
    nav: SettingsNavigator,
    sideInsets: SideInsets,
    bottomInset: Dp,
    backBlur: Boolean,
    underBlur: MutableFloatState,
    onOpenGallery: () -> Unit,
) {
    // Its own back dispatcher, on only while it is open (the tabs' are off meanwhile).
    val dispatcher = rememberNavigationEventDispatcherOwner(enabled = nav.isOpen)
    CompositionLocalProvider(
        LocalNavigationEventDispatcherOwner provides dispatcher,
        LocalSideInsets provides sideInsets,
        LocalBottomBarInset provides bottomInset,
    ) {
        val backProgress = rememberBackProgress()
        val backGesture = remember { derivedStateOf { backProgress.value != null } }
        val lastGestureAt = remember { LongArray(1) }
        LaunchedEffect(backProgress) { snapshotFlow { backProgress.value }.collect { if (it != null) lastGestureAt[0] = SystemClock.uptimeMillis() } }
        val backStack: List<Any> = listOf<Any>(Underneath) + nav.stack
        // Pages fade as they come and go (a back's page below starts at 60%): between two settings pages that would show the app
        // through them, so a surface lies under the layer whenever the empty bottom entry is not composed, which is only while
        // Settings opens or closes (and while it is closed). Written from effects: a state written in a transition spec snapped
        // the transition instead of animating it.
        val underneathShown = remember { mutableStateOf(true) }
        Backdrop { nav.isOpen && !underneathShown.value }
        // Remembered, like the tabs' entry provider: the entries are built once, and read what changes through states.
        val blurOn = rememberUpdatedState(backBlur)
        val openGallery = rememberUpdatedState(onOpenGallery)
        val entryProvider = remember(nav) {
            { key: Any ->
                NavEntry(key) {
                    if (key == Underneath) {
                        // Comes back in only when Settings closes: the app under it comes into focus over the whole motion, as
                        // BackEffects does for a page a back uncovers (the gesture seeks it).
                        val transition = LocalNavAnimatedContentScope.current.transition
                        val ms = if (backGesture.value || nav.lastBackByGesture) GestureMs else BackMs
                        val blur by transition.animateDp(
                            transitionSpec = { tween(if (initialState == EnterExitState.PreEnter) ms else 0, easing = LinearEasing) },
                            label = "under-settings-blur",
                        ) { state -> if (state == EnterExitState.PreEnter && blurOn.value) BackBlur else 0.dp }
                        val px = with(LocalDensity.current) { blur.toPx() }
                        SideEffect { underBlur.floatValue = px }
                        DisposableEffect(Unit) {
                            underneathShown.value = true
                            onDispose { underBlur.floatValue = 0f; underneathShown.value = false }
                        }
                    }
                    if (key is SettingsPage) {
                        val leavingBack = key !in nav.stack || nav.stack.lastOrNull() == key
                        BackEffects(
                            leavingBack, backing = nav.lastWasBack || backGesture.value, blurred = blurOn.value,
                            ms = if (backGesture.value || nav.lastBackByGesture) GestureMs else BackMs,
                        ) {
                            // A page takes every touch, so nothing reaches the app under it.
                            Box(Modifier.fillMaxSize().pointerInput(Unit) {}) {
                                SettingsRoute(
                                    page = key,
                                    onOpen = nav::push,
                                    onBack = { nav.pop() },
                                    onOpenGallery = { openGallery.value() },
                                )
                            }
                        }
                    }
                }
            }
        }
        // A finger only drives the hold; letting go plays the rest (HoldingBack.kt).
        CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides rememberHoldingBackOwner()) {
        NavDisplay(
            backStack = backStack,
            modifier = Modifier.fillMaxSize(),
            onBack = { nav.pop(byGesture = SystemClock.uptimeMillis() - lastGestureAt[0] < 600) },
            entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator()),
            entryProvider = entryProvider,
            transitionSpec = { pushTransition() },
            popTransitionSpec = { backTransition(gesture = false) },
            predictivePopTransitionSpec = { edge -> backTransition(gesture = true, fromRight = edge == NavigationEvent.EDGE_RIGHT) },
        )
        }
    }
}
