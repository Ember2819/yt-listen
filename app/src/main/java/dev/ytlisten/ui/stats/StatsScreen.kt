package dev.ytlisten.ui.stats

import kotlinx.coroutines.delay
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import design.dither.components.CircleIconButton
import design.dither.components.EmptyState
import design.dither.components.Overline
import design.dither.components.ScreenHeader
import design.dither.components.SectionHeader
import design.dither.components.SpinningOutline
import design.dither.components.drawPolygon
import design.dither.dither.Illustration
import design.dither.dither.ditherTexture
import design.dither.shapes.Shapes
import design.dither.theme.Dither
import design.dither.theme.LocalReduceMotion
import design.dither.theme.Motion
import design.dither.theme.Radius
import dev.ytlisten.core.ListeningStats
import dev.ytlisten.core.TopItem
import dev.ytlisten.ui.common.LocalBottomInset
import dev.ytlisten.ui.common.LocalNav
import dev.ytlisten.ui.common.depsViewModel
import dev.ytlisten.ui.common.plural
import dev.ytlisten.ui.components.ConfirmDialog
import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

@Composable
fun StatsScreen() {
    val model = depsViewModel { deps, app -> StatsViewModel(deps, app) }
    val stats by model.stats.collectAsStateWithLifecycle()
    val nav = LocalNav.current
    val bottom = LocalBottomInset.current
    var confirmReset by rememberSaveable { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Listening stats", onBack = nav::back) {
            if (stats?.isEmpty == false) {
                CircleIconButton(Icons.Rounded.RestartAlt, "Reset stats", { confirmReset = true }, tint = Dither.colors.textSecondary)
            }
        }
        val s = stats ?: return@Column
        if (s.isEmpty) {
            EmptyState(
                Illustration.Wave,
                "Nothing counted yet",
                "Play something and your listening time shows up here. Counting starts from this version on.",
            )
            return@Column
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = bottom + 16.dp)) {
            Hero(s)
            TileGrid(
                listOf(
                    "Today" to minutes(s.todayMs),
                    "Last 7 days" to minutes(s.weekMs),
                    "Last 30 days" to minutes(s.monthMs),
                    "Daily average" to minutes(if (s.activeDays > 0) s.totalMs / s.activeDays else 0),
                ),
                unit = "min",
            )
            Spacer(Modifier.height(10.dp))
            TileGrid(
                listOf(
                    "Plays" to count(s.plays.toLong()),
                    "Tracks" to count(s.distinctTracks.toLong()),
                    "Current streak" to count(s.currentStreak.toLong()),
                    "Longest streak" to count(s.longestStreak.toLong()),
                ),
                unit = null,
                units = listOf(null, null, if (s.currentStreak == 1) "day" else "days", if (s.longestStreak == 1) "day" else "days"),
            )
            SectionHeader("Last 14 days", Modifier.padding(top = 18.dp))
            DayBars(s.lastDays)
            if (s.topTracks.isNotEmpty()) {
                SectionHeader("Top tracks", Modifier.padding(top = 14.dp))
                s.topTracks.forEachIndexed { i, t -> TopRow(i + 1, t, t.subtitle) }
            }
            if (s.topChannels.isNotEmpty()) {
                SectionHeader("Top channels", Modifier.padding(top = 14.dp))
                s.topChannels.forEachIndexed { i, c -> TopRow(i + 1, c, plural(c.plays, "play")) }
            }
        }
    }

    if (confirmReset) {
        ConfirmDialog(
            "Reset listening stats?",
            "This clears every minute and play counted so far. Your library and play counts on tracks stay as they are.",
            "Reset",
            model::reset,
            { confirmReset = false },
            danger = true,
        )
    }
}

private fun minutes(ms: Long): String = when {
    ms <= 0 -> "0"
    ms < 60_000 -> "<1"
    else -> count(ms / 60_000)
}

private fun count(n: Long): String = NumberFormat.getIntegerInstance().format(n)

@Composable
private fun Hero(s: ListeningStats) {
    val since = s.firstDay?.let { LocalDate.ofEpochDay(it).format(DateTimeFormatter.ofPattern("MMM d, yyyy")) }
    val hours = s.totalMs / 3_600_000.0
    val shape = RoundedCornerShape(Radius.xl)
    Box(
        Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(Dither.colors.accentWash)
            .semantics(mergeDescendants = true) {},
    ) {
        // Two outlined shapes turn slowly in the corner of the card.
        SpinningOutline(
            Shapes.Sunny,
            Modifier.align(Alignment.CenterEnd).offset(x = 48.dp).size(180.dp),
            color = Dither.colors.accent.copy(alpha = 0.35f),
            periodMs = 40_000,
        )
        SpinningOutline(
            Shapes.Cookie9,
            Modifier.align(Alignment.CenterEnd).offset(x = 20.dp).size(120.dp),
            color = Dither.colors.accent.copy(alpha = 0.25f),
            periodMs = 28_000,
            reverse = true,
        )
        Column(Modifier.padding(horizontal = 20.dp, vertical = 18.dp)) {
        Overline("Minutes listened", color = Dither.colors.accent)
        Text(minutes(s.totalMs), style = Dither.type.monoLarge)
        Text(
            buildString {
                if (hours >= 1) append(String.format(Locale.getDefault(), "%.1f hours", hours)).append(" · ")
                append(plural(s.activeDays, "day"))
                if (since != null) append(" since ").append(since)
            },
            style = Dither.type.small,
            color = Dither.colors.textSecondary,
        )
        }
    }
}

