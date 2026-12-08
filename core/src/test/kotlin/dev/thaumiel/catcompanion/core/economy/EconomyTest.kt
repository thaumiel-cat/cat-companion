package dev.thaumiel.catcompanion.core.economy

import dev.thaumiel.catcompanion.core.Rng
import dev.thaumiel.catcompanion.core.TestContent
import dev.thaumiel.catcompanion.core.at
import dev.thaumiel.catcompanion.core.content.Currency
import dev.thaumiel.catcompanion.core.content.Slot
import dev.thaumiel.catcompanion.core.persist.CatProgress
import dev.thaumiel.catcompanion.core.persist.Event
import dev.thaumiel.catcompanion.core.persist.Save
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Port of the tests in src/economy/mod.rs. */
class EconomyTest {
    private val reg = TestContent.registry

    /** Coins and Paw Stars as the session history and event log account for them. */
    private fun ledger(s: Save): Pair<Long, Long> = (s.history.sumOf { it.coins } + s.events.sumOf { it.coins }) to s.events.sumOf { it.stars }

    @Test
    fun theLogsAccountForEveryCoinAndPawStar() {
        val s = Save.new(reg)
        val rng = Rng(3)
        // A grant is logged the way --debug-grant logs it.
        s.coins += 5_000
        s.pawStars += 20
        s.log(Event.now("debug_grant").coins(5_000).stars(20))
        for (day in 1..3) completeFocus(s, reg, 50.0, 50.0, at(2026, 3, day, 10), rng)
        abandonFocus(s, reg, 10.0, at(2026, 3, 3, 12))
        val cat = reg.cats.first { !it.starter && it.meta.tier <= 1 && it.meta.currency == Currency.Coins }
        buy(s, reg, Kind.Cat, cat.meta.id).getOrThrow()
        val item = reg.room.first { it.meta.price > 0 && it.meta.tier <= 1 && it.meta.currency == Currency.Coins }
        buy(s, reg, Kind.Room, item.meta.id).getOrThrow()
        buyConsumable(s, Consumable.Treat).getOrThrow()
        completeFocus(s, reg, 25.0, 75.0, at(2026, 3, 3, 14), rng)
        assertEquals(s.coins to s.pawStars, ledger(s), "before prestige")

        s.player.level = PRESTIGE_LEVEL
        val stars = prestige(s, reg).getOrThrow()
        buyPerk(s, reg, reg.perks[0].id).getOrThrow()
        assertEquals(s.coins to s.pawStars, ledger(s), "after prestige and a perk")

        val kinds = s.events.map { it.kind }
        for (kind in listOf("purchase", "achievement", "prestige", "perk")) assertTrue(kind in kinds, "no $kind event in $kinds")
        val p = s.events.first { it.kind == "prestige" }
        assertEquals(stars, p.stars)
        assertTrue(p.removed.contains(Kind.Room.key(item.meta.id)), "${p.removed}")
        assertEquals(JsonPrimitive(PRESTIGE_LEVEL.toLong()), p.details["player_level"])
        assertTrue(s.events.any { it.kind == "purchase" && it.coins < 0 && it.item?.endsWith(cat.meta.id) == true })
        // The treat was used by the next completed session, and that's recorded.
        assertTrue(s.history.any { it.boostsUsed == listOf("treat") }, "${s.history}")
    }

    @Test
    fun rewardsScaleWithStreak() {
        val s = Save.new(reg)
        val rng = Rng(1)
        val r1 = completeFocus(s, reg, 25.0, 25.0, at(2026, 3, 2, 10), rng)
        assertEquals(5, r1.dailyBonus)
        assertEquals(50L + 5, r1.coins)
        assertEquals(300, r1.xp)
        val r2 = completeFocus(s, reg, 25.0, 25.0, at(2026, 3, 2, 11), rng)
        assertEquals(0, r2.dailyBonus)
        assertEquals(55, r2.coins, "second session today gets x1.1")
        for (h in 12 until 20) completeFocus(s, reg, 25.0, 25.0, at(2026, 3, 2, h), rng)
        val capped = completeFocus(s, reg, 25.0, 25.0, at(2026, 3, 2, 21), rng)
        assertTrue(abs(capped.streakMult - STREAK_CAP) < 1e-9)
    }

    @Test
    fun dayStreakAndFreeze() {
        val s = Save.new(reg)
        val rng = Rng(1)
        completeFocus(s, reg, 25.0, 25.0, at(2026, 3, 1, 10), rng)
        completeFocus(s, reg, 25.0, 25.0, at(2026, 3, 2, 10), rng)
        assertEquals(2, s.streak.days)
        // One missed day, one freeze.
        s.boosts.freezes = 3
        var r = completeFocus(s, reg, 25.0, 25.0, at(2026, 3, 4, 10), rng)
        assertEquals(Triple(1, 2, 3), Triple(r.freezesUsed, s.boosts.freezes, s.streak.days))
        // Two missed days take two.
        r = completeFocus(s, reg, 25.0, 25.0, at(2026, 3, 7, 10), rng)
        assertEquals(Triple(2, 0, 4), Triple(r.freezesUsed, s.boosts.freezes, s.streak.days))
        // Three missed days with one freeze: the streak resets, the freeze is kept.
        s.boosts.freezes = 1
        r = completeFocus(s, reg, 25.0, 25.0, at(2026, 3, 11, 10), rng)
        assertEquals(Triple(0, 1, 1), Triple(r.freezesUsed, s.boosts.freezes, s.streak.days))
    }

