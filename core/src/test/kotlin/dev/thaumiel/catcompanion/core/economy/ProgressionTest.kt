package dev.thaumiel.catcompanion.core.economy

import dev.thaumiel.catcompanion.core.TestContent
import dev.thaumiel.catcompanion.core.content.Currency
import dev.thaumiel.catcompanion.core.content.PerkEffect
import dev.thaumiel.catcompanion.core.content.Slot
import dev.thaumiel.catcompanion.core.persist.CatProgress
import dev.thaumiel.catcompanion.core.persist.CatStats
import dev.thaumiel.catcompanion.core.persist.PlayerProgress
import dev.thaumiel.catcompanion.core.persist.Save
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of the tests in src/economy/{progression,prestige,achievements,camos}.rs. */
class ProgressionTest {
    private val reg = TestContent.registry

    // ----- progression.rs -----

    @Test
    fun curveIsIncreasing() {
        assertEquals(36, xpToNext(1))
        assertTrue(xpToNext(10) > xpToNext(9))
    }

    @Test
    fun maxLevelTakesAboutFourHours() {
        val minutes = (1 until CAT_MAX_LEVEL).sumOf { xpToNext(it) } / XP_PER_MIN
        assertTrue(minutes in 220.0..270.0, "$minutes min")
    }

    @Test
    fun unlocksAreSpreadOverTheRun() {
        fun minutesTo(level: Int) = (1 until level).sumOf { xpToNext(it) } / XP_PER_MIN
        val unlocks = listOf(TAIL_LEVEL, slotLevel(Slot.Neck, false), slotLevel(Slot.Face, false), slotLevel(Slot.Back, false), VARIANT_LEVEL, CAT_MAX_LEVEL)
        assertEquals(unlocks.sorted(), unlocks, "unlocks in order")
        // The first lands within a 25-minute first session...
        assertTrue(minutesTo(unlocks.first()) <= 25.0)
        // ...and no stretch between two unlocks is more than an hour of focus.
        for ((a, b) in unlocks.zipWithNext()) assertTrue(minutesTo(b) - minutesTo(a) <= 60.0, "Lv $a -> $b")
    }

    @Test
    fun addXpRollsOverMultipleLevels() {
        val p = CatProgress()
        val gained = addXp(p, xpToNext(1) + xpToNext(2) + 5)
        assertEquals(listOf(2, 3), gained)
        assertEquals(3, p.level)
        assertEquals(5, p.xp)
    }

    @Test
    fun levelsCapAndStopAccruing() {
        val p = CatProgress(level = CAT_MAX_LEVEL - 1)
        assertEquals(listOf(CAT_MAX_LEVEL), addXp(p, 1_000_000))
        assertEquals(0, p.xp)
        assertTrue(addXp(p, 500).isEmpty())

        val pl = PlayerProgress()
        val gained = addPlayerXp(pl, 10_000_000)
        assertEquals(PLAYER_MAX_LEVEL, pl.level)
        assertEquals(PLAYER_MAX_LEVEL - 1, gained.size)
    }

    @Test
    fun unlockNotesMentionSlotsAndVariant() {
        assertTrue(unlockNotes(TAIL_LEVEL, false).any { it.contains("tail") })
        assertTrue(unlockNotes(slotLevel(Slot.Neck, false), false).any { it.contains("Neck") })
        assertTrue(unlockNotes(VARIANT_LEVEL, false).any { it.contains("variant") })
        assertTrue(unlockNotes(slotLevel(Slot.Face, false), true).isEmpty())
    }

    // ----- prestige.rs -----

    @Test
    fun tiersFollowPlayerLevel() {
        assertEquals(1, shopTier(1))
        assertEquals(1, shopTier(9))
        assertEquals(2, shopTier(10))
        assertEquals(3, shopTier(25))
        assertEquals(4, shopTier(55))
        assertEquals(3 to 25, nextTier(12))
        assertNull(nextTier(45))
    }

    @Test
    fun starFormula() {
        assertEquals(0, starsFor(54, 100.0))
        assertEquals(5, starsFor(55, 0.0))
        assertEquals(5 + 4, starsFor(55, 45.0))
    }

    @Test
    fun prestigeResetsPlayerButKeepsCatsAndCamos() {
        val s = Save.new(reg)
        assertTrue(prestige(s, reg).isFailure)

        s.coins = 1_000_000
        s.player.level = PRESTIGE_LEVEL
        val coinCat = reg.cats.first { !it.starter && it.meta.tier == 1 && it.meta.price > 0 }
        buy(s, reg, Kind.Cat, coinCat.meta.id).getOrThrow()
        val theme = reg.themes.first { it.meta.price > 0 && it.meta.tier == 1 }
        buy(s, reg, Kind.Theme, theme.meta.id).getOrThrow()
        val room = reg.room.first { it.meta.tier == 1 }
        buy(s, reg, Kind.Room, room.meta.id).getOrThrow()
        s.achievements += "first_session"
        s.cats.getValue(coinCat.meta.id).apply {
            level = 30
            camos += "pinstripe"
            camo = "pinstripe"
            stats.sessions = 40
        }
        s.stats.runFocusSecs = 20.0 * 3600.0

        val stars = prestige(s, reg).getOrThrow()
        assertEquals(5L + 2, stars)
        assertEquals(stars, s.pawStars)
        assertEquals(1, s.prestigeCount)
        assertEquals(0, s.coins)
        assertEquals(PlayerProgress(), s.player)
        assertTrue(s.room.isEmpty() && s.owned.isEmpty())
        val p = s.cats.getValue(coinCat.meta.id)
        assertEquals(30, p.level, "cats keep their levels")
        assertTrue(p.camos.contains("pinstripe") && p.camo != null, "and their camos")
        assertEquals(40, p.stats.sessions, "and their challenge progress")
        assertTrue(isOwned(s, reg, Kind.Theme, theme.meta.id), "themes survive prestige")
        assertTrue(s.achievements.contains("first_session"))
    }

