package dev.thaumiel.catcompanion.core.render

import dev.thaumiel.catcompanion.core.content.Art
import dev.thaumiel.catcompanion.core.content.Rgb
import dev.thaumiel.catcompanion.core.content.WallFx
import dev.thaumiel.catcompanion.core.TestContent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class WallFxTest {
    private val fx = WallFx(warp = 1.5, pulse = 0.5, glitch = 0.1, color = Rgb(0x3d, 0x08, 0x12), glow = Rgb(0xff, 0x3a, 0x4a))
    private val pattern = Art.parse("||:|!|||:\n|:||||!|:")

    private fun draw(t: Double, colour: Fx = Fx.Rgb): Grid =
        Grid(40, 12).also { it.tileFx(Rect(0, 0, 40, 12), pattern, fx, t, colour) }

    private fun colours(g: Grid) = (0 until g.height).flatMap { y -> (0 until g.width).mapNotNull { x -> g.style(x, y).rgb } }

    @Test fun redStaticHasALivingWall() {
        val reg = TestContent.registry
        val wall = assertNotNull(reg.scene("red_static")?.wallFx)
        assertTrue(wall.warp > 0 && wall.pulse > 0)
        assertNotNull(reg.outdoor("red_static")?.layers?.firstOrNull { it.fx != null }, "the run's static band should move too")
    }

    @Test fun theWallBendsOverTime() {
        assertNotEquals(draw(0.0).toString(), draw(1.3).toString())
        assertEquals(draw(2.0).toString(), draw(2.0).toString(), "the same moment draws the same wall")
    }

    @Test fun rowsShiftByDifferentAmounts() {
        val shifts = (0 until 12).map { wallShift(fx.copy(glitch = 0.0), it, 0.7) }.toSet()
        assertTrue(shifts.size > 1, "rows should ripple, not slide together: $shifts")
    }

    @Test fun theColourPulsesBetweenRestAndGlow() {
        val seen = (0 until 20).flatMap { colours(draw(it * 0.37)) }.toSet()
        assertTrue(seen.size > 3, "expected several shades, got $seen")
        assertTrue(seen.all { it.r >= fx.color!!.r && it.r <= fx.glow!!.r })
    }

    private val wild = fx.copy(surge = 0.9, cascade = 0.25, smear = 0.2, dropout = 0.05, hot = Rgb(0xff, 0xd0, 0xc8))

    @Test fun aSurgePressesOutFromOnePointAndSagsBack() {
        // Somewhere in the first surge the wall is pushed hard; much later in it, barely.
        val peak = (0 until 40).maxOf { x -> (0 until 12).maxOf { y -> surgePush(wild, 40, 12, x, y, 0.25) } }
        val late = (0 until 40).maxOf { x -> (0 until 12).maxOf { y -> surgePush(wild, 40, 12, x, y, 2.5) } }
        assertTrue(peak > 0.5, "peak push $peak")
        assertTrue(late < peak / 4, "late push $late should have sagged from $peak")
    }

    @Test fun theWildWallFlaresHotAndKeepsMoving() {
        fun g(t: Double) = Grid(60, 20).also { it.tileFx(Rect(0, 0, 60, 20), pattern, wild, t, Fx.Rgb) }
        assertTrue((0 until 12).any { anyHot(g(it * 0.21), wild) }, "cascade heads, smears and surges should flare hot")
        val frames = (0 until 6).map { g(it / 12.0).toString() }.toSet()
        assertEquals(6, frames.size, "every twelfth of a second should look different")
        assertEquals(g(3.3).toString(), g(3.3).toString())
    }

    @Test fun monoUsesTheThemeNotColour() {
        val g = draw(1.0, Fx.Mono)
        assertTrue(colours(g).isEmpty())
    }
}

/** How far the surge pushes at a cell. */
private fun surgePush(fx: WallFx, w: Int, h: Int, x: Int, row: Int, t: Double): Double {
    val sg = surgeAt(fx, w, h, t * fx.speed) ?: return 0.0
    val d = kotlin.math.sqrt(((x - sg.cx) / 2.0).let { it * it } + (row - sg.cy).let { it * it }) / (sg.radius / 2)
    val k = (1 - d).coerceAtLeast(0.0)
    return sg.strength * k * k
}

/** Whether any cell is lit hotter than the glow colour. */
private fun anyHot(g: Grid, fx: WallFx): Boolean {
    val glow = fx.glow ?: return false
    val hot = fx.hot ?: return false
    for (y in 0 until g.height) for (x in 0 until g.width) {
        val c = g.style(x, y).rgb ?: continue
        if (c != glow && kotlin.math.abs(c.g - hot.g) < kotlin.math.abs(glow.g - hot.g)) return true
    }
    return false
}
