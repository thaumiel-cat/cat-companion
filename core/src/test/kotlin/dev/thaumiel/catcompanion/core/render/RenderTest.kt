package dev.thaumiel.catcompanion.core.render

import dev.thaumiel.catcompanion.core.Rng
import dev.thaumiel.catcompanion.core.TestContent
import dev.thaumiel.catcompanion.core.content.CamoEffect
import dev.thaumiel.catcompanion.core.content.Pose
import dev.thaumiel.catcompanion.core.content.Size
import dev.thaumiel.catcompanion.core.content.Slot
import dev.thaumiel.catcompanion.core.persist.CatProgress
import dev.thaumiel.catcompanion.core.persist.Save
import dev.thaumiel.catcompanion.core.render.cat.PoseSpec
import java.time.LocalTime
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ported from src/render/{mod,anim,fx}.rs tests. */
class RenderTest {
    private val reg = TestContent.registry
    private val noon = LocalTime.NOON

    private fun render(w: Int, h: Int, save: Save, t: Double = 1.0, area: Rect = Rect(0, 0, w, h), gw: Int = w, gh: Int = h): Pair<Grid, Drawn> {
        val g = Grid(gw, gh)
        val v = View.home(reg, save, t, Pose.Sit, null, noon)
        return g to drawView(g, area, v)
    }

    private fun equipAll(save: Save) {
        for (slot in Slot.entries) {
            reg.accessories.firstOrNull { it.slot == slot && !it.meta.hidden }?.let { save.active().equipped[slot] = it.meta.id }
        }
    }

    @Test fun nappingCatStaysCentredAndInside() {
        val area = Rect(10, 0, 40, 10)
        assertEquals(20, napX(area, 25, 10, 20) { 0 })
        assertEquals(30, napX(area, 40, 10, 20) { 0 })
        assertEquals(10, napX(area, 10, 10, 20) { 0 })
        assertEquals(15, napX(area, 25, 10, 20) { x -> (x + 20 - 35).coerceIn(0, 10) })
        assertEquals(12, napX(area, 25, 10, 20) { x -> abs(x - 12) + 1 })
    }

    @Test fun sizeTierTracksAvailableSpace() {
        val save = Save.new(reg)
        assertEquals(Size.Small, render(30, 12, save).second.size)
        assertEquals(Size.Medium, render(60, 18, save).second.size)
        assertEquals(Size.Large, render(120, 30, save).second.size)
    }

    @Test fun fullLoadoutRendersAtManySizes() {
        val save = Save.new(reg)
        for (item in reg.room) save.room[item.slot] = item.meta.id
        save.activeToy = reg.toys.first().meta.id
        save.active().level = 20
        equipAll(save)
        for (scene in reg.scenes) {
            save.activeScene = scene.meta.id
            for ((w, h) in listOf(10 to 5, 40 to 14, 80 to 24, 200 to 60)) render(w, h, save)
        }
        for (cat in reg.cats) {
            save.cats.getOrPut(cat.meta.id) { CatProgress() }
            save.activeCat = cat.meta.id
            val (grid, d) = render(100, 28, save)
            assertTrue(d.cat.width > 0)
            assertTrue(grid.toString().trim().length > 20, "${cat.meta.id} drew nothing")
            for (camo in reg.camos) {
                save.active().camo = camo.id
                save.active().camos += camo.id
                for ((w, h) in listOf(12 to 6, 40 to 14, 100 to 28)) render(w, h, save)
            }
        }
    }

    @Test fun everyToyRendersInsideTheRoomForEveryCatAndSize() {
        val save = Save.new(reg)
        equipAll(save)
        reg.cats.forEachIndexed { i, cat ->
            save.cats.getOrPut(cat.meta.id) { CatProgress() }
            save.activeCat = cat.meta.id
            save.active().camo = reg.camos[i % reg.camos.size].id
            save.activeToy = reg.toys[i % reg.toys.size].meta.id
            for ((w, h) in listOf(12 to 6, 40 to 14, 100 to 28, 200 to 60)) {
                val area = Rect(3, 2, w, h)
                for (t in listOf(0.0, 0.7, 1.9, 3.3)) {
                    val (grid, _) = render(w, h, save, t, area, w + 6, h + 4)
                    for (y in 0 until h + 4) for (x in 0 until w + 6) {
                        if (!area.contains(x, y)) assertEquals(' ', grid.char(x, y), "${cat.meta.id} ${w}x$h t=$t")
                    }
                    grid.fine?.let { f ->
                        for (y in 0 until f.h) for (x in 0 until f.w) if (f.char(x, y) != ' ') {
                            assertTrue(area.contains((f.x + x) / 2, (f.y + y) / 2), "${cat.meta.id} ${w}x$h t=$t: cat outside the room")
                        }
                    }
                }
            }
        }
    }

