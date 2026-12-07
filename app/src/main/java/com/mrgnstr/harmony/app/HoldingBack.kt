package com.mrgnstr.harmony.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.NavigationEventHandler
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.NavigationEventInput
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner

/**
 * How much of a back transition a finger can drive: the drag's progress (0..1) is scaled into 0..[HoldShare], the "hold" (the page
 * shrinks and leans, the one below comes into view), and only letting go plays the rest (the page leaves). NavDisplay seeks its
 * transition with the system's raw progress, which HyperOS takes to 1 after half the screen's width: the page then left entirely
 * under a finger that was still down, with no hold at all.
 */
internal const val HoldShare = 0.5f

/**
 * A back dispatcher for a NavDisplay that passes on the [LocalNavigationEventDispatcherOwner]'s back events with their progress scaled
 * by [HoldShare]. It takes events only while something under it can go back (the NavDisplay with more than one page, or a page's own
 * handler), so otherwise they go on to whatever else handles back.
 */
@Composable
internal fun rememberHoldingBackOwner(): NavigationEventDispatcherOwner {
    val parent = LocalNavigationEventDispatcherOwner.current?.navigationEventDispatcher
    val relay = remember { HoldingBackRelay() }
    DisposableEffect(parent, relay) {
        parent?.addHandler(relay.handler)
        onDispose { relay.handler.remove() }
    }
    return relay
}

private class HoldingBackRelay : NavigationEventDispatcherOwner {
    private val input: Relay = Relay()

    val handler: NavigationEventHandler<NavigationEventInfo> = Handler()

    private inner class Handler : NavigationEventHandler<NavigationEventInfo>(NavigationEventInfo.None, false) {
        override fun onBackStarted(event: NavigationEvent) = input.started(event.held())
        override fun onBackProgressed(event: NavigationEvent) = input.progressed(event.held())
        override fun onBackCompleted() = input.completed()
        override fun onBackCancelled() = input.cancelled()
    }

    private inner class Relay : NavigationEventInput() {
        fun started(event: NavigationEvent) = dispatchOnBackStarted(event)
        fun progressed(event: NavigationEvent) = dispatchOnBackProgressed(event)
        fun completed() = dispatchOnBackCompleted()
        fun cancelled() = dispatchOnBackCancelled()
        override fun onHasEnabledHandlersChanged(hasEnabledHandlers: Boolean) { handler.isBackEnabled = hasEnabledHandlers }
    }

    override val navigationEventDispatcher: NavigationEventDispatcher = NavigationEventDispatcher().also { it.addInput(input) }
}

private fun NavigationEvent.held() = NavigationEvent(
    touchX = touchX, touchY = touchY, progress = progress * HoldShare, swipeEdge = swipeEdge, frameTimeMillis = frameTimeMillis,
)
