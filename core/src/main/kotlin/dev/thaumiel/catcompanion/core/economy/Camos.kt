package dev.thaumiel.catcompanion.core.economy

import dev.thaumiel.catcompanion.core.content.CamoCategory
import dev.thaumiel.catcompanion.core.content.CamoDef
import dev.thaumiel.catcompanion.core.content.CatMetric
import dev.thaumiel.catcompanion.core.content.Registry
import dev.thaumiel.catcompanion.core.persist.CatProgress
import dev.thaumiel.catcompanion.core.persist.Event
import dev.thaumiel.catcompanion.core.persist.Save

/* Camo challenges: checking, unlocking, progress and equipping (src/economy/camos.rs). */

/** A per-cat challenge statistic. */
fun catMetric(p: CatProgress, m: CatMetric): Long {
    val s = p.stats
    return when (m) {
        CatMetric.Sessions -> s.sessions
        CatMetric.FocusHours -> (s.focusSecs / 3600.0 + 1e-9).toLong()
        CatMetric.LongestSession -> (s.longestSessionMin + 1e-6).toLong()
        CatMetric.LongSessions -> s.longSessions
        CatMetric.ChainMinutes -> (s.bestChainMin + 1e-6).toLong()
        CatMetric.EarlySessions -> s.earlySessions
        CatMetric.LateSessions -> s.lateSessions
        CatMetric.DaySessions -> s.bestDaySessions.toLong()
        CatMetric.Level -> p.level.toLong()
    }
}

/** How many cats have a camo. */
fun catsWith(save: Save, camo: String): Int = save.cats.values.count { it.camos.contains(camo) }

private fun baseIds(reg: Registry) = reg.camos.filter { it.category == CamoCategory.Base }.map { it.id }

/** Requirements (other than the challenge itself) that aren't met yet, as text. */
fun missingRequirements(save: Save, reg: Registry, p: CatProgress, camo: CamoDef): List<String> {
    val out = mutableListOf<String>()
    if (camo.requiresAllBase) {
        val ids = baseIds(reg)
        val have = ids.count { p.camos.contains(it) }
        if (have < ids.size) out += "all base camos ($have/${ids.size})"
    }
    for (r in camo.requires) if (!p.camos.contains(r)) out += reg.camoName(r)
    camo.requiresCats?.let { rc ->
        val have = catsWith(save, rc.camo)
        if (have < rc.count) out += "${reg.camoName(rc.camo)} on ${rc.count} cats ($have/${rc.count})"
    }
    return out
}

/** The challenge text, e.g. "Do 5 hours of uninterrupted work". */
fun challengeText(camo: CamoDef): String = camo.challenge?.let { it.metric.describe(it.threshold) } ?: "Meet the requirements"

/** Challenge progress as (current, target), capped at the target. */
fun challengeProgress(p: CatProgress, camo: CamoDef): Pair<Long, Long> =
    camo.challenge?.let { minOf(catMetric(p, it.metric), it.threshold) to it.threshold } ?: (1L to 1L)

private fun earned(save: Save, reg: Registry, p: CatProgress, camo: CamoDef): Boolean {
    val (cur, max) = challengeProgress(p, camo)
    return cur >= max && missingRequirements(save, reg, p, camo).isEmpty()
}

data class CamoUnlock(val cat: String, val catName: String, val camo: String, val camoName: String, val category: CamoCategory, val xp: Long)

/**
 * Unlock every camo that is now earned, on every owned cat (collection-wide
 * tiers can open on one cat because of another). Pays player XP for each.
 * Returns the unlocks and any player levels reached.
 */
fun checkCamos(save: Save, reg: Registry): Pair<List<CamoUnlock>, List<Int>> {
    val unlocks = mutableListOf<CamoUnlock>()
    // Repeat until stable: a mastery camo can open right after a base one.
    while (true) {
        val found = mutableListOf<Pair<String, CamoDef>>()
        for ((catId, p) in save.cats) {
            for (camo in reg.camos) if (!p.camos.contains(camo.id) && earned(save, reg, p, camo)) found += catId to camo
        }
        if (found.isEmpty()) break
        for ((catId, camo) in found) {
            save.cats[catId]?.camos?.add(camo.id)
            save.log(Event.now("camo").item(camo.id).cat(catId).xp(camo.xpReward()))
            unlocks += CamoUnlock(catId, reg.catName(catId), camo.id, camo.name, camo.category, camo.xpReward())
        }
    }
    val levels = addPlayerXp(save.player, unlocks.sumOf { it.xp })
    return unlocks to levels
}

/** Equip a camo on a cat (null takes it off; the equipped one toggles off). */
fun equipCamo(save: Save, reg: Registry, cat: String, camo: String?): Result<String> = runCatching {
    val p = save.cats[cat] ?: throw GameError("You don't own that cat")
    if (camo == null) {
        p.camo = null
        return@runCatching "Camo removed"
    }
    val def = reg.camo(camo) ?: throw GameError("No such camo")
    if (!p.camos.contains(camo)) throw GameError("${def.name} is locked: ${challengeText(def)}")
    if (p.camo == camo) {
        p.camo = null
        return@runCatching "Took off ${def.name}"
    }
    p.camo = camo
    "Equipped ${def.name}"
}