    @Test fun everyCatDrawsEveryPoseAtEverySize() {
        for (cat in reg.cats) for (look in listOf(cat.look, cat.variant)) for (size in Size.entries) {
            val (fw, fh) = footprint(look, size)
            for (pose in Pose.entries) for (t in listOf(0.0, 0.4, 1.0, 2.0)) {
                val spec = poseSpec(pose, t, t)
                val c = catCanvas(look, spec, size)
                val img = paintLook(c, look, t, Fx.Rgb)
                val text = String(img.chars)
                assertTrue(text.count { it != ' ' } > 20, "${cat.meta.id} $size $pose drew nothing")
                // Eyes show when open, and the cat isn't much bigger than its footprint.
                if (pose == Pose.Sit && !spec.sleep) assertTrue(img.chars.indices.any { c.reg[it] == 'e' || c.reg[it] == 'k' }, "${cat.meta.id} $size has no eyes")
                if (!spec.sleep) assertTrue(cellsOf(c).second <= fh + 4, "${cat.meta.id} $size $pose is ${cellsOf(c)} vs $fw x $fh")
            }
        }
    }

    @Test fun aCatFacingLeftIsItsMirrorImage() {
        val look = reg.cat("tabby")!!.look
        val r = catCanvas(look, PoseSpec(), Size.Large)
        val l = catCanvas(look, PoseSpec(), Size.Large, mirrored = true)
        for (y in 0 until r.h) for (x in 0 until r.w) {
            val a = r.reg[r.idx(x, y)]
            val b = l.reg[l.idx(r.w - 1 - x, y)]
            assertEquals(if (dev.thaumiel.catcompanion.core.render.cat.kindOf(a) == dev.thaumiel.catcompanion.core.render.cat.CellKind.Line) dev.thaumiel.catcompanion.core.content.mirrorChar(a) else a, b)
        }
        // The same frame is drawn the same every time.
        assertEquals(String(paintLook(r, look, 1.0, Fx.Rgb).chars), String(paintLook(catCanvas(look, PoseSpec(), Size.Large), look, 1.0, Fx.Rgb).chars))
    }

    @Test fun particlesFillTheRainyScene() {
        val save = Save.new(reg)
        val scene = reg.scenes.first { it.particles.isNotEmpty() }
        save.activeScene = scene.meta.id
        val ps = ParticleSystem()
        ps.update(scene, 0.1f, Rng(1))
        val with = Grid(80, 24).also { drawView(it, it.area, View.home(reg, save, 1.0, Pose.Sit, ps, noon)) }
        val without = render(80, 24, save).first
        assertNotEquals(without.toString(), with.toString())
    }

    @Test fun theLureHangsAboveTheCat() {
        val area = Rect(1, 1, 150, 39)
        for (i in 0 until 200) {
            val l = lureAt(i * 0.1, area, home = 76, catHw = 12, catTop = 26, toyW = 5)
            assertTrue(l.end.second + 1 < 26 && l.end.second > l.tip.second, "$l")
            assertTrue(l.end.first >= area.left && l.end.first < area.right, "$l")
        }
    }

    // anim.rs

    @Test fun sleepsOnBreakAndNeverFlicksTailWhenLocked() {
        val a = Animator(Rng(7))
        a.update(0.0, AnimCtx(onBreak = true))
        assertEquals(Pose.Sleep, a.pose)
        var t = 0.0
        repeat(500) {
            t += 0.5
            a.update(t, AnimCtx(focusPaused = true))
            assertTrue(a.pose !in setOf(Pose.Tail, Pose.Play, Pose.Sleep), "${a.pose}")
        }
    }

