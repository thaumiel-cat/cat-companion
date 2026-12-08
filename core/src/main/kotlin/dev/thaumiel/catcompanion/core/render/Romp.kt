package dev.thaumiel.catcompanion.core.render

import dev.thaumiel.catcompanion.core.Rng
import dev.thaumiel.catcompanion.core.content.Placement
import dev.thaumiel.catcompanion.core.content.Pose
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

/*
 * Play with toys (src/render/romp.rs): a roaming toy is chased and batted
 * around the room, a dangling lure swings and the cat swats at it. Positions
 * are computed from the time alone, so any frame can be drawn at any moment.
 */

const val DEFAULT_REST = 0.8
private const val LUNGE = 2
private const val CAT_SPOT_LO = 0.3
private const val CAT_SPOT_HI = 0.7
private const val TAU = 2 * PI

enum class RompKind {
    Chase, Dangle;

    companion object {
        fun forToy(placement: Placement, play: Boolean): RompKind? = when {
            placement == Placement.Roam && play -> Chase
            placement == Placement.Dangle -> Dangle
            else -> null
        }
    }
}

private sealed class Act {
    data class Run(val delay: Double) : Act()
    data object Wiggle : Act()
    data object Pounce : Act()
    data object Hold : Act()
    data object Home : Act()
}

private class Step(val start: Double, val dur: Double, val act: Act, val from: Double, val to: Double)

data class Geometry(
    val left: Int, val right: Int, val top: Int, val floor: Int,
    /** The cat's resting head column. */
    val home: Int,
    /** Half the cat's width, so it stays inside the room. */
    val catHw: Int,
    val catTop: Int,
    val toyW: Int,
    val toyH: Int,
) {
    fun toyX(frac: Double): Int {
        val span = maxOf(right - left - toyW, 0)
        return left + toyW / 2 + rnd(frac.coerceIn(0.0, 1.0) * span)
    }

    internal fun clampCat(x: Double): Double {
        val lo = (left + catHw).toDouble()
        val hi = maxOf((right - 1 - catHw).toDouble(), lo)
        return x.coerceIn(lo, hi)
    }
}

data class Frame(val cat: Int, val hop: Int, val facingLeft: Boolean, val pose: Pose, val toy: Int, val toyRight: Boolean) {
    companion object {
        fun resting(g: Geometry, pose: Pose, toyRest: Double) = Frame(g.home, 0, false, pose, g.toyX(toyRest), false)
    }
}

data class Lure(val tip: Pair<Int, Int>, val end: Pair<Int, Int>)

private fun smoothstep(x: Double): Double {
    val c = x.coerceIn(0.0, 1.0)
    return c * c * (3.0 - 2.0 * c)
}

private fun runTime(dist: Double) = 0.35 + 1.8 * abs(dist)
private fun sign(x: Double) = if (x < 0.0) -1.0 else 1.0

private class Timeline {
    val steps = mutableListOf<Step>()
    var t = 0.0
    fun push(act: Act, dur: Double, from: Double, to: Double) {
        steps += Step(t, dur, act, from, to)
        t += dur
    }
}

private fun bat(toy: Double, dir: Double, last: Boolean, rng: Rng): Double {
    var next = toy + dir * rng.rangeF32(0.25f, 0.5f)
    if (next < 0.05 || next > 0.95) next = toy - dir * rng.rangeF32(0.3f, 0.55f)
    next = next.coerceIn(0.05, 0.95)
    return if (last && next >= CAT_SPOT_LO && next < CAT_SPOT_HI) (if (next < 0.5) 0.2 else 0.8) else next
}

