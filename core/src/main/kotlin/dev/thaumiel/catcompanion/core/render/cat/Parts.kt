package dev.thaumiel.catcompanion.core.render.cat

import dev.thaumiel.catcompanion.core.content.Rgb
import dev.thaumiel.catcompanion.core.content.mirrorChar
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/*
 * Cats are hand-drawn as region masks: one letter per fine text cell (half a
 * room cell each way) saying what is there, not which character to print.
 * Parts (body, head, ears, tail, a raised paw, accessories) are placed at
 * named anchors and stacked into a Canvas; Paint.kt turns the canvas into
 * characters and colours. Masks are drawn at the large size and shrunk for
 * the smaller ones.
 *
 * Mask letters:
 *   b fur            c chest, bib and muzzle (white on many breeds)
 *   f paws           p tips (ears, tail end): darker on colourpoint breeds
 *   u face mask      i inner ear
 *   e eye            k pupil          n nose
 *   m open mouth     t tongue         w whisker (drawn only on empty space)
 *   punctuation      a line, printed as is in the line colour (mouth, toes, legs)
 *   . or space       empty
 */

typealias Pt = Pair<Int, Int>

/** What a mask cell is. */
enum class CellKind { Empty, Fill, Feature, Line, Whisker }

internal const val FILL_LETTERS = "bcfpui"
internal const val FEATURE_LETTERS = "eknmt"
internal const val LINE_CHARS = "/\\_-|()',`<>^~:;=*+\"!"

fun kindOf(c: Char): CellKind = when {
    c == ' ' -> CellKind.Empty
    c in FILL_LETTERS -> CellKind.Fill
    c in FEATURE_LETTERS -> CellKind.Feature
    c == 'w' -> CellKind.Whisker
    else -> CellKind.Line
}

/** One hand-drawn part: its cells and named anchor points. */
class Mask(val w: Int, val h: Int, val cells: CharArray, val anchors: Map<String, Pt>) {
    fun at(x: Int, y: Int): Char = if (x in 0 until w && y in 0 until h) cells[y * w + x] else ' '

    fun anchor(name: String): Pt = anchors[name] ?: error("mask has no '$name' anchor")

    /**
     * For tails: how far along each cell is from the "root" anchor, 0..1,
     * walking inside the mask. -1 for empty cells.
     */
    val along: FloatArray by lazy {
        val d = IntArray(w * h) { -1 }
        val root = anchors["root"]
        val q = ArrayDeque<Int>()
        if (root != null) {
            // Start from the filled cell nearest the root.
            var best = -1
            var bestD = Int.MAX_VALUE
            for (i in cells.indices) if (kindOf(cells[i]) == CellKind.Fill) {
                val dd = Math.abs(i % w - root.first) + Math.abs(i / w - root.second)
                if (dd < bestD) { bestD = dd; best = i }
            }
            if (best >= 0) { d[best] = 0; q.add(best) }
        }
        while (q.isNotEmpty()) {
            val i = q.removeFirst()
            val x = i % w
            val y = i / w
            for ((dx, dy) in NEIGHBOURS) {
                val nx = x + dx
                val ny = y + dy
                if (nx !in 0 until w || ny !in 0 until h) continue
                val j = ny * w + nx
                if (d[j] >= 0 || kindOf(cells[j]) == CellKind.Empty || kindOf(cells[j]) == CellKind.Whisker) continue
                d[j] = d[i] + 1
                q.add(j)
            }
        }
        val max = maxOf(d.maxOrNull() ?: 1, 1)
        FloatArray(w * h) { if (d[it] < 0) -1f else d[it].toFloat() / max }
    }

    companion object {
        private val NEIGHBOURS = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)

        /** Parse mask text: rows of cells, '.' and ' ' empty. Blank lines at either end are dropped. */
        fun parse(src: String, anchors: Map<String, Pt>, allowed: (Char) -> Boolean = { true }): Mask {
            val rows = src.split('\n').map { it.removeSuffix("\r").trimEnd() }
                .dropWhile { it.isEmpty() }.dropLastWhile { it.isEmpty() }
            val w = rows.maxOfOrNull { it.length } ?: 0
            val cells = CharArray(w * rows.size) { ' ' }
            for ((y, r) in rows.withIndex()) for ((x, c) in r.withIndex()) {
                val v = if (c == '.') ' ' else c
                if (v != ' ' && !allowed(v)) throw IllegalArgumentException("'$c' on row ${y + 1}")
                cells[y * w + x] = v
            }
            return Mask(w, rows.size, cells, anchors)
        }
    }
}

