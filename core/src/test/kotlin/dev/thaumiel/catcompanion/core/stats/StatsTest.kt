package dev.thaumiel.catcompanion.core.stats

import dev.thaumiel.catcompanion.core.persist.SessionRecord
import dev.thaumiel.catcompanion.core.persist.Stats
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StatsTest {
    private val utc: ZoneId = ZoneOffset.UTC

    /** A session that started on [day] at [hour]:00 UTC. */
    private fun rec(day: String, hour: Int, minutes: Double, completed: Boolean = true, planned: Double? = minutes, start: Boolean = true): SessionRecord {
        val s = OffsetDateTime.parse("${day}T%02d:00:00Z".format(hour))
        val end = s.plusSeconds((minutes * 60).toLong())
        return SessionRecord(at = end, startedAt = if (start) s else null, minutes = minutes, plannedMin = planned, completed = completed, cat = "tabby")
    }

    @Test
    fun groupsByStartDayInTheLocalZone() {
        // Starts 23:30 UTC on the 1st, ends on the 2nd: belongs to the 1st in UTC, the 2nd at +02:00.
        val r = SessionRecord(
            at = OffsetDateTime.parse("2026-03-02T00:00:00Z"),
            startedAt = OffsetDateTime.parse("2026-03-01T23:30:00Z"),
            minutes = 30.0, completed = true,
        )
        assertEquals(LocalDate.of(2026, 3, 1), History(listOf(r), utc).days.firstKey())
        assertEquals(LocalDate.of(2026, 3, 2), History(listOf(r), ZoneOffset.ofHours(2)).days.firstKey())
        // Old records without a start fall back to the end time.
        assertEquals(LocalDate.of(2026, 3, 2), History(listOf(r.copy(startedAt = null)), utc).days.firstKey())
    }

    @Test
    fun dailyTotals() {
        val h = History(
            listOf(rec("2026-03-01", 9, 25.0), rec("2026-03-01", 10, 10.0, completed = false, planned = 25.0), rec("2026-03-03", 9, 40.0, planned = 25.0)),
            utc,
        )
        val d = h.day(LocalDate.of(2026, 3, 1))!!
        assertEquals(35.0, d.minutes)
        assertEquals(1, d.completed)
        assertEquals(1, d.abandoned)
        assertEquals(2, d.sessions.size)
        assertNull(h.day(LocalDate.of(2026, 3, 2)))
        assertEquals(75.0, h.totalMinutes)
        assertEquals(2, h.completed)
        assertEquals(15.0, h.overtimeMinutes)
        assertEquals(40.0, h.longestSessionMin)
        assertEquals(40.0, h.maxDayMinutes(YearMonth.of(2026, 3)))
        assertEquals(0.0, h.maxDayMinutes(YearMonth.of(2026, 4)))
        assertEquals(YearMonth.of(2026, 3), h.firstMonth)
    }

    @Test
    fun streaksCountOnlyCompletedDays() {
        val h = History(
            listOf(
                rec("2026-03-01", 9, 25.0), rec("2026-03-02", 9, 25.0), rec("2026-03-03", 9, 25.0),
                rec("2026-03-04", 9, 5.0, completed = false), // breaks the streak
                rec("2026-03-05", 9, 25.0), rec("2026-03-06", 9, 25.0),
            ),
            utc,
        )
        assertEquals(3, h.longestStreak)
        assertEquals(5, h.focusDays)
        assertEquals(2, h.currentStreak(LocalDate.of(2026, 3, 6)))
        assertEquals(2, h.currentStreak(LocalDate.of(2026, 3, 7))) // today not focused yet
        assertEquals(0, h.currentStreak(LocalDate.of(2026, 3, 8)))
    }

    @Test
    fun monthGridIsMondayFirst() {
        // 1 March 2026 is a Sunday: six blanks, then the 31 days, padded to 42 cells.
        val g = monthGrid(YearMonth.of(2026, 3))
        assertEquals(42, g.size)
        assertTrue(g.take(6).all { it == null })
        assertEquals(LocalDate.of(2026, 3, 1), g[6])
        assertEquals(LocalDate.of(2026, 3, 31), g[36])
        // June 2026 starts on a Monday.
        val june = monthGrid(YearMonth.of(2026, 6))
        assertEquals(LocalDate.of(2026, 6, 1), june[0])
        assertEquals(35, june.size)
    }

    @Test
    fun milestonesReplayHistoryForDates() {
        val h = History(
            listOf(rec("2026-03-01", 9, 30.0), rec("2026-03-02", 9, 20.0), rec("2026-03-03", 9, 50.0, planned = 25.0), rec("2026-03-04", 9, 25.0, completed = false)),
            utc,
        )
        val t = milestones(h).associateBy { it.kind }

        val hours = t.getValue(MilestoneKind.Hours)
        assertEquals(125.0 / 60, hours.current)
        assertEquals(MilestoneStep(1, true, LocalDate.of(2026, 3, 3)), hours.steps[0])
        assertFalse(hours.steps[1].reached)
        assertEquals(5, hours.next!!.target)
        assertEquals((125.0 / 60 - 1) / 4, hours.progress, 1e-9)

        val sessions = t.getValue(MilestoneKind.Sessions)
        assertEquals(3.0, sessions.current)
        assertEquals(LocalDate.of(2026, 3, 1), sessions.steps[0].on)

        val streak = t.getValue(MilestoneKind.Streak)
        assertEquals(LocalDate.of(2026, 3, 3), streak.steps[0].on)
        assertEquals(1, streak.reachedCount)

        val longest = t.getValue(MilestoneKind.LongestSession)
        assertEquals(LocalDate.of(2026, 3, 1), longest.steps[0].on)
        assertFalse(longest.steps[1].reached)
    }

    @Test
    fun statsTotalsFillInForOldSaves() {
        val h = History(listOf(rec("2026-03-01", 9, 25.0)), utc)
        val stats = Stats(lifetimeFocusSecs = 6.0 * 3600, sessionsCompleted = 12, maxStreak = 4, longestSessionMin = 60.0)
        val t = milestones(h, stats).associateBy { it.kind }
        val hours = t.getValue(MilestoneKind.Hours)
        assertEquals(6.0, hours.current)
        assertEquals(MilestoneStep(5, true, null), hours.steps[1]) // reached before history: no date
        val sessions = t.getValue(MilestoneKind.Sessions)
        assertEquals(LocalDate.of(2026, 3, 1), sessions.steps[0].on)
        assertTrue(sessions.steps[1].reached)
        assertNull(sessions.steps[1].on)
        assertEquals(1, t.getValue(MilestoneKind.Streak).reachedCount)
        assertEquals(2, t.getValue(MilestoneKind.LongestSession).reachedCount)
    }

    @Test
    fun emptyHistory() {
        val h = History(emptyList(), utc)
        assertEquals(0, h.currentStreak(LocalDate.of(2026, 3, 1)))
        assertNull(h.firstMonth)
        val all = milestones(h)
        assertTrue(all.all { it.reachedCount == 0 && it.progress == 0.0 })
    }
}
