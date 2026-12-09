package dev.thaumiel.catcompanion.core.economy

import dev.thaumiel.catcompanion.core.Rng
import dev.thaumiel.catcompanion.core.content.Currency
import dev.thaumiel.catcompanion.core.content.Meta
import dev.thaumiel.catcompanion.core.content.PerkEffect
import dev.thaumiel.catcompanion.core.content.Registry
import dev.thaumiel.catcompanion.core.content.Slot
import dev.thaumiel.catcompanion.core.persist.CatStats
import dev.thaumiel.catcompanion.core.persist.Clock
import dev.thaumiel.catcompanion.core.persist.Event
import dev.thaumiel.catcompanion.core.persist.Save
import dev.thaumiel.catcompanion.core.persist.SessionRecord
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.roundToLong

/*
 * Coins, XP, purchases and equipping (src/economy/mod.rs).
 *
 * Rust's `Result<String, String>` becomes Kotlin's Result<String>: success
 * carries the message to show, failure an exception whose message says why.
 */

const val COINS_PER_MIN = 2.0
const val XP_PER_MIN = 12.0

/** Streak multiplier per extra completed session today, capped. */
const val STREAK_STEP = 0.1
const val STREAK_CAP = 1.5

/** Base rebuy discount for cats owned in an earlier run. */
const val SILHOUETTE_DISCOUNT = 0.5

class GameError(message: String) : Exception(message)

private fun fail(msg: String): Nothing = throw GameError(msg)

/** Rust's `f64::round`: halves away from zero (Kotlin's roundToLong rounds them up). */
internal fun roundHalfAway(x: Double): Long = if (x < 0) -kotlin.math.floor(-x + 0.5).toLong() else kotlin.math.floor(x + 0.5).toLong()

enum class Kind(val prefix: String) {
    Cat("cat"), Accessory("acc"), Room("room"), Toy("toy"), Scene("scene"), Theme("theme");

    fun key(id: String) = "$prefix:$id"

    /** Scenes and themes survive prestige even when bought with coins. */
    internal val permanent: Boolean get() = this == Scene || this == Theme
}

fun meta(reg: Registry, kind: Kind, id: String): Meta? = when (kind) {
    Kind.Cat -> reg.cat(id)?.meta
    Kind.Accessory -> reg.accessory(id)?.meta
    Kind.Room -> reg.roomItem(id)?.meta
    Kind.Toy -> reg.toy(id)?.meta
    Kind.Scene -> reg.scene(id)?.meta
    Kind.Theme -> reg.theme(id)?.meta
}

fun perkRank(save: Save, reg: Registry, effect: PerkEffect): Int = reg.perkByEffect(effect)?.let { save.perk(it.id) } ?: 0

fun perkValue(save: Save, reg: Registry, effect: PerkEffect): Double = reg.perkByEffect(effect)?.let { it.perRank * save.perk(it.id) } ?: 0.0

fun hasDresser(save: Save, reg: Registry): Boolean = perkRank(save, reg, PerkEffect.Dresser) > 0

private fun freeUnlocked(save: Save, m: Meta) = m.price == 0L && m.prestigeReq <= save.prestigeCount

fun isOwned(save: Save, reg: Registry, kind: Kind, id: String): Boolean = when (kind) {
    Kind.Cat -> save.cats.containsKey(id)
    else -> save.owns(kind.key(id)) || meta(reg, kind, id)?.let { freeUnlocked(save, it) } == true
}

fun isEquipped(save: Save, kind: Kind, id: String): Boolean = when (kind) {
    Kind.Cat -> save.activeCat == id
    Kind.Accessory -> save.active().equipped.values.any { it == id }
    Kind.Room -> save.room.values.any { it == id }
    Kind.Toy -> save.activeToy == id
    Kind.Scene -> save.activeScene == id
    Kind.Theme -> save.theme == id
}

