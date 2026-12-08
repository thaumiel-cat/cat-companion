package dev.thaumiel.catcompanion.core.economy

import dev.thaumiel.catcompanion.core.content.Slot
import dev.thaumiel.catcompanion.core.persist.CatProgress
import dev.thaumiel.catcompanion.core.persist.PlayerProgress

/*
 * Cat levels, the player level, and what each cat level unlocks
 * (src/economy/progression.rs). Every session's XP goes to both the active
 * cat and the player, and each levels on its own curve.
 */

const val CAT_MAX_LEVEL = 50
const val PLAYER_MAX_LEVEL = 55

/*
 * Cat unlocks are spaced by focus time, not by level: level-ups come fast at
 * first and slow down, so evenly spaced levels would bunch the unlocks at the
 * start. At the base 12 XP a minute, roughly:
 *
 *   tail flicks  Lv 8   ~23 min (the end of a first 25-minute session)
 *   neck slot    Lv 16  ~54 min
 *   face slot    Lv 25  ~95 min
 *   back slot    Lv 34  ~143 min
 *   variant look Lv 42  ~192 min
 *   max level    Lv 50  ~245 min
 */

/** Tail-flick idle animation. */
const val TAIL_LEVEL = 8

/** Alternate "character" look. */
const val VARIANT_LEVEL = 42

/**
 * Cat XP needed to go from [level] to level + 1: 36 XP (3 min) at level 1,
 * rising to 84 XP (7 min) at 49. About 4 focus hours from level 1 to max.
 * (The desktop version takes about 25 hours; the phone version is shorter on purpose.)
 */
fun xpToNext(level: Int): Long = 35 + 1L * maxOf(level, 1)

/** Player XP needed to go from [level] to level + 1. */
fun playerXpToNext(level: Int): Long = 200 + 20L * maxOf(level, 1)

private class Leveled(var level: Int, var xp: Long)

/** Add XP up to [max] levels; returns every new level reached. XP stops at the cap. */
private fun levelUp(l: Leveled, xp: Long, max: Int, need: (Int) -> Long): List<Int> {
    val gained = mutableListOf<Int>()
    if (l.level >= max) {
        l.xp = 0
        return gained
    }
    l.xp += xp
    while (l.level < max && l.xp >= need(l.level)) {
        l.xp -= need(l.level)
        l.level += 1
        gained += l.level
    }
    if (l.level >= max) l.xp = 0
    return gained
}

/** Add cat XP, returning every new level reached. */
fun addXp(p: CatProgress, xp: Long): List<Int> {
    val l = Leveled(p.level, p.xp)
    return levelUp(l, xp, CAT_MAX_LEVEL, ::xpToNext).also { p.level = l.level; p.xp = l.xp }
}

/** Add player XP, returning every new player level reached. */
fun addPlayerXp(p: PlayerProgress, xp: Long): List<Int> {
    val l = Leveled(p.level, p.xp)
    return levelUp(l, xp, PLAYER_MAX_LEVEL, ::playerXpToNext).also { p.level = l.level; p.xp = l.xp }
}

fun slotLevel(slot: Slot, dresser: Boolean): Int = if (dresser) 1 else when (slot) {
    Slot.Hat -> 1
    Slot.Neck -> 16
    Slot.Face -> 25
    Slot.Back -> 34
}

/** Human-readable unlocks for reaching [level]. */
fun unlockNotes(level: Int, dresser: Boolean): List<String> {
    val notes = mutableListOf<String>()
    if (level == TAIL_LEVEL) notes += "New idle animation: tail flicks"
    for (slot in Slot.entries) {
        if (slotLevel(slot, dresser) == level && level > 1) notes += "${slot.key.replaceFirstChar { it.uppercase() }} accessory slot unlocked"
    }
    if (level == VARIANT_LEVEL) notes += "Character variant unlocked (tap Variant in Collection)"
    if (level == CAT_MAX_LEVEL) notes += "Max level!"
    return notes
}
