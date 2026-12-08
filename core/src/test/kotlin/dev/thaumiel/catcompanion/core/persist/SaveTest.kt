package dev.thaumiel.catcompanion.core.persist

import dev.thaumiel.catcompanion.core.TestContent
import dev.thaumiel.catcompanion.core.content.Registry
import dev.thaumiel.catcompanion.core.content.RoomSlot
import dev.thaumiel.catcompanion.core.content.Slot
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.nio.file.Files
import java.time.OffsetDateTime
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of the tests in src/persist.rs, plus save compatibility with the desktop version. */
class SaveTest {
    private val reg = TestContent.registry

    private fun tempDir(): File = Files.createTempDirectory("cc-save").toFile()

    private fun without(full: Registry, cat: String, rug: String, hat: String) = Registry(
        full.cats.filter { it.meta.id != cat }, full.accessories.filter { it.meta.id != hat }, full.room.filter { it.meta.id != rug },
        full.toys, full.scenes, full.themes, full.perks, full.achievements, full.camos, emptyList(),
    )

    @Test
    fun roundtripAndSanitize() {
        val s = Save.new(reg)
        s.coins = 1234
        s.owned += "acc:bow"
        s.room[RoomSlot.Rug] = "rug"
        s.activeMut().equipped[Slot.Hat] = "top_hat"
        val dir = tempDir()
        val file = File(dir, "save.json")
        SaveFile.store(file, s)
        val loaded = SaveFile.load(file, reg)
        dir.deleteRecursively()
        assertNull(loaded.note)
        assertEquals(s, loaded.save)
    }

    @Test
    fun progressForMissingContentIsSetAsideAndComesBack() {
        val full = reg
        val cat = full.cats.first { !it.starter }.meta.id
        val rug = full.room.first { it.slot == RoomSlot.Rug }.meta.id
        val hat = full.accessories.first { it.slot == Slot.Hat }.meta.id
        var s = Save.new(full)
        s.cats[cat] = CatProgress(xp = 777).also { it.equipped[Slot.Hat] = hat }
        s.room[RoomSlot.Rug] = rug
        s.activeMut().equipped[Slot.Hat] = hat
        val before = s.deepCopy()

        // A content pack goes missing: nothing is deleted, only set aside.
        val partial = without(full, cat, rug, hat)
        s.sanitize(partial)
        assertFalse(s.cats.containsKey(cat))
        assertEquals(777, s.dormant.cats.getValue(cat).xp)
        assertEquals(rug, s.dormant.room[RoomSlot.Rug])
        assertEquals(hat, s.dormant.equipped.getValue(s.activeCat)[Slot.Hat])
        assertTrue(s.active().equipped.isEmpty())

        // It survives a save and load, and returns with the content.
        s = SaveJson.decode(SaveJson.encode(s))
        s.sanitize(full)
        assertTrue(s.dormant.isEmpty, "${s.dormant}")
        assertEquals(before.cats, s.cats)
        assertEquals(before.room, s.room)

        // If something took its place meanwhile, it waits in dormant.
        s.sanitize(partial)
        val other = full.room.first { it.slot == RoomSlot.Rug && it.meta.id != rug }.meta.id
        s.room[RoomSlot.Rug] = other
        s.sanitize(full)
        assertEquals(other, s.room[RoomSlot.Rug])
        assertEquals(rug, s.dormant.room[RoomSlot.Rug])
    }

    @Test
    fun oldSavesMissingFieldsStillLoad() {
        val s = SaveJson.decode("""{"coins": 50, "active_cat": "ghost-of-a-cat"}""")
        s.sanitize(reg)
        assertEquals(50, s.coins)
        assertEquals(reg.starter(), s.activeCat)
        assertEquals(25, s.settings.focusMin)
    }

    @Test
    fun v1SavesGainPlayerLevelAndCatStats() {
        val starter = reg.starter()
        val s = SaveJson.decode(
            """{"version": 1, "active_cat": "$starter",
                "stats": {"lifetime_focus_secs": 36000.0},
                "history": [
                  {"at": "2026-03-01T10:00:00+00:00", "minutes": 50.0, "completed": true, "coins": 0, "xp": 0, "cat": "$starter"},
                  {"at": "2026-03-01T11:00:00+00:00", "minutes": 10.0, "completed": false, "coins": 0, "xp": 0, "cat": "$starter"}
                ]}""",
        )
        s.sanitize(reg)
        assertTrue(s.player.level > 1, "10 hours of focus is worth some player levels")
        val st = s.cats.getValue(starter).stats
        assertEquals(1, st.sessions)
        assertEquals(1, st.longSessions)
        assertTrue(abs(st.focusSecs - 3600.0) < 1e-6)
        // Sanitizing again (now the current version) must not double count.
        s.sanitize(reg)
        assertEquals(1, s.cats.getValue(starter).stats.sessions)
    }