/** Price after discounts (silhouette rebuys). */
fun priceOf(save: Save, reg: Registry, kind: Kind, m: Meta): Long =
    if (kind == Kind.Cat && save.silhouettes.contains(m.id) && m.currency == Currency.Coins) {
        val discount = minOf(SILHOUETTE_DISCOUNT + perkValue(save, reg, PerkEffect.RebuyDiscount), 0.9)
        roundHalfAway(m.price.toDouble() * (1.0 - discount))
    } else m.price

sealed class Lock {
    data object Open : Lock()

    /** Needs shop tier [tier], reached at player level [level]. */
    data class Tier(val tier: Int, val level: Int) : Lock()
    data class Prestige(val count: Int) : Lock()
}

fun lockOf(save: Save, m: Meta): Lock {
    if (m.prestigeReq > save.prestigeCount) return Lock.Prestige(m.prestigeReq)
    if (m.currency == Currency.Coins) {
        val total = playerLevel(save)
        if (m.tier > shopTier(total)) return Lock.Tier(m.tier, TIER_LEVELS[m.tier.coerceIn(1, 4) - 1])
    }
    return Lock.Open
}

fun buy(save: Save, reg: Registry, kind: Kind, id: String): Result<String> = runCatching {
    val m = meta(reg, kind, id) ?: fail("No such item")
    if (isOwned(save, reg, kind, id)) fail("You already own ${m.name}")
    when (val l = lockOf(save, m)) {
        Lock.Open -> {}
        is Lock.Tier -> fail("${m.name} needs Tier ${roman(l.tier)} (player level ${l.level})")
        is Lock.Prestige -> fail("${m.name} unlocks at prestige ${l.count}")
    }
    val price = priceOf(save, reg, kind, m)
    when (m.currency) {
        Currency.Coins -> {
            if (save.coins < price) fail("Need ${price - save.coins} more coins for ${m.name}")
            save.coins -= price
        }
        Currency.Stars -> {
            if (save.pawStars < price) fail("Need ${price - save.pawStars} more Paw Stars for ${m.name}")
            save.pawStars -= price
        }
    }
    val key = kind.key(id)
    val event = Event.now("purchase").item(key)
    save.log(if (m.currency == Currency.Coins) event.coins(-price) else event.stars(-price))
    if (m.currency == Currency.Stars || kind.permanent) save.perm += key else if (kind != Kind.Cat) save.owned += key
    if (kind == Kind.Cat && id !in save.cats) save.cats[id] = dev.thaumiel.catcompanion.core.persist.CatProgress()
    save.stats.purchases += 1
    // Auto-equip so a purchase is visible straight away.
    val equipNote = if (equip(save, reg, kind, id).isSuccess) " and equipped" else ""
    val cost = if (m.currency == Currency.Coins) "$price coins" else "$price Paw Stars"
    "Bought ${m.name} for $cost$equipNote"
}

/** Equip (not toggle). Fails if the item can't be equipped right now. */
private fun equip(save: Save, reg: Registry, kind: Kind, id: String): Result<Unit> = runCatching {
    when (kind) {
        Kind.Cat -> save.activeCat = id
        Kind.Accessory -> {
            val acc = reg.accessory(id) ?: fail("No such accessory")
            val need = slotLevel(acc.slot, hasDresser(save, reg))
            if (save.active().level < need) fail("${acc.slot.key} slot unlocks at cat level $need")
            save.activeMut().equipped[acc.slot] = id
        }
        Kind.Room -> {
            val item = reg.roomItem(id) ?: fail("No such item")
            save.room[item.slot] = id
        }
        Kind.Toy -> save.activeToy = id
        Kind.Scene -> save.activeScene = id
        Kind.Theme -> save.theme = id
    }
}