/** A base's own parts: the sitting and sleeping body, heads and raised paws. */
class BaseArt(
    val id: String,
    val sit: Mask,
    val sleep: Mask,
    /** neutral, yawn, groom. */
    val heads: Map<String, Mask>,
    /** play, groom: frames of a raised front paw. */
    val paws: Map<String, List<Mask>>,
    /** Long-haired: tufty edges. */
    val fluffy: Boolean = false,
    /** Running, side view facing right: gallop frames, played in a loop. Includes the head and ears. */
    val run: List<Mask> = emptyList(),
)

class EarArt(val id: String, val far: Mask, val near: Mask)

/** A tail frame and whether it is drawn in front of the body. */
class TailFrame(val mask: Mask, val front: Boolean)

/** [run] streams behind a running cat; null draws the sleeping tail instead. */
class TailArt(val id: String, val frames: List<TailFrame>, val sleep: TailFrame, val run: TailFrame? = null)

/**
 * Everything a breed is drawn from. [size] scales the whole cat (1 is a normal
 * cat). [moves] are the side-view poses for playing (walk, stalk, leap, ...),
 * shared by every base.
 */
class CatArt(val base: BaseArt, val ears: EarArt, val tail: TailArt, val size: Double = 1.0, val moves: Map<String, List<Mask>> = emptyMap())

/**
 * Accessory art: palette keys per fine cell (see-through '.' or ' '), at
 * the large size. [anchor] lands on the cat's anchor for the slot. A
 * punctuation key prints as itself (line art); [glyphs] pins the character
 * for a letter; other letters get a dense fill.
 */
class FineArt(val mask: Mask, val palette: Map<Char, Rgb>, val glyphs: Map<Char, Char>, val anchor: Pt)

enum class PartKind { None, Body, Head, Ear, Tail, Paw, Acc }

enum class Eyes { Open, Half, Closed }

/** Which parts make up one frame. */
data class PoseSpec(
    val sleep: Boolean = false,
    /** Running: [runFrame] picks the gallop frame (looped). */
    val run: Boolean = false,
    val runFrame: Int = 0,
    /** A side-view play pose from cat_parts/moves.toml, and which of its frames; wins over [run]. */
    val move: String? = null,
    val moveFrame: Int = 0,
    val head: String = "neutral",
    val eyes: Eyes = Eyes.Open,
    /** "play" or "groom", and which of its frames. */
    val paw: String? = null,
    val pawFrame: Int = 0,
    val tailFrame: Int = 0,
    /** Sleeping: 1 when breathing in (the back rises a cell). */
    val breath: Int = 0,
)

/** An accessory to place: its art, the cat anchor it goes on, and whether it is behind the cat. */
data class PlacedAcc(val art: FineArt, val anchor: String, val behind: Boolean)

/**
 * A composed cat: per fine cell the mask letter, which part (group) and how
 * high in the stack it is, and where the cell sits on its part (for
 * patterns, which then stay put as parts move and as the cat is shrunk).
 */
class Canvas(val w: Int, val h: Int) {
    val reg = CharArray(w * h) { ' ' }
    val group = IntArray(w * h)
    val z = IntArray(w * h)
    val kind = Array(w * h) { PartKind.None }
    /** Position on the part, in large-size cells. */
    val lx = FloatArray(w * h)
    val ly = FloatArray(w * h)
    /** Position on the part as a fraction of its size. */
    val nx = FloatArray(w * h)
    val ny = FloatArray(w * h)
    /** Along the tail, 0 at the root; -1 elsewhere. */
    val along = FloatArray(w * h) { -1f }
    /** For accessory cells, which accessory. */
    val acc = arrayOfNulls<FineArt>(w * h)
    val anchors = HashMap<String, Pair<Double, Double>>()
    /** Large-size cells per cell of this canvas (1 at large, more once shrunk). */
    var unit = 1.0

    fun idx(x: Int, y: Int) = y * w + x
    fun inside(x: Int, y: Int) = x in 0 until w && y in 0 until h
    fun filled(i: Int): Boolean = reg[i] != ' ' && reg[i] != 'w'
    fun filled(x: Int, y: Int): Boolean = inside(x, y) && filled(idx(x, y))

