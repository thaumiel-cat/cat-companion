package dev.thaumiel.catcompanion.core.render

import dev.thaumiel.catcompanion.core.TestContent
import dev.thaumiel.catcompanion.core.render.cat.FurPoint
import dev.thaumiel.catcompanion.core.render.cat.PartKind
import dev.thaumiel.catcompanion.core.render.cat.Pattern
import dev.thaumiel.catcompanion.core.render.cat.markBold
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class OcelotTest {
    private fun body(x: Double, y: Double, ny: Double) = FurPoint(PartKind.Body, 'b', x, y, 0.5, ny, -1.0)
    private fun tail(along: Double) = FurPoint(PartKind.Tail, 't', 0.0, 0.0, 0.5, 0.5, along)

    @Test fun theOcelotIsInTheShopWithItsOwnCoat() {
        val cat = assertNotNull(TestContent.registry.cat("ocelot"))
        assertEquals(4, cat.meta.tier)
    }

    @Test fun rosettesAreOpenRingsNotSolidSpots() {
        // Across the body, marks come in short runs with fur between: rims, not blobs.
        val row = (0 until 80).map { markBold(Pattern.Ocelot, body(it.toDouble(), 30.0, 0.6), 0) }
        val marked = row.count { it > 0 }
        assertTrue(marked in 8..56, "expected a broken line of rims, got $marked of 80 marked")
    }

    @Test fun theTailIsRingedWithADarkTip() {
        assertEquals(1.0, markBold(Pattern.Ocelot, tail(0.95), 0))
        val rings = (0 until 60).map { markBold(Pattern.Ocelot, tail(it / 60.0 * 0.85), 0) }
        val changes = rings.zipWithNext().count { (a, b) -> a != b }
        assertTrue(changes >= 4, "expected bands along the tail, got $changes changes")
    }

    @Test fun theChestStaysClear() {
        val chest = FurPoint(PartKind.Body, 'c', 10.0, 20.0, 0.5, 0.5, -1.0)
        assertEquals(0.0, markBold(Pattern.Ocelot, chest, 0))
    }
}
