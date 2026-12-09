package dev.thaumiel.catcompanion.core.render

import dev.thaumiel.catcompanion.core.content.Art
import dev.thaumiel.catcompanion.core.content.TRANSPARENT
import dev.thaumiel.catcompanion.core.content.WallFx
import kotlin.math.abs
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

/** How bright the wall's waves are at (x, row) at time t, 0 to 1. Exposed for tests. */
internal fun wallGlow(fx: WallFx, x: Int, row: Int, t: Double): Double {
    val s = t * fx.speed
    val wave = 0.5 + 0.5 * sin(x * 0.19 + 2.4 * sin(row * 0.17 + s * 0.7) - s * 1.3)
    val breath = 0.5 + 0.5 * sin(s * 1.9)
    return (wave * (1 - fx.pulse + fx.pulse * breath)).coerceIn(0.0, 1.0)
}

private fun styleAt(fx: WallFx, bright: Double, colour: Fx, base: Style): Style {
    val from = fx.color
    if (colour == Fx.Mono || from == null) return when {
        bright > 1.15 -> Style.ACCENT
        bright > 0.62 -> Style.BASE
        else -> Style.DIM
    }
    val glow = fx.glow ?: from
    val k = floor(bright.coerceIn(0.0, HOT) / HOT * (LEVELS - 1) + 0.5) / (LEVELS - 1) * HOT
    val rgb = if (k <= 1.0) lerp(from, glow, k) else lerp(glow, fx.hot ?: glow, (k - 1.0) / (HOT - 1.0))
    // Marked so the app keeps these exact colours: lifting the dark end for
    // readability would flatten the pulse.
    return base.copy(rgb = rgb, mark = true)
}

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
            var bright = wallGlow(fx, c, r, t)

            // Falling code: the column's pattern streams down, with a bright head.
            if (fx.cascade > 0) {
                val ch = fxHash(c + dx, 97, 3)
                if (chance(ch, fx.cascade)) {
                    val rate = 5.0 + Math.floorMod(ch ushr 10, 9)
                    val fall = floor(s * rate).toInt()
                    row = r - fall
                    val head = Math.floorMod(fall + (ch ushr 6), h + 10)
                    val behind = head - r
                    bright = maxOf(bright, 0.45)
                    if (behind in 0..4) bright = maxOf(bright, 1.5 - behind * 0.22)
                }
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
            put(rect, x, y, ch, styleAt(fx, bright, colour, base))
        }
    }
}

/** For tests: how far the surge pushes at a cell. */
internal fun surgePush(fx: WallFx, w: Int, h: Int, x: Int, row: Int, t: Double): Double =
    push(surgeAt(fx, w, h, t * fx.speed), x, row)

/** For tests: whether any cell in a rect is lit hotter than the glow colour. */
internal fun anyHot(g: Grid, fx: WallFx): Boolean {
    val glow = fx.glow ?: return false
    val hot = fx.hot ?: return false
    for (y in 0 until g.height) for (x in 0 until g.width) {
        val c = g.style(x, y).rgb ?: continue
        if (c != glow && abs(c.g - hot.g) < abs(glow.g - hot.g)) return true
    }
    return false
}
