package dev.thaumiel.catcompanion.core.render

import dev.thaumiel.catcompanion.core.content.Art
import dev.thaumiel.catcompanion.core.content.TRANSPARENT
import dev.thaumiel.catcompanion.core.content.WallFx
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * A living wall. Each row of the tiled pattern is shifted sideways by two
 * slow sine waves, so the wall seems to bend and ripple; now and then a band
 * of rows tears sideways (glitch). Brightness moves across the wall in waves
 * and the whole wall breathes (pulse). In colour the brightness blends
 * `color` into `glow`; in mono it switches between the dim and base roles.
 * Everything is a function of t, so pausing freezes it.
 */

/** Brightness levels; colours are quantised so the app's colour cache stays small. */
private const val LEVELS = 8

/** How bright the wall is at (x, row) at time t, 0 to 1. Exposed for tests. */
internal fun wallGlow(fx: WallFx, x: Int, row: Int, t: Double): Double {
    val s = t * fx.speed
    val wave = 0.5 + 0.5 * sin(x * 0.19 + 2.4 * sin(row * 0.17 + s * 0.7) - s * 1.3)
    val breath = 0.5 + 0.5 * sin(s * 1.9)
    return (wave * (1 - fx.pulse + fx.pulse * breath)).coerceIn(0.0, 1.0)
}

/** How far a row is pushed sideways at time t, in cells. Exposed for tests. */
internal fun wallShift(fx: WallFx, row: Int, t: Double): Int {
    val s = t * fx.speed
    var shift = fx.warp * (sin(row * 0.45 + s * 1.7) + 0.6 * sin(row * 0.13 - s))
    if (fx.glitch > 0) {
        // A band of three rows, re-rolled eight times a second.
        val h = fxHash(row / 3, 7, floor(s * 8).toLong())
        if (Math.floorMod(h, 1000) < fx.glitch * 1000) shift += (Math.floorMod(h ushr 10, 13) - 6) * 2
    }
    return shift.roundToInt()
}

private fun styleAt(fx: WallFx, glow: Double, colour: Fx, base: Style): Style {
    val from = fx.color
    if (colour == Fx.Mono || from == null) return if (glow > 0.62) Style.BASE else Style.DIM
    val k = floor(glow * (LEVELS - 1) + 0.5) / (LEVELS - 1)
    // Marked so the app keeps these exact colours: lifting the dark end for
    // readability would flatten the pulse.
    return base.copy(rgb = lerp(from, fx.glow ?: from, k), mark = true)
}

/**
 * [Grid.tile] for a living wall: [pattern] across [rect], scrolled left by
 * [dx] cells, with [fx] applied at time [t]. Cells in the darkest trough are
 * left empty so the wall seems to thin out between waves.
 */
fun Grid.tileFx(rect: Rect, pattern: Art, fx: WallFx, t: Double, colour: Fx, base: Style = Style.DIM, dx: Int = 0) {
    if (pattern.width == 0 || pattern.height == 0) return
    for (y in rect.top until rect.bottom) {
        val r = y - rect.top
        val row = pattern.rows[r % pattern.height]
        if (row.isEmpty()) continue
        val shift = wallShift(fx, r, t)
        for (x in rect.left until rect.right) {
            val ch = row.getOrElse(Math.floorMod(x - rect.left + dx + shift, pattern.width)) { ' ' }
            if (ch == ' ' || ch == TRANSPARENT) continue
            val g = wallGlow(fx, x - rect.left, r, t)
            if (g < 0.08) continue
            put(rect, x, y, ch, styleAt(fx, g, colour, base))
        }
    }
}
