package dev.thaumiel.catcompanion.core.content

import dev.thaumiel.catcompanion.core.TestContent
import dev.thaumiel.catcompanion.core.render.cat.Pattern
import org.tomlj.Toml
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Port of the tests in src/content/mod.rs, plus a check on every asset file. */
class RegistryTest {
    private val reg = TestContent.registry

    @Test
    fun everyAssetFileParsesOnItsOwn() {
        assertTrue(TestContent.files.size > 100, "found ${TestContent.files.size} files in ${TestContent.assets}")
        for (f in TestContent.files) {
            val r = Toml.parse(f.text)
            assertFalse(r.hasErrors(), "${f.rel}: ${r.errors()}")
            val one = Registry.fromFiles(listOf(f))
            val own = one.errors.filter { it.startsWith(f.label) }
            assertTrue(own.isEmpty(), "${f.rel}: $own")
        }
    }

    @Test
    fun builtinContentLoadsCleanly() {
        assertTrue(reg.errors.isEmpty(), "content errors:\n${reg.errors.joinToString("\n")}")
        assertTrue(reg.cats.size >= 20, "cats: ${reg.cats.size}")
        assertTrue(reg.accessories.count { !it.meta.hidden } >= 18)
        assertTrue(reg.toys.size >= 12)
        assertTrue(reg.room.size >= 15)
        assertTrue(reg.scenes.size >= 10)
        assertTrue(reg.themes.size >= 8)
        assertTrue(reg.perks.size >= 6)
        assertTrue(reg.achievements.size >= 30)
        assertTrue(reg.camos.size >= 14)
    }

    @Test
    fun theCountsMatchTheReadme() {
        assertEquals(25, reg.cats.size)
        assertEquals(25, reg.accessories.size)
        assertEquals(15, reg.room.size)
        assertEquals(13, reg.toys.size)
        assertEquals(13, reg.scenes.size)
        assertEquals(11, reg.themes.size)
        assertEquals(45, reg.achievements.size)
    }

    @Test
    fun aCatHasItsOwnColoursPatternAndShape() {
        val c = reg.cat("fellini")!!
        assertEquals(Rgb(0xf2, 0x68, 0x7e), c.look.colors.fur)
        assertEquals(Rgb(0x7d, 0xff, 0xf0), c.variant.colors.eyes)
        // Camos keep the breed's colours and add their own pattern.
        val camo = c.camoLooks(reg.camos.first().id)!!.first
        assertEquals(c.look.colors, camo.colors)
        assertNotNull(camo.paint.camo)
        val tabby = reg.cat("tabby")!!
        assertEquals(Pattern.Tabby, tabby.look.paint.pattern)
        assertEquals(Rgb(0x9c, 0x84, 0x68), tabby.look.colors.fur)
        // Breeds pick their ears and tail; ordinary cats get ordinary ones.
        assertEquals("folded", reg.cat("scottish_fold")!!.look.art.ears.id)
        assertEquals("plume", reg.cat("maine_coon")!!.look.art.tail.id)
        assertTrue(reg.cat("maine_coon")!!.look.art.base.fluffy, "maine coon is fluffy")
        assertEquals("slim", tabby.look.art.tail.id)
        assertEquals("pointed", tabby.look.art.ears.id)
        // Every breed with a black body gets an outline that isn't black.
        assertTrue(reg.cat("black_cat")!!.look.colors.line().luminance > 0.25)
    }

    @Test
    fun aBadCatColourIsReported() {
        val raw = T(Toml.parse("id = \"x\"\nname = \"X\"\nbase = \"shorthair\"\ncolors = { fur = \"pink\" }"), "x")
        val c = reg.cat("tabby")!!.look.art
        val err = assertFailsWith<ContentError> {
            resolveCat(raw, mapOf("shorthair" to c.base), mapOf("pointed" to c.ears), mapOf("slim" to c.tail), emptyList())
        }
        assertTrue(err.message!!.contains("fur colour 'pink'"), err.message)
    }

