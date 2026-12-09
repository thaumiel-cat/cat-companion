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

/*
 * Play with toys (Android). The room zooms out (the app's camera) and the cat,
 * side on, walks over to the toy, swats it once and walks back to the middle:
 * a ball rolls off, the laser dot flicks away and goes out, and a lure on a
 * wand gets batted from up on the hind legs. No leaps or crouches.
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

/** Walking pace, in body lengths a second. */
private const val WALK = 1.2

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

    /** One swat at the floor in front: paws come down on the toy, then back to standing. */
    fun swat() {
        stand()
        val x0 = x
        val l = left
        // Standing as the walk left it (legs mid-stride), or square if it didn't need to walk.
        val legs = segs.lastOrNull()?.let { it.at(it.dur).spec }?.takeIf { it.move == "walk" } ?: move("walk", 0)
        add(0.12) { CatAt(x0, 0.0, l, Pose.Sit, legs) }
        add(0.3) { CatAt(x0, 0.0, l, Pose.Sit, move("pin", 0)) }
        add(0.15) { CatAt(x0, 0.0, l, Pose.Sit, legs) }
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

    /** Walk back to where it sits, then sit facing the room until [len] (a moment at least). */
    fun home(len: Double = 0.0) {
        // Stand where sitting down puts the face at home, facing the way it came (no turning on the spot).
        stand()
        val far = abs(g.home * 2.0 - x) > L * 0.3
        val faceLeft = if (far) g.home * 2.0 < x else left
        val h = g.home * 2.0 - (if (faceLeft) -1 else 1) * L * 0.18
        if (abs(h - x) > 0.5) walk(h, WALK, turn = far)
        left = faceLeft
        x = h
        sit(maxOf(len - t, 0.3))
    }
}

/** How far from a toy the cat stands to swat it: its balance point, so the forepaws land on the toy. */
private const val SWAT_REACH = 0.42

/** A beat, then a walk to stand by [toyX] (fine columns) facing it. */
private fun Choreo.walkTo(toyX: Double) {
    face(toyX)
    sit(rng.rangeF32(0.6f, 1.0f).toDouble())
    walk(toyX - sign(toyX - x) * L * SWAT_REACH, WALK)
    face(toyX)
}

/** The laser dot: walk over, swat at it, it flicks away and goes off, walk back. */
private fun laserPlan(g: Geometry, rng: Rng, rest: Double): Plan {
    val c = Choreo(g, rng)
    val dotX = g.toyFine(rest).coerceIn(g.toyLo, g.toyHi)
    c.walkTo(dotX)
    val hit = c.t
    c.swat()
    // It slips out from under the paw, away from the cat, and goes off.
    var away = dotX + (if (c.left) -1 else 1) * c.L * rng.rangeF32(1f, 1.8f)
    if (away < g.toyLo || away > g.toyHi) away = dotX - (if (c.left) -1 else 1) * c.L * 1.2
    val flick = hit + 0.12
    c.toyMoves += ToyMove(flick, 0.2, dotX, 0.0, away.coerceIn(g.toyLo, g.toyHi), 0.0, roll = false)
    c.sit(rng.rangeF32(0.4f, 0.7f).toDouble())
    c.home()
    return Plan(c.t, c.segs, dotX to 0.0, c.toyMoves, 0.3..flick + 0.2, emptyList())
}

/** A toy on the floor: walk over, one swat sends it rolling a little way, watch it, walk back. */
private fun chasePlan(g: Geometry, rng: Rng, rest: Double): Plan {
    val c = Choreo(g, rng)
    val toyX = g.toyFine(rest).coerceIn(g.toyLo, g.toyHi)
    c.walkTo(toyX)
    val hit = c.t + 0.12
    c.swat()
    // Onward, away from the cat; off a wall it comes back.
    var to = toyX + (if (c.left) -1 else 1) * rng.rangeF32(1f, 2f) * c.L
    if (to > g.toyHi) to = 2 * g.toyHi - to
    if (to < g.toyLo) to = 2 * g.toyLo - to
    to = to.coerceIn(g.toyLo, g.toyHi)
    c.toyMoves += ToyMove(hit, 0.8 + abs(to - toyX) / (c.L * 6), toyX, 0.0, to, 0.0, roll = true)
    c.sit(rng.rangeF32(0.6f, 1.0f).toDouble())
    c.home()
    return Plan(c.t, c.segs, toyX to 0.0, c.toyMoves, 0.0..Double.MAX_VALUE, emptyList())
}

/** A lure on a wand: walk to where it will be, rear up and swat it once, walk back. */
private fun danglePlan(len: Double, g: Geometry, rng: Rng, romp: Romp): Plan {
    val c = Choreo(g, rng)
    val kicks = c.kicks
    fun lureX(local: Double) = lureWith(romp.start + local, romp, g, kicks).end.first * 2.0 + 1
    c.sit(rng.rangeF32(0.8f, 1.2f).toDouble())
    // Aim for where it will be on arrival: a second guess with the walk the first one needs.
    var aim = lureX(c.t)
    repeat(2) { aim = lureX(c.t + abs(aim - c.x) / (WALK * c.L)) }
    c.walk(aim - sign(aim - c.x) * c.L * 0.3, WALK)
    c.face(lureX(c.t))
    val t0 = c.t
    c.rear(0.7) { t -> lureX(t) }
    kicks += Kick(t0 + 0.3, if (c.left) -1.0 else 1.0, rng.rangeF32(0.3f, 0.5f).toDouble())
    c.home(len)
    return Plan(maxOf(len, c.t), c.segs, 0.0 to 0.0, emptyList(), 0.0..Double.MAX_VALUE, kicks)
}

class Romp private constructor(val kind: RompKind, val start: Double, private val nominal: Double, private val seed: Long, private val rest: Double, internal val phase: Double) {
    @Volatile private var plan: Pair<Geometry, Plan>? = null

    private fun planFor(g: Geometry): Plan {
        plan?.let { (pg, p) -> if (pg == g) return p }
        val rng = Rng(seed)
        val p = when (kind) {
            RompKind.Laser -> laserPlan(g, rng, rest)
            RompKind.Chase -> chasePlan(g, rng, rest)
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
            // Floor toys end when the cat is home again; this is only a guess until the room is known. The lure
            // swings for this long, so the cat gets there and back while it is still swinging.
            val len = when (kind) {
                RompKind.Laser, RompKind.Chase -> 7f
                RompKind.Dangle -> rng.rangeF32(8f, 10f)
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
