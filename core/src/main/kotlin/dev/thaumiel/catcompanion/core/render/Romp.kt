package dev.thaumiel.catcompanion.core.render

import dev.thaumiel.catcompanion.core.Rng
import dev.thaumiel.catcompanion.core.content.Placement
import dev.thaumiel.catcompanion.core.content.Pose
import dev.thaumiel.catcompanion.core.content.ToyDef
import dev.thaumiel.catcompanion.core.render.cat.PoseSpec
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Play with toys (Android). The room zooms out (the app's camera) and the cat
 * plays across all of it, side on: it stalks, wiggles, leaps in an arc,
 * lands, pins, gallops after a laser dot that skips up the walls, and rears
 * up or springs straight up at a lure swinging from a wand.
 *
 * A romp is a choreography worked out once for a room (its Geometry), from a
 * seed, as a list of timed moves: each gives the cat's position, height off
 * the floor and pose at any moment, so any frame can be drawn at any time.
 * Positions are in fine cells (the cat's half-cell text), so the cat moves
 * smoothly rather than a room cell at a time; leaps follow a parabola and the
 * legs keep pace with the ground (walk and gallop frames advance with the
 * distance covered, not the clock).
 */

const val DEFAULT_REST = 0.8
private const val TAU = 2 * PI

/** Roam toys the cat can't catch: a light that skips about, up the walls too. Toys are synced from the desktop game, so this is by id. */
private val POINTER_TOYS = setOf("laser")

enum class RompKind {
    /** A toy on the floor, batted about. */
    Chase,
    /** The laser dot. */
    Laser,
    /** A lure on a string. */
    Dangle;

    companion object {
        fun forToy(placement: Placement, play: Boolean, id: String? = null): RompKind? = when {
            placement == Placement.Roam && play -> if (id in POINTER_TOYS) Laser else Chase
            placement == Placement.Dangle -> Dangle
            else -> null
        }

        fun of(toy: ToyDef): RompKind? = forToy(toy.placement, toy.play, toy.meta.id)
    }
}

/**
 * The room in room cells, and the cat's size side on, in fine cells.
 */
data class Geometry(
    val left: Int, val right: Int, val top: Int, val floor: Int,
    /** The cat's resting head column. */
    val home: Int,
    /** Half the sitting cat's width, so it stays inside the room. */
    val catHw: Int,
    val catTop: Int,
    val toyW: Int,
    val toyH: Int,
    /** Nose to rump, side on (fine columns). */
    val bodyLen: Int = catHw * 4,
    /** Floor to the top of the head, standing side on (fine rows). */
    val bodyH: Int = (floor - catTop) * 2,
    /** Floor to the forepaws of the cat reared up (fine rows). */
    val reachH: Int = (floor - catTop) * 2 + 6,
) {
    fun toyX(frac: Double): Int {
        val span = maxOf(right - left - toyW, 0)
        return left + toyW / 2 + rnd(frac.coerceIn(0.0, 1.0) * span)
    }

    /** The toy's centre at [frac] across the room, in fine columns. */
    internal fun toyFine(frac: Double): Double {
        val span = maxOf(right - left - toyW, 0)
        return (left + toyW / 2.0 + frac.coerceIn(0.0, 1.0) * span) * 2 + 1
    }

    internal fun toyFrac(fine: Double): Double {
        val span = maxOf(right - left - toyW, 1)
        return ((fine - 1) / 2 - left - toyW / 2.0) / span
    }

    /** Where the cat's balance point may go, side on: its body inside the room. */
    internal val catLo: Double get() = left * 2 + bodyLen * 0.62 + 1
    internal val catHi: Double get() = maxOf(right * 2 - bodyLen * 0.62 - 1, catLo)
    internal fun clampCat(x: Double): Double = x.coerceIn(catLo, catHi)

    internal val toyLo: Double get() = left * 2 + toyW + 1.0
    internal val toyHi: Double get() = maxOf(right * 2 - toyW - 2.0, toyLo)

    /** Fine rows of wall above the floor. */
    internal val wallRows: Int get() = (floor - top) * 2
}

/**
 * One frame of a romp. [x] is in fine columns: the face of a sitting cat, or
 * the balance point of one side on ([spec] set). [lift] is how far its lowest
 * point is off the floor, in fine rows. The toy is at [toyX] (fine columns),
 * [toyLift] fine rows up (the laser on a wall).
 */
data class Frame(
    val x: Double,
    val lift: Double,
    val facingLeft: Boolean,
    val pose: Pose,
    val spec: PoseSpec? = null,
    val toyX: Double,
    val toyLift: Double = 0.0,
    val toyShown: Boolean = true,
    val toyRight: Boolean = false,
) {
    /** The room column the cat is at. */
    val cat: Int get() = floor(x / 2).toInt()
    val toy: Int get() = floor(toyX / 2).toInt()

    companion object {
        fun resting(g: Geometry, pose: Pose, toyRest: Double) = Frame(g.home * 2.0, 0.0, false, pose, null, g.toyFine(toyRest))
    }
}

data class Lure(val tip: Pair<Int, Int>, val end: Pair<Int, Int>)

internal fun smoothstep(x: Double): Double {
    val c = x.coerceIn(0.0, 1.0)
    return c * c * (3.0 - 2.0 * c)
}

private fun sign(x: Double) = if (x < 0.0) -1.0 else 1.0

private data class CatAt(val x: Double, val lift: Double, val left: Boolean, val pose: Pose, val spec: PoseSpec?)

private class Seg(val t0: Double, val dur: Double, val at: (Double) -> CatAt)

/** A dart of the toy from one spot to another (fine columns and rows), or a roll that slows to a stop. */
private class ToyMove(val t0: Double, val dur: Double, val fromX: Double, val fromLift: Double, val toX: Double, val toLift: Double, val roll: Boolean)

/** A knock to the lure: it swings away and settles. */
internal class Kick(val t: Double, val dir: Double, val strength: Double)

private class Plan(
    val len: Double,
    val segs: List<Seg>,
    val toyStart: Pair<Double, Double>,
    val toyMoves: List<ToyMove>,
    val toyOn: ClosedFloatingPointRange<Double>,
    val kicks: List<Kick>,
) {
    fun cat(local: Double): CatAt {
        val s = segs.lastOrNull { local >= it.t0 } ?: segs.first()
        return s.at((local - s.t0).coerceIn(0.0, s.dur))
    }

    /** The toy's position (fine x, lift) and whether it is moving right. */
    fun toy(local: Double): Triple<Double, Double, Boolean> {
        var x = toyStart.first
        var l = toyStart.second
        var right = false
        for (m in toyMoves) {
            if (local < m.t0) break
            if (m.toX != m.fromX) right = m.toX > m.fromX
            val q = ((local - m.t0) / m.dur).coerceIn(0.0, 1.0)
            // A roll slows down (it was hit); a dart is quick and smooth (a hand flicking a laser).
            val p = if (m.roll) 1.0 - (1.0 - q) * (1.0 - q) * (1.0 - q) else smoothstep(q)
            x = m.fromX + (m.toX - m.fromX) * p
            l = m.fromLift + (m.toLift - m.fromLift) * p
        }
        return Triple(x, l, right)
    }
}

/** Builds a choreography: the cat's moves one after another, from where the last left it. */
private class Choreo(val g: Geometry, val rng: Rng) {
    val segs = mutableListOf<Seg>()
    val toyMoves = mutableListOf<ToyMove>()
    val kicks = mutableListOf<Kick>()
    var t = 0.0
    /** A sitting cat's face, or a standing one's balance point. */
    var x = g.home * 2.0
    var left = false
    var sitting = true
    val L = maxOf(g.bodyLen.toDouble(), 8.0)
    /** Gravity, fine rows a second squared: scaled to the cat, so a big cat's leap takes as long as a small one's. */
    val grav = g.bodyH * 22.0

    fun add(dur: Double, at: (Double) -> CatAt) {
        if (dur <= 0.0) return
        segs += Seg(t, dur, at)
        t += dur
    }

    fun face(target: Double) {
        if (abs(target - x) > 1.0) left = target < x
    }

    /** From sitting (face at [x]) to standing side on: the body settles back behind the head. */
    fun stand() {
        if (!sitting) return
        sitting = false
        x = g.clampCat(x - (if (left) -1 else 1) * L * 0.18)
    }

    fun sit(dur: Double, watch: Boolean = true) {
        if (!sitting) {
            sitting = true
            x += (if (left) -1 else 1) * L * 0.18
        }
        val x0 = x
        val l = left
        val phase = rng.f32() * 3.0
        add(dur) { u -> CatAt(x0, 0.0, l, if (watch && ((u * 1.6 + phase).toLong() % 3 == 0L)) Pose.Tail else Pose.Sit, null) }
    }

    private fun move(name: String, frame: Int) = PoseSpec(move = name, moveFrame = frame)

    /** Walk to [to] at a steady pace, legs in step with the ground. */
    fun walk(to: Double, speed: Double = 0.85, turn: Boolean = true) {
        stand()
        val target = g.clampCat(to)
        if (turn) face(target)
        val x0 = x
        val d = target - x0
        val l = left
        val stride = L * 0.15
        add(abs(d) / (speed * L)) { u ->
            val s = minOf(u * speed * L, abs(d))
            CatAt(x0 + sign(d) * s, 0.0, l, Pose.Sit, move("walk", floor(s / stride).toInt()))
        }
        x = target
    }

    /** Gallop to [to]: speed up, run, slow down; the gallop frames keep pace with the ground. */
    fun run(to: Double) {
        stand()
        val target = g.clampCat(to)
        face(target)
        val x0 = x
        val d = abs(target - x0)
        if (d < 1.0) return
        val dir = sign(target - x0)
        val vmax = 3.4 * L
        val acc = 10.0 * L
        val ta: Double
        val tc: Double
        val vpk: Double
        if (d < vmax * vmax / acc) {
            vpk = sqrt(d * acc); ta = vpk / acc; tc = 0.0
        } else {
            vpk = vmax; ta = vmax / acc; tc = (d - vmax * vmax / acc) / vmax
        }
        val dur = 2 * ta + tc
        val l = left
        add(dur) { u ->
            val (s, v) = when {
                u < ta -> 0.5 * acc * u * u to acc * u
                u < ta + tc -> 0.5 * acc * ta * ta + vpk * (u - ta) to vpk
                else -> (d - 0.5 * acc * (dur - u) * (dur - u)) to acc * (dur - u)
            }
            val spec = if (v < 0.9 * L) move("walk", floor(s / (L * 0.15)).toInt()) else PoseSpec(run = true, runFrame = floor(s / (L * 0.24)).toInt())
            CatAt(x0 + dir * s.coerceIn(0.0, d), 0.0, l, Pose.Sit, spec)
        }
        x = target
    }

    /** Creep low toward [to]. */
    fun stalk(to: Double, dur: Double) {
        stand()
        val target = g.clampCat(to)
        face(target)
        val x0 = x
        val d = target - x0
        val l = left
        add(dur) { u ->
            val s = abs(d) * smoothstep(u / dur)
            CatAt(x0 + sign(d) * s, 0.0, l, Pose.Sit, move("stalk", floor(s / (L * 0.1)).toInt()))
        }
        x = target
    }

    /** Rump wiggle, gathering for a pounce. */
    fun wiggle(dur: Double) {
        stand()
        val x0 = x
        val l = left
        val hz = rng.rangeF32(6f, 8f).toDouble()
        add(dur) { u -> CatAt(x0, 0.0, l, Pose.Sit, if (u > dur - 0.12) move("crouch", 0) else move("stalk", (u * hz).toInt())) }
    }

    /**
     * Leap to land at [to]: gather, push off, stretch out over the top, reach
     * down, land. Returns when the forepaws come down.
     */
    fun leap(to: Double, rise: Double? = null): Double {
        stand()
        val target = g.clampCat(to)
        face(target)
        val x0 = x
        val d = target - x0
        val l = left
        add(0.14) { CatAt(x0, 0.0, l, Pose.Sit, move("crouch", 0)) }
        val h = (rise ?: (abs(d) * 0.16 + g.bodyH * 0.1)).coerceIn(2.0, g.wallRows * 0.6)
        val dur = 2 * sqrt(2 * h / grav)
        add(dur) { u ->
            val q = (u / dur).coerceIn(0.0, 1.0)
            val frame = when {
                q < 0.3 -> 0
                q < 0.62 -> 1
                else -> 2
            }
            CatAt(x0 + d * q, 4 * h * q * (1 - q), l, Pose.Sit, move("leap", frame))
        }
        x = target
        val down = t
        add(0.13) { CatAt(target, 0.0, l, Pose.Sit, move("land", 0)) }
        return down
    }

    /** Spring straight up, forepaws high, to [rise] fine rows. Returns when it is at the top. */
    fun jumpUp(rise: Double): Double {
        stand()
        val x0 = x
        val l = left
        add(0.22) { CatAt(x0, 0.0, l, Pose.Sit, move("crouch", 0)) }
        val h = rise.coerceIn(2.0, g.wallRows * 0.7)
        val dur = 2 * sqrt(2 * h / grav)
        val top = t + dur / 2
        add(dur) { u ->
            val q = (u / dur).coerceIn(0.0, 1.0)
            CatAt(x0, 4 * h * q * (1 - q), l, Pose.Sit, move("jump", 0))
        }
        add(0.16) { CatAt(x0, 0.0, l, Pose.Sit, move("crouch", 0)) }
        return top
    }

    /** Hold the last pose a moment. */
    fun hold(dur: Double) {
        val s = segs.last()
        add(dur) { s.at(s.dur) }
    }

    fun pin(dur: Double) {
        stand()
        val x0 = x
        val l = left
        add(dur) { CatAt(x0, 0.0, l, Pose.Sit, move("pin", 0)) }
    }

    /** Up on the hind legs batting, shuffling after [follow] (fine x at a time), paws in turn. */
    fun rear(dur: Double, follow: (Double) -> Double) {
        stand()
        val x0 = x
        val l = left
        val start = t
        // Shuffle at most a few columns a second toward what it's batting at.
        val n = 8
        val xs = DoubleArray(n + 1)
        xs[0] = x0
        for (i in 1..n) {
            val want = follow(start + dur * i / n)
            val step = (want - xs[i - 1]).coerceIn(-L * 0.06, L * 0.06)
            xs[i] = g.clampCat(xs[i - 1] + step)
        }
        val end = xs[n]
        val hz = rng.rangeF32(3.5f, 5f).toDouble()
        add(dur) { u ->
            val f = (u / dur * n).coerceIn(0.0, n.toDouble())
            val i = minOf(f.toInt(), n - 1)
            val px = xs[i] + (xs[i + 1] - xs[i]) * (f - i)
            CatAt(px, 0.0, l, Pose.Sit, move("rear", (u * hz).toInt()))
        }
        x = end
    }

    /** Back to where it sits, then sit facing the room until [len]. */
    fun home(len: Double) {
        // Stand where sitting down puts the face at home, facing the way it came (no turning on the spot).
        stand()
        val far = abs(g.home * 2.0 - x) > L * 0.3
        val faceLeft = if (far) g.home * 2.0 < x else left
        val h = g.home * 2.0 - (if (faceLeft) -1 else 1) * L * 0.18
        when {
            abs(h - x) > L * 2.5 -> run(h)
            abs(h - x) > 0.5 -> walk(h, turn = far)
        }
        left = faceLeft
        x = h
        sit(maxOf(len - t, 0.3))
    }
}

private fun laserPlan(len: Double, g: Geometry, rng: Rng, rest: Double): Plan {
    val c = Choreo(g, rng)
    val L = c.L
    var dotX = g.toyFine(rest).coerceIn(g.toyLo, g.toyHi)
    var dotLift = 0.0
    val start = dotX to 0.0
    fun dart(at: Double, x: Double, lift: Double, dur: Double = 0.16) {
        c.toyMoves += ToyMove(at, dur, dotX, dotLift, x, lift, roll = false)
        dotX = x
        dotLift = lift
    }
    /** The next spot: a skip along the floor, often past the cat, sometimes up the wall. */
    fun next(first: Boolean): Pair<Double, Double> {
        if (!first && rng.chance(0.3f) && g.wallRows > g.reachH + 4) {
            val x = (c.x + (rng.f32() - 0.5) * L * 3).coerceIn(g.catLo, g.catHi)
            val lift = rng.rangeF32(g.reachH * 0.75f, minOf(g.reachH + g.bodyH * 0.7f, g.wallRows - 3f)).toDouble()
            return x to lift
        }
        val dir = if (rng.chance(0.55f)) (if (c.left) -1.0 else 1.0) else (if (c.left) 1.0 else -1.0)
        var x = c.x + dir * rng.rangeF32(1.8f, 4.5f) * L
        if (x < g.toyLo || x > g.toyHi) x = c.x - dir * rng.rangeF32(1.8f, 3.5f) * L
        return x.coerceIn(g.toyLo, g.toyHi) to 0.0
    }

    c.face(dotX)
    c.sit(0.9)
    var first = true
    val on = 0.3
    while (c.t < len - 3.5) {
        // The first time it goes for the dot where it is; after that the dot has always just moved.
        if (!first) {
            val (tx, tl) = next(false)
            dart(c.t, tx, tl, if (tl > 0 || dotLift > 0) 0.22 else 0.16)
        }
        first = false
        // A beat to react.
        if (c.sitting) c.sit(rng.rangeF32(0.15f, 0.35f).toDouble()) else c.hold(0.12)
        c.face(dotX)
        val dir = sign(dotX - c.x)
        if (dotLift > 0) {
            // Up the wall: run beneath it and spring.
            c.run(dotX - dir * L * 0.2)
            c.face(dotX)
            c.wiggle(rng.rangeF32(0.25f, 0.5f).toDouble())
            val top = c.jumpUp(dotLift - g.reachH + 3)
            // It slides off down the wall just as the paws get there.
            val nx = (dotX + (rng.f32() - 0.5) * L * 4).coerceIn(g.toyLo, g.toyHi)
            dart(top - 0.05, nx, 0.0, 0.3)
            continue
        }
        if (abs(dotX - c.x) > L * 2.4) c.run(dotX - dir * L * 1.5)
        c.face(dotX)
        if (rng.chance(0.65f)) {
            c.stalk(c.x + sign(dotX - c.x) * L * rng.rangeF32(0.1f, 0.3f), rng.rangeF32(0.35f, 0.7f).toDouble())
            c.wiggle(rng.rangeF32(0.35f, 0.7f).toDouble())
        }
        val landAt = dotX - sign(dotX - c.x) * L * 0.42
        val before = c.t
        val down = c.leap(landAt)
        if (rng.chance(0.65f)) {
            // Gone just before the paws come down.
            val (nx, nl) = next(false)
            dart(before + (down - before) * 0.8, nx, nl, if (nl > 0) 0.25 else 0.18)
            if (nl > 0) {
                c.sit(0.25)
                c.face(dotX)
            }
        } else {
            // Caught! ... and it slips out from under the paws.
            c.pin(rng.rangeF32(0.4f, 0.7f).toDouble())
        }
    }
    val off = c.t
    c.sit(0.5)
    c.home(len)
    return Plan(maxOf(len, c.t), c.segs, start, c.toyMoves, on..off, emptyList())
}

private fun chasePlan(len: Double, g: Geometry, rng: Rng, rest: Double): Plan {
    val c = Choreo(g, rng)
    val L = c.L
    var toyX = g.toyFine(rest).coerceIn(g.toyLo, g.toyHi)
    val start = toyX to 0.0
    fun bat(at: Double, dir: Double) {
        var to = toyX + dir * rng.rangeF32(2.5f, 5f) * L
        // Off a wall it comes back.
        if (to > g.toyHi) to = 2 * g.toyHi - to
        if (to < g.toyLo) to = 2 * g.toyLo - to
        to = to.coerceIn(g.toyLo, g.toyHi)
        c.toyMoves += ToyMove(at, 0.9 + abs(to - toyX) / (L * 6), toyX, 0.0, to, 0.0, roll = true)
        toyX = to
    }
    c.face(toyX)
    c.sit(0.8)
    var bouts = 0
    while (c.t < len - 3.5 || bouts == 0) {
        bouts++
        c.face(toyX)
        val dir = sign(toyX - c.x)
        if (abs(toyX - c.x) > L * 2.2) c.run(toyX - dir * L * 1.4)
        c.face(toyX)
        if (rng.chance(0.6f)) c.wiggle(rng.rangeF32(0.3f, 0.6f).toDouble())
        c.leap(toyX - sign(toyX - c.x) * L * 0.42)
        c.pin(rng.rangeF32(0.25f, 0.5f).toDouble())
        // A swat sends it off, mostly onward, sometimes back past the cat.
        bat(c.t, if (rng.chance(0.7f)) (if (c.left) -1.0 else 1.0) else (if (c.left) 1.0 else -1.0))
        c.sit(rng.rangeF32(0.15f, 0.4f).toDouble())
    }
    c.home(len)
    return Plan(maxOf(len, c.t), c.segs, start, c.toyMoves, 0.0..Double.MAX_VALUE, emptyList())
}

private fun danglePlan(len: Double, g: Geometry, rng: Rng, romp: Romp): Plan {
    val c = Choreo(g, rng)
    val L = c.L
    val kicks = c.kicks
    fun lure(local: Double): Pair<Double, Double> {
        val l = lureWith(romp.start + local, romp, g, kicks)
        // Fine column of its middle, and how far its bottom is off the floor (fine rows).
        return (l.end.first * 2.0 + 1) to ((g.floor - l.end.second - g.toyH) * 2.0)
    }
    c.sit(0.8)
    while (c.t < len - 3.0) {
        val (lx, ll) = lure(c.t + 0.4)
        c.face(lx)
        val reach = g.reachH.toDouble()
        when {
            abs(lx - c.x) > L * 1.0 -> {
                // Follow it: predict where it'll be when we get there.
                val (fx, _) = lure(c.t + abs(lx - c.x) / (2.5 * L))
                if (abs(fx - c.x) > L * 2.5) c.run(fx - sign(fx - c.x) * L * 0.3)
                else if (rng.chance(0.5f)) c.leap(fx - sign(fx - c.x) * L * 0.3) else c.walk(fx - sign(fx - c.x) * L * 0.3, 1.4)
            }
            ll < reach + 2 -> {
                // In reach standing: up on the hind legs and bat it about.
                val dur = rng.rangeF32(0.8f, 1.5f).toDouble()
                val t0 = c.t
                c.rear(dur) { t -> lure(t).first }
                var k = t0 + 0.2
                while (k < t0 + dur) {
                    kicks += Kick(k, if (rng.chance(0.5f)) 1.0 else -1.0, rng.rangeF32(0.15f, 0.3f).toDouble())
                    k += rng.rangeF32(0.3f, 0.55f)
                }
            }
            ll < reach + g.bodyH * 0.9 -> {
                // Overhead: spring up at it.
                c.wiggle(rng.rangeF32(0.2f, 0.45f).toDouble())
                val top = c.jumpUp(ll - reach + 3)
                kicks += Kick(top, if (c.left) -1.0 else 1.0, rng.rangeF32(0.35f, 0.6f).toDouble())
            }
            else -> if (rng.chance(0.5f)) c.sit(rng.rangeF32(0.4f, 0.8f).toDouble()) else c.wiggle(rng.rangeF32(0.4f, 0.8f).toDouble())
        }
    }
    c.home(len)
    return Plan(maxOf(len, c.t), c.segs, 0.0 to 0.0, emptyList(), 0.0..Double.MAX_VALUE, kicks)
}

class Romp private constructor(val kind: RompKind, val start: Double, private val nominal: Double, private val seed: Long, private val rest: Double, internal val phase: Double) {
    @Volatile private var plan: Pair<Geometry, Plan>? = null

    private fun planFor(g: Geometry): Plan {
        plan?.let { (pg, p) -> if (pg == g) return p }
        val rng = Rng(seed)
        val p = when (kind) {
            RompKind.Laser -> laserPlan(nominal, g, rng, rest)
            RompKind.Chase -> chasePlan(nominal, g, rng, rest)
            RompKind.Dangle -> danglePlan(nominal, g, rng, this)
        }
        plan = g to p
        return p
    }

    /** When it ends: its planned length in the room it was last drawn in. */
    val end: Double get() = start + (plan?.second?.len ?: nominal)

    /** Where the toy is (0..1 across the room) at time [t]. */
    fun toyAt(t: Double): Double {
        val (g, p) = plan ?: return rest.coerceIn(0.05, 0.95)
        return g.toyFrac(p.toy(t - start).first).coerceIn(0.0, 1.0)
    }

    fun rest(): Double = toyAt(end)

    fun frameAt(t: Double, g: Geometry): Frame {
        val p = planFor(g)
        val local = (t - start).coerceIn(0.0, p.len)
        val cat = p.cat(local)
        val (tx, tl, right) = p.toy(local)
        val x = if (cat.spec == null) cat.x else g.clampCat(cat.x)
        return Frame(x, cat.lift, cat.left, cat.pose, cat.spec, tx, tl, kind != RompKind.Laser || local in p.toyOn, right)
    }

    internal fun excitement(t: Double): Double {
        val local = t - start
        val len = nominal
        return smoothstep(local / 0.8) * smoothstep((len - local) / 1.2)
    }

    internal fun kicksFor(g: Geometry): List<Kick> = planFor(g).kicks

    companion object {
        fun new(kind: RompKind, start: Double, rest: Double, rng: Rng): Romp {
            val phase = rng.f32() * TAU
            val len = when (kind) {
                RompKind.Laser -> rng.rangeF32(12f, 16f)
                RompKind.Chase -> rng.rangeF32(10f, 14f)
                RompKind.Dangle -> rng.rangeF32(10f, 14f)
            }.toDouble()
            return Romp(kind, start, len, rng.nextU64(), rest, phase)
        }
    }
}

private fun rodTip(g: Geometry): Pair<Int, Int> = (g.home + g.catHw / 2 + 3).coerceIn(g.left + 2, maxOf(g.right - 3, g.left + 2)) to g.top

/** Where a dangling lure hangs at time [t]: still at rest, swooping about the room during a romp. */
fun lureAt(t: Double, romp: Romp?, g: Geometry): Lure {
    val r = romp?.takeIf { it.kind == RompKind.Dangle }
    return lureWith(t, r, g, r?.kicksFor(g) ?: emptyList())
}

private fun lureWith(t: Double, r: Romp?, g: Geometry, kicks: List<Kick>): Lure {
    val e = r?.excitement(t) ?: 0.0
    val phase = r?.phase ?: 0.0
    val rest = rodTip(g)
    // In a romp the wand sweeps about over the room.
    val span = (g.right - g.left) / 2.0
    val sweep = minOf(span * 0.6, g.catHw * 5.0)
    val tipX = (rest.first + e * sweep * (sin(0.43 * t + phase) * 0.75 + sin(0.91 * t + 2 * phase) * 0.25)).let { rnd(it) }
        .coerceIn(g.left + 2, maxOf(g.right - 3, g.left + 2))
    val tip = tipX to rest.second
    val idle = maxOf((g.catTop - tip.second) * 0.55, 2.0)
    // In play it bobs about the cat's reach: low enough to bat reared up, then up where it has to spring.
    val wave = 0.5 + 0.5 * sin(1.3 * t + phase)
    val playLift = g.reachH / 2.0 * (0.55 + 0.75 * wave)
    val deep = maxOf(minOf(g.floor - g.toyH - tip.second - playLift, g.floor - g.toyH - 1.0 - tip.second), idle)
    val rows = idle + e * (deep - idle)
    var angle = (0.18 + 0.5 * e) * sin(2.2 * t + phase) + 0.25 * e * sin(3.7 * t + 2.0 * phase)
    var bounce = 0.0
    for (k in kicks) {
        val dt = t - k.t
        if (dt < 0 || dt > 4) continue
        val decay = exp(-1.4 * dt)
        angle += k.dir * k.strength * decay * sin(5.0 * dt + 0.4)
        bounce += k.strength * 3 * decay * abs(sin(6.0 * dt))
    }
    val len = maxOf(rows - bounce, 1.0)
    val dx = rnd(2.0 * len * sin(angle))
    val dy = maxOf(rnd(len * cos(angle)), 1)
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
