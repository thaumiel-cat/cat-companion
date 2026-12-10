package dev.thaumiel.catcompanion.core.persist

import dev.thaumiel.catcompanion.core.content.Registry
import dev.thaumiel.catcompanion.core.content.RoomSlot
import dev.thaumiel.catcompanion.core.content.Slot
import dev.thaumiel.catcompanion.core.economy.PLAYER_MAX_LEVEL
import dev.thaumiel.catcompanion.core.economy.XP_PER_MIN
import dev.thaumiel.catcompanion.core.economy.addPlayerXp
import dev.thaumiel.catcompanion.core.economy.recordCatSession
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.TreeMap
import java.util.TreeSet

/*
 * The save, ported from src/persist.rs. The format is documented in the
 * desktop repo's docs/save-format.md. In short: fields are only ever added,
 * fields this version doesn't know are kept as they are (`unknown`), and
 * `history` records every focus session.
 *
 * Field names below are the Kotlin spelling of the JSON names
 * (pawStars <-> paw_stars); SaveJson does the mapping.
 */

/** 3: full session history with start time, planned length, pauses and chain; unknown fields are kept. */
const val SAVE_VERSION: Int = 3

/** Fields this version doesn't know, kept so that saving doesn't drop what a newer version wrote. */
typealias Unknown = TreeMap<String, JsonElement>

val EPOCH: OffsetDateTime = OffsetDateTime.of(1970, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC)

/** Per-cat numbers that camo challenges track. */
data class CatStats(
    var sessions: Long = 0,
    var focusSecs: Double = 0.0,
    var longestSessionMin: Double = 0.0,
    /** Completed sessions of 50+ minutes. */
    var longSessions: Long = 0,
    /** Longest uninterrupted chain of focus, in minutes. */
    var bestChainMin: Double = 0.0,
    var earlySessions: Long = 0,
    var lateSessions: Long = 0,
    var day: LocalDate? = null,
    var daySessions: Int = 0,
    var bestDaySessions: Int = 0,
    val unknown: Unknown = Unknown(),
)

data class CatProgress(
    var level: Int = 1,
    /** XP into the current level. */
    var xp: Long = 0,
    val equipped: TreeMap<Slot, String> = TreeMap(),
    /** Show the level-10 variant look. */
    var variant: Boolean = false,
    /** Challenge statistics for this cat. */
    var stats: CatStats = CatStats(),
    /** Unlocked camo ids. */
    val camos: TreeSet<String> = TreeSet(),
    /** Equipped camo, if any. */
    var camo: String? = null,
    val unknown: Unknown = Unknown(),
)

/** The account ("player") level, separate from every cat's level. */
data class PlayerProgress(var level: Int = 1, var xp: Long = 0, val unknown: Unknown = Unknown())

data class Settings(
    var focusMin: Int = 25,
    var shortMin: Int = 5,
    var longMin: Int = 15,
    var longEvery: Int = 4,
    var autoBreaks: Boolean = true,
    /** Start the next focus session as soon as a break ends. */
    var autoFocus: Boolean = false,
    var bell: Boolean = true,
    /** Notifications when a timer ends. */
    var notifications: Boolean = true,
    /** Colour effects on mastery camos (off: bold/dim shimmer only). */
    var camoColors: Boolean = true,
    /** Force a cat size; null picks the largest that fits. */
    var artSize: dev.thaumiel.catcompanion.core.content.Size? = null,
    val unknown: Unknown = Unknown(),
) {
    // Android-only settings live among the unknown fields, so a desktop save
    // that never had them round-trips unchanged, and the desktop keeps them.

    /** Seconds you may spend in another app during focus before the session is abandoned. */
    var leaveGraceSecs: Int
        get() = unknown[LEAVE_GRACE_KEY]?.jsonPrimitive?.intOrNull?.coerceIn(LEAVE_GRACE_RANGE) ?: DEFAULT_LEAVE_GRACE_SECS
        set(v) {
            unknown[LEAVE_GRACE_KEY] = JsonPrimitive(v.coerceIn(LEAVE_GRACE_RANGE))
        }

    /** Draw the cat as solid blocks of colour instead of characters (Android only). */
    var solidCats: Boolean
        get() = unknown[CAT_STYLE_KEY]?.jsonPrimitive?.contentOrNull == "solid"
        set(v) {
            unknown[CAT_STYLE_KEY] = JsonPrimitive(if (v) "solid" else "text")
        }

    /** Silence other apps' notifications during focus, with a Do Not Disturb rule (Android only). */
    var quietFocus: Boolean
        get() = unknown[QUIET_FOCUS_KEY]?.jsonPrimitive?.booleanOrNull ?: false
        set(v) {
            unknown[QUIET_FOCUS_KEY] = JsonPrimitive(v)
        }

    companion object {
        const val QUIET_FOCUS_KEY = "android_quiet_focus"
        const val CAT_STYLE_KEY = "android_cat_style"
        const val LEAVE_GRACE_KEY = "android_leave_grace_secs"
        const val DEFAULT_LEAVE_GRACE_SECS = 10
        val LEAVE_GRACE_RANGE = 3..120
    }
}

