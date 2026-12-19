package dev.ytlisten.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.Track
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.Slate
import kotlin.math.roundToInt

fun downloadStatusText(track: Track): String = when (track.downloadState) {
    DownloadState.QUEUED -> "Queued"
    DownloadState.RESOLVING -> "Finding audio"
    DownloadState.DOWNLOADING -> "Downloading ${(track.progress.coerceIn(0f, 1f) * 100).roundToInt()}%"
    DownloadState.FAILED -> track.errorMessage?.takeIf { it.isNotBlank() }?.let { "Failed · $it" } ?: "Download failed"
    DownloadState.PAUSED -> "Paused"
    DownloadState.STREAMING -> "Streaming"
    DownloadState.DONE -> "On device"
}

@Composable
private fun rememberSpin(): State<Float> {
    if (LocalReduceMotion.current) return remember { mutableFloatStateOf(0f) }
    return rememberInfiniteTransition(label = "spin").animateFloat(
        0f,
        360f,
        infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Restart),
        label = "angle",
    )
}

/**
 * Per-track download state. Tapping cancels an active download and retries a failed or paused
 * one. Finished downloads show a small, quiet mark.
 */
@Composable
fun DownloadIndicator(track: Track, onRetry: () -> Unit, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    val colors = Slate.colors
    if (track.downloadState == DownloadState.DONE) {
        Box(modifier.size(24.dp), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.DownloadDone, "Downloaded", Modifier.size(16.dp), tint = colors.textTertiary)
        }
        return
    }
    if (track.downloadState == DownloadState.STREAMING) {
        CircleIconButton(Icons.Rounded.ArrowDownward, "Download for offline listening", onRetry, modifier, size = CircleSize.S)
        return
    }
    val retry = track.downloadState == DownloadState.FAILED || track.downloadState == DownloadState.PAUSED
    val label = when (track.downloadState) {
        DownloadState.FAILED -> "Download failed. Retry"
        DownloadState.PAUSED -> "Download paused. Resume"
        else -> "${downloadStatusText(track)}. Cancel download"
    }
    val progress = animateFloatAsState(track.progress.coerceIn(0f, 1f), tween(300), label = "progress")
    Box(
        modifier
            .size(40.dp)
            .clip(CircleShape)
            .tappable(if (retry) onRetry else onCancel, scale = 0.86f, role = Role.Button)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        val spin = if (track.downloadState == DownloadState.RESOLVING) rememberSpin() else null
        Canvas(Modifier.size(26.dp)) {
            val stroke = 1.6.dp.toPx()
            val inset = Offset(stroke / 2, stroke / 2)
            val arc = Size(size.width - stroke, size.height - stroke)
            when (track.downloadState) {
                DownloadState.QUEUED -> drawCircle(
                    colors.textTertiary,
                    radius = arc.width / 2,
                    style = Stroke(stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))),
                )
                DownloadState.RESOLVING -> {
                    drawCircle(colors.hairline, radius = arc.width / 2, style = Stroke(stroke))
                    drawArc(colors.accent, (spin?.value ?: 0f) - 90f, 80f, false, inset, arc, style = Stroke(stroke, cap = StrokeCap.Round))
                }
                DownloadState.DOWNLOADING -> {
                    drawCircle(colors.hairlineStrong, radius = arc.width / 2, style = Stroke(stroke))
                    drawArc(colors.accent, -90f, 360f * progress.value, false, inset, arc, style = Stroke(stroke, cap = StrokeCap.Round))
                }
                DownloadState.FAILED -> drawCircle(colors.danger, radius = arc.width / 2, style = Stroke(stroke), alpha = 0.55f)
                else -> drawCircle(colors.hairlineStrong, radius = arc.width / 2, style = Stroke(stroke))
            }
        }
        val icon = when (track.downloadState) {
            DownloadState.FAILED -> Icons.Rounded.Refresh
            DownloadState.PAUSED -> Icons.Rounded.PlayArrow
            else -> Icons.Rounded.Close
        }
        Icon(
            icon,
            null,
            Modifier.size(if (retry) 15.dp else 11.dp),
            tint = if (track.downloadState == DownloadState.FAILED) colors.danger else colors.textSecondary,
        )
    }
}
