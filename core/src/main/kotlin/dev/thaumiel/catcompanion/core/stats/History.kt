package dev.thaumiel.catcompanion.core.stats

import dev.thaumiel.catcompanion.core.persist.SessionRecord
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.TreeMap

/*
 * The focus history by day, for the Stats screen: built from Save.history,
 * keyed by the local date each session started on.
 */

/** The local date a session belongs to: the day it started (or ended, for records without a start). */
fun SessionRecord.day(zone: ZoneId): LocalDate = (startedAt ?: at).atZoneSameInstant(zone).toLocalDate()

/** Minutes past the planned length (overtime), 0 if none or unknown. */
fun SessionRecord.overtimeMin(): Double = plannedMin?.let { (minutes - it).coerceAtLeast(0.0) } ?: 0.0

/** One day's focus. */
data class DaySummary(val date: LocalDate, val sessions: List<SessionRecord>) {
    val minutes: Double = sessions.sumOf { it.minutes }
    val completed: Int = sessions.count { it.completed }
    val abandoned: Int = sessions.size - completed

    /** A day counts towards streaks and "days focused" if a session was completed on it. */
    val focused: Boolean get() = completed > 0
}

class History(records: List<SessionRecord>, val zone: ZoneId) {
    /** Every session, in the order they started. */
    val sessions: List<SessionRecord> = records.sortedBy { (it.startedAt ?: it.at).toInstant() }

    /** Days with at least one session, oldest first. */
    val days: TreeMap<LocalDate, DaySummary> = TreeMap<LocalDate, DaySummary>().also { m ->
        sessions.groupBy { it.day(zone) }.forEach { (d, list) -> m[d] = DaySummary(d, list) }
    }

    fun day(date: LocalDate): DaySummary? = days[date]

    val totalMinutes: Double = sessions.sumOf { it.minutes }
    val completed: Int = sessions.count { it.completed }
    val abandoned: Int = sessions.size - completed
    val overtimeMinutes: Double = sessions.sumOf { it.overtimeMin() }
    val longestSessionMin: Double = sessions.maxOfOrNull { it.minutes } ?: 0.0
    val focusDays: Int = days.values.count { it.focused }

    /** The longest run of consecutive focused days. */
    val longestStreak: Int = run {
        var best = 0
        var cur = 0
        var prev: LocalDate? = null
        for (d in days.values) {
            if (!d.focused) continue
            cur = if (prev != null && d.date == prev.plusDays(1)) cur + 1 else 1
            best = maxOf(best, cur)
            prev = d.date
        }
        best
    }

    /** Consecutive focused days ending today, or yesterday if today has none yet. */
    fun currentStreak(today: LocalDate): Int {
        var d = if (days[today]?.focused == true) today else today.minusDays(1)
        var n = 0
        while (days[d]?.focused == true) {
            n++
            d = d.minusDays(1)
        }
        return n
    }

    /** The most minutes focused on any one day of [month] (0 if none): the calendar's shading scale. */
    fun maxDayMinutes(month: YearMonth): Double =
        days.subMap(month.atDay(1), true, month.atEndOfMonth(), true).values.maxOfOrNull { it.minutes } ?: 0.0

    /** The month of the first session, or null with no history. */
    val firstMonth: YearMonth? get() = days.firstEntry()?.key?.let(YearMonth::from)
}

/** A Monday-first month grid: the month's dates, padded with nulls to whole weeks. */
fun monthGrid(month: YearMonth): List<LocalDate?> {
    val lead = month.atDay(1).dayOfWeek.value - DayOfWeek.MONDAY.value
    val cells = ArrayList<LocalDate?>()
    repeat(lead) { cells += null }
    for (d in 1..month.lengthOfMonth()) cells += month.atDay(d)
    while (cells.size % 7 != 0) cells += null
    return cells
}
