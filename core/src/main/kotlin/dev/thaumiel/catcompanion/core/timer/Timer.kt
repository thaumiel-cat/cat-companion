package dev.thaumiel.catcompanion.core.timer

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/*
 * Pomodoro state machine, ported from src/timer.rs.
 *
 * Driven entirely by timestamps passed in, so it never drifts and is easy to
 * test. A timestamp ("instant") is a Long of nanoseconds on a monotonic clock
 * that keeps counting in deep sleep: on Android, SystemClock.elapsedRealtimeNanos().
 * Durations are Longs of nanoseconds too.
 */

enum class Phase(val label: String) {
    Idle("READY"),
    Focus("FOCUS"),
    ShortBreak("SHORT BREAK"),
    LongBreak("LONG BREAK");

    val isBreak: Boolean get() = this == ShortBreak || this == LongBreak
}

data class TimerConfig(
    val shortMin: Double = 5.0,
    val longMin: Double = 15.0,
    val longEvery: Int = 4,
    val autoBreaks: Boolean = true,
    /** Start the next focus session as soon as a break ends. */
    val autoFocus: Boolean = false,
    /** Length of an automatically started focus session. */
    val focusMin: Double = 25.0,
)

/** Allowed focus lengths in minutes, wherever they're set. */
val FOCUS_MIN_RANGE: IntRange = 1..240

/** How late the next focus may start after its break is due to end, and still count as uninterrupted. */
const val CHAIN_GRACE_MIN: Double = 2.0

/**
 * How far past its length a focus session may run, as a multiple of the
 * length: a missed 25 minute session stops itself at 50 minutes.
 */
const val OVERTIME_CAP: Double = 2.0

sealed class TimerEvent {
    /**
     * [minutes] focused, overtime included; [planned] the session's set length.
     * [paused]: the session was paused at some point. [onTime]: it started
     * within its break (plus grace) of the previous focus ending.
     */
    data class FocusComplete(val minutes: Double, val paused: Boolean, val onTime: Boolean, val planned: Double = minutes) : TimerEvent()

    /** A focus session reached its length: it keeps running until finished. */
    data object OvertimeStarted : TimerEvent()

    /** Another full minute of overtime has passed ([minutes] in all). */
    data class OvertimeMinute(val minutes: Int) : TimerEvent()

    /** [autoFocus]: a new focus session started automatically. */
    data class BreakComplete(val autoFocus: Boolean) : TimerEvent()
}

private const val NANOS_PER_SEC = 1_000_000_000.0

/** Minutes as a duration (Rust `mins`). */
fun mins(m: Double): Long = (maxOf(m * 60.0, 0.0) * NANOS_PER_SEC).toLong()

fun secs(d: Long): Double = d / NANOS_PER_SEC

private fun sinceSat(now: Long, at: Long): Long = maxOf(0L, now - at)

private fun mulF(d: Long, f: Double): Long = if (f == 1.0) d else (d.toDouble() * f).toLong()

private fun divF(d: Long, f: Double): Long = if (f == 1.0) d else (d.toDouble() / f).toLong()

class Timer(var config: TimerConfig) {
    var phase: Phase = Phase.Idle
    var target: Long = 0
    var elapsed: Long = 0
    var running: Boolean = false
    private var last: Long? = null

    /** Focus sessions completed in the current set (drives long breaks). */
    var cycle: Int = 0

    /** Time multiplier: 1.0 normally, 60.0 in fast mode. */
    var scale: Double = 1.0

    /** The current focus session has been paused. */
    var pausedInFocus: Boolean = false

    /** The current focus session started on time after the previous one. */
    var onTime: Boolean = false

    /**
     * The focus session has passed its length and is running on until
     * [finish]ed, or until it reaches [OVERTIME_CAP] times its length.
     */
    var overtime: Boolean = false
        private set

    /** Overtime minutes already announced, so each is announced once. */
    private var overtimeBuzzed: Int = 0

    /**
     * When the last focus completed, and how long the gap after it may be.
     * Time the break spends paused, or waiting to be started, moves the
     * completion time forward, so it doesn't eat into the grace period.
     */
    private var focusEnded: Pair<Long, Long>? = null

    /** When the clock was last stopped (paused, or a break waiting to start). */
    private var stoppedAt: Long? = null

    /** When the phase that last finished really ended (Android: for wall-clock times after a catch-up). */
    var lastEndedAt: Long = 0
        private set

    fun startFocus(now: Long, minutes: Double) {
        onTime = focusEnded?.let { (at, allowed) -> mulF(sinceSat(now, at), scale) <= allowed } ?: false
        focusEnded = null
        stoppedAt = null
        pausedInFocus = false
        overtime = false
        overtimeBuzzed = 0
        phase = Phase.Focus
        target = mins(minutes)
        elapsed = 0
        running = true
        last = now
    }

