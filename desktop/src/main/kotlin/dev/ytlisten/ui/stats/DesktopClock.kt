package dev.ytlisten.ui.stats

import dev.ytlisten.platform.PlatformContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** Java has no cross-platform clock-change broadcast. Recheck while the stats screen is visible. */
internal fun systemClockChanges(context: PlatformContext): Flow<Unit> = flow {
    while (true) {
        emit(Unit)
        delay(30_000)
    }
}