    internal fun copyCell(to: Int, from: Canvas, i: Int) {
        reg[to] = from.reg[i]; group[to] = from.group[i]; z[to] = from.z[i]; kind[to] = from.kind[i]
        lx[to] = from.lx[i]; ly[to] = from.ly[i]; nx[to] = from.nx[i]; ny[to] = from.ny[i]
        along[to] = from.along[i]; acc[to] = from.acc[i]
    }

    /** Bounds of the filled cells: (x0, y0, x1, y1), exclusive ends. */
    fun bounds(): IntArray {
        var x0 = w; var y0 = h; var x1 = 0; var y1 = 0
        for (y in 0 until h) for (x in 0 until w) if (filled(idx(x, y))) {
            if (x < x0) x0 = x; if (y < y0) y0 = y; if (x + 1 > x1) x1 = x + 1; if (y + 1 > y1) y1 = y + 1
        }
        return if (x1 == 0) intArrayOf(0, 0, 0, 0) else intArrayOf(x0, y0, x1, y1)
    }
}

private class Placed(
    val mask: Mask, val x: Int, val y: Int, val kind: PartKind, val group: Int, val z: Int,
    val acc: FineArt? = null, val tail: Boolean = false,
)

/** The head mask with its eyes half or fully shut. */
internal fun withEyes(m: Mask, eyes: Eyes): Mask {
    if (eyes == Eyes.Open) return m
    val cells = m.cells.copyOf()
    val seen = BooleanArray(cells.size)
    for (start in cells.indices) {
        if (seen[start] || (cells[start] != 'e' && cells[start] != 'k')) continue
        // One eye: its connected cells.
        val comp = mutableListOf<Int>()
        val q = ArrayDeque(listOf(start))
        seen[start] = true
        while (q.isNotEmpty()) {
            val i = q.removeFirst()
            comp += i
            val x = i % m.w
            val y = i / m.w
            for (dy in -1..1) for (dx in -1..1) {
                val nx = x + dx
                val ny = y + dy
                if (nx !in 0 until m.w || ny !in 0 until m.h) continue
                val j = ny * m.w + nx
                if (!seen[j] && (cells[j] == 'e' || cells[j] == 'k')) { seen[j] = true; q.add(j) }
            }
        }
        val rows = comp.map { it / m.w }
        val top = rows.min()
        val bottom = rows.max()
        val lid = if (eyes == Eyes.Closed) (top + bottom + 1) / 2 else (top + bottom) / 2
        for (i in comp) {
            val y = i / m.w
            cells[i] = when {
                y == lid -> if (eyes == Eyes.Closed) '-' else '~'
                y < lid -> 'b'
                eyes == Eyes.Closed -> 'b'
                else -> cells[i]
            }
        }
    }
    return Mask(m.w, m.h, cells, m.anchors)
}

private operator fun Pt.plus(o: Pt): Pt = (first + o.first) to (second + o.second)
private operator fun Pt.minus(o: Pt): Pt = (first - o.first) to (second - o.second)