    @Test
    fun fieldsFromANewerVersionSurviveARoundTrip() {
        val starter = reg.starter()
        val s = SaveJson.decode(
            """{"version": 9, "coins": 7, "active_cat": "$starter", "garden": {"plots": 3},
                "cats": {"$starter": {"level": 4, "nickname": "Biscuit", "stats": {"sessions": 2, "naps": 5}}},
                "settings": {"focus_min": 30, "haptics": true},
                "history": [{"at": "2026-03-01T10:00:00+01:00", "minutes": 25.0, "completed": true,
                              "coins": 50, "xp": 300, "cat": "$starter", "mood": "sleepy"}]}""",
        )
        s.sanitize(reg)
        assertEquals(9, s.version, "a newer format keeps its number")
        val out = SaveJson.encodeSave(s)
        val cat = out["cats"]!!.jsonObject[starter]!!.jsonObject
        assertEquals(JsonPrimitive(3), out["garden"]!!.jsonObject["plots"])
        assertEquals(JsonPrimitive("Biscuit"), cat["nickname"])
        assertEquals(JsonPrimitive(5), cat["stats"]!!.jsonObject["naps"])
        assertEquals(JsonPrimitive(4), cat["level"])
        assertEquals(JsonPrimitive(true), out["settings"]!!.jsonObject["haptics"])
        assertEquals(JsonPrimitive(30), out["settings"]!!.jsonObject["focus_min"])
        val rec = out["history"]!!.jsonArray[0].jsonObject
        assertEquals(JsonPrimitive("sleepy"), rec["mood"])
        assertEquals(JsonPrimitive("2026-03-01T10:00:00+01:00"), rec["at"], "time zone offsets are kept")
        assertEquals(JsonPrimitive(Save.APP_VERSION), out["app_version"])
        // Facts a v2 save never had stay out rather than being made up.
        assertNull(rec["started_at"])
        assertNull(rec["paused"])
    }

    @Test
    fun historyKeepsEverySessionAndRebuildsCatStats() {
        val s = Save.new(reg)
        val cat = s.activeCat
        val at = OffsetDateTime.parse("2026-03-01T10:00:00+00:00")
        for (i in 0 until 600) {
            s.pushHistory(SessionRecord(at = at.plusHours(i.toLong()), minutes = 25.0, completed = true, chainMin = if (i == 7) 150.0 else 25.0, cat = cat))
        }
        assertEquals(600, s.history.size, "no session is dropped")
        val stats = s.catStatsFromHistory().getValue(cat)
        assertEquals(600, stats.sessions)
        assertTrue(abs(stats.focusSecs - 600.0 * 25.0 * 60.0) < 1e-6)
        assertEquals(150.0, stats.bestChainMin)
    }

    @Test
    fun corruptSaveIsBackedUp() {
        val dir = tempDir()
        val file = File(dir, "save.json")
        file.writeText("{ not json")
        val loaded = SaveFile.load(file, reg)
        val leftovers = dir.listFiles()!!.size
        dir.deleteRecursively()
        assertNotNull(loaded.note)
        assertTrue(loaded.writable)
        assertEquals(1, leftovers, "corrupt file renamed, not deleted")
    }

    @Test
    fun unreadableSaveIsNeverOverwritten() {
        val dir = tempDir()
        // Not UTF-8: backed up like any corrupt save.
        val file = File(dir, "save.json")
        file.writeBytes(byteArrayOf('{'.code.toByte(), '"'.code.toByte(), 'c'.code.toByte(), '"'.code.toByte(), ':'.code.toByte(), 0xff.toByte(), '}'.code.toByte()))
        var loaded = SaveFile.load(file, reg)
        assertTrue(loaded.writable && !file.exists(), "bad bytes are moved aside")
        // A directory where the save should be can't be read at all.
        val d = File(dir, "dir.json").also { it.mkdirs() }
        loaded = SaveFile.load(d, reg)
        dir.deleteRecursively()
        assertNotNull(loaded.note)
        assertFalse(loaded.writable, "a save we couldn't read must not be replaced")
    }

    // ----- Compatibility with the desktop version -----

    private val rustSave: String = javaClass.getResource("/rust-save.json")!!.readText()

