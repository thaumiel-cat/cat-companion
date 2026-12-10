package dev.thaumiel.catcompanion.core.render

import dev.thaumiel.catcompanion.core.TestContent
import dev.thaumiel.catcompanion.core.content.Messages
import dev.thaumiel.catcompanion.core.content.Pose
import dev.thaumiel.catcompanion.core.content.Quote
import dev.thaumiel.catcompanion.core.persist.Save
import java.io.File
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The focus-session run (render/Run.kt). */
class RunTest {
    private val reg = TestContent.registry
    private val target = 25 * 60.0

    private fun view(scene: String? = null, pose: Pose = Pose.Run, t: Double = 1.0): View {
        val save = Save.new(reg)
        if (scene != null) save.activeScene = scene
        return View.home(reg, save, t, pose, null, LocalTime.NOON)
    }

    private fun clock(elapsed: Double) = RunClock(elapsed, target, target - elapsed)

    private fun run(w: Int, h: Int, v: View, c: RunClock): Pair<Grid, Drawn> {
        val g = Grid(w, h)
        return g to drawRun(g, g.area, v, c)
    }

    /** The grid as text, with the cat's fine layer folded into cells. */
    private fun text(g: Grid): String {
        val rows = (0 until g.height).map { g.row(it).toCharArray() }
        g.fine?.let { f ->
            for (fy in 0 until f.h) for (fx in 0 until f.w) {
                val ch = f.char(fx, fy)
                if (ch == ' ') continue
                val x = Math.floorDiv(f.x + fx, 2)
                val y = Math.floorDiv(f.y + fy, 2)
                if (y in rows.indices && x in 0 until g.width && rows[y][x] == ' ') rows[y][x] = ch
            }
        }
        return rows.joinToString("\n") { String(it).trimEnd() }
    }

    @Test fun everySceneHasItsOutdoors() {
        for (s in reg.scenes) assertNotNull(reg.outdoor(s.meta.id), "no outdoors for ${s.meta.id}")
        assertTrue(reg.messages.nudges.isNotEmpty())
        assertTrue(reg.messages.quotes.isNotEmpty())
        for (q in reg.messages.quotes) assertTrue(q.who.isNotBlank(), "uncredited quote: ${q.text}")
    }

    @Test fun drawsAtEverySizeAndProgress() {
        for (s in reg.scenes) for ((w, h) in listOf(24 to 12, 44 to 20, 80 to 30)) for (e in listOf(0.0, target / 2, target - 1)) {
            val (g, d) = run(w, h, view(s.meta.id), clock(e))
            assertNotNull(d.size, "${s.meta.id} ${w}x$h at $e")
            assertNotNull(g.fine)
        }
    }

    @Test fun tooSmallDrawsNothing() {
        assertNull(run(8, 4, view(), clock(0.0)).second.size)
    }

    @Test fun goalArrivesBesideTheCat() {
        val v = view("japanese_garden")
        val out = reg.outdoor("japanese_garden")!!
        val (far, _) = run(60, 24, v, clock(10.0))
        val (near, d) = run(60, 24, v, clock(target - 1))
        val goalRow = out.near.rows.first().trim()
        assertTrue(goalRow !in text(far), "the near goal shows from the start")
        val at = text(near).lines().indexOfFirst { goalRow in it }
        assertTrue(at >= 0, "the goal isn't there at the end:\n${text(near)}")
        val gx = text(near).lines()[at].indexOf(goalRow)
        assertTrue(gx >= d.cat.right && gx <= d.cat.right + 12, "goal at $gx, cat ends at ${d.cat.right}")
        assertTrue("Made it!" in text(near))
    }

    @Test fun pausingFreezesTheWorld() {
        // Same elapsed time, different wall-clock t: only the cat may change.
        val a = run(60, 24, view(pose = Pose.Sit, t = 3.0), clock(300.0)).first
        val b = run(60, 24, view(pose = Pose.Sit, t = 9.0), clock(300.0)).first
        assertEquals(a.toString(), b.toString())
        val c = run(60, 24, view(pose = Pose.Sit, t = 9.0), clock(301.0)).first
        assertNotEquals(a.toString(), c.toString(), "the ground should move with elapsed time")
    }

    @Test fun messagesAlternateAndCredit() {
        val m = Messages(listOf("Phone down, {name}."), listOf(Quote("Q.", "Someone", "A Book")))
        assertEquals("Phone down, Tabby." to null, runMessage(m, clock(10.0), "Tabby"))
        val (q, credit) = runMessage(m, clock(MESSAGE_EVERY + 1), "Tabby")!!
        assertTrue("Q." in q)
        assertEquals("— Someone, A Book", credit)
        assertNull(runMessage(Messages.EMPTY, clock(0.0), "x"))
    }

    @Test fun theTrackCanBeLeftToTheApp() {
        val with = Grid(60, 30).also { drawRun(it, it.area, view(), clock(600.0)) }
        val without = Grid(60, 30).also { drawRun(it, it.area, view(), clock(600.0), track = false) }
        assertTrue(with.row(29).trim().startsWith("["))
        assertTrue((0 until 30).none { without.row(it).trim().startsWith("[") })
        assertTrue(without.row(29).isNotBlank(), "the ground moves down to the bottom row")
    }

    @Test fun trackFillsWithProgress() {
        assertEquals("[>····· o]", runTrack(0.0, 10, 'o'))
        assertEquals("[======= o]", runTrack(1.0, 11, 'o'))
        assertEquals(20, runTrack(0.5, 20, '*').length)
    }

    @Test fun wrapsAtSpaces() {
        assertEquals(listOf("one two", "three"), wrap("one two three", 8))
        assertEquals(listOf("abcd", "ef"), wrap("abcdef", 4))
    }

    /** Not a check: writes every scene's strip to build/run-preview.txt to look at. */
    @Test fun writePreview() {
        val sb = StringBuilder()
        for (s in reg.scenes) for (e in listOf(30.0, target * 0.6, target - 2)) {
            val (g, _) = run(52, 22, view(s.meta.id, t = e), clock(e))
            sb.append("== ${s.meta.id} at ${e.toInt()}s\n").append(text(g)).append("\n\n")
        }
        File("build/run-preview.txt").writeText(sb.toString())
    }
}
