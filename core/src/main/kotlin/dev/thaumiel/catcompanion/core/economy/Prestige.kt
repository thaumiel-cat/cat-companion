package dev.thaumiel.catcompanion.core.economy

import dev.thaumiel.catcompanion.core.content.PerkEffect
import dev.thaumiel.catcompanion.core.content.Registry
import dev.thaumiel.catcompanion.core.persist.Event
import dev.thaumiel.catcompanion.core.persist.PlayerProgress
import dev.thaumiel.catcompanion.core.persist.Save
import kotlin.math.floor

/* Player level, shop tiers, and the prestige reset (src/economy/prestige.rs). */

/** Prestige becomes available at max player level. */
const val PRESTIGE_LEVEL = PLAYER_MAX_LEVEL

/** Player level needed for shop tiers I..IV. */
val TIER_LEVELS = listOf(1, 10, 25, 40)

/** Player level a run starts at with the Old Friend perk. */
const val HEAD_START_LEVEL = 10

fun playerLevel(save: Save): Int = save.player.level

fun shopTier(level: Int): Int = TIER_LEVELS.indexOfLast { level >= it }.let { if (it < 0) 1 else it + 1 }

/** The next tier and the player level it needs. */
fun nextTier(level: Int): Pair<Int, Int>? {
    val t = shopTier(level)
    return TIER_LEVELS.getOrNull(t)?.let { (t + 1) to it }
}

/** Paw Stars for prestiging: a flat 5, plus one per 10 hours focused this run. */
fun starsFor(level: Int, runFocusHours: Double): Long = if (level < PRESTIGE_LEVEL) 0 else 5 + floor(runFocusHours / 10.0).toLong()

fun pendingStars(save: Save): Long = starsFor(playerLevel(save), save.stats.runFocusSecs / 3600.0)

fun prestigeTitle(count: Int): String = when (count) {
    0 -> "Kitten Sitter"
    1 -> "Kitten Whisperer"
    2 -> "Cat Herder"
    3 -> "Cat Sage"
    4 -> "Feline Scholar"
    else -> "Feline Deity"
}

/** Cosmetic unlocks by prestige count, for the rewards ladder. */
fun ladder(reg: Registry): List<Pair<Int, String>> {
    val borders = listOf("plain", "rounded", "double", "thick")
    return (1..5).map { p ->
        val items = mutableListOf("title \"${prestigeTitle(p)}\"")
        if (p < borders.size) items += "${borders[p]} borders"
        reg.scenes.filter { it.meta.prestigeReq == p }.forEach { items += "scene ${it.meta.name}" }
        reg.themes.filter { it.meta.prestigeReq == p }.forEach { items += "theme ${it.meta.name}" }
        reg.cats.filter { it.meta.prestigeReq == p }.forEach { items += "cat ${it.meta.name}" }
        p to items.joinToString(", ")
    }
}

/**
 * Reset the run for Paw Stars. Returns the stars earned.
 * The player level, coins, room items, toys and accessories reset. Every cat
 * keeps its level, camos and challenge progress.
 */
fun prestige(save: Save, reg: Registry): Result<Long> = runCatching {
    val level = playerLevel(save)
    if (level < PRESTIGE_LEVEL) throw GameError("Prestige needs player level $PRESTIGE_LEVEL (you have $level)")
    val stars = pendingStars(save)
    val coinsBefore = save.coins
    val removed = save.owned.toMutableList()
    val runHours = save.stats.runFocusSecs / 3600.0
    save.owned.clear()
    save.room.clear()
    save.activeToy = null
    save.player = PlayerProgress()
    if (perkRank(save, reg, PerkEffect.KeepLevel) > 0) save.player.level = HEAD_START_LEVEL
    // Accessories bought with coins are gone, so take them off.
    val gone = save.cats.values.flatMap { it.equipped.values }.filter { !isOwned(save, reg, Kind.Accessory, it) }.toSet()
    for (p in save.cats.values) p.equipped.values.removeIf { it in gone }
    save.coins = perkValue(save, reg, PerkEffect.StartCoins).toLong()
    save.boosts.freezes += perkRank(save, reg, PerkEffect.StreakShield)
    save.stats.runFocusSecs = 0.0
    save.stats.starsEarned += stars
    save.pawStars += stars
    save.prestigeCount += 1
    val event = Event.now("prestige")
        .coins(save.coins - coinsBefore)
        .stars(stars)
        .detail("player_level", level)
        .detail("prestige", save.prestigeCount)
        .detail("run_focus_hours", runHours)
    event.removed += removed
    save.log(event)
    save.sanitize(reg)
    stars
}

fun buyPerk(save: Save, reg: Registry, id: String): Result<String> = runCatching {
    val perk = reg.perk(id) ?: throw GameError("No such perk")
    val rank = save.perk(id)
    if (rank >= perk.maxRank) throw GameError("${perk.name} is maxed")
    val cost = perk.cost(rank)
    if (save.pawStars < cost) throw GameError("Need ${cost - save.pawStars} more Paw Stars")
    save.pawStars -= cost
    save.perks[id] = rank + 1
    save.log(Event.now("perk").item(id).stars(-cost).detail("rank", rank + 1))
    "${perk.name} is now rank ${rank + 1}/${perk.maxRank}"
}