    @Test
    fun aSaveWrittenByTheRustVersionRoundTripsByteForByte() {
        val s = SaveJson.decode(rustSave)
        s.sanitize(reg)
        assertEquals(rustSave, SaveJson.encode(s))
    }

    @Test
    fun theRustFixtureLoadsWithEverythingInPlace() {
        val s = SaveJson.decode(rustSave)
        s.sanitize(reg)
        assertEquals("tuxedo", s.activeCat)
        assertEquals(26, s.cats.getValue("tabby").level)
        assertEquals("pinstripe", s.cats.getValue("tabby").camo)
        assertEquals("bow", s.cats.getValue("tuxedo").equipped[Slot.Hat])
        assertEquals(11, s.history.size)
        assertEquals(listOf("freeze"), s.history.last().boostsUsed)
        assertEquals(12, s.dormant.cats.getValue("custom_dragon").level, "progress for content we don't have is kept")
        assertEquals(dev.thaumiel.catcompanion.core.content.Size.Medium, s.settings.artSize)
        // Unknown fields at every level.
        assertEquals(JsonPrimitive("Biscuit"), s.cats.getValue("tabby").unknown["nickname"])
        assertEquals(JsonPrimitive(5), s.cats.getValue("tabby").stats.unknown["naps"])
        assertEquals(JsonPrimitive(true), s.settings.unknown["haptics"])
        assertEquals(JsonPrimitive("fancy"), s.player.unknown["title_style"])
        assertTrue(s.unknown["garden"] is JsonObject)
        assertEquals(JsonPrimitive("test"), s.events[0].unknown["source"])
        // The ledger balances, as on the desktop.
        assertEquals(s.coins, s.history.sumOf { it.coins } + s.events.sumOf { it.coins })
        assertEquals(s.pawStars, s.events.sumOf { it.stars })
    }

    @Test
    fun playingOnThePhoneKeepsTheDesktopsUnknownFields() {
        val s = SaveJson.decode(rustSave)
        s.sanitize(reg)
        dev.thaumiel.catcompanion.core.economy.completeFocus(s, reg, 25.0, 25.0, OffsetDateTime.parse("2026-03-06T10:00:00Z"), dev.thaumiel.catcompanion.core.Rng(1))
        s.settings.leaveGraceSecs = 15
        val out = SaveJson.decodeSave(SaveJson.parse(SaveJson.encode(s)))
        assertEquals(JsonPrimitive("Biscuit"), out.cats.getValue("tabby").unknown["nickname"])
        assertEquals(s.unknown["garden"], out.unknown["garden"])
        assertEquals(12, out.history.size)
        assertEquals(15, out.settings.leaveGraceSecs)
        assertEquals(JsonPrimitive(15), out.settings.unknown[Settings.LEAVE_GRACE_KEY], "stored as a field the desktop keeps")
    }

    @Test
    fun androidSettingsDoNotAppearUntilSet() {
        val s = Save.new(reg)
        assertEquals(Settings.DEFAULT_LEAVE_GRACE_SECS, s.settings.leaveGraceSecs)
        assertFalse(SaveJson.encode(s).contains(Settings.LEAVE_GRACE_KEY))
    }

    @Test
    fun floatsAndTimesAreWrittenTheRustWay() {
        assertEquals("25.0", formatF64(25.0))
        assertEquals("29250.0", formatF64(29250.0))
        assertEquals("10000000.0", formatF64(1e7))
        assertEquals("1e16", formatF64(1e16))
        assertEquals("1.5e-7", formatF64(1.5e-7))
        assertEquals("0.0001", formatF64(1e-4))
        assertEquals("0.1", formatF64(0.1))
        assertEquals("12.5", formatF64(12.5))
        assertEquals("0.30000000000000004", formatF64(0.1 + 0.2))
        assertEquals("-2.5", formatF64(-2.5))
        assertEquals("2026-03-01T07:00:00Z", formatTime(OffsetDateTime.parse("2026-03-01T07:00:00Z")))
        assertEquals("2026-12-08T13:19:22.824294300Z", formatTime(OffsetDateTime.parse("2026-12-08T13:19:22.8242943Z")))
        assertEquals("2026-12-08T13:19:22.824865Z", formatTime(OffsetDateTime.parse("2026-12-08T13:19:22.824865Z")))
        assertEquals("2026-12-07T10:25:03.120+01:00", formatTime(OffsetDateTime.parse("2026-12-07T10:25:03.12+01:00")))
        assertEquals("2026-12-07T10:25:03-05:30", formatTime(OffsetDateTime.parse("2026-12-07T10:25:03-05:30")))
    }
}
