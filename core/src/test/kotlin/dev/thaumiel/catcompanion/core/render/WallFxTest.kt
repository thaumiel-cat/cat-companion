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

    @Test fun monoUsesTheThemeNotColour() {
        val g = draw(1.0, Fx.Mono)
        assertTrue(colours(g).isEmpty())
    }
}