@Composable
private fun TileGrid(items: List<Pair<String, String>>, unit: String?, units: List<String?> = List(items.size) { unit }) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items.chunked(2).forEachIndexed { row, pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                pair.forEachIndexed { col, (label, value) ->
                    Tile(label, value, units[row * 2 + col], Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun Tile(label: String, value: String, unit: String?, modifier: Modifier) {
    val shape = RoundedCornerShape(Radius.l)
    Column(
        modifier
            .clip(shape)
            .background(Dither.colors.surface)
            .border(1.dp, Dither.colors.hairline, shape)
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .semantics(mergeDescendants = true) {},
    ) {
        Overline(label)
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, style = Dither.type.headline, maxLines = 1)
            if (unit != null) {
                Spacer(Modifier.width(4.dp))
                Text(unit, style = Dither.type.mono, color = Dither.colors.textTertiary, modifier = Modifier.padding(bottom = 3.dp))
            }
        }
    }
}

@Composable
private fun DayBars(days: List<Long>) {
    val today = LocalDate.now()
    val max = days.maxOrNull()?.takeIf { it > 0 } ?: 1L
    val reduceMotion = LocalReduceMotion.current
    val summary = "Last 14 days: " + days.mapIndexed { i, ms ->
        val d = today.minusDays((days.lastIndex - i).toLong())
        "${d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())} ${d.dayOfMonth}, ${minutes(ms)} min"
    }.joinToString("; ")
    Column(Modifier.padding(horizontal = 16.dp).clearAndSetSemantics { contentDescription = summary }) {
        Row(
            Modifier.fillMaxWidth().height(120.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            days.forEachIndexed { i, ms ->
                val isToday = i == days.lastIndex
                val target = if (ms <= 0) 0f else (ms.toFloat() / max).coerceIn(0.06f, 1f)
                // Bars spring up one after another when the screen opens.
                val grown = remember { Animatable(if (reduceMotion) 1f else 0f) }
                LaunchedEffect(Unit) {
                    if (reduceMotion) return@LaunchedEffect
                    delay(120L + i * 35L)
                    grown.animateTo(1f, Motion.springy())
                }
                val settled by animateFloatAsState(target, if (reduceMotion) snap() else Motion.gentle(), label = "bar")
                val fraction = (settled * grown.value).coerceIn(0f, 1f)
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.BottomCenter) {
                    // A hairline floor so empty days still read as days.
                    Box(Modifier.fillMaxWidth().height(2.dp).clip(RoundedCornerShape(1.dp)).background(Dither.colors.hairline))
                    if (fraction > 0f) {
                        val shape = RoundedCornerShape(50)
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .fillMaxHeight(fraction)
                                .clip(shape)
                                .then(
                                    if (isToday) Modifier.background(Dither.colors.accent)
                                    else Modifier.background(Dither.colors.raised).ditherTexture(Dither.colors.accent, 0.55f),
                                ),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            days.indices.forEach { i ->
                val d = today.minusDays((days.lastIndex - i).toLong())
                Text(
                    d.dayOfWeek.getDisplayName(TextStyle.NARROW, Locale.getDefault()),
                    Modifier.weight(1f),
                    style = Dither.type.monoSmall,
                    color = if (i == days.lastIndex) Dither.colors.text else Dither.colors.textTertiary,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun TopRow(rank: Int, item: TopItem, detail: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The podium sits in shapes; the rest of the ranks are plain numerals.
        val podium = when (rank) {
            1 -> Shapes.Cookie9
            2 -> Shapes.Clover4
            3 -> Shapes.Sunny
            else -> null
        }
        Box(Modifier.width(44.dp), contentAlignment = Alignment.CenterStart) {
            if (podium != null) {
                val path = remember { androidx.compose.ui.graphics.Path() }
                val fill = if (rank == 1) Dither.colors.accent else Dither.colors.accentWash
                Box(Modifier.size(34.dp).drawBehind { drawPolygon(podium, fill, path) }, contentAlignment = Alignment.Center) {
                    Text(rank.toString(), style = Dither.type.mono, color = if (rank == 1) Dither.colors.onAccent else Dither.colors.accent)
                }
            } else {
                Text(rank.toString().padStart(2, '0'), style = Dither.type.mono, color = Dither.colors.textTertiary, modifier = Modifier.padding(start = 6.dp))
            }
        }
        Column(Modifier.weight(1f)) {
            Text(item.title, style = Dither.type.bodyStrong, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail.isNotBlank()) {
                Text(detail, style = Dither.type.small, color = Dither.colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(12.dp))
        Text("${minutes(item.listenedMs)} min", style = Dither.type.mono, color = Dither.colors.textSecondary)
    }
}
