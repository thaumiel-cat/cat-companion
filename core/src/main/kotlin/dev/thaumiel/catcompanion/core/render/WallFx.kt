package dev.thaumiel.catcompanion.core.render

import dev.thaumiel.catcompanion.core.content.Art
import dev.thaumiel.catcompanion.core.content.TRANSPARENT
import dev.thaumiel.catcompanion.core.content.WallFx
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * A living wall, built from a tiled pattern and a stack of effects, all
 * functions of (cell, t) so the same moment always draws the same wall and
 * pausing freezes it:
 *
 *   warp     rows bend sideways on slow sine waves, with a choppy jitter
 *   glitch   a band of rows jumps sideways for a moment
 *   surge    something presses from behind: the wall bulges out from a point
 *            and flares hot, then sags back; a new point every few seconds
 *   cascade  some columns stream downward like falling code, each with a
 *            bright head
 *   smear    a stretch of a row (or, less often, a column) smears into one
 *            stretched character fading from hot to dark, like sorted pixels
 *   dropout  blocks of the wall cut out to black for a moment
 *   pulse    the whole wall breathes brighter and darker
 *
 * Brightness runs 0 (gone) to 1 (glow) and up to 1.6 (hot). In colour it
 * blends color -> glow -> hot; in mono it picks dim, base or accent.
 */

/** Colour steps; colours are quantised so the app's colour cache stays small. */
private const val LEVELS = 10
private const val HOT = 1.6

/** Re-rolled [rate] times a second: a fresh random number per (a, b) slot. */
private fun roll(a: Int, b: Int, salt: Int, s: Double, rate: Double): Int =
    Math.floorMod(fxHash(a * 31 + salt, b, floor(s * rate).toLong() * 7 + salt), 1 shl 20)

private fun chance(r: Int, p: Double) = Math.floorMod(r, 1000) < p * 1000

/** Where the current surge presses from, how hard (0 to 1), as of time [s]. */
internal class Surge(val cx: Double, val cy: Double, val strength: Double, val radius: Double)

internal fun surgeAt(fx: WallFx, w: Int, h: Int, s: Double): Surge? {
    if (fx.surge <= 0 || w <= 0 || h <= 0) return null
    val period = 2.6
    val epoch = floor(s / period).toLong()
    val p = s / period - epoch
    // A sharp hit, then a slow sag.
    val env = if (p < 0.08) p / 0.08 else exp(-(p - 0.08) * 3.2)
    val hx = Math.floorMod(fxHash(epoch.toInt(), 11, 3), 1000) / 1000.0
    val hy = Math.floorMod(fxHash(epoch.toInt(), 13, 5), 1000) / 1000.0
    return Surge(w * (0.15 + 0.7 * hx), h * (0.2 + 0.6 * hy), fx.surge * env, maxOf(h * 0.55, w * 0.3))
}

/** How hard the surge pushes at (x, row), 0 to its strength. */
private fun push(sg: Surge?, x: Int, row: Int): Double {
    if (sg == null) return 0.0
    // Cells are about twice as tall as wide.
    val d = sqrt(((x - sg.cx) / 2.0).let { it * it } + (row - sg.cy).let { it * it }) / (sg.radius / 2)
    val k = (1 - d).coerceAtLeast(0.0)
    return sg.strength * k * k
}

/** How far a row is pushed sideways at time t, in cells (before the surge). Exposed for tests. */
internal fun wallShift(fx: WallFx, row: Int, t: Double): Int {
    val s = t * fx.speed
    var shift = fx.warp * (sin(row * 0.45 + s * 1.7) + 0.6 * sin(row * 0.13 - s))
    if (fx.glitch > 0) {
        // Choppy jitter: pairs of rows step to a new offset twelve times a second.
        val j = roll(row / 2, 1, 17, s, 12.0)
        if (chance(j, fx.glitch * 3)) shift += (Math.floorMod(j ushr 10, 5) - 2) * fx.warp
        // A band of three rows jumps hard.
        val h = roll(row / 3, 7, 0, s, 8.0)
        if (chance(h, fx.glitch)) shift += (Math.floorMod(h ushr 10, 13) - 6) * 2
    }
    return shift.roundToInt()
}

/** The style for each brightness step, from gone (0) to hot. */
private fun levelStyles(fx: WallFx, colour: Fx, base: Style): Array<Style> = Array(LEVELS) { i ->
    val k = i.toDouble() / (LEVELS - 1) * HOT
    val from = fx.color
    if (colour == Fx.Mono || from == null) {
        when {
            k > 1.15 -> Style.ACCENT
            k > 0.62 -> Style.BASE
            else -> Style.DIM
        }
    } else {
        val glow = fx.glow ?: from
        val rgb = if (k <= 1.0) lerp(from, glow, k) else lerp(glow, fx.hot ?: glow, (k - 1.0) / (HOT - 1.0))
        // Marked so the app keeps these exact colours: lifting the dark end for
        // readability would flatten the pulse.
        base.copy(rgb = rgb, mark = true)
    }
}

