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
        val toys = reg.toys.filter { RompKind.of(it) != null }
        assertTrue(toys.size >= 5, "chase and dangle toys exist")
        val rng = Rng(4)
        reg.cats.forEachIndexed { i, cat ->
            save.cats.getOrPut(cat.meta.id) { CatProgress() }
            save.activeCat = cat.meta.id
            save.active().camo = reg.camos[i % reg.camos.size].id
            val toy = toys[i % toys.size]
            save.activeToy = toy.meta.id
            val romp = Romp.new(RompKind.of(toy)!!, 0.0, DEFAULT_REST, rng)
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

    @Test fun everyCatDrawsEveryPlayMoveAtEverySize() {
        val names = listOf("walk", "stalk", "crouch", "leap", "land", "pin", "rear", "jump")
        for (cat in reg.cats) {
            assertEquals(names.toSet(), cat.look.art.moves.keys, cat.meta.id)
            for (size in Size.entries) for (m in names) for (f in cat.look.art.moves.getValue(m).indices) {
                val c = catCanvas(cat.look, PoseSpec(move = m, moveFrame = f), size, mirrored = f % 2 == 1)
                assertTrue(c.anchors.containsKey("centre"), "${cat.meta.id} $m")
                assertTrue(String(paintLook(c, cat.look, 0.0, Fx.Rgb).chars).count { it != ' ' } > 20, "${cat.meta.id} $size $m[$f] drew nothing")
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

    // Romps (Android: side on, across the zoomed-out room).

    private val room = Geometry(left = 1, right = 151, top = 1, floor = 40, home = 76, catHw = 12, catTop = 26, toyW = 5, toyH = 1, bodyLen = 40, bodyH = 20, reachH = 30)

    private fun sample(r: Romp, every: Double) = generateSequence(0) { it + 1 }.map { r.start + it * every }.takeWhile { it <= r.end + 0.5 }

    private fun romp(kind: RompKind, seed: Long, start: Double = 0.0, rest: Double = DEFAULT_REST) =
        Romp.new(kind, start, rest, Rng(seed)).also { it.frameAt(start, room) }

    @Test fun everyRompEndsSittingAtHome() {
        for (kind in RompKind.entries) for (seed in 0L until 60L) {
            val r = romp(kind, seed, 10.0, Rng(seed + 99).f32().toDouble())
            val first = r.frameAt(10.0, room)
            assertEquals(Triple(room.home, null, 0.0), Triple(first.cat, first.spec, first.lift), "$kind seed $seed starts")
            val end = r.frameAt(r.end, room)
            assertEquals(Triple(room.home, null, 0.0), Triple(end.cat, end.spec, end.lift), "$kind seed $seed")
            assertTrue(r.end - r.start in 2.0..30.0, "$kind seed $seed lasts ${r.end - r.start}")
        }
    }

    @Test fun theCatMovesSmoothlyAndStaysInTheRoom() {
        val l = room.bodyLen
        for (kind in RompKind.entries) for (seed in 0L until 40L) {
            val r = romp(kind, seed)
            var last: Frame? = null
            for (t in sample(r, 1.0 / 60.0)) {
                val f = r.frameAt(t, room)
                assertTrue(f.lift >= 0.0 && f.lift < room.wallRows, "$kind seed $seed t $t: $f")
                if (f.spec != null) assertTrue(f.x - l * 0.6 >= room.left * 2 && f.x + l * 0.6 <= room.right * 2, "$kind seed $seed t $t: outside $f")
                last?.let { p ->
                    // At most a gallop's worth per frame, or the small shift between sitting and standing.
                    assertTrue(abs(f.x - p.x) <= l * 0.2 + 1, "$kind seed $seed t $t: ${p.x} -> ${f.x}")
                    assertTrue(abs(f.lift - p.lift) <= room.bodyH * 0.5, "$kind seed $seed t $t: lift ${p.lift} -> ${f.lift}")
                }
                last = f
            }
        }
    }

    @Test fun theCatWalksOverSwatsOnceAndWalksBack() {
        for (kind in RompKind.entries) for (seed in 0L until 40L) {
            for (rest in listOf(0.05, 0.3, 0.5, 0.95)) {
                val r = romp(kind, seed, rest = rest)
                val frames = sample(r, 1.0 / 60.0).map { r.frameAt(it, room) }.toList()
                val moves = frames.mapNotNull { it.spec?.move }.toSet()
                val swat = if (kind == RompKind.Dangle) "rear" else "pin"
                assertTrue(swat in moves && moves.all { it == "walk" || it == swat }, "$kind seed $seed rest $rest: only walks and swats, $moves")
                assertTrue(frames.all { it.lift == 0.0 && it.spec?.run != true }, "$kind seed $seed: never leaves the floor or gallops")
                // One swat: a single unbroken run of swatting frames.
                val bouts = frames.map { it.spec?.move == swat }.zipWithNext().count { (a, b) -> !a && b }
                assertEquals(1, bouts, "$kind seed $seed rest $rest swats")
                if (kind != RompKind.Dangle) {
                    val hit = frames.first { it.spec?.move == swat }
                    assertTrue(abs(hit.toyX - hit.x) <= room.bodyLen * 0.6, "$kind seed $seed rest $rest: swatted from too far: $hit")
                    assertEquals(hit.toyX < hit.x, hit.facingLeft, "$kind seed $seed rest $rest: faces the toy")
                }
            }
        }
    }

    @Test fun theLaserFlicksAwayAndGoesOutAfterTheSwat() {
        for (seed in 0L until 30L) {
            val r = romp(RompKind.Laser, seed)
            val frames = sample(r, 1.0 / 30.0).map { r.frameAt(it, room) }.toList()
            for (f in frames) assertTrue(f.toyLift == 0.0 && f.toyX >= room.left * 2 && f.toyX <= room.right * 2, "seed $seed: $f")
            val swatAt = frames.indexOfFirst { it.spec?.move == "pin" }
            assertTrue(frames[swatAt].toyShown, "seed $seed: the dot is there when the paw comes down")
            assertFalse(frames.last().toyShown, "seed $seed: the laser is off at the end")
        }
    }

    @Test fun legsKeepPaceWithTheGround() {
        // Walk frames advance with the distance covered: the same distance, the same frame.
        val r = romp(RompKind.Chase, 5, rest = 0.95)
        val moving = sample(r, 1.0 / 120.0).map { r.frameAt(it, room) }.filter { it.spec?.move == "walk" }.toList()
        assertTrue(moving.size > 10)
        assertTrue(moving.map { it.spec!!.moveFrame }.distinct().size > 1, "the legs move")
        for ((a, b) in moving.zipWithNext()) if (a.x == b.x) assertEquals(a.spec!!.moveFrame, b.spec!!.moveFrame)
    }

    @Test fun aBattedToyRollsSmoothlyAndStops() {
        for (seed in 0L until 20L) {
            val r = romp(RompKind.Chase, seed, 5.0, 0.2)
            var last = r.frameAt(5.0, room).toyX
            for (t in sample(r, 0.01)) {
                val now = r.frameAt(t, room).toyX
                assertTrue(abs(now - last) < room.bodyLen * 0.35, "seed $seed: jumped from $last to $now at $t")
                last = now
            }
            assertEquals(r.rest(), r.toyAt(r.end + 5))
        }
    }

    @Test fun theLureHangsAboveTheCatAtRestAndTheCatGoesForItInARomp() {
        val g = room
        for (i in 0 until 200) {
            val l = lureAt(i * 0.1, null, g)
            assertTrue(l.end.second + g.toyH < g.catTop, "$l")
        }
        for (seed in 0L until 20L) {
            val r = romp(RompKind.Dangle, seed)
            var reared = 0
            for (t in sample(r, 0.05)) {
                val l = lureAt(t, r, g)
                assertTrue(l.end.first >= g.left && l.end.first < g.right && l.end.second + g.toyH <= g.floor && l.end.second > l.tip.second, "$l")
                val f = r.frameAt(t, g)
                if (f.spec?.move == "rear") {
                    reared++
                    // Batting it: the lure is within a body length or so, still swinging.
                    assertTrue(abs(l.end.first * 2.0 + 1 - f.x) <= g.bodyLen * 1.5, "seed $seed t $t: rears at nothing, $l $f")
                }
            }
            assertTrue(reared > 0, "seed $seed never went for it")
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

    /** The camera sampled at 120 Hz from [from] to [to]: no step between frames bigger than an eased 0.9 s glide allows. */
    private fun assertGlides(a: Animator, from: Double, to: Double, drive: (Double) -> Unit = {}) {
        var prev = a.camera(from)
        var t = from
        while (t < to) {
            t += 1.0 / 120
            drive(t)
            val c = a.camera(t)
            // FastOutSlowIn's steepest slope is under 3x the linear one (0.4 over 0.9 s): ~0.01 a frame at most. A snap is 0.4.
            assertTrue(abs(c - prev) < 0.015, "camera jumped ${"%.3f".format(prev)} -> ${"%.3f".format(c)} at t=${"%.3f".format(t)}")
            prev = c
        }
    }

    @Test fun cameraGlidesOutAndBackInAroundARomp() {
        val a = Animator(Rng(4))
        val ctx = AnimCtx(romp = RompKind.Laser, toyPlay = true)
        assertEquals(1.0, a.camera(0.0))
        assertTrue(a.startRomp(1.0, ctx))
        assertTrue(a.zoomed(1.0))
        assertEquals(1.0, a.camera(1.0), 1e-9, "starts close up")
        assertTrue(a.camera(1.0 + CAMERA_SECS / 2) in PLAY_ZOOM + 0.01..0.99, "halfway out is in between")
        assertEquals(PLAY_ZOOM, a.camera(1.0 + CAMERA_SECS), 1e-9)
        val end = a.romp!!.end
        assertGlides(a, 1.0, end + 2 * CAMERA_SECS) { a.update(it, ctx) }
        assertEquals(1.0, a.camera(end + 2 * CAMERA_SECS), 1e-9, "back close up")
        assertFalse(a.zoomed(end + 2 * CAMERA_SECS))
    }

    @Test fun cameraCutShortTurnsBackFromWhereItIs() {
        val a = Animator(Rng(5))
        a.startRomp(0.0, AnimCtx(romp = RompKind.Chase, toyPlay = true))
        val mid = a.camera(0.3)
        a.react(0.3, "!", Pose.Play)
        assertEquals(mid, a.camera(0.3), 1e-9, "no jump when a pat stops play mid-zoom")
        assertTrue(a.zoomed(0.3), "still drawn zoomed until the camera is back")
        assertGlides(a, 0.3, 0.3 + 2 * CAMERA_SECS)
        assertEquals(1.0, a.camera(0.3 + CAMERA_SECS), 1e-9)
    }

    @Test fun easingRunsFromZeroToOne() {
        assertEquals(0.0, fastOutSlowIn(0.0))
        assertEquals(1.0, fastOutSlowIn(1.0))
        var prev = 0.0
        for (i in 1..100) fastOutSlowIn(i / 100.0).also { assertTrue(it >= prev); prev = it }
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