data class Stats(
    var lifetimeFocusSecs: Double = 0.0,
    /** Focus time since the last prestige. */
    var runFocusSecs: Double = 0.0,
    var sessionsCompleted: Long = 0,
    var sessionsAbandoned: Long = 0,
    var coinsEarned: Long = 0,
    var starsEarned: Long = 0,
    var maxStreak: Int = 0,
    var longestSessionMin: Double = 0.0,
    var nightOwl: Boolean = false,
    var earlyBird: Boolean = false,
    var treatsUsed: Long = 0,
    var purchases: Long = 0,
    val unknown: Unknown = Unknown(),
)

data class Streak(var lastDay: LocalDate? = null, var days: Int = 0, var todaySessions: Int = 0, val unknown: Unknown = Unknown()) {
    /** Sessions completed on [day]: todaySessions is stale once the day rolls over. */
    fun sessionsOn(day: LocalDate): Int = if (lastDay == day) todaySessions else 0
}

data class Boosts(
    /** Armed treats: 2x XP on the next completed sessions. */
    var treats: Int = 0,
    /** Armed catnip: 2x coins on the next completed sessions. */
    var catnip: Int = 0,
    /** Streak freezes, used up automatically when a day is missed. */
    var freezes: Int = 0,
    val unknown: Unknown = Unknown(),
)

/**
 * Something that changed the save outside a focus session: a purchase, a
 * prestige, a reward. `kind` is a plain string so unknown kinds survive.
 * Kinds so far: purchase, perk, prestige, achievement, camo, found, debug_grant.
 */
data class Event(
    var at: OffsetDateTime = EPOCH,
    var kind: String = "",
    var item: String? = null,
    var cat: String? = null,
    /** Change in coins: negative when spent. */
    var coins: Long = 0,
    /** Change in Paw Stars: negative when spent. */
    var stars: Long = 0,
    /** Player XP gained. */
    var xp: Long = 0,
    /** Items it took away: what a prestige cleared. */
    val removed: MutableList<String> = mutableListOf(),
    /** Anything else worth keeping, e.g. the player level at a prestige. */
    val details: TreeMap<String, JsonElement> = TreeMap(),
    val unknown: Unknown = Unknown(),
) {
    fun item(v: String) = apply { item = v }
    fun cat(v: String) = apply { cat = v }
    fun coins(delta: Long) = apply { coins = delta }
    fun stars(delta: Long) = apply { stars = delta }
    fun xp(v: Long) = apply { xp = v }
    fun detail(key: String, value: Number) = apply { details[key] = if (value is Double || value is Float) f64(value.toDouble()) else JsonPrimitive(value.toLong()) }

    companion object {
        /** A new event of [kind], now (in local time). */
        fun now(kind: String) = Event(at = Clock.now(), kind = kind)
    }
}

/** Where "now" comes from, so tests (and the app) can pin it. */
object Clock {
    var source: () -> OffsetDateTime = { OffsetDateTime.now() }
    fun now(): OffsetDateTime = source()
}

