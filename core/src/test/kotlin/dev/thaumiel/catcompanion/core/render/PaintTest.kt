package dev.thaumiel.catcompanion.core.render

import dev.thaumiel.catcompanion.core.TestContent
import dev.thaumiel.catcompanion.core.content.Rgb
import dev.thaumiel.catcompanion.core.content.Size
import dev.thaumiel.catcompanion.core.render.cat.FUR
import dev.thaumiel.catcompanion.core.render.cat.MONO_MARK
import dev.thaumiel.catcompanion.core.render.cat.PoseSpec
import kotlin.test.Test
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

    @Test fun monoMarksUseTheirOwnCharacter() {
        val chars = img("tabby", Fx.Mono).chars.toSet()
        assertTrue(MONO_MARK in chars, "tabby stripes should show in mono")
        assertTrue('o' in chars, "fur should be 'o' in mono")
    }
}
