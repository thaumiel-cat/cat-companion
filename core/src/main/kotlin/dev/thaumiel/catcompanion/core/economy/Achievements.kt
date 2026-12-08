package dev.thaumiel.catcompanion.core.economy

import dev.thaumiel.catcompanion.core.content.AchievementDef
import dev.thaumiel.catcompanion.core.content.CamoCategory
import dev.thaumiel.catcompanion.core.content.Metric
import dev.thaumiel.catcompanion.core.content.Registry
import dev.thaumiel.catcompanion.core.persist.Event
import dev.thaumiel.catcompanion.core.persist.Save

/* Achievements: data-defined thresholds on tracked metrics (src/economy/achievements.rs). */

fun metric(save: Save, reg: Registry, m: Metric): Long {
    fun count(prefix: String) = (save.owned.asSequence() + save.perm.asSequence()).count { it.startsWith(prefix) }.toLong()
    return when (m) {
        Metric.SessionsCompleted -> save.stats.sessionsCompleted
        Metric.FocusHours -> (save.stats.lifetimeFocusSecs / 3600.0).toLong()
        Metric.DayStreak -> save.stats.maxStreak.toLong()
        Metric.CatsOwned -> save.cats.size.toLong()
        Metric.AccessoriesOwned -> count("acc:")
        Metric.RoomOwned -> count("room:")
        Metric.ToysOwned -> count("toy:")
        Metric.ScenesOwned -> reg.scenes.count { isOwned(save, reg, Kind.Scene, it.meta.id) }.toLong()
        Metric.ThemesOwned -> reg.themes.count { isOwned(save, reg, Kind.Theme, it.meta.id) }.toLong()
        Metric.PlayerLevel -> playerLevel(save).toLong()
        Metric.PrestigeCount -> save.prestigeCount.toLong()
        Metric.MaxCatLevel -> (save.cats.values.maxOfOrNull { it.level } ?: 1).toLong()
        Metric.CoinsEarned -> save.stats.coinsEarned
        Metric.LongestSession -> save.stats.longestSessionMin.toLong()
        Metric.NightOwl -> if (save.stats.nightOwl) 1 else 0
        Metric.EarlyBird -> if (save.stats.earlyBird) 1 else 0
        Metric.Abandoned -> save.stats.sessionsAbandoned
        Metric.TreatsUsed -> save.stats.treatsUsed
        Metric.Purchases -> save.stats.purchases
        Metric.CamosUnlocked -> save.cats.values.sumOf { p -> p.camos.count { reg.camo(it) != null } }.toLong()
        Metric.MasteryCamos -> save.cats.values.sumOf { p -> p.camos.count { reg.camo(it)?.category == CamoCategory.Mastery } }.toLong()
        Metric.LongestChain -> save.cats.values.fold(0.0) { acc, p -> maxOf(acc, p.stats.bestChainMin) }.toLong()
    }
}

fun progress(save: Save, reg: Registry, a: AchievementDef): Pair<Long, Long> = minOf(metric(save, reg, a.metric), a.threshold) to a.threshold

/** Unlock anything newly reached, pay out coins, and return (name, reward). */
fun checkAchievements(save: Save, reg: Registry): List<Pair<String, Long>> {
    val out = mutableListOf<Pair<String, Long>>()
    for (a in reg.achievements) {
        if (save.achievements.contains(a.id)) continue
        if (metric(save, reg, a.metric) >= a.threshold) {
            save.achievements += a.id
            save.coins += a.reward
            save.stats.coinsEarned += a.reward
            save.log(Event.now("achievement").item(a.id).coins(a.reward))
            out += a.name to a.reward
        }
    }
    return out
}