    private fun advance(now: Long) {
        if (!running) return
        last?.let { elapsed += mulF(sinceSat(now, it), scale) }
        last = now
    }

    fun pause(now: Long) {
        if (phase == Phase.Focus && running) pausedInFocus = true
        advance(now)
        if (running) stoppedAt = now
        running = false
        last = null
    }

    /** A stopped break doesn't count towards the gap after the last focus. */
    private fun creditStoppedBreak(now: Long) {
        val stopped = stoppedAt ?: return
        stoppedAt = null
        val ended = focusEnded
        if (phase.isBreak && ended != null) {
            focusEnded = (ended.first + sinceSat(now, stopped)) to ended.second
        }
    }

    fun resume(now: Long) {
        if (phase != Phase.Idle) {
            creditStoppedBreak(now)
            running = true
            last = now
        }
    }

    private val cap: Long get() = mulF(target, OVERTIME_CAP)

    private fun overtimeMinutes(): Int = (maxOf(0L, elapsed - target) / mins(1.0)).toInt()

    /** Advance the clock; returns an event when a phase finishes or overtime moves on. */
    fun tick(now: Long): TimerEvent? {
        advance(now)
        if (phase == Phase.Idle || !running || elapsed < target) return null
        return when (phase) {
            Phase.Focus -> when {
                // Missed sessions stop themselves eventually; one slept through
                // entirely goes straight here, with no overtime buzzes to catch up.
                elapsed >= cap -> completeFocus(now)
                !overtime -> {
                    overtime = true
                    // Woken late: the minutes already gone are announced by this event.
                    overtimeBuzzed = overtimeMinutes()
                    TimerEvent.OvertimeStarted
                }
                overtimeMinutes() > overtimeBuzzed -> {
                    overtimeBuzzed = overtimeMinutes()
                    TimerEvent.OvertimeMinute(overtimeBuzzed)
                }
                else -> null
            }
            Phase.ShortBreak, Phase.LongBreak -> {
                val overshoot = divF(maxOf(0L, elapsed - target), maxOf(scale, 1e-9))
                val breakEnded = now - overshoot
                lastEndedAt = breakEnded
                val ended = focusEnded
                resetIdle()
                focusEnded = ended
                if (config.autoFocus) startFocus(breakEnded, config.focusMin)
                TimerEvent.BreakComplete(config.autoFocus)
            }
            Phase.Idle -> null
        }
    }

    /** End a focus session in overtime, crediting all of it (up to the cap). */
    fun finish(now: Long): TimerEvent.FocusComplete? {
        advance(now)
        if (phase != Phase.Focus || elapsed < target) return null
        return completeFocus(now)
    }

    private fun completeFocus(now: Long): TimerEvent.FocusComplete {
        val planned = secs(target) / 60.0
        val credited = minOf(elapsed, cap)
        val minutes = secs(credited) / 60.0
        // Credit the moment the cap was reached, not when we noticed.
        val overshoot = divF(elapsed - credited, maxOf(scale, 1e-9))
        val ended = now - overshoot
        lastEndedAt = ended
        cycle += 1
        overtime = false
        overtimeBuzzed = 0
        val long = config.longEvery > 0 && cycle % config.longEvery == 0
        phase = if (long) Phase.LongBreak else Phase.ShortBreak
        target = mins(if (long) config.longMin else config.shortMin)
        elapsed = 0
        running = config.autoBreaks
        // Android: the next phase starts when this one really ended, not
        // when the tick noticed. On the desktop the two are milliseconds
        // apart; on a phone that slept through the end they can be an
        // hour apart. Callers tick until null to catch up.
        last = if (running) ended else null
        stoppedAt = if (!running) ended else null
        focusEnded = ended to (target + mins(CHAIN_GRACE_MIN))
        return TimerEvent.FocusComplete(minutes, pausedInFocus, onTime, planned)
    }

    private fun resetIdle() {
        stoppedAt = null
        overtime = false
        overtimeBuzzed = 0
        phase = Phase.Idle
        target = 0
        elapsed = 0
        running = false
        last = null
    }

    /** Abandon a focus session. Returns the minutes actually focused. */
    fun abandon(now: Long): Double? {
        if (phase != Phase.Focus) return null
        advance(now)
        val minutes = secs(minOf(elapsed, target)) / 60.0
        resetIdle()
        focusEnded = null
        return minutes
    }

    fun skipBreak(now: Long): Boolean {
        if (!phase.isBreak) return false
        creditStoppedBreak(now)
        val ended = focusEnded
        resetIdle()
        focusEnded = ended
        return true
    }

