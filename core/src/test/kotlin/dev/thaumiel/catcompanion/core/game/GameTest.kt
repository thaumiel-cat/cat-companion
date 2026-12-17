package dev.thaumiel.catcompanion.core.game

import dev.thaumiel.catcompanion.core.TestContent
import dev.thaumiel.catcompanion.core.at
import dev.thaumiel.catcompanion.core.persist.Save
import dev.thaumiel.catcompanion.core.timer.Phase
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GameTest {
    private val reg = TestContent.registry
    private fun s(x: Double) = (x * NANOS).toLong()
    private fun min(x: Double) = s(x * 60)

    private fun game(): Game {
        val save = Save.new(reg)
        save.settings.autoBreaks = true
        return Game(reg, save, { at(2026, 3, 2, 10) }, seed = 1)
    }

    private fun Game.focusing(now: Long) {
        setFocusMinutes(25)
        tick(now)
        toggleTimer(now)
        tick(now)
        assertEquals(Phase.Focus, timer.phase)
    }

    @Test fun lockingTheScreenIsAllowed() {
        val g = game()
        val t0 = s(100.0)
        g.focusing(t0)
        assertEquals(Leave.Locked, g.onBackground(t0 + s(1.0), screenOn = false))
        g.tick(t0 + min(10.0))
        assertEquals(Phase.Focus, g.timer.phase)
        assertTrue(g.timer.running)
        g.tick(t0 + min(25.0) + s(1.0))
        assertTrue(g.timer.overtime, "a missed end runs on")
        g.tick(t0 + min(50.0) + s(1.0))
        assertEquals(Phase.ShortBreak, g.timer.phase)
        assertEquals(1L, g.save.stats.sessionsCompleted)
        assertEquals(50.0, g.save.history.last().minutes, 1e-6)
    }

    @Test fun comingBackInTimeOnlyGetsAReaction() {
        val g = game()
        val t0 = s(100.0)
        g.focusing(t0)
        val leave = g.onBackground(t0 + min(1.0), screenOn = true)
        assertIs<Leave.Grace>(leave)
        assertEquals(t0 + min(1.0) + s(10.0), leave.deadline)
        assertTrue(g.onForeground(t0 + min(1.0) + s(6.0)))
        assertEquals("You're back!", g.anim.bubble)
        assertNull(g.graceDeadline)
        g.tick(t0 + min(2.0))
        assertEquals(Phase.Focus, g.timer.phase)
        assertEquals(0L, g.save.stats.sessionsAbandoned)
    }

    @Test fun stayingAwayAbandonsAtTheDeadline() {
        val g = game()
        val t0 = s(100.0)
        g.focusing(t0)
        g.onBackground(t0 + min(5.0), screenOn = true)
        // The alarm (or the next look at the app) comes much later.
        g.tick(t0 + min(20.0))
        assertEquals(Phase.Idle, g.timer.phase)
        assertEquals(1L, g.save.stats.sessionsAbandoned)
        val rec = g.save.history.last()
        assertEquals(false, rec.completed)
        // Counted up to the deadline, not to when it was noticed.
        assertEquals(5.0 + 10.0 / 60.0, rec.minutes, 1e-6)
        assertTrue(g.notices.any { it.kind == Notice.Kind.Abandoned })
        assertTrue(g.popups.any { it is Popup.Info && it.title == "Session abandoned" })
        assertTrue(!g.onForeground(t0 + min(21.0)))
    }

    @Test fun aSessionThatEndsDuringTheGracePeriodStillCounts() {
        val g = game()
        val t0 = s(100.0)
        g.focusing(t0)
        g.onBackground(t0 + min(25.0) - s(3.0), screenOn = true)
        g.tick(t0 + min(30.0))
        assertEquals(1L, g.save.stats.sessionsCompleted)
        assertEquals(0L, g.save.stats.sessionsAbandoned)
        assertNull(g.graceDeadline)
    }

    @Test fun unlockingIntoAnotherAppStartsTheCountdown() {
        val g = game()
        val t0 = s(100.0)
        g.focusing(t0)
        assertEquals(Leave.Locked, g.onBackground(t0 + s(5.0), screenOn = false))
        assertIs<Leave.Grace>(g.onUnlockedElsewhere(t0 + min(3.0)))
        assertEquals(Leave.Ignored, g.onUnlockedElsewhere(t0 + min(3.0) + s(1.0)))
    }

    @Test fun leavingWhileIdleOrPausedIsIgnored() {
        val g = game()
        assertEquals(Leave.Ignored, g.onBackground(s(1.0), screenOn = true))
        g.focusing(s(2.0))
        g.toggleTimer(s(3.0))
        assertEquals(Leave.Ignored, g.onBackground(s(4.0), screenOn = true))
    }

    @Test fun stateSurvivesProcessDeathAndReboots() {
        val g = game()
        val t0 = s(1000.0)
        g.focusing(t0)
        g.onBackground(t0 + min(2.0), screenOn = true)
        val json = Json.parseToJsonElement(g.state().toString()) as JsonObject
        // Same boot: nothing shifts.
        val h = Game(reg, g.save, { at(2026, 3, 2, 10) }, seed = 2)
        h.restore(json, 0)
        assertEquals(g.graceDeadline, h.graceDeadline)
        assertEquals(Phase.Focus, h.timer.phase)
        // After a reboot the clock restarted near zero: shift by the difference.
        val r = Game(reg, g.save, { at(2026, 3, 2, 10) }, seed = 3)
        val shift = s(5.0) - (t0 + min(2.0))
        r.restore(json, shift)
        assertEquals(s(5.0) + s(10.0), r.graceDeadline)
        assertNotNull(r.timer.remainingAt(s(5.0)))
        assertEquals(min(23.0), r.timer.remainingAt(s(5.0)))
    }

    @Test fun unseenResultsSurviveProcessDeath() {
        val g = game()
        g.focusing(s(1.0))
        g.onBackground(s(2.0), screenOn = true)
        g.tick(s(60.0))
        val json = Json.parseToJsonElement(g.state().toString()) as JsonObject
        val h = Game(reg, g.save, { at(2026, 3, 2, 10) }, seed = 2)
        h.restore(json, 0)
        assertEquals("Session abandoned", (h.popups.first() as Popup.Info).title)
    }

    @Test fun catchingUpAfterSleepPaysEverySession() {
        val g = game()
        g.save.settings.autoFocus = true
        val t0 = s(100.0)
        g.focusing(t0)
        // Missed sessions run to their cap: 50 + 5 + 50 + 5 = 110 min later,
        // two sessions and two breaks.
        g.tick(t0 + min(111.0))
        assertEquals(2L, g.save.stats.sessionsCompleted)
        assertEquals(Phase.Focus, g.timer.phase)
        assertEquals(min(24.0), g.timer.remainingAt(t0 + min(111.0)))
    }

    @Test fun abandonAsksFirst() {
        val g = game()
        g.focusing(s(1.0))
        g.askAbandon()
        val p = g.popups.first()
        assertIs<Popup.Ask>(p)
        g.answer(true, s(60.0))
        assertEquals(Phase.Idle, g.timer.phase)
        assertEquals(1L, g.save.stats.sessionsAbandoned)
    }

    @Test fun settingsStepThroughTheirRanges() {
        val g = game()
        g.adjust(Setting.LeaveGrace, 1)
        assertEquals(15, g.save.settings.leaveGraceSecs)
        repeat(20) { g.adjust(Setting.LeaveGrace, 1) }
        assertEquals(120, g.save.settings.leaveGraceSecs)
        repeat(20) { g.adjust(Setting.LeaveGrace, -1) }
        assertEquals(3, g.save.settings.leaveGraceSecs)
        g.adjust(Setting.FocusMin, 1)
        assertEquals(30, g.nextFocusMin)
    }

    @Test fun catStyleSwitchesBetweenTextAndSolidAndIsSaved() {
        val g = game()
        assertEquals("text", g.settingValue(Setting.CatStyle))
        g.adjust(Setting.CatStyle, 1)
        assertEquals("solid", g.settingValue(Setting.CatStyle))
        val back = dev.thaumiel.catcompanion.core.persist.SaveJson.decode(dev.thaumiel.catcompanion.core.persist.SaveJson.encode(g.save))
        assertTrue(back.settings.solidCats)
        g.adjust(Setting.CatStyle, -1)
        assertFalse(g.save.settings.solidCats)
    }

    @Test fun otherAppsAreSilencedOnlyWhileFocusingWithUs() {
        val g = game()
        val t0 = s(100.0)
        assertFalse(g.quietWanted)
        g.focusing(t0)
        assertFalse(g.quietWanted, "off unless the setting is on")
        g.adjust(Setting.QuietFocus, 1)
        assertEquals("on", g.settingValue(Setting.QuietFocus))
        assertTrue(g.quietWanted)
        g.onBackground(t0 + s(1.0), screenOn = false)
        assertTrue(g.quietWanted, "locking the phone keeps it quiet")
        g.onForeground(t0 + s(2.0))
        g.onBackground(t0 + s(3.0), screenOn = true)
        assertFalse(g.quietWanted, "the leave warning must get through")
        g.onForeground(t0 + s(4.0))
        assertTrue(g.quietWanted)
        g.toggleTimer(t0 + s(5.0))
        assertFalse(g.quietWanted, "paused")
        g.toggleTimer(t0 + s(6.0))
        g.tick(t0 + min(26.0))
        assertTrue(g.quietWanted, "overtime is still focus")
        g.finishFocus(t0 + min(26.5))
        assertFalse(g.quietWanted, "breaks are not quiet")
        val back = dev.thaumiel.catcompanion.core.persist.SaveJson.decode(dev.thaumiel.catcompanion.core.persist.SaveJson.encode(g.save))
        assertTrue(back.settings.quietFocus)
    }

    // ----- Overtime -----

    @Test fun overtimeBuzzesEachMinuteThenFinishCreditsIt() {
        val g = game()
        val t0 = s(100.0)
        g.focusing(t0)
        g.tick(t0 + min(25.0))
        assertTrue(g.timer.overtime)
        assertEquals(listOf(Notice.Kind.Overtime), g.notices.map { it.kind })
        assertEquals(t0 + min(26.0), g.phaseEndsAt(t0 + min(25.0)), "wakes for the next buzz")
        g.notices.clear()
        g.tick(t0 + min(25.5))
        assertTrue(g.notices.isEmpty())
        g.tick(t0 + min(26.0))
        assertEquals(listOf(Notice.Kind.Overtime), g.notices.map { it.kind })
        g.notices.clear()
        g.finishFocus(t0 + min(32.0))
        assertEquals(Phase.ShortBreak, g.timer.phase)
        assertTrue(g.timer.running, "the break starts as usual")
        assertEquals(listOf(Notice.Kind.FocusDone), g.notices.map { it.kind })
        val rec = g.save.history.last()
        assertTrue(rec.completed)
        assertEquals(32.0, rec.minutes, 1e-6)
        assertEquals(25.0, rec.plannedMin!!, 1e-6)
        assertEquals(1L, g.save.stats.sessionsCompleted)
        assertTrue((g.popups.last() as Popup.Info).lines.first().contains("(7 overtime)"))
    }

    @Test fun abandoningInOvertimeFinishesInstead() {
        val g = game()
        val t0 = s(100.0)
        g.focusing(t0)
        g.tick(t0 + min(30.0))
        g.askAbandon(t0 + min(30.0))
        assertTrue(g.popups.none { it is Popup.Ask }, "nothing to lose, so no question")
        assertEquals(Phase.ShortBreak, g.timer.phase)
        assertEquals(1L, g.save.stats.sessionsCompleted)
        assertEquals(0L, g.save.stats.sessionsAbandoned)
        assertEquals(30.0, g.save.history.last().minutes, 1e-6)
    }

    @Test fun confirmingAnAbandonThatReachedItsLengthFinishes() {
        val g = game()
        val t0 = s(100.0)
        g.focusing(t0)
        g.askAbandon(t0 + min(24.0))
        g.answer(true, t0 + min(27.0))
        assertEquals(1L, g.save.stats.sessionsCompleted)
        assertEquals(0L, g.save.stats.sessionsAbandoned)
        assertEquals(27.0, g.save.history.last().minutes, 1e-6)
    }

    @Test fun leavingDuringOvertimeFinishesWithCredit() {
        val g = game()
        val t0 = s(100.0)
        g.focusing(t0)
        g.tick(t0 + min(26.0))
        assertIs<Leave.Grace>(g.onBackground(t0 + min(28.0), screenOn = true))
        g.tick(t0 + min(40.0))
        assertNull(g.graceDeadline)
        assertEquals(1L, g.save.stats.sessionsCompleted)
        assertEquals(0L, g.save.stats.sessionsAbandoned)
        assertTrue(g.notices.none { it.kind == Notice.Kind.Abandoned })
        // Credited up to when the grace ran out.
        assertEquals(28.0 + 10.0 / 60.0, g.save.history.last().minutes, 1e-6)
    }

    @Test fun overtimeSurvivesProcessDeath() {
        val g = game()
        val t0 = s(100.0)
        g.focusing(t0)
        g.tick(t0 + min(27.0))
        val json = Json.parseToJsonElement(g.state().toString()) as JsonObject
        val h = Game(reg, g.save, { at(2026, 3, 2, 10) }, seed = 2)
        h.restore(json, 0)
        assertTrue(h.timer.overtime)
        h.tick(t0 + min(52.0))
        assertEquals(Phase.ShortBreak, h.timer.phase)
        assertEquals(50.0, h.save.history.last().minutes, 1e-6)
    }
}
