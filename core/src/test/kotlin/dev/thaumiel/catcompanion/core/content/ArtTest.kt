package dev.thaumiel.catcompanion.core.content

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Port of the tests in src/content/art.rs. */
class ArtTest {
    @Test
    fun parseKeepsIndentAndTrims() {
        val a = Art.parse("\n  /\\_/\\  \n ( o.o )\n\n")
        assertEquals(2, a.height)
        assertEquals(8, a.width)
        assertEquals('/', a.rows[0][2])
    }

    @Test
    fun substitutionAndPatch() {
        var a = Art.parse("E E\nFFF")
        a = a.substitute(mapOf('E' to 'o', 'F' to '~'))
        assertEquals("o o", a.rows[0])
        a = a.patchRow(3, "xx")
        assertEquals(4, a.height)
        assertTrue(a.rows[2].isEmpty())
    }

    @Test
    fun mirroringSwapsPairedCharacters() {
        val flipped = "(@)-~/<".reversed().map(::mirrorChar).joinToString("")
        assertEquals(">\\~-(@)", flipped)
    }

    @Test
    fun tabsExpandToTabStops() {
        val a = Art.parse("\tx\n ab\tc\t\n")
        assertEquals("    x", a.rows[0])
        assertEquals(" ab c", a.rows[1])
        assertEquals(5, a.width)
        // Leading tab-spaces stay transparent.
        assertEquals(4 to 4, Art.opaqueSpan(a.rows[0]))
    }

    @Test
    fun controlAndWideCharsBecomeReplacement() {
        val a = Art.parse("a\u0007b\n\u732b\uD83D\uDC31x\ne\u0301")
        assertEquals("a?b", a.rows[0])
        assertEquals("??x", a.rows[1])
        assertEquals("e?", a.rows[2])
        assertEquals(3, a.width)
    }

    @Test
    fun patchAndSubstitutionAreCleaned() {
        var a = Art.parse("E")
        a = a.substitute(mapOf('E' to '\u732b'))
        assertEquals("?", a.rows[0])
        a = a.patchRow(0, "\tz\u001b")
        assertEquals("    z?", a.rows[0])
        a = a.substitute(mapOf('z' to '\t'))
        assertEquals("     ?", a.rows[0])
    }

    @Test
    fun problemsListsLines() {
        assertTrue(artProblems(" /\\_/\\ \n( o.o )\t\n").isEmpty())
        assertEquals(
            listOf(2 to ArtProblem.Tab, 2 to ArtProblem.Control(7), 3 to ArtProblem.Width(0x732b)),
            artProblems("ok\n\tx\u0007\n\u732b"),
        )
    }

    @Test
    fun opaqueSpanIgnoresOuterSpaces() {
        assertEquals(2 to 6, Art.opaqueSpan("  (a b)  "))
        assertEquals(null, Art.opaqueSpan("  "))
    }
}
