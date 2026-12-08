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

    @Test
    fun autoFocusLoopsFocusAndBreaks() {
        val t = Timer(cfg(true).copy(autoFocus = true))
        t.startFocus(t0, 25.0)
        assertFalse(t.onTime, "the first session starts a chain")
        val e = t.tick(at(25.0))
        assertTrue(e is TimerEvent.FocusComplete && !e.onTime)
        assertEquals(TimerEvent.BreakComplete(autoFocus = true), t.tick(at(30.0)))
        assertEquals(Phase.Focus, t.phase)
        assertTrue(t.running && t.onTime)
        assertEquals(TimerEvent.FocusComplete(25.0, paused = false, onTime = true), t.tick(at(55.0)))
        assertEquals(Phase.LongBreak, t.phase)
    }

    @Test
    fun lateRestartOrPauseIsReported() {
        val t = Timer(cfg(true))
        t.startFocus(t0, 25.0)
        t.tick(at(25.0))
        t.tick(at(30.0))
        assertEquals(Phase.Idle, t.phase)
        // Within the 2 minute grace.
        t.startFocus(at(31.5), 25.0)
        assertTrue(t.onTime)
        t.pause(at(40.0))
        t.resume(at(41.0))
        val e = t.tick(at(58.0))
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
        t.tick(at(25.0))
        t.pause(at(27.0))
        t.resume(at(30.0))
        assertEquals(TimerEvent.BreakComplete(autoFocus = true), t.tick(at(33.01)))
        assertTrue(t.onTime, "the break ended on time, counting the pause")

        // Manual breaks: starting the break 3 minutes late is fine too.
        t = Timer(cfg(false).copy(autoFocus = true))
        t.startFocus(t0, 25.0)
        t.tick(at(25.0))
        assertFalse(t.running)
        t.resume(at(28.0))
        t.tick(at(33.01))
        assertTrue(t.onTime)

        // But starting the next focus long after a paused break still ends it.
        t = Timer(cfg(true))
        t.startFocus(t0, 25.0)
        t.tick(at(25.0))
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
        t.tick(at(25.0))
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
        assertEquals(TimerEvent.FocusComplete(25.0, paused = false, onTime = false), t.tick(at(25.0)))
        assertEquals(Phase.ShortBreak, t.phase)
        assertTrue(t.running)
        val t1 = at(30.0)
        assertEquals(TimerEvent.BreakComplete(autoFocus = false), t.tick(t1))
        assertEquals(Phase.Idle, t.phase)
        t.startFocus(t1, 25.0)
        t.tick(t1 + mins(25.0))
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
        assertTrue(t.tick(at(85.0)) is TimerEvent.FocusComplete)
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
        t.tick(at(1.0))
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
        assertTrue(t.tick(t0 + 25_000_000_000L) is TimerEvent.FocusComplete)
    }

    // ----- Android additions -----

    @Test
    fun aSnapshotRestoresTheSameTimer() {
        val t = Timer(cfg(true))
        t.startFocus(t0, 25.0)
        t.tick(at(25.0))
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
        // The phone sleeps through the whole session: the next tick, an hour
        // later, completes it and credits the moment it really ended.
        val t = Timer(cfg(false))
        t.startFocus(t0, 25.0)
        val back = Timer.restore(t.snapshot(), cfg(false))
        assertEquals(TimerEvent.FocusComplete(25.0, paused = false, onTime = false), back.tick(at(60.0)))
        // The break waits to be started; the 35 extra minutes count as waiting, not as lateness.
        back.resume(at(61.0))
        back.tick(at(66.0))
        back.startFocus(at(66.5), 25.0)
        assertTrue(back.onTime)
    }

    @Test
    fun catchingUpAfterSleepRunsEveryPhaseThatEnded() {
        // Auto loop, phone asleep for 69 minutes: focus (25) -> break (5) ->
        // focus (25) -> long break, each starting when the last really ended.
        val t = Timer(cfg(true).copy(autoFocus = true))
        t.startFocus(t0, 25.0)
        val events = generateSequence { t.tick(at(69.0)) }.toList()
        assertEquals(
            listOf(
                TimerEvent.FocusComplete(25.0, paused = false, onTime = false),
                TimerEvent.BreakComplete(autoFocus = true),
                TimerEvent.FocusComplete(25.0, paused = false, onTime = true),
            ),
            events,
        )
        assertEquals(Phase.LongBreak, t.phase)
        assertEquals(mins(1.0), t.remaining(), "the long break began at 55 minutes")
    }

    @Test
    fun remainingAtDoesNotChangeTheTimer() {
        val t = Timer(cfg(true))
        t.startFocus(t0, 25.0)
        assertEquals(mins(15.0), t.remainingAt(at(10.0)))
        assertEquals(mins(25.0), t.remaining())
    }
}
