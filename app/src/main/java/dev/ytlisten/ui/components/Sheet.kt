package dev.ytlisten.ui.components

import androidx.compose.foundation.focusGroup
import dev.ytlisten.platform.PredictiveBackHandler
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Slate
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private val SheetShape = RoundedCornerShape(28.dp)
private val SheetGap = 8.dp
private const val FLING = 1100f

/** How far a sheet is from open: 0 resting, 1 gone below the screen. */
@Stable
private class SheetPosition(private val scope: CoroutineScope) {
    var hidden by mutableFloatStateOf(1f)
        private set
    var closing by mutableStateOf(false)

    /** Measured height of the sheet in pixels. */
    var height = 1f
    private var motion: Job? = null

    fun dragBy(delta: Float) {
        if (closing) return
        motion?.cancel()
        hidden = (hidden + delta / height).coerceIn(0f, 1f)
    }

    fun moveTo(target: Float, spec: AnimationSpec<Float>, velocity: Float = 0f): Job {
        motion?.cancel()
        return scope.launch {
            animate(hidden, target, velocity, spec) { value, _ -> hidden = value }
        }.also { motion = it }
    }
}

/** What the touch now on a sheet has done so far. */
private class ScrollGesture {
    var pressing = false
    var scrolledContent = false
}

/**
 * The app's bottom sheet: a detached card that springs up over a scrim. It can be dragged or
 * flung away, from its body or from the top of a list inside it, and follows the back gesture.
 * Content receives a `close` function that animates the sheet away and then runs the follow-up.
 */
@Composable
fun SlateSheet(
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.(close: (then: () -> Unit) -> Unit) -> Unit,
) {
    val dismiss by rememberUpdatedState(onDismiss)
    Overlay { visible, remove -> SheetLayer(visible, remove, { dismiss() }, content) }
}

@Composable
private fun SheetLayer(
    visible: Boolean,
    remove: () -> Unit,
    dismiss: () -> Unit,
    content: @Composable ColumnScope.(close: (then: () -> Unit) -> Unit) -> Unit,
) {
    val colors = Slate.colors
    val scope = rememberCoroutineScope()
    val position = remember { SheetPosition(scope) }
    val still = LocalReduceMotion.current
    val enter: AnimationSpec<Float> = if (still) snap() else Motion.sheet()
    val exit: AnimationSpec<Float> = if (still) snap() else tween(200)
    val focus = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }

    LaunchedEffect(visible) {
        if (visible) {
            position.moveTo(0f, enter).join()
        } else {
            if (focused) focus.clearFocus()
            position.moveTo(1f, exit).join()
            remove()
        }
    }

    val close: (() -> Unit) -> Unit = { then ->
        if (visible && !position.closing) {
            position.closing = true
            if (focused) focus.clearFocus()
            position.moveTo(1f, exit).invokeOnCompletion {
                dismiss()
                then()
            }
        }
    }
    val latestClose by rememberUpdatedState(close)

    fun settle(velocity: Float) {
        if (velocity > FLING || (position.hidden > 0.35f && velocity > -400f)) latestClose {}
        else position.moveTo(0f, enter, velocity / position.height)
    }

    PredictiveBackHandler(visible && !position.closing) { events ->
        try {
            events.collect { position.moveTo(it.progress * 0.2f, snap()) }
            latestClose {}
        } catch (e: CancellationException) {
            position.moveTo(0f, enter)
            throw e
        }
    }

    // A list already at its top hands a downward drag to the sheet. A gesture that scrolled the
    // list never does, so flicking back to the top cannot carry on into closing the sheet.
    val gesture = remember { ScrollGesture() }
    val nested = remember(position) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (!gesture.pressing || source != NestedScrollSource.UserInput || available.y >= 0f || position.hidden <= 0f) return Offset.Zero
                val used = max(available.y, -position.hidden * position.height)
                position.dragBy(used)
                return Offset(0f, used)
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (!gesture.pressing || source != NestedScrollSource.UserInput) return Offset.Zero
                if (consumed.y != 0f) gesture.scrolledContent = true
                if (gesture.scrolledContent || available.y <= 0f) return Offset.Zero
                position.dragBy(available.y)
                return Offset(0f, available.y)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (position.hidden <= 0f || position.closing) return Velocity.Zero
                settle(available.y)
                return available
            }
        }
    }

    val drag = rememberDraggableState { position.dragBy(it) }
    val density = LocalDensity.current
    val bottomInsets = WindowInsets.navigationBars.union(WindowInsets.ime)

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .drawBehind { drawRect(ScrimColor, alpha = SCRIM_ALPHA * (1f - position.hidden).coerceIn(0f, 1f)) }
                .then(if (visible) Modifier.pointerInput(Unit) { detectTapGestures { latestClose {} } } else Modifier),
        )
        Box(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .windowInsetsPadding(bottomInsets)
                .padding(SheetGap),
            contentAlignment = Alignment.BottomCenter,
        ) {
            // Travel past the sheet's own height, so it clears the gap and system bar beneath it.
            val below = bottomInsets.getBottom(density) + with(density) { SheetGap.toPx() }
            Column(
                Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .onSizeChanged { position.height = it.height.toFloat().coerceAtLeast(1f) }
                    .graphicsLayer { translationY = position.hidden * (size.height + below) }
                    .clip(SheetShape)
                    .background(colors.surface)
                    .border(Dp.Hairline, colors.hairlineStrong, SheetShape)
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            gesture.scrolledContent = false
                            // A mouse wheel doesn't release with a fling. It must only scroll the
                            // content, never interrupt the sheet animation or start a drag.
                            gesture.pressing = true
                            try {
                                do {
                                    val event = awaitPointerEvent(PointerEventPass.Final)
                                } while (event.changes.any { it.pressed })
                            } finally {
                                gesture.pressing = false
                            }
                        }
                    }
                    .nestedScroll(nested)
                    .draggable(drag, Orientation.Vertical, onDragStopped = { settle(it) })
                    .onFocusChanged { focused = it.hasFocus }
                    .focusGroup()
                    .semantics {
                        isTraversalGroup = true
                        paneTitle = "Sheet"
                        dismiss {
                            latestClose {}
                            true
                        }
                    },
            ) {
                Box(Modifier.fillMaxWidth().height(24.dp), contentAlignment = Alignment.Center) {
                    // The handle stretches as the sheet is pulled away.
                    Box(
                        Modifier
                            .size(40.dp, 5.dp)
                            .graphicsLayer { scaleX = 1f + position.hidden.coerceIn(0f, 1f) * 0.8f }
                            .clip(CircleShape)
                            .background(colors.hairlineStrong),
                    )
                }
                content(close)
            }
        }
    }
}
