package dev.thaumiel.catcompanion.core.render.cat

import kotlin.math.floor
import kotlin.math.sqrt

/* Small deterministic noise helpers for coat patterns and glyph variety. */

internal fun clamp01(x: Double) = x.coerceIn(0.0, 1.0)
internal fun smooth(x: Double): Double = clamp01(x).let { it * it * (3 - 2 * it) }
internal fun mix(a: Double, b: Double, k: Double) = a + (b - a) * k
internal fun fract(x: Double) = x - floor(x)

/** Deterministic hash of integer coordinates to 0..1. */
internal fun hash3(x: Int, y: Int, z: Int, seed: Int = 0): Double {
    var h = x * 374761393 + y * 668265263 + z * 1274126177 + seed * 1442695041
    h = (h xor (h ushr 13)) * 1274126177
    h = h xor (h ushr 16)
    return (h and 0xffffff) / 16777216.0
}

/** Smooth value noise in 2D, 0..1. */
internal fun noise2(x: Double, y: Double, seed: Int = 0): Double {
    val xi = floor(x).toInt()
    val yi = floor(y).toInt()
    val xf = x - xi
    val yf = y - yi
    val u = xf * xf * (3 - 2 * xf)
    val v = yf * yf * (3 - 2 * yf)
    fun h(a: Int, b: Int) = hash3(xi + a, yi + b, 0, seed)
    return mix(mix(h(0, 0), h(1, 0), u), mix(h(0, 1), h(1, 1), u), v)
}

/** Distance to the nearest jittered feature point (cellular noise), in cell units. */
internal fun cells2(x: Double, y: Double, seed: Int): Double {
    val xi = floor(x).toInt()
    val yi = floor(y).toInt()
    var best = 9.0
    for (a in -1..1) for (b in -1..1) {
        val px = xi + a + hash3(xi + a, yi + b, 0, seed)
        val py = yi + b + hash3(xi + a, yi + b, 0, seed + 1)
        val d = (px - x) * (px - x) + (py - y) * (py - y)
        if (d < best) best = d
    }
    return sqrt(best)
}
