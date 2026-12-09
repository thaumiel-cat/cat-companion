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
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ported from src/render/{mod,romp,anim,fx}.rs tests. */
class RenderTest {
    private val reg = TestContent.registry
    private val noon = LocalTime.NOON

    private fun render(w: Int, h: Int, save: Save, t: Double = 1.0, romp: Romp? = null, area: Rect = Rect(0, 0, w, h), gw: Int = w, gh: Int = h): Pair<Grid, Drawn> {
        val g = Grid(gw, gh)
        val v = View.home(reg, save, t, Pose.Sit, null, noon).copy(romp = romp)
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

    @Test fun everyRompRendersForEveryCatAndSize() {
        val save = Save.new(reg)
        equipAll(save)
        val toys = reg.toys.filter { RompKind.forToy(it.placement, it.play) != null }
        assertTrue(toys.size >= 5, "chase and dangle toys exist")
        val rng = Rng(4)
        reg.cats.forEachIndexed { i, cat ->
            save.cats.getOrPut(cat.meta.id) { CatProgress() }
            save.activeCat = cat.meta.id
            save.active().camo = reg.camos[i % reg.camos.size].id
            val toy = toys[i % toys.size]
            save.activeToy = toy.meta.id
            val romp = Romp.new(RompKind.forToy(toy.placement, toy.play)!!, 0.0, DEFAULT_REST, rng)
            for ((w, h) in listOf(12 to 6, 40 to 14, 100 to 28, 200 to 60)) {
                val area = Rect(3, 2, w, h)
                val frames = HashSet<String>()
                var t = 0.0
                while (t < romp.end) {
                    val (grid, _) = render(w, h, save, t, romp, area, w + 6, h + 4)
                    for (y in 0 until h + 4) for (x in 0 until w + 6) {
                        if (!area.contains(x, y)) assertEquals(' ', grid.char(x, y), "${cat.meta.id} ${w}x$h t=$t")
                    }
                    grid.fine?.let { f ->
                        for (y in 0 until f.h) for (x in 0 until f.w) if (f.char(x, y) != ' ') {
                            assertTrue(area.contains((f.x + x) / 2, (f.y + y) / 2), "${cat.meta.id} ${w}x$h t=$t: cat outside the room")
                        }
                    }
                    frames += grid.toString() + grid.fine?.let { "@${it.x},${it.y}\n$it" }
                    t += 0.25
                }
                if (w >= 40) assertTrue(frames.size > 5, "${cat.meta.id} with ${toy.meta.id}: the romp barely moves")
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

    // romp.rs

    private val room = Geometry(left = 1, right = 71, top = 1, floor = 30, home = 36, catHw = 12, catTop = 16, toyW = 5, toyH = 1)

    private fun sample(r: Romp, every: Double) = generateSequence(0) { it + 1 }.map { r.start + it * every }.takeWhile { it <= r.end + 0.5 }

    @Test fun chasesEndAtHomeWithTheToyClearOfTheCat() {
        for (seed in 0L until 200L) {
            val rng = Rng(seed)
            val rest = rng.f32().toDouble()
            val r = Romp.new(RompKind.Chase, 10.0, rest, rng)
            assertEquals(rest.coerceIn(0.05, 0.95), r.toyAt(10.0))
            assertFalse(r.rest() >= 0.3 && r.rest() < 0.7, "seed $seed: toy rests at ${r.rest()}")
            val end = r.chaseFrame(r.end, room)
            assertEquals(Triple(36, 0, Pose.Sit), Triple(end.cat, end.hop, end.pose), "seed $seed")
        }
    }

    @Test fun theCatStaysInTheRoomAndMovesSmoothly() {
        val g = room
        for (seed in 0L until 100L) {
            val r = Romp.new(RompKind.Chase, 0.0, DEFAULT_REST, Rng(seed))
            var last = g.home
            for (t in sample(r, 1.0 / 30.0)) {
                val f = r.chaseFrame(t, g)
                assertTrue(f.cat - g.catHw >= g.left && f.cat + g.catHw < g.right, "seed $seed t $t: $f")
                assertTrue(f.toy - g.toyW / 2 >= g.left && f.toy + g.toyW / 2 < g.right, "$f")
                assertTrue(f.hop in 0..2)
                assertTrue(abs(f.cat - last) <= 4, "seed $seed t $t: $last -> ${f.cat}")
                last = f.cat
            }
        }
    }

    @Test fun theCatCatchesUpAndPounces() {
        val r = Romp.new(RompKind.Chase, 0.0, 0.85, Rng(3))
        val pounces = sample(r, 0.05).map { r.chaseFrame(it, room) }.filter { it.pose == Pose.Play }.toList()
        assertTrue(pounces.isNotEmpty())
        for (f in pounces) {
            assertTrue(abs(f.toy - f.cat) <= room.catHw + room.toyW + 2 + 2, "pounced from too far: $f")
            assertEquals(f.toy < f.cat, f.facingLeft, "faces the toy: $f")
        }
        assertTrue(pounces.any { it.hop > 0 })
    }

    @Test fun theToyRollsContinuously() {
        val r = Romp.new(RompKind.Chase, 5.0, 0.2, Rng(11))
        var last = r.toyAt(5.0)
        for (t in sample(r, 0.01)) {
            val now = r.toyAt(t)
            assertTrue(abs(now - last) < 0.05, "jumped from $last to $now at $t")
            last = now
        }
        assertEquals(r.rest(), last)
    }

    @Test fun theLureHangsAboveTheCatAtRestAndSwoopsLowInARomp() {
        val g = room
        for (i in 0 until 200) {
            val l = lureAt(i * 0.1, null, g)
            assertTrue(l.end.second + g.toyH < g.catTop, "$l")
        }
        val r = Romp.new(RompKind.Dangle, 0.0, 0.0, Rng(5))
        assertTrue(sample(r, 0.05).count { lureAt(it, r, g).end.second >= g.catTop } > 0)
        assertTrue(sample(r, 0.05).count { r.dangleFrame(it, g).pose == Pose.Play } > 0)
        for (t in sample(r, 0.05)) {
            val l = lureAt(t, r, g)
            assertTrue(l.end.first >= g.left && l.end.first < g.right && l.end.second + g.toyH <= g.floor, "$l")
        }
    }

    @Test fun dangleRompsStartAndEndAtHome() {
        val r = Romp.new(RompKind.Dangle, 2.0, 0.0, Rng(9))
        assertEquals(room.home, r.dangleFrame(2.0, room).cat)
        assertEquals(room.home, r.dangleFrame(r.end, room).cat)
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

    @Test fun runsWhileFocusingSitsWhenPausedAndNeverRomps() {
        val a = Animator(Rng(3))
        var t = 0.0
        repeat(2_000) {
            t += 0.1
            a.update(t, AnimCtx(focusing = true, romp = RompKind.Chase, toyPlay = true))
            assertEquals(Pose.Run, a.pose)
            assertFalse(a.romping)
        }
        a.update(t + 0.1, AnimCtx(focusPaused = true, romp = RompKind.Chase, toyPlay = true))
        assertEquals(Pose.Sit, a.pose)
        assertFalse(a.startRomp(t + 0.2, AnimCtx(focusing = true, romp = RompKind.Chase)))
        assertFalse(a.startRomp(t + 0.2, AnimCtx(onBreak = true, romp = RompKind.Chase)))
        a.update(t + 0.3, AnimCtx(onBreak = true))
        assertEquals(Pose.Sleep, a.pose)
    }

    @Test fun rompsHappenOnTheirOwnAndFinish() {
        val a = Animator(Rng(1))
        val ctx = AnimCtx(romp = RompKind.Chase)
        var t = 0.0
        var started = 0
        var finished = 0
        repeat(20_000) {
            t += 0.1
            val before = a.romping
            a.update(t, ctx)
            if (!before && a.romping) started++
            if (before && !a.romping) finished++
        }
        assertTrue(started > 3, "started $started")
        assertTrue(finished >= started - 1)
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