    fun remaining(): Long = maxOf(0L, target - elapsed)

    /** Remaining time as of [now], without changing the timer (for drawing between ticks). */
    fun remainingAt(now: Long): Long {
        val extra = if (running) last?.let { mulF(sinceSat(now, it), scale) } ?: 0L else 0L
        return maxOf(0L, target - elapsed - extra)
    }

    /** Time past the session's length as of [now] (0 before it), without changing the timer. */
    fun overtimeAt(now: Long): Long {
        if (phase != Phase.Focus) return 0
        val extra = if (running) last?.let { mulF(sinceSat(now, it), scale) } ?: 0L else 0L
        return (elapsed + extra - target).coerceIn(0L, cap - target)
    }

    /**
     * Clock time from [now] until [tick] next has something to report: the
     * phase's end, or in overtime the next minute or the cap. Null when stopped.
     */
    fun untilNextEvent(now: Long): Long? {
        if (!running || phase == Phase.Idle) return null
        val left = if (overtime) {
            val over = overtimeAt(now)
            minOf(mins(1.0) * (over / mins(1.0) + 1) - over, cap - target - over)
        } else {
            remainingAt(now)
        }
        return divF(maxOf(0L, left), maxOf(scale, 1e-9))
    }

    fun progress(): Double = if (target == 0L) 0.0 else (elapsed.toDouble() / target.toDouble()).coerceIn(0.0, 1.0)

    val focusing: Boolean get() = phase == Phase.Focus

    // ----- Surviving process death (Android only; the desktop never needs it) -----

    /**
     * Everything needed to rebuild this timer later. Instants are stored as
     * they are, so the caller must shift them if the clock restarted (reboot):
     * see [restore].
     */
    fun snapshot(): JsonObject = buildJsonObject {
        put("phase", phase.name)
        put("target", target)
        put("elapsed", elapsed)
        put("running", running)
        last?.let { put("last", it) }
        put("cycle", cycle)
        put("scale", scale)
        put("paused_in_focus", pausedInFocus)
        put("on_time", onTime)
        put("overtime", overtime)
        put("overtime_buzzed", overtimeBuzzed)
        focusEnded?.let { put("focus_ended_at", it.first); put("focus_ended_allowed", it.second) }
        stoppedAt?.let { put("stopped_at", it) }
    }

    companion object {
        /**
         * Rebuild a timer from [snapshot]. [shift] is added to every stored
         * instant: 0 normally, or the clock difference after a reboot.
         */
        fun restore(json: JsonObject, config: TimerConfig, shift: Long = 0): Timer {
            fun long(k: String) = json[k]?.jsonPrimitive?.longOrNull
            val t = Timer(config)
            t.phase = json["phase"]?.jsonPrimitive?.content?.let { p -> Phase.entries.firstOrNull { it.name == p } } ?: Phase.Idle
            t.target = long("target") ?: 0
            t.elapsed = long("elapsed") ?: 0
            t.running = json["running"]?.jsonPrimitive?.booleanOrNull ?: false
            t.last = long("last")?.plus(shift)
            t.cycle = json["cycle"]?.jsonPrimitive?.intOrNull ?: 0
            t.scale = json["scale"]?.jsonPrimitive?.doubleOrNull ?: 1.0
            t.pausedInFocus = json["paused_in_focus"]?.jsonPrimitive?.booleanOrNull ?: false
            t.onTime = json["on_time"]?.jsonPrimitive?.booleanOrNull ?: false
            // Older snapshots predate overtime: the next tick finds it if it is due.
            t.overtime = json["overtime"]?.jsonPrimitive?.booleanOrNull ?: false
            t.overtimeBuzzed = json["overtime_buzzed"]?.jsonPrimitive?.intOrNull ?: 0
            val fa = long("focus_ended_at")
            val fl = long("focus_ended_allowed")
            t.focusEnded = if (fa != null && fl != null) (fa + shift) to fl else null
            t.stoppedAt = long("stopped_at")?.plus(shift)
            return t
        }
    }
}

/** An uninterrupted run of focus sessions with one cat. */
data class Chain(val cat: String, val minutes: Double)

/**
 * Fold a completed focus session into the chain; returns the new chain and
 * its length. The chain carries on only if the session wasn't paused,
 * started on time after the previous one, and used the same cat; otherwise
 * it starts over (an un-paused session still starts a new chain).
 */
fun extendChain(chain: Chain?, cat: String, minutes: Double, paused: Boolean, onTime: Boolean): Pair<Chain?, Double> {
    if (paused) return null to 0.0
    val next = if (chain != null && onTime && chain.cat == cat) chain.copy(minutes = chain.minutes + minutes) else Chain(cat, minutes)
    return next to next.minutes
}