    @Test fun runsWhileFocusingAndSitsWhenPaused() {
        val a = Animator(Rng(3))
        var t = 0.0
        repeat(2_000) {
            t += 0.1
            a.update(t, AnimCtx(focusing = true, toyPlay = true))
            assertEquals(Pose.Run, a.pose)
        }
        a.update(t + 0.1, AnimCtx(focusPaused = true, toyPlay = true))
        assertEquals(Pose.Sit, a.pose)
        a.update(t + 0.3, AnimCtx(onBreak = true))
        assertEquals(Pose.Sleep, a.pose)
    }

    @Test fun playsInPlaceOnlyWithAPlayableToy() {
        fun plays(toyPlay: Boolean): Int {
            val a = Animator(Rng(1))
            var t = 0.0
            var n = 0
            repeat(20_000) {
                t += 0.1
                a.update(t, AnimCtx(toyPlay = toyPlay))
                if (a.pose == Pose.Play) n++
            }
            return n
        }
        assertTrue(plays(true) > 0, "plays with a toy out")
        assertEquals(0, plays(false), "never plays without one")
    }

    @Test fun reactionsHoldThenClear() {
        val a = Animator(Rng(2))
        a.react(0.0, "!", Pose.Play, 2.0)
        a.update(1.0, AnimCtx())
        assertEquals(Pose.Play, a.pose)
        assertEquals("!", a.bubble)
        a.update(2.5, AnimCtx())
        assertNull(a.bubble)
    }

    // fx.rs

    @Test fun effectsColourWhenAllowedAndShimmerWhenNot() {
        assertTrue(fxStyle(CamoEffect.Gilded, Style.BASE, Fx.Rgb, 20, 0, 0.0, '$').rgb != null)
        for (e in listOf(CamoEffect.Gilded, CamoEffect.Opaline, CamoEffect.Prismatic, CamoEffect.Nebula)) {
            assertNull(fxStyle(e, Style.BASE, Fx.Mono, 4, 1, 0.5, '*').rgb, "$e must not use colour in mono")
        }
        assertEquals(Style.BASE, fxStyle(CamoEffect.Nebula, Style.BASE, Fx.Rgb, 1, 1, 0.0, ' '))
    }

    @Test fun prismaticMovesOverTime() {
        assertNotEquals(fxStyle(CamoEffect.Prismatic, Style.BASE, Fx.Rgb, 5, 5, 0.0, '=').rgb, fxStyle(CamoEffect.Prismatic, Style.BASE, Fx.Rgb, 5, 5, 1.0, '=').rgb)
    }

    // theme/mod.rs

    @Test fun builtInThemesHaveReadableDimText() {
        fun lum(c: dev.thaumiel.catcompanion.core.content.Rgb): Double {
            fun ch(v: Int): Double { val x = v / 255.0; return if (x <= 0.03928) x / 12.92 else Math.pow((x + 0.055) / 1.055, 2.4) }
            return 0.2126 * ch(c.r) + 0.7152 * ch(c.g) + 0.0722 * ch(c.b)
        }
        for (def in reg.themes) {
            val t = Theme.resolve(def.meta.id, reg, true, 0)
            val dim = t.dim ?: continue
            val bg = t.bg ?: continue
            val (a, b) = lum(dim) to lum(bg)
            assertTrue((maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05) >= 3.5, def.meta.id)
        }
    }

    @Test fun autoFollowsTheSystem() {
        assertEquals("mono-light", Theme.resolve("auto", reg, false, 0).id)
        assertEquals("mono-dark", Theme.resolve("auto", reg, true, 0).id)
        assertEquals(Border.Double, Theme.resolve("terminal", reg, true, 2).border)
        assertNull(Theme.resolve("terminal", reg, true, 0).fg)
    }

    /** Prints a few scenes: `./gradlew :core:test -Pdump` is not wired; run this test alone to look. */
    @Test fun dumpForEyeballing() {
        val save = Save.new(reg)
        val out = StringBuilder()
        for ((w, h) in listOf(36 to 14, 60 to 20)) {
            val g = render(w, h, save).first
            out.append("== ${w}x$h\n").append(g).append('\n').append(g.fine).append('\n')
        }
        java.io.File("build/scene-dump.txt").writeText(out.toString())
    }
}
