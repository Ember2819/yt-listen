package dev.ytlisten.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxSize
import dev.ytlisten.ui.shapes.Shapes
import dev.ytlisten.ui.dither.DitherIllustration
import dev.ytlisten.ui.dither.Illustration
import dev.ytlisten.ui.dither.ditherSkeleton
import dev.ytlisten.ui.dither.rememberShimmerPhase
import dev.ytlisten.ui.theme.Radius
import dev.ytlisten.ui.theme.Slate

@Composable
fun EmptyState(
    illustration: Illustration,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: () -> Unit = {},
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // The illustration sits in two outlined shapes turning opposite ways.
        Box(Modifier.size(196.dp), contentAlignment = Alignment.Center) {
            SpinningOutline(Shapes.Cookie12, Modifier.fillMaxSize(), color = Slate.colors.hairlineStrong, periodMs = 30_000)
            SpinningOutline(Shapes.Clover8, Modifier.size(168.dp), color = Slate.colors.accent.copy(alpha = 0.35f), periodMs = 22_000, reverse = true)
            DitherIllustration(illustration, size = 120.dp)
        }
        Spacer(Modifier.height(22.dp))
        Text(title, style = Slate.type.headline, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(body, Modifier.widthIn(max = 300.dp), style = Slate.type.body, color = Slate.colors.textSecondary, textAlign = TextAlign.Center)
        if (actionLabel != null) {
            Spacer(Modifier.height(22.dp))
            PillButton(actionLabel, onAction, style = PillStyle.Secondary)
        }
    }
}

@Composable
fun ErrorState(message: String, onRetry: (() -> Unit)?, modifier: Modifier = Modifier, title: String = "Couldn't load this") {
    EmptyState(
        Illustration.Signal,
        title,
        message,
        modifier,
        actionLabel = if (onRetry != null) "Try again" else null,
        onAction = onRetry ?: {},
    )
}

@Composable
fun InlineError(message: String, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(message, Modifier.weight(1f), style = Slate.type.small, color = Slate.colors.textSecondary)
        Spacer(Modifier.width(12.dp))
        PillButton("Retry", onRetry, style = PillStyle.Secondary, icon = Icons.Rounded.Refresh)
    }
}

@Composable
fun SkeletonBlock(phase: State<Float>, modifier: Modifier, radius: Dp = Radius.xs) {
    Box(modifier.clip(RoundedCornerShape(radius)).ditherSkeleton(phase))
}

enum class SkeletonKind { Video, Track, Channel }

@Composable
fun SkeletonRows(kind: SkeletonKind, rows: Int, modifier: Modifier = Modifier) {
    val phase = rememberShimmerPhase()
    Column(modifier.semantics { contentDescription = "Loading" }) {
        repeat(rows) { index ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                when (kind) {
                    SkeletonKind.Video -> SkeletonBlock(phase, Modifier.size(120.dp, 68.dp), Radius.s)
                    SkeletonKind.Track -> SkeletonBlock(phase, Modifier.size(52.dp), Radius.s)
                    SkeletonKind.Channel -> Box(Modifier.size(52.dp).clip(CircleShape).ditherSkeleton(phase))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SkeletonBlock(phase, Modifier.fillMaxWidth(if (index % 2 == 0) 0.92f else 0.7f).height(12.dp))
                    SkeletonBlock(phase, Modifier.fillMaxWidth(if (index % 3 == 0) 0.4f else 0.55f).height(10.dp))
                }
            }
        }
    }
}