/** Stack a cat's parts for [pose], with [accs] on their anchors, at the large size. */
fun compose(art: CatArt, pose: PoseSpec, accs: List<PlacedAcc> = emptyList()): Canvas {
    val parts = mutableListOf<Placed>()
    val anchors = HashMap<String, Pt>()
    val base = art.base
    val moveFrames = pose.move?.let { art.moves[it] }?.takeIf { it.isNotEmpty() }
    // Moves and the gallop are side on: their bodies include the head and its profile ears.
    val running = moveFrames != null || (pose.run && base.run.isNotEmpty())
    val body = when {
        pose.sleep -> base.sleep
        moveFrames != null -> moveFrames[Math.floorMod(pose.moveFrame, moveFrames.size)]
        running -> base.run[Math.floorMod(pose.runFrame, base.run.size)]
        else -> base.sit
    }
    parts += Placed(body, 0, 0, PartKind.Body, 1, 30)
    if (pose.sleep || running) {
        // The sleeping and running bodies include the head; ears and tail attach to them.
        for (k in listOf("hat", "face", "neck", "back", "centre")) body.anchors[k]?.let { anchors[k] = it }
        // A running cat is side on and draws its own ears.
        if (!running) {
            val far = body.anchor("ear_far") - art.ears.far.anchor("base")
            val near = body.anchor("ear_near") - art.ears.near.anchor("base")
            parts += Placed(art.ears.far, far.first, far.second, PartKind.Ear, 1, 10)
            parts += Placed(art.ears.near, near.first, near.second, PartKind.Ear, 1, 20)
        }
        val tf = (if (running) art.tail.run else null) ?: art.tail.sleep
        val tp = body.anchor("tail") - tf.mask.anchor("root")
        parts += Placed(tf.mask, tp.first, tp.second, PartKind.Tail, 3, if (tf.front) 60 else 15, tail = true)
    } else {
        val head = withEyes(base.heads[pose.head] ?: base.heads.getValue("neutral"), pose.eyes)
        val hp = body.anchor("head") - head.anchor("neck")
        parts += Placed(head, hp.first, hp.second, PartKind.Head, 2, 50)
        val far = hp + head.anchor("ear_far") - art.ears.far.anchor("base")
        val near = hp + head.anchor("ear_near") - art.ears.near.anchor("base")
        parts += Placed(art.ears.far, far.first, far.second, PartKind.Ear, 2, 40)
        parts += Placed(art.ears.near, near.first, near.second, PartKind.Ear, 2, 45)
        // Swishing goes back and forth through the frames.
        val frames = art.tail.frames
        val period = maxOf(2 * (frames.size - 1), 1)
        val k = Math.floorMod(pose.tailFrame, period)
        val tf = frames[if (k < frames.size) k else period - k]
        val tp = body.anchor("tail") - tf.mask.anchor("root")
        parts += Placed(tf.mask, tp.first, tp.second, PartKind.Tail, 3, if (tf.front) 60 else 15, tail = true)
        pose.paw?.let { base.paws[it] }?.takeIf { it.isNotEmpty() }?.let { fr ->
            val pm = fr[Math.floorMod(pose.pawFrame, fr.size)]
            val pp = body.anchor("paw") - pm.anchor("root")
            parts += Placed(pm, pp.first, pp.second, PartKind.Paw, 4, 70)
        }
        for (k in listOf("hat", "face")) head.anchors[k]?.let { anchors[k] = hp + it }
        for (k in listOf("neck", "back")) body.anchors[k]?.let { anchors[k] = it }
    }
    for ((i, a) in accs.withIndex()) {
        val at = anchors[a.anchor] ?: continue
        val p = at - a.art.anchor
        parts += Placed(a.art.mask, p.first, p.second, PartKind.Acc, 10 + i, if (a.behind) 5 + i else 80 + i, acc = a.art)
    }

    val x0 = parts.minOf { it.x }
    // A spare row on top of a sleeping cat, for breathing in.
    val y0 = parts.minOf { it.y } - (if (pose.sleep) 1 else 0)
    val x1 = parts.maxOf { it.x + it.mask.w }
    val y1 = parts.maxOf { it.y + it.mask.h }
    val c = Canvas(x1 - x0, y1 - y0)
    for (p in parts.sortedBy { it.z }) {
        val along = if (p.tail) p.mask.along else null
        for (my in 0 until p.mask.h) for (mx in 0 until p.mask.w) {
            val ch = p.mask.cells[my * p.mask.w + mx]
            if (ch == ' ') continue
            val i = c.idx(p.x - x0 + mx, p.y - y0 + my)
            // Whiskers only go on empty space; anything else covers what is below.
            if (ch == 'w' && c.reg[i] != ' ') continue
            c.reg[i] = ch
            c.group[i] = if (ch == 'w') 0 else p.group
            c.z[i] = p.z
            c.kind[i] = p.kind
            c.lx[i] = mx.toFloat()
            c.ly[i] = my.toFloat()
            c.nx[i] = mx / maxOf(p.mask.w - 1f, 1f)
            c.ny[i] = my / maxOf(p.mask.h - 1f, 1f)
            c.along[i] = along?.get(my * p.mask.w + mx) ?: -1f
            c.acc[i] = p.acc
        }
    }
    if (pose.sleep && pose.breath > 0) breathe(c)
    for ((k, v) in anchors) c.anchors[k] = (v.first - x0).toDouble() to (v.second - y0).toDouble()
    // Where the cat meets the floor: the bottom of the body.
    c.anchors["floor"] = 0.0 to (body.h - y0).toDouble()
    return c
}

