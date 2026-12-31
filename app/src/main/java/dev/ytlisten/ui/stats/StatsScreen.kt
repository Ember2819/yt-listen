package dev.ytlisten.ui.stats

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Path
import dev.ytlisten.platform.LocalPlatformContext
import dev.ytlisten.platform.applicationContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ytlisten.core.ListeningStats
import dev.ytlisten.core.TopItem
import dev.ytlisten.ui.common.LocalBottomInset
import dev.ytlisten.ui.common.LocalNav
import dev.ytlisten.ui.common.depsViewModel
import dev.ytlisten.ui.common.plural
import dev.ytlisten.ui.components.CircleIconButton
import dev.ytlisten.ui.components.ConfirmDialog
import dev.ytlisten.ui.components.EmptyState
import dev.ytlisten.ui.components.Hairline
import dev.ytlisten.ui.components.LoadingIndicator
import dev.ytlisten.ui.components.ScreenHeader
import dev.ytlisten.ui.components.SectionHeader
import dev.ytlisten.ui.components.drawPolygon
import dev.ytlisten.ui.dither.Illustration
import dev.ytlisten.ui.shapes.Shapes
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.ui.theme.Slate
import kotlinx.coroutines.delay
import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

@Composable
fun StatsScreen() {
    val context = applicationContext(LocalPlatformContext.current)
    val model = depsViewModel { deps, app -> StatsViewModel(deps, app, systemClockChanges(context)) }
    val datedStats = model.stats.collectAsStateWithLifecycle().value
    val nav = LocalNav.current
    val bottom = LocalBottomInset.current
    val scroll = rememberScrollState()
    var confirmReset by rememberSaveable { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Listening stats", onBack = nav::back) {
            if (datedStats?.stats?.isEmpty == false) {
                CircleIconButton(Icons.Rounded.RestartAlt, "Reset stats", { confirmReset = true }, tint = Slate.colors.textSecondary)
            }
        }
        if (datedStats == null) {
            Box(Modifier.fillMaxSize().padding(bottom = bottom), contentAlignment = Alignment.Center) {
                LoadingIndicator(description = "Loading listening stats")
            }
            return@Column
        }
        val (date, s) = datedStats
        if (s.isEmpty) {
            EmptyState(
                Illustration.Wave,
                "Nothing counted yet",
                "Play something and your listening time shows up here. Counting starts from this version on.",
            )
            return@Column
        }
        Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(bottom = bottom + 16.dp)) {
            Hero(s)
            DayBars(s.lastDays, date)
            SectionHeader("Listening time", Modifier.padding(top = 20.dp))
            Figures(
                listOf(
                    Figure("Today", minutes(s.todayMs), "min"),
                    Figure("Last 7 days", minutes(s.weekMs), "min"),
                    Figure("Last 30 days", minutes(s.monthMs), "min"),
                    Figure("Daily average", minutes(if (s.activeDays > 0) s.totalMs / s.activeDays else 0), "min"),
                ),
            )
            SectionHeader("Plays and streaks", Modifier.padding(top = 20.dp))
            Streak(s.currentStreak, s.longestStreak)
            Figures(
                listOf(
                    Figure("Plays", count(s.plays.toLong()), null),
                    Figure("Tracks", count(s.distinctTracks.toLong()), null),
                ),
            )
            if (s.topTracks.isNotEmpty()) {
                SectionHeader("Top tracks", Modifier.padding(top = 20.dp))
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
            "This clears listening time and plays here and on devices you sync with next. Your library and per-track play counts stay as they are.",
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

private fun days(n: Int) = if (n == 1) "day" else "days"

/** The one big number: total minutes, set large in Geist with tabular figures, no frame around it. */
@Composable
private fun Hero(s: ListeningStats) {
    val since = s.firstDay?.let { LocalDate.ofEpochDay(it).format(DateTimeFormatter.ofPattern("MMM d, yyyy")) }
    val hours = s.totalMs / 3_600_000.0
    val total = minutes(s.totalMs)
    // Shrinks a step for very long totals so it never wraps.
    val size = when {
        total.length <= 5 -> 96
        total.length <= 7 -> 76
        else -> 60
    }
    val numeral = Slate.type.display.copy(
        fontSize = size.sp,
        lineHeight = (size * 0.8f).sp,
        fontWeight = FontWeight(750),
        letterSpacing = (-0.055f).em,
        fontFeatureSettings = "tnum",
        // Trimmed so the caption tucks right under the figures instead of under a line box.
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Proportional, LineHeightStyle.Trim.Both),
    )
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 20.dp, top = 20.dp, bottom = 4.dp)
            .semantics(mergeDescendants = true) {},
    ) {
        Text(total, style = numeral, maxLines = 1)
        Text("minutes listened", Modifier.padding(start = 2.dp, top = 4.dp), style = Slate.type.title, color = Slate.colors.accent)
        Text(
            buildString {
                if (hours >= 1) append(String.format(Locale.getDefault(), "%.1f hours", hours)).append(" · ")
                append(plural(s.activeDays, "day"))
                if (since != null) append(" since ").append(since)
            },
            Modifier.padding(start = 2.dp, top = 4.dp),
            style = Slate.type.small,
            color = Slate.colors.textSecondary,
        )
    }
}

private data class Figure(val label: String, val value: String, val unit: String?)