/** Tap on an owned item: equip it, or take it off if it is already on. */
fun toggleEquip(save: Save, reg: Registry, kind: Kind, id: String): Result<String> = runCatching {
    if (!isOwned(save, reg, kind, id)) fail("You don't own that yet")
    val name = meta(reg, kind, id)?.name ?: ""
    val equipped = isEquipped(save, kind, id)
    when {
        kind == Kind.Accessory && equipped -> {
            save.activeMut().equipped.values.removeIf { it == id }
            "Took off $name"
        }
        kind == Kind.Room && equipped -> {
            save.room.values.removeIf { it == id }
            "Removed $name"
        }
        kind == Kind.Toy && equipped -> {
            save.activeToy = null
            "Put away $name"
        }
        equipped -> "$name is already active"
        else -> equip(save, reg, kind, id).getOrThrow().let { "Equipped $name" }
    }
}

/** Equip or clear an accessory slot on a specific cat (Collection screen). */
fun setAccessory(save: Save, reg: Registry, cat: String, slot: Slot, acc: String?): Result<Unit> = runCatching {
    val dresser = hasDresser(save, reg)
    val p = save.cats[cat] ?: fail("You don't own that cat")
    val need = slotLevel(slot, dresser)
    if (p.level < need) fail("${slot.key} slot unlocks at level $need")
    if (acc != null) p.equipped[slot] = acc else p.equipped.remove(slot)
}

fun roman(t: Int): String = when (t) {
    1 -> "I"
    2 -> "II"
    3 -> "III"
    4 -> "IV"
    else -> "?"
}

enum class Consumable(val displayName: String, val description: String, val key: String, val price: Long) {
    Treat("Tuna Treat", "Double XP for your next completed focus session.", "consumable:treat", 40),
    Catnip("Catnip Pouch", "Double coins for your next completed focus session.", "consumable:catnip", 60),
    Freeze("Streak Freeze", "Covers one missed day of your day streak. Used automatically.", "consumable:freeze", 150);

    fun held(save: Save): Int = when (this) {
        Treat -> save.boosts.treats
        Catnip -> save.boosts.catnip
        Freeze -> save.boosts.freezes
    }
}

fun buyConsumable(save: Save, c: Consumable): Result<String> = runCatching {
    if (save.coins < c.price) fail("Need ${c.price - save.coins} more coins")
    save.coins -= c.price
    save.log(Event.now("purchase").item(c.key).coins(-c.price))
    when (c) {
        Consumable.Treat -> save.boosts.treats += 1
        Consumable.Catnip -> save.boosts.catnip += 1
        Consumable.Freeze -> save.boosts.freezes += 1
    }
    save.stats.purchases += 1
    "Bought a ${c.displayName} (you have ${c.held(save)})"
}

data class Reward(
    val minutes: Double = 0.0,
    val coins: Long = 0,
    /** Session XP, paid to both the cat and the player. */
    val xp: Long = 0,
    val catName: String = "",
    val catLevel: Int = 0,
    /** Cat levels reached. */
    val newLevels: List<Int> = emptyList(),
    val playerLevel: Int = 0,
    /** Player levels reached (session XP plus camo XP). */
    val playerLevels: List<Int> = emptyList(),
    val camos: List<CamoUnlock> = emptyList(),
    /** The uninterrupted chain this session is part of, in minutes. */
    val chainMin: Double = 0.0,
    val unlocks: List<String> = emptyList(),
    val streakDays: Int = 0,
    val streakMult: Double = 0.0,
    val dailyBonus: Long = 0,
    val treatUsed: Boolean = false,
    val catnipUsed: Boolean = false,
    val foundTreat: Boolean = false,
    /** Streak Freezes spent covering missed days. */
    val freezesUsed: Int = 0,
    val tierUp: Int? = null,
    val achievements: List<Pair<String, Long>> = emptyList(),
)

/** Coin multiplier for the nth completed session today (0-based), capped. */
private fun streakMult(sessionsBefore: Int): Double = minOf(1.0 + STREAK_STEP * sessionsBefore, STREAK_CAP)

