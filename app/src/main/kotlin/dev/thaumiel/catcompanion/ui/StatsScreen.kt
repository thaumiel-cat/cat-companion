package dev.thaumiel.catcompanion.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.thaumiel.catcompanion.GameStore
import dev.thaumiel.catcompanion.core.game.hm
import dev.thaumiel.catcompanion.core.persist.SessionRecord
import dev.thaumiel.catcompanion.core.stats.History
import dev.thaumiel.catcompanion.core.stats.MilestoneKind
import dev.thaumiel.catcompanion.core.stats.MilestoneTrack
import dev.thaumiel.catcompanion.core.stats.milestones
import dev.thaumiel.catcompanion.core.stats.monthGrid
import dev.thaumiel.catcompanion.core.stats.overtimeMin
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToLong

private val DAY_FMT = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.getDefault())
private val SHORT_DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault())
private val TIME_FMT = DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())

/** Focus statistics: totals, a calendar of focus by day, and milestones. */
@Composable
fun StatsScreen(store: GameStore) {
    val rev = store.rev.intValue
    val game = store.game
    val s = game.save
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    // Records are filled in after they're added, so rebuild on every change, not only when the count changes.
    val history = remember(rev, s.history.size) { History(s.history.toList(), zone) }
    val tracks = remember(history) { milestones(history, s.stats) }
    // Saved as plain numbers so they survive rotation.
    var monthIdx by rememberSaveable { mutableLongStateOf(YearMonth.from(today).let { it.year * 12L + it.monthValue - 1 }) }
    var selected by rememberSaveable { mutableLongStateOf(today.toEpochDay()) }
    val month = YearMonth.of((monthIdx / 12).toInt(), (monthIdx % 12).toInt() + 1)
    val selectedDay = LocalDate.ofEpochDay(selected)

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Panel("Focus stats", Modifier.fillMaxWidth()) {
            Row {
                Column(Modifier.weight(1f)) {
                    Line("Total  ${hm(history.totalMinutes)}", size = 13)
                    Line("Done   ${history.completed}", size = 13)
                    Line("Left   ${history.abandoned}", size = 12, dim = true)
                }
                Column(Modifier.weight(1f)) {
                    Line("Streak ${history.currentStreak(today)} d", size = 13, accent = true)
                    Line("Best   ${history.longestStreak} d", size = 13)
                    Line("Days   ${history.focusDays}", size = 12, dim = true)
                }
            }
            if (history.overtimeMinutes >= 1) Line("Overtime ${hm(history.overtimeMinutes)}", dim = true, size = 12)
        }
        Panel("Calendar", Modifier.fillMaxWidth()) {
            Calendar(history, month, today, selectedDay, onMonth = { monthIdx += it }, onDay = { selected = it.toEpochDay() })
        }
        Panel(selectedDay.format(DAY_FMT), Modifier.fillMaxWidth()) {
            DaySessions(store, history, selectedDay)
        }
        Panel("Milestones", Modifier.fillMaxWidth()) {
            for (t in tracks) MilestoneRow(t)
        }
    }
}

