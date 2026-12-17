package dev.thaumiel.catcompanion.core.game

import dev.thaumiel.catcompanion.core.Rng
import dev.thaumiel.catcompanion.core.content.CamoCategory
import dev.thaumiel.catcompanion.core.content.Currency
import dev.thaumiel.catcompanion.core.content.Meta
import dev.thaumiel.catcompanion.core.content.Pose
import dev.thaumiel.catcompanion.core.content.Registry
import dev.thaumiel.catcompanion.core.content.Size
import dev.thaumiel.catcompanion.core.content.Slot
import dev.thaumiel.catcompanion.core.economy.Consumable
import dev.thaumiel.catcompanion.core.economy.Kind
import dev.thaumiel.catcompanion.core.economy.PRESTIGE_LEVEL
import dev.thaumiel.catcompanion.core.economy.Reward
import dev.thaumiel.catcompanion.core.economy.TAIL_LEVEL
import dev.thaumiel.catcompanion.core.economy.VARIANT_LEVEL
import dev.thaumiel.catcompanion.core.economy.abandonFocus
import dev.thaumiel.catcompanion.core.economy.buy
import dev.thaumiel.catcompanion.core.economy.buyConsumable
import dev.thaumiel.catcompanion.core.economy.buyPerk
import dev.thaumiel.catcompanion.core.economy.checkAchievements
import dev.thaumiel.catcompanion.core.economy.checkCamos
import dev.thaumiel.catcompanion.core.economy.completeFocus
import dev.thaumiel.catcompanion.core.economy.equipCamo
import dev.thaumiel.catcompanion.core.economy.isOwned
import dev.thaumiel.catcompanion.core.economy.ladder
import dev.thaumiel.catcompanion.core.economy.pendingStars
import dev.thaumiel.catcompanion.core.economy.playerLevel
import dev.thaumiel.catcompanion.core.economy.prestige
import dev.thaumiel.catcompanion.core.economy.prestigeTitle
import dev.thaumiel.catcompanion.core.economy.roman
import dev.thaumiel.catcompanion.core.economy.setAccessory
import dev.thaumiel.catcompanion.core.economy.toggleEquip
import dev.thaumiel.catcompanion.core.persist.Save
import dev.thaumiel.catcompanion.core.persist.Settings
import dev.thaumiel.catcompanion.core.persist.formatTime
import dev.thaumiel.catcompanion.core.persist.parseTime
import dev.thaumiel.catcompanion.core.render.AnimCtx
import dev.thaumiel.catcompanion.core.render.Animator
import dev.thaumiel.catcompanion.core.render.ParticleSystem
import dev.thaumiel.catcompanion.core.render.RompKind
import dev.thaumiel.catcompanion.core.timer.Chain
import dev.thaumiel.catcompanion.core.timer.FOCUS_MIN_RANGE
import dev.thaumiel.catcompanion.core.timer.Phase
import dev.thaumiel.catcompanion.core.timer.Timer
import dev.thaumiel.catcompanion.core.timer.TimerConfig
import dev.thaumiel.catcompanion.core.timer.TimerEvent
import dev.thaumiel.catcompanion.core.timer.extendChain
import dev.thaumiel.catcompanion.core.timer.secs
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.time.OffsetDateTime
import kotlin.math.roundToLong

/*
 * The game's state and rules, as src/app.rs has them, minus the keyboard:
 * the Android UI calls these methods from buttons. Times are
 * SystemClock.elapsedRealtimeNanos() values; [wall] gives the local time.
 * Everything here runs on the main thread.
 */

enum class Screen(val title: String) { Home("Home"), Collection("Collection"), Shop("Shop"), Achievements("Achievements"), Settings("Settings"), Prestige("Prestige") }

enum class ShopTab(val title: String) { Cats("Cats"), Accessories("Accessories"), Room("Room"), Toys("Toys"), Scenes("Scenes"), Themes("Themes"), Treats("Treats") }

enum class Confirm { Abandon, Prestige }

sealed class Popup {
    data class Info(val title: String, val lines: List<String>, val confetti: Boolean = false) : Popup()
    data class Ask(val title: String, val lines: List<String>, val action: Confirm) : Popup()
}