/** Coins and XP for [minutes] of focus, before the daily streak bonus. */
private fun payout(save: Save, reg: Registry, minutes: Double, streakMult: Double, catnip: Boolean, treat: Boolean): Pair<Long, Long> {
    val coinMult = 1.0 + perkValue(save, reg, PerkEffect.CoinMult)
    val xpMult = 1.0 + perkValue(save, reg, PerkEffect.XpMult)
    fun double(on: Boolean) = if (on) 2.0 else 1.0
    val coins = minutes * COINS_PER_MIN * streakMult * coinMult * double(catnip)
    val xp = minutes * XP_PER_MIN * xpMult * double(treat)
    return roundHalfAway(coins) to roundHalfAway(xp)
}

/** Advance the day streak. Returns the day bonus and the freezes used up. */
private fun updateStreak(save: Save, now: OffsetDateTime): Pair<Long, Int> {
    val today = now.toLocalDate()
    val s = save.streak
    // Same day, or the clock went back (a time zone change): nothing new.
    if (s.lastDay?.let { today <= it } == true) return 0L to 0
    var freezesUsed = 0
    // Each missed day takes one freeze. Without enough to cover the gap the streak starts again, and the freezes are kept.
    val missed = s.lastDay?.let { ChronoUnit.DAYS.between(it, today) - 1 }
    when {
        missed == 0L -> s.days += 1
        missed != null && missed <= save.boosts.freezes -> {
            freezesUsed = missed.toInt()
            save.boosts.freezes -= freezesUsed
            s.days += 1
        }
        else -> s.days = 1
    }
    s.lastDay = today
    s.todaySessions = 0
    save.stats.maxStreak = maxOf(save.stats.maxStreak, s.days)
    return 5L * minOf(s.days, 10) to freezesUsed
}

/** Record a session (completed or not) in a cat's challenge statistics. [at] is when it ended, in the time zone it happened in. */
fun recordCatSession(st: CatStats, minutes: Double, completed: Boolean, at: OffsetDateTime) {
    st.focusSecs += minutes * 60.0
    if (!completed) return
    st.sessions += 1
    st.longestSessionMin = maxOf(st.longestSessionMin, minutes)
    if (minutes >= 50.0 - 1e-6) st.longSessions += 1
    val hour = at.hour
    if (hour in 4 until 9) st.earlySessions += 1
    if (hour !in 4 until 21) st.lateSessions += 1
    val day = at.toLocalDate()
    if (st.day?.let { day > it } != false) {
        st.day = day
        st.daySessions = 0
    }
    st.daySessions += 1
    st.bestDaySessions = maxOf(st.bestDaySessions, st.daySessions)
}