/** Breathing in: the top of the sleeping body (not the head end) rises a cell. */
private fun breathe(c: Canvas) {
    val b = c.bounds()
    val cols = (b[0] until b[2]).filter { x ->
        val top = (0 until c.h).firstOrNull { y -> c.filled(c.idx(x, y)) } ?: return@filter false
        c.kind[c.idx(x, top)] == PartKind.Body
    }
    if (cols.size < 4) return
    // The middle stretch of the back only.
    val lo = cols[cols.size / 5]
    val hi = cols[cols.size - 1 - cols.size / 4]
    for (x in lo..hi) {
        val top = (0 until c.h).firstOrNull { y -> c.filled(c.idx(x, y)) } ?: continue
        if (top == 0 || c.kind[c.idx(x, top)] != PartKind.Body) continue
        c.copyCell(c.idx(x, top - 1), c, c.idx(x, top))
        // The cell that was the edge becomes plain fur below the new edge.
        if (kindOf(c.reg[c.idx(x, top)]) != CellKind.Fill) c.reg[c.idx(x, top)] = 'b'
    }
}

/** Priority of a letter when shrinking: features and lines survive over fur. */
private fun priority(ch: Char): Int = when (kindOf(ch)) {
    CellKind.Feature -> if (ch == 'k') 6 else 5
    CellKind.Line -> 3
    CellKind.Fill -> if (ch == 'i') 2 else 1
    else -> 0
}

/**
 * The canvas at [scale] (below 1 shrinks). Each new cell looks at the block
 * of old cells it covers, and blocks never overlap, so an eye or a nose is
 * never drawn twice: empty if mostly empty, else its eye, nose or line
 * if one is there, else the most common letter.
 */
fun resample(c: Canvas, scale: Double): Canvas {
    if (scale == 1.0) return c
    val w = maxOf(1, ceil(c.w * scale).toInt())
    val h = maxOf(1, ceil(c.h * scale).toInt())
    val out = Canvas(w, h)
    out.unit = c.unit / scale
    val counts = IntArray(128)
    for (y in 0 until h) for (x in 0 until w) {
        val sx0 = floor(x / scale).toInt().coerceIn(0, c.w - 1)
        val sy0 = floor(y / scale).toInt().coerceIn(0, c.h - 1)
        val sx1 = maxOf(sx0 + 1, minOf(c.w, floor((x + 1) / scale).toInt()))
        val sy1 = maxOf(sy0 + 1, minOf(c.h, floor((y + 1) / scale).toInt()))
        java.util.Arrays.fill(counts, 0)
        var total = 0
        var filled = 0
        var whisker = -1
        var bestPri = -1
        var bestPriIdx = -1
        for (sy in sy0 until sy1) for (sx in sx0 until sx1) {
            val i = c.idx(sx, sy)
            total++
            val ch = c.reg[i]
            if (ch == 'w') { whisker = i; continue }
            if (ch == ' ') continue
            filled++
            if (ch.code < 128) counts[ch.code]++
            val p = priority(ch)
            if (p > bestPri || (p == bestPri && c.z[i] > c.z[bestPriIdx])) { bestPri = p; bestPriIdx = i }
        }
        val o = out.idx(x, y)
        if (filled * 2 < total) {
            // Mostly empty: keep a whisker if there was one.
            if (whisker >= 0 && filled == 0 && scale > 0.6) out.copyCell(o, c, whisker)
            continue
        }
        // Eyes and noses always survive; a line wins if it covers a fair part of the block; otherwise the commonest letter.
        val src = if (bestPri >= 5 || (bestPri >= 3 && counts[c.reg[bestPriIdx].code] * 4 >= total)) bestPriIdx else {
            var best = -1
            var bestN = -1
            var bestZ = -1
            for (sy in sy0 until sy1) for (sx in sx0 until sx1) {
                val i = c.idx(sx, sy)
                val ch = c.reg[i]
                if (ch == ' ' || ch == 'w') continue
                val n = counts[ch.code]
                if (n > bestN || (n == bestN && c.z[i] > bestZ)) { best = i; bestN = n; bestZ = c.z[i] }
            }
            best
        }
        out.copyCell(o, c, src)
    }
    for ((k, v) in c.anchors) out.anchors[k] = v.first * scale to v.second * scale
    return out
}

/** The canvas mirrored left to right, lines flipped to match. */
fun mirror(c: Canvas): Canvas {
    val out = Canvas(c.w, c.h)
    out.unit = c.unit
    for (y in 0 until c.h) for (x in 0 until c.w) {
        val o = out.idx(c.w - 1 - x, y)
        out.copyCell(o, c, c.idx(x, y))
        if (kindOf(out.reg[o]) == CellKind.Line) out.reg[o] = mirrorChar(out.reg[o])
    }
    for ((k, v) in c.anchors) out.anchors[k] = (c.w - 1 - v.first) to v.second
    return out
}

internal fun Double.cell(): Int = roundToInt()