    @Test
    fun clockGoingBackChangesNoStreak() {
        val s = Save.new(reg)
        val rng = Rng(1)
        completeFocus(s, reg, 25.0, 25.0, at(2026, 3, 2, 10), rng)
        s.boosts.freezes = 1
        val coins = s.coins
        val r = completeFocus(s, reg, 25.0, 25.0, at(2026, 3, 1, 22), rng)
        assertEquals(0, r.freezesUsed, "no freeze spent going back a day")
        assertEquals(1 to 1, s.streak.days to s.boosts.freezes)
        completeFocus(s, reg, 25.0, 25.0, at(2026, 3, 2, 11), rng)
        assertEquals(1, s.streak.days, "still the same day as the first session")
        assertTrue(s.coins > coins)
    }

    @Test
    fun boostsDoubleAndAreConsumed() {
        val s = Save.new(reg)
        s.boosts.treats = 1
        s.boosts.catnip = 1
        val r = completeFocus(s, reg, 10.0, 10.0, at(2026, 3, 1, 10), Rng(1))
        assertEquals(240, r.xp)
        assertEquals(40L + 5, r.coins)
        assertEquals(0 to 0, s.boosts.treats to s.boosts.catnip)
    }

    @Test
    fun catAndPlayerXpAreIndependent() {
        val s = Save.new(reg)
        val rng = Rng(1)
        val other = reg.cats.first { !it.starter }.meta.id
        s.cats.getOrPut(other) { CatProgress() }
        val r = completeFocus(s, reg, 25.0, 25.0, at(2026, 3, 2, 10), rng)
        assertEquals(s.active().level, r.catLevel)
        val first = s.player.level to s.player.xp
        assertNotEquals(1 to 0L, first)
        // Switch cats: the new cat starts at level 1 but the player keeps going.
        s.activeCat = other
        completeFocus(s, reg, 25.0, 25.0, at(2026, 3, 2, 11), rng)
        assertTrue(s.cats.getValue(reg.starter()).level > 1)
        assertTrue(s.player.level > first.first || (s.player.level == first.first && s.player.xp > first.second))
        assertEquals(1, s.cats.getValue(other).stats.sessions)
        assertEquals(1, s.cats.getValue(reg.starter()).stats.sessions)
    }

    @Test
    fun sessionStatsFeedCamos() {
        val s = Save.new(reg)
        val rng = Rng(1)
        val got = mutableListOf<String>()
        for (h in 10 until 15) {
            val r = completeFocus(s, reg, 25.0, 25.0 * (h - 9), at(2026, 3, 2, h), rng)
            got += r.camos.map { it.camo }
        }
        assertTrue("pinstripe" in got, "5 sessions: $got")
        assertTrue("houndstooth" in got, "4 in a day: $got")
        assertTrue("woven" in got, "a 2h chain: $got")
        val st = s.active().stats
        assertEquals(5, st.bestDaySessions)
        assertTrue(abs(st.bestChainMin - 125.0) < 1e-9)
    }

    @Test
    fun abandonPaysHalfXpNoCoins() {
        val s = Save.new(reg)
        val r = abandonFocus(s, reg, 10.0, at(2026, 3, 1, 10))
        assertEquals(60L to 0L, r.xp to r.coins)
        assertEquals(0, s.history.last().coins)
        assertFalse(s.history.last().completed)
        assertEquals(1, s.stats.sessionsAbandoned)
    }

    @Test
    fun buyingChecksFundsTierAndAutoEquips() {
        val s = Save.new(reg)
        val cheap = reg.accessories.first { !it.meta.hidden && it.meta.tier == 1 && it.slot == Slot.Hat && it.meta.price > 0 }
        assertTrue(buy(s, reg, Kind.Accessory, cheap.meta.id).isFailure, "no coins yet")
        s.coins = 10_000
        buy(s, reg, Kind.Accessory, cheap.meta.id).getOrThrow()
        assertTrue(isEquipped(s, Kind.Accessory, cheap.meta.id))
        assertTrue(buy(s, reg, Kind.Accessory, cheap.meta.id).isFailure, "already owned")
        val tier3 = reg.cats.first { it.meta.tier == 3 && it.meta.currency == Currency.Coins }
        val err = buy(s, reg, Kind.Cat, tier3.meta.id).exceptionOrNull()!!.message!!
        assertTrue(err.contains("Tier III"), err)
        // Toggle off and on.
        toggleEquip(s, reg, Kind.Accessory, cheap.meta.id).getOrThrow()
        assertFalse(isEquipped(s, Kind.Accessory, cheap.meta.id))
    }

    @Test
    fun neckSlotNeedsItsLevel() {
        val s = Save.new(reg)
        s.coins = 10_000
        val neck = reg.accessories.first { !it.meta.hidden && it.slot == Slot.Neck && it.meta.tier == 1 }
        val msg = buy(s, reg, Kind.Accessory, neck.meta.id).getOrThrow()
        assertFalse(msg.contains("equipped"), "level 1 cat cannot wear neck items: $msg")
        s.activeMut().level = slotLevel(Slot.Neck, false)
        toggleEquip(s, reg, Kind.Accessory, neck.meta.id).getOrThrow()
        assertTrue(isEquipped(s, Kind.Accessory, neck.meta.id))
    }

    @Test
    fun roundingMatchesRust() {
        assertEquals(3, roundHalfAway(2.5))
        assertEquals(-3, roundHalfAway(-2.5))
        assertEquals(2, roundHalfAway(2.4999))
    }
}