/** Figures set two to a line between hairline rules, like a printed table rather than a wall of tiles. */
@Composable
private fun Figures(items: List<Figure>) {
    Column(Modifier.padding(horizontal = 20.dp)) {
        items.chunked(2).forEach { pair ->
            Hairline()
            Row(Modifier.fillMaxWidth()) {
                pair.forEach { FigureCell(it, Modifier.weight(1f)) }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        Hairline()
    }
}

@Composable
private fun FigureCell(figure: Figure, modifier: Modifier) {
    Column(modifier.padding(top = 14.dp, bottom = 14.dp, end = 12.dp).semantics(mergeDescendants = true) {}) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(figure.value, style = figureStyle(), maxLines = 1)
            if (figure.unit != null) {
                Text(
                    figure.unit,
                    Modifier.padding(start = 5.dp, bottom = 3.dp),
                    style = Slate.type.small,
                    color = Slate.colors.textTertiary,
                )
            }
        }
        Text(figure.label, Modifier.padding(top = 2.dp), style = Slate.type.small, color = Slate.colors.textSecondary, maxLines = 1)
    }
}

@Composable
private fun figureStyle() = Slate.type.monoLarge.copy(fontSize = 28.sp, lineHeight = 34.sp, letterSpacing = (-0.03f).em)

/** The current streak sits in a scalloped seal: a small award for showing up day after day. */
@Composable
private fun Streak(current: Int, longest: Int) {
    val colors = Slate.colors
    val path = remember { Path() }
    val lit = current > 0
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 14.dp)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(64.dp).drawBehind { drawPolygon(Shapes.Cookie12, if (lit) colors.accent else colors.accentWash, path) },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                current.toString(),
                style = figureStyle().copy(fontSize = 24.sp, lineHeight = 28.sp),
                color = if (lit) colors.onAccent else colors.accent,
            )
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text("Current streak", style = Slate.type.bodyStrong)
            Text(
                "$current ${days(current)} in a row · longest $longest ${days(longest)}",
                style = Slate.type.small,
                color = colors.textSecondary,
            )
        }
    }
}

@Composable
private fun DayBars(days: List<Long>, today: LocalDate) {
    val colors = Slate.colors
    val max = days.maxOrNull()?.takeIf { it > 0 } ?: 1L
    val peak = days.indexOf(days.maxOrNull() ?: 0L).takeIf { (days.maxOrNull() ?: 0L) > 0 }
    val reduceMotion = LocalReduceMotion.current
    val plot = 128.dp
    val summary = "Last 14 days: " + days.mapIndexed { i, ms ->
        val d = today.minusDays((days.lastIndex - i).toLong())
        "${d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())} ${d.dayOfMonth}, ${minutes(ms)} min"
    }.joinToString("; ")
    Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 28.dp).clearAndSetSemantics { contentDescription = summary }) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text("Last 14 days", Modifier.weight(1f), style = Slate.type.bodyStrong)
            Text("min per day", style = Slate.type.small, color = colors.textTertiary)
        }
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            days.forEachIndexed { i, ms ->
                val isToday = i == days.lastIndex
                val target = if (ms <= 0) 0f else (ms.toFloat() / max).coerceIn(0.05f, 1f)
                // Bars spring up one after another when the screen opens.
                val grown = remember { Animatable(if (reduceMotion) 1f else 0f) }
                LaunchedEffect(Unit) {
                    if (reduceMotion) return@LaunchedEffect
                    delay(120L + i * 35L)
                    grown.animateTo(1f, Motion.springy())
                }
                val settled by animateFloatAsState(target, if (reduceMotion) snap() else Motion.gentle(), label = "bar")
                val fraction = (settled * grown.value).coerceIn(0f, 1.08f)
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    // Only today and the busiest day carry their number, so the row of bars stays quiet.
                    val labelled = isToday || i == peak
                    Text(
                        if (labelled) minutes(ms) else "",
                        style = Slate.type.monoSmall,
                        color = if (isToday) colors.accent else colors.textTertiary,
                        maxLines = 1,
                        softWrap = false,
                    )
                    Spacer(Modifier.height(4.dp))
                    Box(Modifier.fillMaxWidth().height(plot), contentAlignment = Alignment.BottomCenter) {
                        if (fraction > 0f) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(plot * fraction)
                                    .clip(RoundedCornerShape(50))
                                    .background(if (isToday) colors.accent else colors.accent.copy(alpha = 0.42f)),
                            )
                        } else {
                            // A short stub so a day with nothing still reads as a day.
                            Box(Modifier.size(6.dp).clip(RoundedCornerShape(50)).background(colors.hairlineStrong))
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            days.indices.forEach { i ->
                val d = today.minusDays((days.lastIndex - i).toLong())
                val isToday = i == days.lastIndex
                Text(
                    d.dayOfWeek.getDisplayName(TextStyle.NARROW, Locale.getDefault()),
                    Modifier.weight(1f),
                    style = Slate.type.small.copy(fontSize = 11.sp),
                    color = if (isToday) colors.text else colors.textTertiary,
                    fontWeight = if (isToday) FontWeight.SemiBold else null,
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
        Box(Modifier.width(48.dp), contentAlignment = Alignment.CenterStart) {
            if (podium != null) {
                val path = remember { Path() }
                val fill = if (rank == 1) Slate.colors.accent else Slate.colors.accentWash
                Box(Modifier.size(34.dp).drawBehind { drawPolygon(podium, fill, path) }, contentAlignment = Alignment.Center) {
                    Text(rank.toString(), style = Slate.type.mono, color = if (rank == 1) Slate.colors.onAccent else Slate.colors.accent)
                }
            } else {
                Text(rank.toString(), Modifier.width(34.dp), style = Slate.type.mono, color = Slate.colors.textTertiary, textAlign = TextAlign.Center)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(item.title, style = Slate.type.bodyStrong, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail.isNotBlank()) {
                Text(detail, style = Slate.type.small, color = Slate.colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(12.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(minutes(item.listenedMs), style = Slate.type.mono, color = Slate.colors.textSecondary)
            Text(" min", style = Slate.type.small.copy(fontSize = 12.sp), color = Slate.colors.textTertiary)
        }
    }
}