/** Progress for content that's missing right now; kept aside, not deleted, and put back when the content returns. */
data class Dormant(
    val cats: TreeMap<String, CatProgress> = TreeMap(),
    val room: TreeMap<RoomSlot, String> = TreeMap(),
    /** Equipped accessories, by cat. */
    val equipped: TreeMap<String, TreeMap<Slot, String>> = TreeMap(),
    val unknown: Unknown = Unknown(),
) {
    val isEmpty: Boolean get() = cats.isEmpty() && room.isEmpty() && equipped.isEmpty() && unknown.isEmpty()
}

/** One focus session, completed or abandoned. Fields saves before version 3 don't have are null. */
data class SessionRecord(
    /** When the session ended, with the UTC offset where it happened. */
    var at: OffsetDateTime = EPOCH,
    /** When the focus started. */
    var startedAt: OffsetDateTime? = null,
    /** Minutes focused: the full length if completed. */
    var minutes: Double = 0.0,
    /** The length the session was set to. */
    var plannedMin: Double? = null,
    var completed: Boolean = false,
    /** It was paused at some point. */
    var paused: Boolean? = null,
    /** The uninterrupted chain this session ended, in minutes, itself included. Completed sessions only. */
    var chainMin: Double? = null,
    /** Coins and XP paid for the session itself (not achievements). */
    var coins: Long = 0,
    var xp: Long = 0,
    /** The cat that was active. */
    var cat: String = "",
    /** Boosts it used up: "treat", "catnip", and one "freeze" per missed day. */
    val boostsUsed: MutableList<String> = mutableListOf(),
    val unknown: Unknown = Unknown(),
)