private fun chase(rest: Double, rng: Rng): Timeline {
    val tl = Timeline()
    var toy = rest.coerceIn(0.05, 0.95)
    tl.push(Act.Run(0.4), 0.4 + runTime(toy - 0.5), toy, toy)
    tl.push(Act.Wiggle, rng.rangeF32(0.5f, 0.8f).toDouble(), toy, toy)
    tl.push(Act.Pounce, 0.35, toy, toy)
    var dir = sign(toy - 0.5)
    val legs = 2 + rng.index(3)
    for (leg in 0 until legs) {
        val next = bat(toy, dir, leg + 1 == legs, rng)
        dir = sign(next - toy)
        tl.push(Act.Run(0.25), 0.45 + runTime(next - toy), toy, next)
        toy = next
        tl.push(Act.Wiggle, rng.rangeF32(0.4f, 0.7f).toDouble(), toy, toy)
        tl.push(Act.Pounce, 0.35, toy, toy)
    }
    tl.push(Act.Hold, 1.0, toy, toy)
    tl.push(Act.Home, runTime(toy - 0.5) + 0.3, toy, toy)
    return tl
}

class Romp private constructor(val kind: RompKind, val start: Double, private val len: Double, private val steps: List<Step>, internal val phase: Double) {
    val end: Double get() = start + len

    /** Where the toy is (0..1 across the room) at time [t]. */
    fun toyAt(t: Double): Double {
        val local = t - start
        val first = steps.firstOrNull() ?: return DEFAULT_REST
        if (local <= 0.0) return first.from
        for (s in steps) {
            if (local < s.start + s.dur) {
                val q = ((local - s.start) / (0.65 * s.dur)).coerceIn(0.0, 1.0)
                return s.from + (s.to - s.from) * (1.0 - (1.0 - q) * (1.0 - q))
            }
        }
        return rest()
    }

    fun rest(): Double = steps.lastOrNull()?.to ?: DEFAULT_REST

    fun chaseFrame(t: Double, g: Geometry): Frame {
        val local = (t - start).coerceIn(0.0, len)
        val reach = (g.catHw + g.toyW / 2 + 1 + LUNGE).toDouble()
        var cat = g.home.toDouble()
        var facingLeft = false
        var toyRight = false
        for (s in steps) {
            val toyEnd = g.toyX(s.to).toDouble()
            if (s.to != s.from) toyRight = s.to > s.from
            val towardToy = sign(toyEnd - cat)
            val target = when (s.act) {
                is Act.Run -> if (abs(toyEnd - cat) < reach) cat else g.clampCat(toyEnd - towardToy * reach)
                Act.Home -> g.home.toDouble()
                Act.Pounce -> g.clampCat(cat + towardToy * LUNGE)
                Act.Wiggle, Act.Hold -> cat
            }
            val movingDir = if (abs(target - cat) > 0.5) sign(target - cat) else towardToy
            facingLeft = movingDir < 0.0
            if (local < s.start + s.dur) {
                val p = (local - s.start) / s.dur
                val toy = g.toyX(toyAt(t))
                fun frame(c: Double, hop: Int, pose: Pose) = Frame(rnd(c), hop, facingLeft, pose, toy, toyRight)
                val stride = (local * 7.0).toLong() % 2 == 0L
                return when (val act = s.act) {
                    is Act.Run, Act.Home -> if (abs(target - cat) > 0.5) {
                        val delay = (act as? Act.Run)?.delay ?: 0.0
                        val q = ((local - s.start - delay) / (s.dur - delay)).coerceIn(0.0, 1.0)
                        val x = cat + (target - cat) * smoothstep(q)
                        if (q > 0.0 && abs(target - x) > 0.5) frame(x, if (stride) 1 else 0, if (stride) Pose.Tail else Pose.Sit) else frame(x, 0, Pose.Sit)
                    } else frame(cat, 0, Pose.Sit)
                    Act.Wiggle -> frame(cat, 0, if ((local * 8.0).toLong() % 2 == 0L) Pose.Tail else Pose.Sit)
                    Act.Pounce -> frame(cat + (target - cat) * p, rnd(2.0 * sin(p * PI)), Pose.Play)
                    Act.Hold -> frame(cat, 0, Pose.Play)
                }
            }
            cat = target
        }
        return Frame(rnd(cat), 0, facingLeft, Pose.Sit, g.toyX(rest()), toyRight)
    }

