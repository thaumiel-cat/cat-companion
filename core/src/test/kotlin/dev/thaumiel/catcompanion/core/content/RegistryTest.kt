package dev.thaumiel.catcompanion.core.content

import dev.thaumiel.catcompanion.core.TestContent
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
        assertEquals(12, reg.scenes.size)
        assertEquals(10, reg.themes.size)
        assertEquals(45, reg.achievements.size)
    }

    @Test
    fun aCatCanHaveItsOwnColoursAndItsEyesAreFound() {
        val c = reg.cat("fellini")!!
        assertEquals(Rgb(0xf2, 0x68, 0x7e), c.look.colors.fur)
        assertEquals(Rgb(0x7d, 0xff, 0xf0), c.variant.colors.eyes)
        // Camos keep the breed's colours.
        assertEquals(c.look.colors, c.camoLooks(reg.camos.first().id)!!.first.colors)
        for (tier in c.look.tiers.values) {
            val sit = tier.pose(Pose.Sit)
            val eyes = (0 until sit.height).flatMap { y -> (0 until sit.width).map { x -> x to y } }.filter { (x, y) -> tier.isEye(Pose.Sit, x, y) }
            assertEquals(2, eyes.size, "$eyes")
            assertTrue(eyes.all { (x, y) -> sit.rows[y][x] == 'O' })
            assertFalse((0 until sit.width).any { x -> tier.isEye(Pose.Blink, x, eyes[0].second) }, "closed eyes aren't lit")
        }
        // Cats without colours keep the theme's.
        assertEquals(CatColors(), reg.cat("tabby")!!.look.colors)
    }

    @Test
    fun aBadCatColourIsReported() {
        val raw = T(Toml.parse("id = \"x\"\nname = \"X\"\nbase = \"shorthair\"\ncolors = { fur = \"pink\" }"), "x")
        val base = T(Toml.parse(TestContent.files.first { it.rel == "bases/shorthair.toml" }.text), "shorthair")
        val err = assertFailsWith<ContentError> { resolveCat(raw, mapOf("shorthair" to base), emptyList()) }
        assertTrue(err.message!!.contains("fur colour 'pink'"), err.message)
    }

    @Test
    fun everyCatHasEveryCamoLookWithoutPlaceholders() {
        for (c in reg.cats) for (camo in reg.camos) {
            val (n, v) = assertNotNull(c.camoLooks(camo.id), "${c.meta.id} lacks ${camo.id}")
            for (look in listOf(n, v)) for (tier in look.tiers.values) for (pose in Pose.entries) {
                for (row in tier.pose(pose).rows) assertFalse(row.any { it in PLACEHOLDERS }, "${c.meta.id} ${camo.id}")
            }
        }
    }

    @Test
    fun everyCatHasAllTiersAndAnchors() {
        for (c in reg.cats) for (size in Size.entries) {
            val tier = assertNotNull(c.look.tiers[size], "${c.meta.id} missing $size")
            for (slot in Slot.entries) assertTrue(tier.anchors.containsKey(slot), "${c.meta.id} $size missing $slot")
            for (pose in Pose.entries) for (row in tier.pose(pose).rows) {
                assertFalse(row.any { it in PLACEHOLDERS }, "${c.meta.id} $size $pose still has a placeholder: $row")
            }
        }
    }

    @Test
    fun tiersGrowWithSize() {
        val c = reg.cat(reg.starter())!!
        fun h(s: Size) = c.look.tiers.getValue(s).pose(Pose.Sit).height
        assertTrue(h(Size.Small) < h(Size.Medium) && h(Size.Medium) < h(Size.Large))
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
}
