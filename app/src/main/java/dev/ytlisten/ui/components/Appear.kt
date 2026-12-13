package dev.ytlisten.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.Motion
import kotlinx.coroutines.delay

/**
 * Tracks which rows of a list have already made their entrance. Only rows that show up within a
 * moment of the list itself (its first screenful) cascade in; anything scrolled to later simply
 * appears. Pass a [key] that changes with the content, such as a search query, to replay it.
 */
@Stable
class Appearance internal constructor() {
    internal val seen = HashSet<Any>()
    internal var started = 0L
    internal var order = 0
}

@Composable
fun rememberAppearance(key: Any? = Unit): Appearance = remember(key) { Appearance() }

private const val WINDOW_NS = 900_000_000L
private const val MAX_STAGGERED = 12

/** Rows rise and fade in one after another the first time the list is shown. */
fun Modifier.appear(appearance: Appearance, key: Any): Modifier = composed {
    val still = LocalReduceMotion.current
    val slot = remember(appearance, key) {
        val now = System.nanoTime()
        if (appearance.started == 0L) appearance.started = now
        val fresh = appearance.seen.add(key) && now - appearance.started < WINDOW_NS
        if (fresh && appearance.order < MAX_STAGGERED) appearance.order++ else -1
    }
    if (slot < 0 || still) return@composed Modifier
    val progress = remember(appearance, key) { Animatable(0f) }
    LaunchedEffect(appearance, key) {
        delay(slot * 38L)
        progress.animateTo(1f, Motion.springy())
    }
    Modifier.graphicsLayer {
        val p = progress.value
        alpha = p.coerceIn(0f, 1f)
        translationY = (1f - p) * 28.dp.toPx()
        val s = 0.96f + 0.04f * p
        scaleX = s
        scaleY = s
    }
}
