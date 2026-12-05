package dev.ytlisten.ui.player

import dev.ytlisten.core.PlayerController
import dev.ytlisten.core.PlayerState
import dev.ytlisten.core.RepeatMode
import kotlin.math.abs
import kotlin.math.sign

/**
 * Which way a finished sideways swipe goes: -1, 1, or 0 to stay. A fling decides on its own, but one
 * thrown back against the displacement is a change of mind and cancels.
 */
internal fun swipeDirection(offset: Float, velocity: Float, distance: Float, fling: Float): Int = when {
    abs(velocity) > fling -> if (velocity * offset > 0f) sign(offset).toInt() else 0
    abs(offset) > distance -> sign(offset).toInt()
    else -> 0
}

/** Whether there is another track to swipe to. */
internal fun PlayerState.canSkip(forward: Boolean): Boolean {
    if (queue.size < 2) return false
    if (repeat == RepeatMode.ALL) return true
    return if (forward) currentIndex < queue.lastIndex else currentIndex > 0
}

/**
 * Changes track for a swipe. Unlike the previous button, swiping back always lands on the earlier
 * track: rewinding first stops the player from merely restarting the current one.
 */
internal fun PlayerController.swipeSkip(forward: Boolean) {
    if (forward) {
        next()
    } else {
        seekTo(0)
        previous()
    }
}