@Composable
private fun Calendar(history: History, month: YearMonth, today: LocalDate, selected: LocalDate, onMonth: (Int) -> Unit, onDay: (LocalDate) -> Unit) {
    val p = LocalPalette.current
    val first = history.firstMonth
    val canBack = first != null && month > first
    val canForward = month < YearMonth.from(today)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Btn("<", enabled = canBack) { onMonth(-1) }
        Text(
            "${month.month.getDisplayName(TextStyle.FULL, Locale.getDefault())} ${month.year}",
            style = mono(14, p.accent, bold = true),
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f),
        )
        Btn(">", enabled = canForward) { onMonth(1) }
    }
    Row(Modifier.fillMaxWidth()) {
        for (d in listOf("Mo", "Tu", "We", "Th", "Fr", "Sa", "Su")) {
            Text(d, style = mono(11, p.dim), textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
        }
    }
    val max = history.maxDayMinutes(month)
    for (week in monthGrid(month).chunked(7)) {
        Row(Modifier.fillMaxWidth()) {
            for (date in week) {
                Box(Modifier.weight(1f).height(38.dp).padding(2.dp)) {
                    if (date != null) DayCell(date, history.day(date)?.minutes ?: 0.0, max, date == today, date == selected, date.isAfter(today)) { onDay(date) }
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("less ", style = mono(11, p.dim))
        for (a in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
            Box(Modifier.weight(1f, fill = false).padding(1.dp).background(if (a == 0f) p.bg else p.accent.copy(alpha = a)).border(1.dp, p.dim.copy(alpha = 0.4f))) {
                Text("  ", style = mono(11))
            }
        }
        Text(" more", style = mono(11, p.dim))
        Spacer(Modifier.weight(1f))
        Text("${hm(history.days.subMap(month.atDay(1), true, month.atEndOfMonth(), true).values.sumOf { it.minutes })} this month", style = mono(11, p.dim))
    }
}

@Composable
private fun DayCell(date: LocalDate, minutes: Double, max: Double, today: Boolean, selected: Boolean, future: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    // At least a quarter shade for any focus, so short days still show.
    val shade = if (minutes > 0 && max > 0) (0.25 + 0.75 * minutes / max).toFloat().coerceAtMost(1f) else 0f
    val outline = when {
        selected -> p.fg
        today -> p.accent
        else -> p.dim.copy(alpha = 0.3f)
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(if (shade > 0) p.accent.copy(alpha = shade) else p.bg)
            .border(if (selected || today) 2.dp else 1.dp, outline)
            .clickable(enabled = !future, role = Role.Button, onClickLabel = date.format(SHORT_DATE), onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        val color = when {
            future -> p.dim.copy(alpha = 0.5f)
            shade > 0.6f -> p.bg
            minutes > 0 -> p.fg
            else -> p.dim
        }
        Text("${date.dayOfMonth}", style = mono(12, color, bold = today || shade > 0.6f))
    }
}

@Composable
private fun DaySessions(store: GameStore, history: History, date: LocalDate) {
    val day = history.day(date)
    if (day == null) {
        Line("No focus sessions.", dim = true, size = 12)
        return
    }
    Line("${hm(day.minutes)} · ${day.completed} done" + if (day.abandoned > 0) " · ${day.abandoned} abandoned" else "", accent = true, size = 12)
    for (rec in day.sessions) SessionLine(store, rec, history.zone)
}

@Composable
private fun SessionLine(store: GameStore, rec: SessionRecord, zone: ZoneId) {
    val p = LocalPalette.current
    val time = (rec.startedAt ?: rec.at).atZoneSameInstant(zone).format(TIME_FMT)
    val over = rec.overtimeMin()
    val length = when {
        rec.completed && over >= 1 -> "${hm(rec.plannedMin ?: rec.minutes)} +${over.roundToLong()} overtime"
        rec.completed -> hm(rec.minutes)
        rec.plannedMin != null -> "${hm(rec.minutes)} of ${hm(rec.plannedMin!!)}"
        else -> hm(rec.minutes)
    }
    val cat = store.game.reg.cat(rec.cat)?.meta?.name ?: rec.cat.ifEmpty { "?" }
    Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("$time  ", style = mono(12, p.dim))
            Text(length, style = mono(12, if (rec.completed) p.fg else p.dim, bold = rec.completed && over >= 1), modifier = Modifier.weight(1f))
            Text(if (rec.completed) "[x]" else "[ ]", style = mono(12, if (rec.completed) p.accent else p.dim))
        }
        Text(
            "       $cat" + (if (rec.completed) "" else " · abandoned") + (if (rec.coins > 0) " · +${rec.coins} c" else ""),
            style = mono(11, p.dim),
        )
    }
}

@Composable
private fun MilestoneRow(t: MilestoneTrack) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(t.kind.title, style = mono(13, p.fg, bold = true), modifier = Modifier.weight(1f))
            Text("${t.reachedCount}/${t.steps.size}", style = mono(12, p.dim))
        }
        val next = t.next
        if (next != null) {
            Text("    next ${goal(t.kind, next.target)}  ${bar(t.progress, 12)} ${amount(t.kind, t.current)}", style = mono(11, p.accent))
        } else {
            Text("    all reached", style = mono(11, p.accent, bold = true))
        }
        // Reached steps, newest first, with the day each was reached.
        for (step in t.steps.filter { it.reached }.asReversed().take(3)) {
            Text("    [x] ${goal(t.kind, step.target)}" + (step.on?.let { "  ${it.format(SHORT_DATE)}" } ?: ""), style = mono(11, p.dim))
        }
        val hidden = t.reachedCount - 3
        if (hidden > 0) Text("    ... and $hidden more", style = mono(11, p.dim))
    }
}

private fun goal(kind: MilestoneKind, target: Int): String = when (kind) {
    MilestoneKind.Hours -> "${target}h"
    MilestoneKind.Sessions -> "$target sessions"
    MilestoneKind.Streak, MilestoneKind.Days -> "$target days"
    MilestoneKind.LongestSession -> "$target min"
}

private fun amount(kind: MilestoneKind, value: Double): String = when (kind) {
    MilestoneKind.Hours -> hm(value * 60)
    MilestoneKind.LongestSession -> "${value.roundToLong()}m"
    else -> "${value.roundToLong()}"
}