/** Pay out a completed focus session. [chainMin] is the uninterrupted chain this session ends, including the session itself. */
fun completeFocus(save: Save, reg: Registry, minutes: Double, chainMin: Double, now: OffsetDateTime, rng: Rng): Reward {
    val tierBefore = shopTier(playerLevel(save))
    val (dailyBonus, freezesUsed) = updateStreak(save, now)
    save.streak.todaySessions += 1
    val mult = streakMult(save.streak.todaySessions - 1)

    val catnipUsed = save.boosts.catnip > 0
    val treatUsed = save.boosts.treats > 0
    if (catnipUsed) save.boosts.catnip -= 1
    if (treatUsed) {
        save.boosts.treats -= 1
        save.stats.treatsUsed += 1
    }

    val (base, xp) = payout(save, reg, minutes, mult, catnipUsed, treatUsed)
    val coins = base + dailyBonus

    save.coins += coins
    val dresser = hasDresser(save, reg)
    val newLevels = addXp(save.activeMut(), xp)
    val unlocks = newLevels.flatMap { unlockNotes(it, dresser) }
    val playerLevels = addPlayerXp(save.player, xp).toMutableList()
    save.activeMut().stats.let {
        recordCatSession(it, minutes, true, now)
        it.bestChainMin = maxOf(it.bestChainMin, chainMin)
    }

    val st = save.stats
    st.coinsEarned += coins
    st.sessionsCompleted += 1
    st.lifetimeFocusSecs += minutes * 60.0
    st.runFocusSecs += minutes * 60.0
    st.longestSessionMin = maxOf(st.longestSessionMin, minutes)
    val hour = now.hour
    if (hour < 4) st.nightOwl = true
    if (hour in 5 until 7) st.earlyBird = true

    val treatChance = perkValue(save, reg, PerkEffect.TreatChance).toFloat()
    val foundTreat = treatChance > 0f && rng.chance(treatChance)
    if (foundTreat) {
        save.boosts.treats += 1
        save.log(Event.now("found").item(Consumable.Treat.key).cat(save.activeCat))
    }

    val catName = reg.catName(save.activeCat)
    save.pushHistory(
        SessionRecord(
            at = now,
            minutes = minutes,
            completed = true,
            chainMin = chainMin,
            coins = coins,
            xp = xp,
            cat = save.activeCat,
            boostsUsed = boostsUsed(treatUsed, catnipUsed, freezesUsed),
        ),
    )

    val (camos, camoLevels) = checkCamos(save, reg)
    playerLevels += camoLevels
    val achievements = checkAchievements(save, reg)
    val tierAfter = shopTier(playerLevel(save))

    return Reward(
        minutes = minutes, coins = coins, xp = xp, catName = catName, catLevel = save.active().level,
        newLevels = newLevels, playerLevel = save.player.level, playerLevels = playerLevels, camos = camos,
        chainMin = chainMin, unlocks = unlocks, streakDays = save.streak.days, streakMult = mult,
        dailyBonus = dailyBonus, treatUsed = treatUsed, catnipUsed = catnipUsed, foundTreat = foundTreat,
        freezesUsed = freezesUsed, tierUp = if (tierAfter > tierBefore) tierAfter else null, achievements = achievements,
    )
}

private fun boostsUsed(treat: Boolean, catnip: Boolean, freezes: Int): MutableList<String> {
    val out = mutableListOf<String>()
    if (treat) out += "treat"
    if (catnip) out += "catnip"
    repeat(freezes) { out += "freeze" }
    return out
}

/** An abandoned session pays no coins and half XP for the time focused. */
fun abandonFocus(save: Save, reg: Registry, minutes: Double, now: OffsetDateTime): Reward {
    val tierBefore = shopTier(playerLevel(save))
    val (_, xp) = payout(save, reg, minutes * 0.5, 1.0, false, false)
    val dresser = hasDresser(save, reg)
    val newLevels = addXp(save.activeMut(), xp)
    val unlocks = newLevels.flatMap { unlockNotes(it, dresser) }
    val playerLevels = addPlayerXp(save.player, xp).toMutableList()
    recordCatSession(save.activeMut().stats, minutes, false, now)
    save.stats.sessionsAbandoned += 1
    save.stats.lifetimeFocusSecs += minutes * 60.0
    save.stats.runFocusSecs += minutes * 60.0
    save.pushHistory(SessionRecord(at = now, minutes = minutes, completed = false, coins = 0, xp = xp, cat = save.activeCat))
    // Time spent still counts towards challenges and achievements.
    val (camos, camoLevels) = checkCamos(save, reg)
    playerLevels += camoLevels
    val achievements = checkAchievements(save, reg)
    val tierAfter = shopTier(playerLevel(save))
    return Reward(
        minutes = minutes, xp = xp, catName = reg.catName(save.activeCat), catLevel = save.active().level,
        newLevels = newLevels, playerLevel = save.player.level, playerLevels = playerLevels, camos = camos,
        unlocks = unlocks, streakDays = save.streak.days, tierUp = if (tierAfter > tierBefore) tierAfter else null,
        achievements = achievements,
    )
}

/** Preview of what the next session would pay, for the timer panel. */
fun preview(save: Save, reg: Registry, minutes: Double): Pair<Long, Long> {
    val today = Clock.now().toLocalDate()
    val mult = streakMult(save.streak.sessionsOn(today))
    return payout(save, reg, minutes, mult, save.boosts.catnip > 0, save.boosts.treats > 0)
}
