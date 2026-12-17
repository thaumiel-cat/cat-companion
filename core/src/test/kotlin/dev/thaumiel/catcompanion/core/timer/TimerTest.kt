package dev.thaumiel.catcompanion.core.timer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of the tests in src/timer.rs. */
class TimerTest {
    private val t0 = 1_000_000_000_000L

    private fun cfg(auto: Boolean) = TimerConfig(shortMin = 5.0, longMin = 15.0, longEvery = 2, autoBreaks = auto, autoFocus = false, focusMin = 25.0)

    private fun at(m: Double) = t0 + mins(m)

    /** Reach the session's length and tap Finish right away (sessions run into overtime otherwise). */
    private fun Timer.done(now: Long): TimerEvent? = when (val e = tick(now)) {
        TimerEvent.OvertimeStarted -> finish(now)
        else -> e
    }

    @Test
    fun autoFocusLoopsFocusAndBreaks() {
        val t = Timer(cfg(true).copy(autoFocus = true))
        t.startFocus(t0, 25.0)
        assertFalse(t.onTime, "the first session starts a chain")
        val e = t.done(at(25.0))
        assertTrue(e is TimerEvent.FocusComplete && !e.onTime)
        assertEquals(TimerEvent.BreakComplete(autoFocus = true), t.tick(at(30.0)))
        assertEquals(Phase.Focus, t.phase)
        assertTrue(t.running && t.onTime)
        assertEquals(TimerEvent.FocusComplete(25.0, paused = false, onTime = true), t.done(at(55.0)))
        assertEquals(Phase.LongBreak, t.phase)
    }

    @Test
    fun lateRestartOrPauseIsReported() {
        val t = Timer(cfg(true))
        t.startFocus(t0, 25.0)
        t.done(at(25.0))
        t.tick(at(30.0))
        assertEquals(Phase.Idle, t.phase)
        // Within the 2 minute grace.
        t.startFocus(at(31.5), 25.0)
        assertTrue(t.onTime)
        t.pause(at(40.0))
        t.resume(at(41.0))
        val e = t.done(at(58.0))
        assertTrue(e is TimerEvent.FocusComplete && e.paused)
        // Skip the break, then come back far too late.
        assertTrue(t.skipBreak(t0))
        t.startFocus(at(120.0), 25.0)
        assertFalse(t.onTime)
    }

    @Test
    fun aPausedOrLateStartedBreakKeepsTheChain() {
        // Pausing the break for 3 minutes doesn't use up the grace period.
        var t = Timer(cfg(true).copy(autoFocus = true))
        t.startFocus(t0, 25.0)
        t.done(at(25.0))
        t.pause(at(27.0))
        t.resume(at(30.0))
        assertEquals(TimerEvent.BreakComplete(autoFocus = true), t.tick(at(33.01)))
        assertTrue(t.onTime, "the break ended on time, counting the pause")

        // Manual breaks: starting the break 3 minutes late is fine too.
        t = Timer(cfg(false).copy(autoFocus = true))
        t.startFocus(t0, 25.0)
        t.done(at(25.0))
        assertFalse(t.running)
        t.resume(at(28.0))
        t.tick(at(33.01))
        assertTrue(t.onTime)

        // But starting the next focus long after a paused break still ends it.
        t = Timer(cfg(true))
        t.startFocus(t0, 25.0)
        t.done(at(25.0))
        t.pause(at(26.0))
        t.resume(at(30.0))
        t.tick(at(34.01))
        t.startFocus(at(40.0), 25.0)
        assertFalse(t.onTime)
    }

    @Test
    fun skippingABreakKeepsTheChainOnTime() {
        val t = Timer(cfg(true))
        t.startFocus(t0, 25.0)
        t.done(at(25.0))
        t.skipBreak(t0)
        t.startFocus(at(26.0), 25.0)
        assertTrue(t.onTime)
    }