data class Save(
    var version: Int = SAVE_VERSION,
    var coins: Long = 0,
    var pawStars: Long = 0,
    var prestigeCount: Int = 0,
    var player: PlayerProgress = PlayerProgress(),
    /** Owned cats and their progress. */
    val cats: TreeMap<String, CatProgress> = TreeMap(),
    /** Cats owned in an earlier run: shown as silhouettes, cheaper to rebuy. */
    val silhouettes: TreeSet<String> = TreeSet(),
    var activeCat: String = "",
    /** Items owned this run ("acc:bow", "room:lamp", "toy:yarn"); wiped on prestige. */
    val owned: TreeSet<String> = TreeSet(),
    /** Items kept forever: scenes, themes and Paw Star purchases. */
    val perm: TreeSet<String> = TreeSet(),
    val room: TreeMap<RoomSlot, String> = TreeMap(),
    var activeToy: String? = null,
    var activeScene: String = "",
    var theme: String = "terminal",
    val perks: TreeMap<String, Int> = TreeMap(),
    val achievements: TreeSet<String> = TreeSet(),
    var stats: Stats = Stats(),
    var streak: Streak = Streak(),
    var boosts: Boosts = Boosts(),
    var settings: Settings = Settings(),
    /** Every focus session, oldest first. */
    val history: MutableList<SessionRecord> = mutableListOf(),
    /** Purchases, prestiges and rewards, oldest first. */
    val events: MutableList<Event> = mutableListOf(),
    /** Progress for content that's missing right now. */
    var dormant: Dormant = Dormant(),
    /** The program version that last wrote this save, e.g. "0.1.0". */
    var appVersion: String = "",
    val unknown: Unknown = Unknown(),
) {
    /** Repair anything that refers to content that no longer exists. */
    fun sanitize(reg: Registry) {
        val migrate = version < 2
        // A save from a newer version keeps its number, so this version doesn't claim to have written that format.
        version = maxOf(version, SAVE_VERSION)
        appVersion = APP_VERSION
        setAsideMissing(reg)
        for (c in reg.cats.filter { it.starter }) cats.getOrPut(c.meta.id) { CatProgress() }
        if (!cats.containsKey(activeCat)) {
            activeCat = reg.starter()
            cats.getOrPut(activeCat) { CatProgress() }
        }
        if (reg.scene(activeScene) == null) activeScene = reg.defaultScene()
        if (theme != "auto" && reg.theme(theme) == null) theme = "terminal"
        if (activeToy?.let { reg.toy(it) == null } == true) activeToy = null
        for (p in cats.values) {
            p.level = maxOf(p.level, 1)
            // Unlocked camos stay even if their content is missing: they were earned. Only one that can be shown is worn.
            if (p.camo?.let { !p.camos.contains(it) || reg.camo(it) == null } == true) p.camo = null
        }
        if (migrate) migrateV1()
        player.level = player.level.coerceIn(1, PLAYER_MAX_LEVEL)
    }

    /** Move progress for content that's missing into dormant, and bring back what's there again. */
    private fun setAsideMissing(reg: Registry) {
        val d = dormant
        // Back first, so a returning cat brings its progress. Only into an empty place.
        for (id in d.cats.keys.filter { reg.cat(it) != null && !cats.containsKey(it) }) cats[id] = d.cats.remove(id)!!
        for (id in cats.keys.filter { reg.cat(it) == null }) d.cats[id] = cats.remove(id)!!

        for (slot in d.room.entries.filter { (s, id) -> reg.roomItem(id) != null && !room.containsKey(s) }.map { it.key }) room[slot] = d.room.remove(slot)!!
        for (slot in room.entries.filter { reg.roomItem(it.value) == null }.map { it.key }) d.room[slot] = room.remove(slot)!!

        for ((cat, p) in cats) {
            d.equipped[cat]?.let { slots ->
                val it = slots.entries.iterator()
                while (it.hasNext()) {
                    val (slot, id) = it.next()
                    if (reg.accessory(id) == null || p.equipped.containsKey(slot)) continue
                    p.equipped[slot] = id
                    it.remove()
                }
            }
            for (slot in p.equipped.entries.filter { reg.accessory(it.value) == null }.map { it.key }) {
                d.equipped.getOrPut(cat) { TreeMap() }[slot] = p.equipped.remove(slot)!!
            }
        }
        d.equipped.entries.removeIf { it.value.isEmpty() }
    }

    /** Record a purchase, prestige or reward. */
    fun log(event: Event) {
        events += event
    }

    /** Version 1 had no player level and no per-cat statistics: derive them. */
    private fun migrateV1() {
        if (player == PlayerProgress()) {
            val xp = (stats.lifetimeFocusSecs / 60.0 * XP_PER_MIN).toLong()
            addPlayerXp(player, xp)
        }
        for ((id, st) in catStatsFromHistory()) cats[id]?.stats = st
    }

    /** Each cat's challenge statistics, rebuilt from the session history. */
    fun catStatsFromHistory(): TreeMap<String, CatStats> {
        val out = TreeMap<String, CatStats>()
        for (rec in history) {
            val st = out.getOrPut(rec.cat) { CatStats() }
            recordCatSession(st, rec.minutes, rec.completed, rec.at)
            rec.chainMin?.let { st.bestChainMin = maxOf(st.bestChainMin, it) }
        }
        return out
    }

    fun owns(key: String): Boolean = owned.contains(key) || perm.contains(key)

    fun perk(id: String): Int = perks[id] ?: 0

    fun active(): CatProgress = cats[activeCat] ?: error("sanitized: active cat is owned")

    fun activeMut(): CatProgress = cats.getOrPut(activeCat) { CatProgress() }

    fun pushHistory(rec: SessionRecord) {
        history += rec
    }

    /** Fill in what only the timer knows about the session just recorded. */
    fun noteLastSession(startedAt: OffsetDateTime?, plannedMin: Double, paused: Boolean) {
        history.lastOrNull()?.let {
            it.startedAt = startedAt
            it.plannedMin = plannedMin
            it.paused = paused
        }
    }

    /** A deep copy (through JSON, which keeps everything). */
    fun deepCopy(): Save = SaveJson.decode(SaveJson.encode(this))

    companion object {
        /** The program version written to app_version: the app sets its versionName here. */
        var APP_VERSION: String = "0.1.0"

        fun new(reg: Registry): Save = Save().also { it.sanitize(reg) }
    }
}
