package dev.thaumiel.catcompanion.core.render

import dev.thaumiel.catcompanion.core.TestContent
import dev.thaumiel.catcompanion.core.content.Rgb
import dev.thaumiel.catcompanion.core.content.Size
import dev.thaumiel.catcompanion.core.render.cat.FUR
import dev.thaumiel.catcompanion.core.render.cat.MONO_MARK
import dev.thaumiel.catcompanion.core.render.cat.PoseSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The flat (A1) painter: readable fur, and marks that show without colour. */
class PaintTest {
    private val reg = TestContent.registry
    private val darkBg = Rgb(0x10, 0x10, 0x12)
    private val lightFg = Rgb(0xd8, 0xd8, 0xdc)

    private fun img(cat: String, fx: Fx) = reg.cat(cat)!!.look.let { paintLook(catCanvas(it, PoseSpec(), Size.Large), it, 0.0, fx) }

    @Test fun darkFurIsLiftedUntilItReads() {
        val fills = img("black_cat", Fx.Rgb).let { i -> i.chars.indices.filter { i.chars[it] == FUR && !i.styles[it].mark }.mapNotNull { i.styles[it].rgb } }
        assertTrue(fills.isNotEmpty())
        for (c in fills.distinct()) assertTrue(c.readableOn(darkBg, lightFg).contrast(darkBg) >= Rgb.MIN_CONTRAST, "$c")
        // Black fur needs it: unlifted it would vanish.
        assertTrue(fills.any { it.contrast(darkBg) < Rgb.MIN_CONTRAST })
    }

    // The shipped light themes' backgrounds (mono-light, paper, inverted) and the system light one.
    private val lightBgs = listOf(Rgb(0xf4, 0xf4, 0xf2), Rgb(0xef, 0xe6, 0xd2), Rgb(0xe8, 0xe8, 0xe8), Rgb(0xfa, 0xfa, 0xf7))

    private fun allFills() = reg.cats.flatMap { c -> img(c.meta.id, Fx.Rgb).let { i -> i.styles.indices.filter { i.chars[it] != ' ' && !i.styles[it].mark }.mapNotNull { i.styles[it].rgb } } }.distinct()

    @Test fun lightThemesAreLightAndDarkOnesAreNot() {
        for (bg in lightBgs) assertTrue(bg.isLight, "$bg")
        assertFalse(darkBg.isLight)
        assertFalse(Rgb(0x11, 0x11, 0x11).isLight)
    }

    @Test fun catColoursReachContrastOnLightThemes() {
        val fills = allFills()
        assertTrue(fills.size > 20)
        // Pale coats need it: as drawn they nearly vanish on a light background.
        assertTrue(fills.any { it.contrast(lightBgs[0]) < 1.5 })
        for (bg in lightBgs) for (c in fills) {
            val v = c.vividOn(bg)
            assertTrue(v.contrast(bg) >= Rgb.LIGHT_CONTRAST - 0.05, "$c on $bg -> $v")
        }
    }

    @Test fun vividKeepsHueAndNeverWashesOut() {
        val bg = lightBgs[1]
        for (c in allFills()) {
            val (h, s, v) = c.hsv()
            val (h2, s2, v2) = c.vividOn(bg).hsv()
            assertTrue(v2 <= v + 0.01, "$c darkens, never lightens")
            // Hue holds wherever there is enough colour left to have one.
            if (s > 0.1 && v2 > 0.15) {
                val d = Math.abs(h - h2).let { minOf(it, 360 - it) }
                assertTrue(d < 8, "$c hue $h -> $h2")
                assertTrue(s2 >= s - 0.03, "$c saturation $s -> $s2")
            }
        }
        // Already strong colours keep their value; white becomes a solid grey, not a tint.
        assertEquals(Rgb.BLACK, Rgb.BLACK.vividOn(bg))
        val w = Rgb.WHITE.vividOn(bg)
        assertTrue(w.r == w.g && w.g == w.b && w.r < 160, "$w")
    }

    @Test fun marksOnlyGainSaturation() {
        val ginger = Rgb(0xd8, 0x80, 0x40)
        val m = ginger.vividOn(lightBgs[0], min = 1.0)
        assertEquals(ginger.hsv()[2], m.hsv()[2], 0.01)
        assertTrue(m.hsv()[1] > ginger.hsv()[1])
    }

    @Test fun hsvRoundTrips() {
        for (c in listOf(Rgb(0xd8, 0x80, 0x40), Rgb(0x30, 0x60, 0xc0), Rgb(0x80, 0x80, 0x80), Rgb(0x12, 0xe0, 0x9a))) {
            val (h, s, v) = c.hsv()
            assertEquals(c, Rgb.ofHsv(h, s, v))
        }
    }

    @Test fun monoMarksUseTheirOwnCharacter() {
        val chars = img("tabby", Fx.Mono).chars.toSet()
        assertTrue(MONO_MARK in chars, "tabby stripes should show in mono")
        assertTrue('o' in chars, "fur should be 'o' in mono")
    }
}