/** One row of a shop-like list. */
sealed class Entry {
    data class Item(val kind: Kind, val id: String) : Entry()
    data class Treat(val c: Consumable) : Entry()
    data class Perk(val id: String) : Entry()
}

/** Something worth a system notification; the app drains these. */
data class Notice(val kind: Kind, val title: String, val text: String) {
    enum class Kind { FocusDone, BreakOver, Mastery, Abandoned, Overtime }
}

/** What leaving the app during focus did. */
sealed class Leave {
    /** Not focusing, or already counting down. */
    data object Ignored : Leave()

    /** The screen went off: allowed, the timer keeps running. */
    data object Locked : Leave()

    /** Switched app: come back before [deadline] or the session is abandoned. */
    data class Grace(val deadline: Long) : Leave()
}

/** Rows of the Settings screen, in display order. */
enum class Setting(val label: String) {
    FocusMin("Focus length"), ShortMin("Short break"), LongMin("Long break"), LongEvery("Long break every"),
    AutoBreaks("Auto-start breaks"), AutoFocus("Auto-start focus"), Bell("Vibrate when done"),
    Notifications("Notifications"), LeaveGrace("Grace after leaving"), QuietFocus("Silence other apps"),
    CamoColors("Cat colours"),
    CatStyle("Cat style"),
    ArtSize("Cat size"), Theme("Theme"),
}

const val NANOS = 1_000_000_000L

/** 135.0 -> "2h 15m". */
fun hm(minutes: Double): String {
    val m = minutes.roundToLong()
    return if (m >= 60) "${m / 60}h ${"%02d".format(m % 60)}m" else "${m}m"
}

fun timerConfig(s: Settings, focusMin: Int) = TimerConfig(
    shortMin = s.shortMin.toDouble(), longMin = s.longMin.toDouble(), longEvery = s.longEvery,
    autoBreaks = s.autoBreaks, autoFocus = s.autoFocus, focusMin = focusMin.toDouble(),
)