    @Test
    fun chainRules() {
        var c: Chain? = null
        fun ext(cat: String, m: Double, paused: Boolean, onTime: Boolean): Double {
            val (next, len) = extendChain(c, cat, m, paused, onTime)
            c = next
            return len
        }
        assertEquals(25.0, ext("tabby", 25.0, false, false))
        assertEquals(50.0, ext("tabby", 25.0, false, true))
        assertEquals(25.0, ext("ginger", 25.0, false, true), "new cat, new chain")
        assertEquals(25.0, ext("ginger", 25.0, false, false), "late start")
        assertEquals(0.0, ext("ginger", 25.0, true, true), "paused")
        assertNull(c)
    }

    @Test
    fun focusCompletesIntoShortThenLongBreak() {
        val t = Timer(cfg(true))
        t.startFocus(t0, 25.0)
        assertNull(t.tick(at(10.0)))
        assertEquals(TimerEvent.FocusComplete(25.0, paused = false, onTime = false), t.done(at(25.0)))
        assertEquals(Phase.ShortBreak, t.phase)
        assertTrue(t.running)
        val t1 = at(30.0)
        assertEquals(TimerEvent.BreakComplete(autoFocus = false), t.tick(t1))
        assertEquals(Phase.Idle, t.phase)
        t.startFocus(t1, 25.0)
        t.done(t1 + mins(25.0))
        assertEquals(Phase.LongBreak, t.phase, "every 2nd cycle is a long break")
        assertEquals(mins(15.0), t.target)
    }

    @Test
    fun pauseFreezesElapsedTime() {
        val t = Timer(cfg(true))
        t.startFocus(t0, 25.0)
        t.pause(at(5.0))
        // An hour passes while paused.
        assertNull(t.tick(at(65.0)))
        assertEquals(mins(5.0), t.elapsed)
        t.resume(at(65.0))
        assertNull(t.tick(at(84.0)))
        assertTrue(t.done(at(85.0)) is TimerEvent.FocusComplete)
    }

    @Test
    fun abandonReportsMinutesAndResets() {
        val t = Timer(cfg(true))
        t.startFocus(t0, 25.0)
        val m = t.abandon(at(12.0))!!
        assertTrue(kotlin.math.abs(m - 12.0) < 1e-6)
        assertEquals(Phase.Idle, t.phase)
        assertNull(t.abandon(at(13.0)))
    }

    @Test
    fun manualBreaksWaitForResume() {
        val t = Timer(cfg(false))
        t.startFocus(t0, 1.0)
        t.done(at(1.0))
        assertEquals(Phase.ShortBreak, t.phase)
        assertFalse(t.running)
        assertNull(t.tick(at(60.0)))
        assertTrue(t.skipBreak(t0))
        assertEquals(Phase.Idle, t.phase)
    }

    @Test
    fun scaleSpeedsUpTime() {
        val t = Timer(cfg(true))
        t.scale = 60.0
        t.startFocus(t0, 25.0)
        assertTrue(t.done(t0 + 25_000_000_000L) is TimerEvent.FocusComplete)
    }

    // ----- Android additions -----

    @Test
    fun aSnapshotRestoresTheSameTimer() {
        val t = Timer(cfg(true))
        t.startFocus(t0, 25.0)
        t.done(at(25.0))
        t.pause(at(27.0))
        val back = Timer.restore(t.snapshot(), cfg(true))
        assertEquals(t.snapshot(), back.snapshot())
        // Both carry on identically, including the chain grace bookkeeping.
        t.resume(at(30.0)); back.resume(at(30.0))
        assertEquals(t.tick(at(33.01)), back.tick(at(33.01)))
        t.startFocus(at(33.5), 25.0); back.startFocus(at(33.5), 25.0)
        assertTrue(t.onTime && back.onTime)
    }