private fun level(bright: Double): Int = floor(bright.coerceIn(0.0, HOT) / HOT * (LEVELS - 1) + 0.5).toInt()

/**
 * [Grid.tile] for a living wall: [pattern] across [rect], scrolled left by
 * [dx] cells, with [fx] applied at time [t]. Cells in the darkest troughs
 * and dropouts are left empty.
 */
fun Grid.tileFx(rect: Rect, pattern: Art, fx: WallFx, t: Double, colour: Fx, base: Style = Style.DIM, dx: Int = 0) {
    if (pattern.width == 0 || pattern.height == 0 || rect.width <= 0 || rect.height <= 0) return
    val s = t * fx.speed
    val w = rect.width
    val h = rect.height
    val sg = surgeAt(fx, w, h, s)
    val styles = levelStyles(fx, colour, base)
    // The whole wall breathes together.
    val breath = 1 - fx.pulse + fx.pulse * (0.5 + 0.5 * sin(s * 1.9))
    val drift = s * 1.3

    // Falling code, per column: how far it has fallen (or -1 for a still column) and where its head is.
    val fall = IntArray(w) { -1 }
    val head = IntArray(w)
    if (fx.cascade > 0) for (c in 0 until w) {
        val ch = fxHash(c + dx, 97, 3)
        if (!chance(ch, fx.cascade)) continue
        fall[c] = floor(s * (5.0 + Math.floorMod(ch ushr 10, 9))).toInt()
        head[c] = Math.floorMod(fall[c] + (ch ushr 6), h + 10)
    }

    fun charAt(col: Int, row: Int): Char {
        val line = pattern.rows[Math.floorMod(row, pattern.height)]
        return line.getOrElse(Math.floorMod(col, pattern.width)) { ' ' }
    }

    // Smears for this moment: per pair of rows, a stretch [start, start+len).
    val rowSmear = IntArray(h) { -1 }
    val rowSmearLen = IntArray(h)
    if (fx.smear > 0) for (b in 0 until (h + 1) / 2) {
        val r = roll(b, 2, 29, s, 10.0)
        if (!chance(r, fx.smear)) continue
        val len = 6 + Math.floorMod(r ushr 10, maxOf(w / 2, 1))
        val start = Math.floorMod(r ushr 4, maxOf(w - 3, 1))
        for (row in b * 2 until minOf(b * 2 + 2, h)) { rowSmear[row] = start; rowSmearLen[row] = len }
    }

    for (r in 0 until h) {
        val rowShift = wallShift(fx, r, t)
        val rowPhase = 2.4 * sin(r * 0.17 + s * 0.7) - drift
        for (c in 0 until w) {
            val x = rect.left + c
            val y = rect.top + r

            // Dropout: 6x3 blocks cut to black.
            if (fx.dropout > 0 && chance(roll(c / 6, r / 3, 41, s, 5.0), fx.dropout)) continue

            val p = push(sg, c, r)
            // The surge shoves cells away from where it presses.
            val bulge = if (sg == null) 0 else (sign(c - sg.cx) * p * 10).roundToInt()
            var col = c + dx + rowShift - bulge
            var row = r
            var bright = (0.5 + 0.5 * sin(c * 0.19 + rowPhase)) * breath

            // Falling code: the column's pattern streams down, with a bright head.
            if (fall[c] >= 0) {
                row = r - fall[c]
                val behind = head[c] - r
                bright = maxOf(bright, 0.45)
                if (behind in 0..4) bright = maxOf(bright, 1.5 - behind * 0.22)
            }

            // Vertical smear: a column segment repeats the character at its top.
            if (fx.smear > 0) {
                val v = roll(c / 2, r / 8, 53, s, 7.0)
                if (chance(v, fx.smear * 0.35)) {
                    val top = (r / 8) * 8
                    row = top - Math.floorMod(floor(s * 6).toInt(), pattern.height)
                    bright = maxOf(bright, 1.2 - (r - top) * 0.12)
                }
            }

            var ch = charAt(col, row)

            // Horizontal smear: one stretched character, hot at the start, fading out.
            val st = rowSmear[r]
            if (st >= 0 && c >= st && c < st + rowSmearLen[r]) {
                bright = HOT - (c - st).toDouble() / rowSmearLen[r] * 1.1
                ch = if (bright > 1.0) '=' else '-'
            }

            if (ch == ' ' || ch == TRANSPARENT) continue
            bright += p * 1.6
            if (bright < 0.08) continue
            put(rect, x, y, ch, styles[level(bright)])
        }
    }
}