    @Test
    fun everyCatHasEveryCamoLook() {
        for (c in reg.cats) for (camo in reg.camos) {
            val (n, v) = assertNotNull(c.camoLooks(camo.id), "${c.meta.id} lacks ${camo.id}")
            assertNotNull(n.paint.camo); assertNotNull(v.paint.camo)
        }
    }

    @Test
    fun sizesGrowAndAccessoriesHaveFineArt() {
        val c = reg.cat(reg.starter())!!
        fun h(s: Size) = dev.thaumiel.catcompanion.core.render.footprint(c.look, s).second
        assertTrue(h(Size.Small) < h(Size.Medium) && h(Size.Medium) < h(Size.Large))
        for (a in reg.accessories) assertNotNull(a.fine, "${a.meta.id} has no [fine] art")
    }

    @Test
    fun userFilesOverrideAndAdd() {
        val files = TestContent.files + listOf(
            SourceFile("themes/mine.toml", "user:themes/mine.toml", "id = \"mine\"\nname = \"Mine\"\nfg = \"#ffffff\"\n"),
            SourceFile("themes/override.toml", "user:themes/override.toml", "id = \"mono-dark\"\nname = \"Overridden\"\n"),
            SourceFile("broken.toml", "user:broken.toml", "this is = = not toml"),
        )
        val r = Registry.fromFiles(files)
        assertNotNull(r.theme("mine"))
        assertEquals("Overridden", r.theme("mono-dark")!!.meta.name)
        assertTrue(r.errors.isNotEmpty(), "broken file should be reported")
    }

    @Test
    fun oddCharactersInArtAreCleanedAndReported() {
        val files = listOf(
            SourceFile("toys/tabby.toml", "user:toys/tabby.toml", "id = \"tabby\"\nname = \"Tabs\"\nart = \"\"\"\n\t(o)\nab\\u0007\n\"\"\"\n"),
            SourceFile("room/neko.toml", "user:room/neko.toml", "id = \"neko\"\nname = \"Neko \\u732b\"\nslot = \"wall_left\"\nframes = [\"[ok]\", \"[\u732b]\"]\n"),
        )
        val r = Registry.fromFiles(files)
        val toy = r.toy("tabby")!!
        assertEquals("    (o)", toy.frames[0].rows[0])
        assertEquals("ab?", toy.frames[0].rows[1])
        val room = r.roomItem("neko")!!
        assertEquals("[?]", room.frames[1].rows[0])
        assertEquals(3, room.frames[1].width)

        val artErrors = r.errors.filter { it.startsWith("user:") }
        assertEquals(2, artErrors.size, "$artErrors")
        assertTrue(artErrors.any { it.startsWith("user:toys/tabby.toml: art: line 1: tab") && it.contains("line 2: control character U+0007") }, "$artErrors")
        // Display names are not art, so only the frame is reported.
        assertTrue(artErrors.any { it.startsWith("user:room/neko.toml: frames[1]: ") && it.contains("not one cell wide") }, "$artErrors")
    }

    @Test
    fun challengeTextReadsNaturally() {
        assertEquals("Do 5 hours of uninterrupted work", dev.thaumiel.catcompanion.core.economy.challengeText(reg.camo("opaline")!!))
        assertEquals("Complete 5 sessions", dev.thaumiel.catcompanion.core.economy.challengeText(reg.camo("pinstripe")!!))
    }

    @Test fun everyBaseRunsWithItsAnchorsAndEveryTailStreams() {
        val reg = TestContent.registry
        for (c in reg.cats) {
            val base = c.look.art.base
            assertEquals(4, base.run.size, "${c.meta.id}: run frames")
            for (m in base.run) for (k in RUN_ANCHORS) assertTrue(k in m.anchors, "${c.meta.id}: run frame lacks '$k'")
            assertTrue(c.look.art.tail.run != null, "${c.meta.id}: tail has no run frame")
        }
    }
}
