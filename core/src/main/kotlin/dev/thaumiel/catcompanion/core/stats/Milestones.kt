package dev.thaumiel.catcompanion.core.stats

import dev.thaumiel.catcompanion.core.persist.Stats
import java.time.LocalDate

/*
 * Milestones: display-only goals on the Stats screen (no rewards). Each one's
 * progress and the date it was reached are worked out by replaying the
 * history. Saves from before full history (v3) may have totals the history
 * doesn't explain; those count as reached, without a date.
 */

enum class MilestoneKind(val title: String, val targets: List<Int>) {
    Hours("Hours focused", listOf(1, 5, 10, 25, 50, 100, 250, 500, 1000)),
    Sessions("Sessions completed", listOf(1, 10, 25, 50, 100, 250, 500, 1000)),
    Streak("Day streak", listOf(3, 7, 14, 30, 60, 100, 365)),
    LongestSession("Longest session (min)", listOf(30, 60, 90, 120)),
    Days("Days focused", listOf(7, 30, 100, 365)),
}

/** One step of a track: [reached] with [on] the day it happened (null if unknown or not reached). */
data class MilestoneStep(val target: Int, val reached: Boolean, val on: LocalDate?)

/** A milestone track: where the player is ([current], in the kind's unit) and each step. */
data class MilestoneTrack(val kind: MilestoneKind, val current: Double, val steps: List<MilestoneStep>) {
    /** The first step not yet reached, or null when all are. */
    val next: MilestoneStep? get() = steps.firstOrNull { !it.reached }
    val reachedCount: Int get() = steps.count { it.reached }

    /** Progress from the last reached step towards [next], 0..1 (1 when all are reached). */
    val progress: Double
        get() {
            val n = next ?: return 1.0
            val from = steps.lastOrNull { it.reached }?.target?.toDouble() ?: 0.0
            return ((current - from) / (n.target - from)).coerceIn(0.0, 1.0)
        }
}

fun milestones(history: History, stats: Stats? = null): List<MilestoneTrack> {
    // The first day each value was reached, per kind, by replaying the history in order.
    val firstAt = MilestoneKind.entries.associateWith { sortedMapOf<Int, LocalDate>() }
    fun note(kind: MilestoneKind, value: Double, day: LocalDate) {
        val m = firstAt.getValue(kind)
        for (t in kind.targets) if (value >= t && t !in m) m[t] = day
    }
    var minutes = 0.0
    var sessions = 0
    var longest = 0.0
    for (rec in history.sessions) {
        val day = rec.day(history.zone)
        minutes += rec.minutes
        note(MilestoneKind.Hours, minutes / 60, day)
        if (rec.completed) {
            sessions++
            note(MilestoneKind.Sessions, sessions.toDouble(), day)
        }
        longest = maxOf(longest, rec.minutes)
        note(MilestoneKind.LongestSession, longest, day)
    }
    var streak = 0
    var days = 0
    var prev: LocalDate? = null
    for (d in history.days.values) {
        if (!d.focused) continue
        days++
        streak = if (prev != null && d.date == prev.plusDays(1)) streak + 1 else 1
        prev = d.date
        note(MilestoneKind.Days, days.toDouble(), d.date)
        note(MilestoneKind.Streak, streak.toDouble(), d.date)
    }

    return MilestoneKind.entries.map { kind ->
        val fromHistory = when (kind) {
            MilestoneKind.Hours -> history.totalMinutes / 60
            MilestoneKind.Sessions -> history.completed.toDouble()
            MilestoneKind.Streak -> history.longestStreak.toDouble()
            MilestoneKind.LongestSession -> history.longestSessionMin
            MilestoneKind.Days -> history.focusDays.toDouble()
        }
        val fromStats = when (kind) {
            MilestoneKind.Hours -> stats?.lifetimeFocusSecs?.div(3600)
            MilestoneKind.Sessions -> stats?.sessionsCompleted?.toDouble()
            MilestoneKind.Streak -> stats?.maxStreak?.toDouble()
            MilestoneKind.LongestSession -> stats?.longestSessionMin
            MilestoneKind.Days -> null
        } ?: 0.0
        val current = maxOf(fromHistory, fromStats)
        val dates = firstAt.getValue(kind)
        MilestoneTrack(kind, current, kind.targets.map { t -> MilestoneStep(t, dates[t] != null || current >= t, dates[t]) })
    }
}