    @Test
    fun timeKeepsCountingWhileTheAppIsGone() {
        // The phone sleeps through the whole session and its overtime: the
        // next tick, an hour later, completes it at the cap and credits the
        // moment it really ended.
        val t = Timer(cfg(false))
        t.startFocus(t0, 25.0)
        val back = Timer.restore(t.snapshot(), cfg(false))
        assertEquals(TimerEvent.FocusComplete(50.0, paused = false, onTime = false, planned = 25.0), back.tick(at(60.0)))
        assertNull(back.tick(at(60.0)), "no overtime buzzes to catch up on")
        // The break waits to be started; the 10 extra minutes count as waiting, not as lateness.
        back.resume(at(61.0))
        back.tick(at(66.0))
        back.startFocus(at(66.5), 25.0)
        assertTrue(back.onTime)
    }

    @Test
    fun catchingUpAfterSleepRunsEveryPhaseThatEnded() {
        // Auto loop, phone asleep for 119 minutes: focus (25 + 25 overtime)
        // -> break (5) -> focus (50) -> long break, each starting when the
        // last really ended.
        val t = Timer(cfg(true).copy(autoFocus = true))
        t.startFocus(t0, 25.0)
        val events = generateSequence { t.tick(at(119.0)) }.toList()
        assertEquals(
            listOf(
                TimerEvent.FocusComplete(50.0, paused = false, onTime = false, planned = 25.0),
                TimerEvent.BreakComplete(autoFocus = true),
                TimerEvent.FocusComplete(50.0, paused = false, onTime = true, planned = 25.0),
            ),
            events,
        )
        assertEquals(Phase.LongBreak, t.phase)
        assertEquals(mins(1.0), t.remaining(), "the long break began at 105 minutes")
    }

    @Test
    fun remainingAtDoesNotChangeTheTimer() {
        val t = Timer(cfg(true))
        t.startFocus(t0, 25.0)
        assertEquals(mins(15.0), t.remainingAt(at(10.0)))
        assertEquals(mins(25.0), t.remaining())
    }

    // ----- Overtime -----

    @Test
    fun reachingTheLengthStartsOvertimeInsteadOfCompleting() {
        val t = Timer(cfg(true))
        t.startFocus(t0, 25.0)
        assertEquals(TimerEvent.OvertimeStarted, t.tick(at(25.0)))
        assertEquals(Phase.Focus, t.phase)
        assertTrue(t.running && t.overtime)
        assertEquals(0L, t.remainingAt(at(26.5)))
        assertEquals(mins(1.5), t.overtimeAt(at(26.5)))
        assertNull(t.tick(at(25.5)))
    }

    @Test
    fun overtimeAnnouncesEachMinuteOnce() {
        val t = Timer(cfg(true))
        t.startFocus(t0, 25.0)
        t.tick(at(25.0))
        assertNull(t.tick(at(25.9)))
        assertEquals(TimerEvent.OvertimeMinute(1), t.tick(at(26.0)))
        assertNull(t.tick(at(26.5)))
        assertEquals(TimerEvent.OvertimeMinute(2), t.tick(at(27.2)))
        // Asleep for a few minutes: one buzz, not one per minute missed.
        assertEquals(TimerEvent.OvertimeMinute(6), t.tick(at(31.0)))
        assertNull(t.tick(at(31.0)))
    }

    @Test
    fun wakingInOvertimeAnnouncesItOnce() {
        val t = Timer(cfg(true))
        t.startFocus(t0, 25.0)
        assertEquals(TimerEvent.OvertimeStarted, t.tick(at(28.5)))
        assertNull(t.tick(at(28.9)))
        assertEquals(TimerEvent.OvertimeMinute(4), t.tick(at(29.0)))
    }

    @Test
    fun theCapCompletesTheSessionAtTwiceItsLength() {
        val t = Timer(cfg(true))
        t.startFocus(t0, 25.0)
        t.tick(at(25.0))
        assertEquals(TimerEvent.OvertimeMinute(24), t.tick(at(49.5)))
        // Noticed a little late: credited at the cap, and the break began then.
        assertEquals(TimerEvent.FocusComplete(50.0, paused = false, onTime = false, planned = 25.0), t.tick(at(51.0)))
        assertEquals(Phase.ShortBreak, t.phase)
        assertFalse(t.overtime)
        assertEquals(at(50.0), t.lastEndedAt)
        assertEquals(mins(4.0), t.remainingAt(at(51.0)))
    }