    internal fun excitement(t: Double): Double {
        val local = t - start
        return smoothstep(local / 0.8) * smoothstep((len - local) / 1.0)
    }

    fun dangleFrame(t: Double, g: Geometry): Frame {
        val e = excitement(t)
        val lure = lureAt(t, this, g)
        val lagged = lureAt(t - 0.35, this, g).end.first
        val maxOff = (g.catHw / 2).toDouble()
        val off = (lagged - g.home).toDouble().coerceIn(-maxOff, maxOff) * e
        val cat = rnd(g.clampCat(g.home + off))
        val (lx, ly) = lure.end
        val bottom = ly + g.toyH
        val near = abs(lx - cat) <= g.catHw + 2
        val (pose, hop) = when {
            e < 0.3 || !near -> (if ((t * 1.5).toLong() % 3 == 0L) Pose.Tail else Pose.Sit) to 0
            bottom >= g.catTop - 1 -> Pose.Play to 0
            bottom >= g.catTop - 5 -> Pose.Play to 2
            else -> Pose.Sit to 0
        }
        return Frame(cat, hop, lx < cat, pose, lx, false)
    }

    companion object {
        fun new(kind: RompKind, start: Double, rest: Double, rng: Rng): Romp {
            val phase = rng.f32() * TAU
            return when (kind) {
                RompKind.Chase -> chase(rest, rng).let { Romp(kind, start, it.t, it.steps, phase) }
                RompKind.Dangle -> Romp(kind, start, rng.rangeF32(6f, 9f).toDouble(), emptyList(), phase)
            }
        }
    }
}

private fun rodTip(g: Geometry): Pair<Int, Int> = (g.home + g.catHw / 2 + 3).coerceIn(g.left + 2, maxOf(g.right - 3, g.left + 2)) to g.top

/** Where a dangling lure hangs at time [t]: still at rest, swooping during a romp. */
fun lureAt(t: Double, romp: Romp?, g: Geometry): Lure {
    val r = romp?.takeIf { it.kind == RompKind.Dangle }
    val e = r?.excitement(t) ?: 0.0
    val phase = r?.phase ?: 0.0
    val tip = rodTip(g)
    val idle = maxOf((g.catTop - tip.second) * 0.55, 2.0)
    val deep = maxOf(minOf(g.catTop + 2 - tip.second, g.floor - g.toyH - 1 - tip.second).toDouble(), idle)
    val rows = idle + e * (deep - idle) * (0.7 + 0.3 * sin(1.6 * t + phase))
    val angle = (0.18 + 0.6 * e) * sin(2.2 * t + phase) + 0.25 * e * sin(3.7 * t + 2.0 * phase)
    val dx = rnd(2.0 * rows * sin(angle))
    val dy = maxOf(rnd(rows * cos(angle)), 1)
    val x = (tip.first + dx).coerceIn(g.left + g.toyW / 2, maxOf(g.right - 1 - g.toyW / 2, g.left))
    return Lure(tip, x to tip.second + dy)
}

/** The rod poking in from the top right, and the string down to the lure. */
internal fun drawRodAndString(grid: Grid, area: Rect, g: Geometry, lure: Lure) {
    val (tx, ty) = lure.tip
    val rows = (g.catTop - 2 - ty).coerceIn(1, 4)
    val step = maxOf(ceil((g.right - tx).toDouble() / rows), 3.0).toInt()
    for (r in 0 until rows) {
        val start = if (r == 0) "o" else "`"
        grid.text(area, tx + r * step, ty + r, "$start${"-".repeat(step - 2)}._", Style.DIM)
    }
    val (ex, ey) = lure.end
    val n = maxOf(ey - ty, 1)
    var prev = tx
    for (r in 1 until n) {
        val cx = tx + rnd((ex - tx).toDouble() * r / n)
        val ch = when {
            cx - prev > 0 -> "\\"
            cx - prev < 0 -> "/"
            else -> "|"
        }
        grid.text(area, cx, ty + r, ch, Style.DIM)
        prev = cx
    }
}