    @Test
    fun headStartPerkAndStartCoins() {
        val s = Save.new(reg)
        s.perks[reg.perkByEffect(PerkEffect.KeepLevel)!!.id] = 1
        s.perks[reg.perkByEffect(PerkEffect.StartCoins)!!.id] = 2
        s.player.level = PRESTIGE_LEVEL
        prestige(s, reg).getOrThrow()
        assertEquals(HEAD_START_LEVEL, s.player.level)
        assertTrue(s.coins > 0)
    }

    @Test
    fun perksCostStarsAndCap() {
        val s = Save.new(reg)
        val perk = reg.perkByEffect(PerkEffect.Dresser)!!
        assertTrue(buyPerk(s, reg, perk.id).isFailure)
        s.pawStars = 1000
        buyPerk(s, reg, perk.id).getOrThrow()
        assertEquals(1, s.perk(perk.id))
        if (perk.maxRank == 1) assertTrue(buyPerk(s, reg, perk.id).isFailure)
    }

    // ----- achievements.rs -----

    @Test
    fun firstSessionAchievementFiresOnce() {
        val s = Save.new(reg)
        s.stats.sessionsCompleted = 1
        assertTrue(checkAchievements(s, reg).isNotEmpty())
        assertTrue(checkAchievements(s, reg).isEmpty())
    }

    // ----- camos.rs -----

    private fun maxedStats(chainMin: Double) = CatStats(
        sessions = 100, focusSecs = 100.0 * 3600.0, longestSessionMin = 90.0, longSessions = 10,
        bestChainMin = chainMin, earlySessions = 5, lateSessions = 5, bestDaySessions = 6,
    )

    @Test
    fun baseThenGildedThenOpalineInOrder() {
        val s = Save.new(reg)
        val cat = reg.starter()
        // Everything but the long chain.
        s.cats.getValue(cat).stats = maxedStats(150.0)
        s.cats.getValue(cat).level = 20
        val before = s.player.level
        val (got, levels) = checkCamos(s, reg)
        val ids = got.map { it.camo }
        assertTrue("gilded" in ids, "$ids")
        assertFalse("opaline" in ids, "needs a 5 hour chain")
        assertFalse("marbled" in ids, "needs level 50")
        assertTrue(s.player.level > before && levels.isNotEmpty(), "camos pay player XP")
        // 5 hours of uninterrupted work.
        s.cats.getValue(cat).stats.bestChainMin = 300.0
        assertEquals(listOf("opaline"), checkCamos(s, reg).first.map { it.camo })
        assertTrue(checkCamos(s, reg).first.isEmpty(), "nothing unlocks twice")
    }

    @Test
    fun prismaticNeedsOpalineOnFiveCats() {
        val s = Save.new(reg)
        val ids = reg.cats.take(5).map { it.meta.id }
        ids.forEachIndexed { i, id ->
            val p = s.cats.getOrPut(id) { CatProgress() }
            p.level = 20
            // The last cat hasn't done its 5 hour chain yet.
            p.stats = maxedStats(if (i == 4) 200.0 else 300.0)
        }
        checkCamos(s, reg)
        assertEquals(4, catsWith(s, "opaline"))
        assertEquals(0, catsWith(s, "prismatic"))
        val missing = missingRequirements(s, reg, s.cats.getValue(ids[0]), reg.camo("prismatic")!!)
        assertTrue(missing.any { it.contains("4/5") }, "$missing")

        s.cats.getValue(ids[4]).stats.bestChainMin = 300.0
        checkCamos(s, reg)
        assertEquals(5, catsWith(s, "opaline"))
        assertEquals(5, catsWith(s, "prismatic"), "every cat with a 3h+ chain gets it at once")
    }

    @Test
    fun equipNeedsUnlockAndToggles() {
        val s = Save.new(reg)
        val cat = reg.starter()
        assertTrue(equipCamo(s, reg, cat, "pinstripe").isFailure)
        s.cats.getValue(cat).camos += "pinstripe"
        equipCamo(s, reg, cat, "pinstripe").getOrThrow()
        assertEquals("pinstripe", s.cats.getValue(cat).camo)
        equipCamo(s, reg, cat, "pinstripe").getOrThrow()
        assertNull(s.cats.getValue(cat).camo)
    }

    @Test
    fun silhouetteRebuysAreDiscounted() {
        val s = Save.new(reg)
        val cat = reg.cats.first { !it.starter && it.meta.price > 0 && it.meta.currency == Currency.Coins }
        s.silhouettes += cat.meta.id
        assertEquals(dev.thaumiel.catcompanion.core.economy.roundHalfAway(cat.meta.price * 0.5), priceOf(s, reg, Kind.Cat, cat.meta))
    }
}
