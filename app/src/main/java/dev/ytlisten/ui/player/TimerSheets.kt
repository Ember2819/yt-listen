package dev.ytlisten.ui.player

import dev.ytlisten.ui.components.CircleSize
import dev.ytlisten.ui.components.CircleStyle
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.ytlisten.core.PlayerState
import dev.ytlisten.ui.common.LocalDeps
import dev.ytlisten.ui.common.formatSpeed
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.components.PillStyle
import dev.ytlisten.ui.components.Chip
import dev.ytlisten.ui.components.Hairline
import dev.ytlisten.ui.components.SeekBar
import dev.ytlisten.ui.components.SheetAction
import dev.ytlisten.ui.components.PillButton
import dev.ytlisten.ui.components.CircleIconButton
import dev.ytlisten.ui.components.SlateSheet
import dev.ytlisten.ui.theme.Slate
import kotlin.math.roundToInt

private val presets = listOf(15, 30, 45, 60)

@Composable
internal fun SleepTimerSheet(state: PlayerState, onDismiss: () -> Unit) {
    val player = LocalDeps.current.player
    val haptics = rememberHaptics()
    val remaining = rememberRemaining(state.sleepTimerEndsAt)
    var custom by rememberSaveable { mutableIntStateOf(20) }
    val active = state.sleepTimerEndsAt != null || state.sleepAtEndOfTrack

    fun minutes(value: Int) {
        player.setSleepAtEndOfTrack(false)
        player.setSleepTimer(value)
        haptics.confirm()
    }

    SlateSheet(onDismiss) { close ->
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 12.dp)) {
            PlayerSheetHeader("Sleep timer", null)
            if (active) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(remaining ?: "End of track", style = if (remaining != null) Slate.type.monoLarge else Slate.type.headline, color = Slate.colors.accent)
                        Text(
                            if (remaining != null) "Until playback pauses" else "Playback pauses when this finishes",
                            style = Slate.type.small,
                            color = Slate.colors.textSecondary,
                        )
                    }
                    PillButton("Turn off", {
                        player.setSleepTimer(0)
                        player.setSleepAtEndOfTrack(false)
                    }, style = PillStyle.Secondary)
                }
                Hairline(Modifier.padding(top = 6.dp))
            }
            presets.forEach { value ->
                SheetAction(Icons.Rounded.Bedtime, "$value minutes", { close { minutes(value) } })
            }
            SheetAction(
                if (state.sleepAtEndOfTrack) Icons.Rounded.Check else Icons.Rounded.MusicNote,
                "End of track",
                {
                    close {
                        player.setSleepTimer(0)
                        player.setSleepAtEndOfTrack(true)
                    }
                },
            )
            Hairline()
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Custom", Modifier.weight(1f), style = Slate.type.body)
                CircleIconButton(Icons.Rounded.Remove, "Less time", {
                    custom = (custom - 5).coerceAtLeast(5)
                }, style = CircleStyle.Outline, size = CircleSize.S)
                Text("$custom min", Modifier.widthIn(min = 64.dp), style = Slate.type.mono, textAlign = TextAlign.Center)
                CircleIconButton(Icons.Rounded.Add, "More time", {
                    custom = (custom + 5).coerceAtMost(240)
                }, style = CircleStyle.Outline, size = CircleSize.S)
                Spacer(Modifier.width(4.dp))
                PillButton("Start", { close { minutes(custom) } }, haptic = false)
            }
        }
    }
}

private val speeds = listOf(0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
private const val MIN_SPEED = 0.5f
private const val MAX_SPEED = 3f

@Composable
internal fun SpeedSheet(state: PlayerState, onDismiss: () -> Unit) {
    val player = LocalDeps.current.player
    val haptics = rememberHaptics()
    var scrub by remember { mutableStateOf<Float?>(null) }
    fun toSpeed(fraction: Float) = ((MIN_SPEED + fraction * (MAX_SPEED - MIN_SPEED)) * 20).roundToInt() / 20f
    val shown = scrub?.let(::toSpeed) ?: state.speed

    SlateSheet(onDismiss) { _ ->
        Column(Modifier.navigationBarsPadding().padding(bottom = 18.dp)) {
            PlayerSheetHeader("Playback speed", null)
            Text(
                formatSpeed(shown),
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                style = Slate.type.monoLarge,
                textAlign = TextAlign.Center,
            )
            SeekBar(
                fraction = { (state.speed - MIN_SPEED) / (MAX_SPEED - MIN_SPEED) },
                onSeek = { player.setSpeed(toSpeed(it)) },
                onScrub = {
                    if (it != null && scrub != null && toSpeed(it) != toSpeed(scrub!!)) haptics.tick()
                    scrub = it
                },
                description = "Playback speed",
                modifier = Modifier.padding(horizontal = 14.dp),
            )
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
                Text(formatSpeed(MIN_SPEED), style = Slate.type.mono, color = Slate.colors.textTertiary)
                Spacer(Modifier.weight(1f))
                Text(formatSpeed(MAX_SPEED), style = Slate.type.mono, color = Slate.colors.textTertiary)
            }
            Spacer(Modifier.height(14.dp))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                speeds.forEach { speed ->
                    Chip(formatSpeed(speed), kotlin.math.abs(state.speed - speed) < 0.01f, { player.setSpeed(speed) })
                }
            }
        }
    }
}