class Game(
    val reg: Registry,
    val save: Save,
    private val wall: () -> OffsetDateTime = { OffsetDateTime.now() },
    seed: Long = System.nanoTime(),
) {
    val rng = Rng(seed)
    var timer = Timer(timerConfig(save.settings, save.settings.focusMin))
        private set
    var nextFocusMin: Int = save.settings.focusMin.coerceIn(FOCUS_MIN_RANGE)
        private set
    var chain: Chain? = null
        private set
    private var focusStarted: OffsetDateTime? = null
    val anim = Animator(Rng(rng.nextU64()))
    val particles = ParticleSystem()

    /** Seconds, for animation: elapsed realtime of the last tick. */
    var t: Double = 0.0
        private set
    private var lastTick: Long? = null

    val popups = ArrayDeque<Popup>()
    var toast: Pair<String, Double>? = null
        private set
    val notices = mutableListOf<Notice>()

    /** Leave detection: when the grace period started and when it runs out. */
    var graceStarted: Long? = null
        private set
    var graceDeadline: Long? = null
        private set

    /** Something changed that should be written to disk. */
    var dirty = false

    init {
        val (unlocked, _) = checkCamos(save, reg)
        if (unlocked.isNotEmpty()) {
            popups += Popup.Info(
                "Camos unlocked",
                listOf("Your cats have already earned:", "") + unlocked.map { "${it.camoName} on ${it.catName} (+${it.xp} player XP)" },
                confetti = true,
            )
            dirty = true
        }
        if (reg.errors.isNotEmpty()) toast = "${reg.errors.size} content problem(s): see Settings" to 6.0
    }

    // ----- Time -----

    fun tick(now: Long) {
        val dt = lastTick?.let { (now - it).coerceAtLeast(0) / NANOS.toDouble() } ?: 0.0
        lastTick = now
        t = now / NANOS.toDouble()
        timer.config = timerConfig(save.settings, nextFocusMin)
        graceDeadline?.let { deadline ->
            if (now >= deadline) {
                // Past its length the session was earned: leaving ends it, with full credit.
                if (!finishFocus(deadline)) {
                    // The session may have finished before the grace period ran out.
                    runTimer(deadline)
                    if (timer.focusing) abandonForLeaving(deadline) else clearGrace()
                }
            }
        }
        runTimer(now)
        if (!timer.focusing) clearGrace()
        if (timer.phase != Phase.Focus) focusStarted = null else if (focusStarted == null) focusStarted = wall()
        anim.update(t, animCtx())
        reg.scene(save.activeScene)?.let { particles.update(it, dt.toFloat(), rng) }
        if (toast?.let { t > it.second } == true) toast = null
    }

    /** Tick the timer until it has caught up (several phases may have ended while asleep). */
    private fun runTimer(now: Long) {
        repeat(16) {
            when (val e = timer.tick(now) ?: return) {
                is TimerEvent.FocusComplete -> focusComplete(e, now)
                TimerEvent.OvertimeStarted -> overtimeNotice(now)
                is TimerEvent.OvertimeMinute -> overtimeNotice(now)
                is TimerEvent.BreakComplete -> {
                    if (e.autoFocus) {
                        focusStarted = wallAt(now, timer.lastEndedAt)
                        notices += Notice(Notice.Kind.BreakOver, "Back to focus", "Break's over: $nextFocusMin-minute focus started")
                        notify("Break's over: $nextFocusMin-minute focus started")
                    } else {
                        notices += Notice(Notice.Kind.BreakOver, "Break's over", "Tap Start to begin the next session.")
                        notify("Break's over. Tap Start for the next session.")
                    }
                    dirty = true
                }
            }
        }
    }

    private fun focusComplete(e: TimerEvent.FocusComplete, now: Long) {
        val (c, len) = extendChain(chain, save.activeCat, e.minutes, e.paused, e.onTime)
        chain = c
        onFocusComplete(e.minutes, e.planned, len, e.paused, wallAt(now, timer.lastEndedAt))
    }

    /** The session ran past its length: buzz (once now, then each minute) until it is finished. */
    private fun overtimeNotice(now: Long) {
        val over = secs(timer.overtimeAt(now)) / 60.0
        val text = if (over < 1.0) "Still focusing: tap Finish to collect." else "Still focusing, ${hm(over)} over: tap Finish to collect."
        notices += Notice(Notice.Kind.Overtime, "Time's up", text)
        notify("Time's up! $text")
        dirty = true
    }

    private fun wallAt(now: Long, at: Long): OffsetDateTime = wall().minusNanos((now - at).coerceAtLeast(0))

    /**
     * Whether other apps' notifications should be silenced now: the setting is
     * on and a focus session is running with the user still with us (in the
     * app or with the phone locked). Off while paused, and off during the
     * grace countdown after leaving, so the "come back" warning gets through.
     */
    val quietWanted: Boolean get() = save.settings.quietFocus && timer.focusing && timer.running && graceDeadline == null

    /**
     * Elapsed-realtime nanos at which the timer next needs a tick, if it is
     * running: the phase's end, or in overtime the next minute's buzz.
     */
    fun phaseEndsAt(now: Long): Long? = timer.untilNextEvent(now)?.let { now + it }

    fun animCtx(): AnimCtx {
        val toy = save.activeToy?.let { reg.toy(it) }
        return AnimCtx(
            onBreak = timer.phase.isBreak,
            focusing = timer.focusing && timer.running,
            focusPaused = timer.focusing && !timer.running,
            tailUnlocked = save.active().level >= TAIL_LEVEL,
            toyPlay = toy?.play == true,
            romp = toy?.let { RompKind.of(it) },
            napSpot = save.room.values.any { id -> reg.roomItem(id)?.napSpot == true },
        )
    }

    fun pose(): Pose = anim.displayPose(t)

    fun notify(msg: String) {
        toast = msg to t + 4.0
    }

    // ----- Timer controls -----

    fun toggleTimer(now: Long) {
        when {
            timer.phase == Phase.Idle -> timer.startFocus(now, nextFocusMin.toDouble())
            timer.phase == Phase.Focus && timer.running -> {
                timer.pause(now)
                if (chain != null) {
                    chain = null
                    notify("Paused: your uninterrupted chain has ended")
                }
            }
            timer.running -> timer.pause(now)
            else -> timer.resume(now)
        }
        if (timer.phase == Phase.Focus && focusStarted == null) focusStarted = wall()
        dirty = true
    }

    fun adjustFocus(step: Int) {
        val n = nextFocusMin
        nextFocusMin = if (step > 0) minOf(n + 5, FOCUS_MIN_RANGE.last) else if (n > 5) n - 5 else n
    }

    fun setFocusMinutes(m: Int) {
        nextFocusMin = m.coerceIn(FOCUS_MIN_RANGE)
    }

    /** [now] defaults to the last tick, which the animation keeps within a frame. */
    fun askAbandon(now: Long? = null) {
        // Past its length there's nothing to lose: no need to ask.
        if (timer.overtime) finishFocus(now ?: lastTick ?: 0)
        else if (timer.focusing) popups += Popup.Ask("Abandon session?", listOf("You'll get half XP and no coins.", "Your chain ends."), Confirm.Abandon)
    }

    fun skipBreak(now: Long) {
        if (timer.skipBreak(now)) {
            notify("Break skipped")
            dirty = true
        }
    }

    private fun abandonSession(at: Long): Pair<Double, Reward>? {
        val planned = secs(timer.target) / 60.0
        val paused = timer.pausedInFocus
        val m = timer.abandon(at) ?: return null
        chain = null
        clearGrace()
        val r = abandonFocus(save, reg, m, wallAt(lastTick ?: at, at))
        save.noteLastSession(focusStarted, planned, paused)
        focusStarted = null
        dirty = true
        return m to r
    }

    /**
     * End a session that has run past its length, crediting the overtime too
     * (up to the cap). False if it hasn't reached its length. Not ticked
     * first: that could buzz for the minute being finished.
     */
    fun finishFocus(now: Long): Boolean {
        val e = timer.finish(now) ?: return false
        clearGrace()
        focusComplete(e, now)
        // Catch up on the break, which may have begun at the cap long ago.
        runTimer(now)
        return true
    }

    fun abandon(now: Long) {
        // It may have reached its length since the last tick (or while being asked).
        if (finishFocus(now)) return
        val (m, r) = abandonSession(now) ?: return
        val summary = "Session abandoned after ${m.roundToLong()} min: +${r.xp} XP, no coins"
        anim.react(t, "...", Pose.Sit)
        val extra = unlockLines(r)
        if (extra.isEmpty()) notify(summary) else popups += Popup.Info("Session abandoned", listOf(summary) + extra, confettiFor(r))
    }

    private fun abandonForLeaving(at: Long) {
        val secs = save.settings.leaveGraceSecs
        val (m, r) = abandonSession(at) ?: return
        val name = reg.catName(save.activeCat)
        notices += Notice(Notice.Kind.Abandoned, "Session abandoned", "You were away for more than $secs seconds. $name waited, then wandered off.")
        popups += Popup.Info(
            "Session abandoned",
            listOf("You left the app for more than $secs seconds.", "Locking the screen is fine; switching apps isn't.", "", "${m.roundToLong()} min focused: +${r.xp} XP, no coins") + unlockLines(r),
            confettiFor(r),
        )
    }

    // ----- Leave detection (Android) -----

    /** The app went to the background. [screenOn] false means the phone was locked. */
    fun onBackground(now: Long, screenOn: Boolean): Leave {
        if (!(timer.focusing && timer.running) || graceDeadline != null) return Leave.Ignored
        if (!screenOn) return Leave.Locked
        return startGrace(now)
    }

    /** The phone was unlocked while the app was in the background (straight into another app). */
    fun onUnlockedElsewhere(now: Long): Leave =
        if (!(timer.focusing && timer.running) || graceDeadline != null) Leave.Ignored else startGrace(now)

    private fun startGrace(now: Long): Leave.Grace {
        val deadline = now + save.settings.leaveGraceSecs * NANOS
        graceStarted = now
        graceDeadline = deadline
        dirty = true
        return Leave.Grace(deadline)
    }

    /** The app came back to the foreground. True if it was in time to save the session. */
    fun onForeground(now: Long): Boolean {
        val deadline = graceDeadline ?: return false
        if (now >= deadline) {
            tick(now)
            return false
        }
        val quick = graceStarted?.let { now - it < 2 * NANOS } == true
        clearGrace()
        if (!quick) anim.react(now / NANOS.toDouble(), "You're back!", Pose.Tail)
        dirty = true
        return true
    }

    private fun clearGrace() {
        if (graceDeadline != null) dirty = true
        graceStarted = null
        graceDeadline = null
    }

    // ----- Results -----

    private fun confettiFor(r: Reward) = r.newLevels.isNotEmpty() || r.playerLevels.isNotEmpty() || r.tierUp != null || r.camos.isNotEmpty()

    private fun onFocusComplete(minutes: Double, planned: Double, chainMin: Double, paused: Boolean, at: OffsetDateTime) {
        val r = completeFocus(save, reg, minutes, chainMin, at, rng)
        save.noteLastSession(focusStarted, planned, paused)
        focusStarted = null
        val next = "${(secs(timer.target) / 60.0).roundToLong()} min ${if (timer.phase == Phase.LongBreak) "long break" else "break"}"
        val started = if (timer.running) "started" else "ready: tap Start"
        notices += Notice(Notice.Kind.FocusDone, "Focus complete", "+${r.coins} coins, +${r.xp} XP for ${r.catName}. $next $started.")
        val over = (minutes - planned).roundToLong()
        val lines = mutableListOf(
            "${r.minutes.roundToLong()} min of focus with ${r.catName}" + if (over > 0) " ($over overtime)" else "", "",
            "+${r.coins} coins",
            "+${r.xp} cat XP     ${r.catName} Lv ${r.catLevel}",
            "+${r.xp} player XP  Player Lv ${r.playerLevel}",
        )
        if (r.chainMin > r.minutes + 1e-6) lines += "Uninterrupted chain: ${hm(r.chainMin)}"
        if (r.streakMult > 1.0) lines += "Session streak x${"%.1f".format(java.util.Locale.ROOT, r.streakMult)} today"
        if (r.dailyBonus > 0) lines += "Day ${r.streakDays} streak bonus: +${r.dailyBonus} coins"
        when (r.freezesUsed) {
            0 -> {}
            1 -> lines += "A Streak Freeze covered the day you missed!"
            else -> lines += "${r.freezesUsed} Streak Freezes covered the days you missed!"
        }
        if (r.catnipUsed) lines += "Catnip doubled your coins"
        if (r.treatUsed) lines += "A treat doubled your XP"
        if (r.foundTreat) lines += "Your cat found a Tuna Treat!"
        lines += unlockLines(r)
        val confetti = confettiFor(r)
        popups += Popup.Info(if (confetti) "Level up!" else "Session complete", lines, confetti)
        anim.react(t, "Purr!", Pose.Tail)
        dirty = true
    }

    private fun unlockLines(r: Reward): List<String> {
        val lines = mutableListOf<String>()
        r.newLevels.lastOrNull()?.let { lvl ->
            lines += ""
            lines += "LEVEL UP! ${r.catName} is now level $lvl"
            r.unlocks.forEach { lines += "  * $it" }
        }
        r.playerLevels.lastOrNull()?.let { lines += "PLAYER LEVEL UP! You are now level $it" }
        if (r.camos.isNotEmpty()) {
            lines += ""
            r.camos.forEach { lines += "Camo unlocked: ${it.camoName} (${it.category.title}) on ${it.catName} +${it.xp} player XP" }
            lines += "Equip camos in Collection"
        }
        r.camos.filter { it.category == CamoCategory.Mastery }.forEach {
            notices += Notice(Notice.Kind.Mastery, "Mastery camo unlocked!", "${it.catName} earned ${it.camoName}")
        }
        r.tierUp?.let { lines += "Shop Tier ${roman(it)} unlocked!" }
        r.achievements.forEach { (name, reward) -> lines += "Achievement: $name (+$reward coins)" }
        if (PRESTIGE_LEVEL in r.playerLevels) lines += "Max player level: prestige is available!"
        return lines
    }

    // ----- Play -----

    fun playWithCat() {
        val ctx = animCtx()
        if (anim.startRomp(t, ctx)) return
        val name = reg.catName(save.activeCat)
        val toy = save.activeToy?.let { reg.toy(it) }
        notify(
            when {
                ctx.onBreak -> "$name is napping. Let them rest!"
                toy == null -> "No toy out: buy one in the Shop, then equip it"
                else -> "$name isn't interested in the ${toy.meta.name}. Try a toy that moves"
            },
        )
    }

    /** Petting the cat on Home: a little reaction. */
    fun pet() {
        if (timer.phase.isBreak) {
            notify("${reg.catName(save.activeCat)} is napping. Let them rest!")
            return
        }
        val lines = listOf("Purr!", "Mrrp?", "*headbutt*", "Meow!", "*slow blink*")
        val pose = if (timer.focusing && timer.running) Pose.Run else if (rng.chance(0.5f)) Pose.Blink else Pose.Tail
        anim.react(t, lines[rng.index(lines.size)], pose, 1.8)
    }

    // ----- Cats, shop, collection -----

    fun setActiveCat(id: String) {
        if (!save.cats.containsKey(id)) return
        if (save.activeCat != id) chain = null
        save.activeCat = id
        notify("${reg.catName(id)} (Lv ${save.active().level}) is now your companion and earns the XP")
        dirty = true
    }

    fun ownedCats(): List<String> = collectionCats().filter { it.second }.map { it.first }

    fun cycleCat(step: Int) {
        val cats = ownedCats()
        if (cats.size < 2) {
            notify("Buy more cats in the shop to switch between them")
            return
        }
        val i = cats.indexOf(save.activeCat).coerceAtLeast(0)
        setActiveCat(cats[Math.floorMod(i + step, cats.size)])
    }

    /** Owned cats first, then silhouettes from earlier runs. */
    fun collectionCats(): List<Pair<String, Boolean>> =
        reg.cats.filter { save.cats.containsKey(it.meta.id) }.map { it.meta.id to true } +
            reg.cats.filter { !save.cats.containsKey(it.meta.id) && it.meta.id in save.silhouettes }.map { it.meta.id to false }

    fun ownedForSlot(slot: Slot): List<String> =
        reg.accessories.filter { it.slot == slot && !it.meta.hidden && isOwned(save, reg, Kind.Accessory, it.meta.id) }.map { it.meta.id }

    fun shopEntries(tab: ShopTab): List<Entry> = when (tab) {
        ShopTab.Cats -> items(Kind.Cat, reg.cats.map { it.meta })
        ShopTab.Accessories -> items(Kind.Accessory, reg.accessories.map { it.meta })
        ShopTab.Room -> items(Kind.Room, reg.room.map { it.meta })
        ShopTab.Toys -> items(Kind.Toy, reg.toys.map { it.meta })
        ShopTab.Scenes -> items(Kind.Scene, reg.scenes.map { it.meta })
        ShopTab.Themes -> items(Kind.Theme, reg.themes.map { it.meta })
        ShopTab.Treats -> Consumable.entries.map { Entry.Treat(it) }
    }

    fun starEntries(): List<Entry> {
        val stars = { m: Meta -> m.currency == Currency.Stars }
        return reg.perks.map { Entry.Perk(it.id) } +
            items(Kind.Cat, reg.cats.map { it.meta }, stars) +
            items(Kind.Scene, reg.scenes.map { it.meta }, stars) +
            items(Kind.Theme, reg.themes.map { it.meta }, stars)
    }

    private fun items(kind: Kind, metas: List<Meta>, keep: (Meta) -> Boolean = { true }) =
        metas.filter { !it.hidden && keep(it) }.map { Entry.Item(kind, it.id) }

    /** Buy, equip or unequip an item; buy a treat or a perk. */
    fun activate(entry: Entry) {
        val catBefore = save.activeCat
        val result = when (entry) {
            is Entry.Item -> if (isOwned(save, reg, entry.kind, entry.id)) toggleEquip(save, reg, entry.kind, entry.id) else buy(save, reg, entry.kind, entry.id)
            is Entry.Treat -> buyConsumable(save, entry.c)
            is Entry.Perk -> buyPerk(save, reg, entry.id)
        }
        result.fold(
            onSuccess = { msg ->
                if (save.activeCat != catBefore) chain = null
                var m = msg
                checkAchievements(save, reg).forEach { (name, reward) -> m += " · Achievement: $name (+$reward)" }
                notify(m)
                dirty = true
            },
            onFailure = { notify(it.message ?: "That didn't work") },
        )
    }

    fun toggleVariant(cat: String) {
        val p = save.cats[cat] ?: return
        if (p.level >= VARIANT_LEVEL) {
            p.variant = !p.variant
            dirty = true
        } else notify("The variant look unlocks at level $VARIANT_LEVEL")
    }

    fun setCatAccessory(cat: String, slot: Slot, acc: String?) {
        setAccessory(save, reg, cat, slot, acc).fold({ dirty = true }, { notify(it.message ?: "") })
    }

    fun setCamo(cat: String, camo: String?) {
        equipCamo(save, reg, cat, camo).fold({ notify(it); dirty = true }, { notify(it.message ?: "") })
    }

    // ----- Prestige -----

    fun askPrestige() {
        val level = playerLevel(save)
        if (level < PRESTIGE_LEVEL) {
            notify("Prestige unlocks at player level $PRESTIGE_LEVEL (you have $level)")
            return
        }
        popups += Popup.Ask(
            "Prestige?",
            listOf(
                "You will earn ${pendingStars(save)} Paw Stars.",
                "Your player level, coins, room items, toys and accessories reset.",
                "Every cat keeps its level, camos and challenge progress.",
                "Scenes, themes, achievements and Paw Star items are kept.",
            ),
            Confirm.Prestige,
        )
    }

    private fun doPrestige() {
        prestige(save, reg).fold(
            onSuccess = { stars ->
                val got = checkAchievements(save, reg)
                val p = save.prestigeCount
                val lines = mutableListOf("You earned $stars Paw Stars.", "New title: ${prestigeTitle(p)}", "", "Spend Paw Stars on permanent perks, legendary cats", "and scenes on the Prestige screen.")
                got.forEach { (name, reward) -> lines += "Achievement: $name (+$reward coins)" }
                ladder(reg).filter { it.first == p }.forEach { lines += ""; lines += "Unlocked: ${it.second}" }
                popups += Popup.Info("Prestige $p!", lines, confetti = true)
                dirty = true
            },
            onFailure = { notify(it.message ?: "") },
        )
    }

    /** Answer the popup at the front of the queue. */
    fun answer(yes: Boolean, now: Long) {
        val p = popups.removeFirstOrNull() ?: return
        dirty = true
        if (p is Popup.Ask && yes) when (p.action) {
            Confirm.Abandon -> abandon(now)
            Confirm.Prestige -> doPrestige()
        }
    }

    // ----- Settings -----

    fun themeChoices(): List<String> = listOf("auto") + reg.themes.filter { isOwned(save, reg, Kind.Theme, it.meta.id) }.map { it.meta.id }

    fun settingValue(s: Setting): String {
        val st = save.settings
        fun onOff(b: Boolean) = if (b) "on" else "off"
        return when (s) {
            Setting.FocusMin -> "${st.focusMin} min"
            Setting.ShortMin -> "${st.shortMin} min"
            Setting.LongMin -> "${st.longMin} min"
            Setting.LongEvery -> "${st.longEvery} sessions"
            Setting.AutoBreaks -> onOff(st.autoBreaks)
            Setting.AutoFocus -> onOff(st.autoFocus)
            Setting.Bell -> onOff(st.bell)
            Setting.Notifications -> onOff(st.notifications)
            Setting.LeaveGrace -> "${st.leaveGraceSecs} s"
            Setting.QuietFocus -> onOff(st.quietFocus)
            Setting.CamoColors -> onOff(st.camoColors)
            Setting.CatStyle -> if (st.solidCats) "solid" else "text"
            Setting.ArtSize -> st.artSize?.key ?: "auto"
            Setting.Theme -> if (save.theme == "auto") "auto" else reg.theme(save.theme)?.meta?.name ?: save.theme
        }
    }

    fun adjust(s: Setting, step: Int) {
        val st = save.settings
        fun bump(v: Int, by: Int, lo: Int, hi: Int) = (v + by).coerceIn(lo, hi)
        when (s) {
            Setting.FocusMin -> {
                st.focusMin = bump(st.focusMin, step * 5, 5, FOCUS_MIN_RANGE.last)
                if (timer.phase == Phase.Idle) nextFocusMin = st.focusMin
            }
            Setting.ShortMin -> st.shortMin = bump(st.shortMin, step, 1, 30)
            Setting.LongMin -> st.longMin = bump(st.longMin, step * 5, 5, 60)
            Setting.LongEvery -> st.longEvery = bump(st.longEvery, step, 2, 8)
            Setting.AutoBreaks -> st.autoBreaks = !st.autoBreaks
            Setting.AutoFocus -> st.autoFocus = !st.autoFocus
            Setting.Bell -> st.bell = !st.bell
            Setting.Notifications -> st.notifications = !st.notifications
            Setting.LeaveGrace -> {
                val i = GRACE_STEPS.indexOfFirst { it >= st.leaveGraceSecs }.let { if (it < 0) GRACE_STEPS.lastIndex else it }
                st.leaveGraceSecs = GRACE_STEPS[(i + step).coerceIn(0, GRACE_STEPS.lastIndex)]
            }
            Setting.QuietFocus -> st.quietFocus = !st.quietFocus
            Setting.CamoColors -> st.camoColors = !st.camoColors
            Setting.CatStyle -> st.solidCats = !st.solidCats
            Setting.ArtSize -> st.artSize = cycle(listOf(null, Size.Small, Size.Medium, Size.Large), st.artSize, step)
            Setting.Theme -> save.theme = cycle(themeChoices(), save.theme, step)
        }
        timer.config = timerConfig(st, nextFocusMin)
        dirty = true
    }

    // ----- Surviving process death -----

    /** Runtime state that isn't in save.json: the timer, the chain, the leave countdown. */
    fun state(): JsonObject = buildJsonObject {
        put("timer", timer.snapshot())
        put("next_focus_min", nextFocusMin)
        chain?.let { put("chain_cat", it.cat); put("chain_min", it.minutes) }
        focusStarted?.let { put("focus_started", formatTime(it)) }
        graceStarted?.let { put("grace_started", it) }
        graceDeadline?.let { put("grace_deadline", it) }
        // Results not yet seen (the app may be killed before they are shown).
        val unseen = popups.filterIsInstance<Popup.Info>()
        if (unseen.isNotEmpty()) {
            put(
                "popups",
                JsonArray(
                    unseen.map { pop ->
                        buildJsonObject {
                            put("title", pop.title)
                            put("lines", JsonArray(pop.lines.map(::JsonPrimitive)))
                            put("confetti", pop.confetti)
                        }
                    },
                ),
            )
        }
    }

    /** Restore [state]; [shift] is added to stored instants (non-zero after a reboot). */
    fun restore(json: JsonObject, shift: Long) {
        json["timer"]?.jsonObject?.let { timer = Timer.restore(it, timerConfig(save.settings, nextFocusMin), shift) }
        fun p(k: String) = json[k]?.jsonPrimitive
        p("next_focus_min")?.intOrNull?.let { nextFocusMin = it.coerceIn(FOCUS_MIN_RANGE) }
        timer.config = timerConfig(save.settings, nextFocusMin)
        val cc = p("chain_cat")?.contentOrNull
        val cm = p("chain_min")?.doubleOrNull
        chain = if (cc != null && cm != null) Chain(cc, cm) else null
        focusStarted = p("focus_started")?.contentOrNull?.let { parseTime(it) }
        graceStarted = p("grace_started")?.longOrNull?.plus(shift)
        graceDeadline = p("grace_deadline")?.longOrNull?.plus(shift)
        (json["popups"] as? JsonArray)?.forEach { e ->
            val o = e as? JsonObject ?: return@forEach
            val title = o["title"]?.jsonPrimitive?.contentOrNull ?: return@forEach
            val lines = (o["lines"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
            val confetti = o["confetti"]?.jsonPrimitive?.booleanOrNull ?: false
            popups += Popup.Info(title, lines, confetti)
        }
    }

    /** Debug builds: run time 60x faster. */
    fun setFast(on: Boolean) {
        timer.scale = if (on) 60.0 else 1.0
    }

    companion object {
        /** Choices for the leave grace period, in seconds (Settings.LEAVE_GRACE_RANGE). */
        val GRACE_STEPS = listOf(3, 5, 10, 15, 20, 30, 45, 60, 90, 120)

        fun <T> cycle(opts: List<T>, current: T, step: Int): T {
            val i = opts.indexOf(current).coerceAtLeast(0)
            return opts[Math.floorMod(i + step, opts.size)]
        }
    }
}