    @Test
    fun finishCreditsTheOvertime() {
        val t = Timer(cfg(true))
        t.startFocus(t0, 25.0)
        assertNull(t.finish(at(10.0)), "nothing to finish before the length")
        t.tick(at(25.0))
        assertEquals(TimerEvent.FocusComplete(32.0, paused = false, onTime = false, planned = 25.0), t.finish(at(32.0)))
        assertEquals(Phase.ShortBreak, t.phase)
        assertEquals(at(32.0), t.lastEndedAt)
        // The next session is on time if it starts within the break after the finish.
        t.done(at(37.0))
        t.startFocus(at(38.0), 25.0)
        assertTrue(t.onTime)
    }

    @Test
    fun pausingInOvertimeStopsItCounting() {
        val t = Timer(cfg(true))
        t.startFocus(t0, 25.0)
        t.tick(at(25.0))
        t.pause(at(27.0))
        assertNull(t.tick(at(90.0)), "paused: no buzzes and no cap")
        assertNull(t.untilNextEvent(at(90.0)))
        assertEquals(mins(2.0), t.overtimeAt(at(90.0)))
        t.resume(at(90.0))
        assertEquals(TimerEvent.OvertimeMinute(3), t.tick(at(91.0)))
        val e = t.finish(at(92.0))
        assertEquals(TimerEvent.FocusComplete(29.0, paused = true, onTime = false, planned = 25.0), e)
    }

    @Test
    fun overtimeWakesForEachMinuteAndTheCap() {
        val t = Timer(cfg(true))
        t.startFocus(t0, 1.0)
        assertEquals(mins(0.5), t.untilNextEvent(at(0.5)))
        t.tick(at(1.0))
        assertEquals(mins(0.75), t.untilNextEvent(at(1.25)), "the cap at 2 minutes")
        val u = Timer(cfg(true))
        u.startFocus(t0, 25.0)
        u.tick(at(25.0))
        assertEquals(mins(0.75), u.untilNextEvent(at(26.25)), "the next minute")
        val fast = Timer(cfg(true))
        fast.scale = 60.0
        fast.startFocus(t0, 25.0)
        assertEquals(TimerEvent.OvertimeStarted, fast.tick(t0 + 25_000_000_000L))
        assertEquals(1_000_000_000L, fast.untilNextEvent(t0 + 25_000_000_000L), "fast mode wakes 60x sooner")
    }

    @Test
    fun overtimeSurvivesASnapshot() {
        val t = Timer(cfg(true))
        t.startFocus(t0, 25.0)
        t.tick(at(25.0))
        t.tick(at(27.0))
        val back = Timer.restore(t.snapshot(), cfg(true))
        assertEquals(t.snapshot(), back.snapshot())
        assertTrue(back.overtime)
        assertNull(back.tick(at(27.5)), "minute 2 was already announced")
        assertEquals(TimerEvent.OvertimeMinute(3), back.tick(at(28.0)))
        // Asleep past the cap after a restore: completes at the cap.
        val e = back.tick(at(80.0))
        assertEquals(TimerEvent.FocusComplete(50.0, paused = false, onTime = false, planned = 25.0), e)
        assertEquals(at(50.0), back.lastEndedAt)
    }

    @Test
    fun oldSnapshotsWithoutOvertimeStillLoad() {
        val t = Timer(cfg(true))
        t.startFocus(t0, 25.0)
        t.tick(at(10.0))
        val old = kotlinx.serialization.json.JsonObject(t.snapshot() - "overtime" - "overtime_buzzed")
        val back = Timer.restore(old, cfg(true))
        assertFalse(back.overtime)
        assertEquals(TimerEvent.OvertimeStarted, back.tick(at(26.0)))
    }
}
