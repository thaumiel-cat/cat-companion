package dev.thaumiel.catcompanion.core.render

import dev.thaumiel.catcompanion.core.content.CamoEffect
import dev.thaumiel.catcompanion.core.content.Rgb
import kotlin.math.floor
import kotlin.math.sin

/* Animated camo effects (src/render/fx.rs), applied per cell on the cat. */

/** Whether effects may use colour: Rgb normally, Mono when camo colours are off. */
enum class Fx {
    Mono, Rgb;

    fun color(c: dev.thaumiel.catcompanion.core.content.Rgb): dev.thaumiel.catcompanion.core.content.Rgb? = if (this == Mono) null else c
}

internal fun fxHash(x: Int, y: Int, k: Long): Int {
    var h = (x * 0x9E3779B1.toInt()) xor (y * 0x85EBCA77.toInt()) xor (k.toInt() * 0xC2B2AE3D.toInt())
    h = h xor (h ushr 15)
    h *= 0x2C1B3C6D
    return h xor (h ushr 13)
}

private fun remEuclid(a: Double, b: Double): Double = ((a % b) + b) % b

private fun u8(v: Double): Int = v.toInt().coerceIn(0, 255)

internal fun hsv(h0: Double, s: Double, v: Double): Rgb {
    val h = remEuclid(h0, 1.0) * 6.0
    val i = floor(h).toInt()
    val f = h - i
    val p = v * (1.0 - s)
    val q = v * (1.0 - s * f)
    val t = v * (1.0 - s * (1.0 - f))
    val (r, g, b) = when (i) {
        0 -> Triple(v, t, p)
        1 -> Triple(q, v, p)
        2 -> Triple(p, v, t)
        3 -> Triple(p, q, v)
        4 -> Triple(t, p, v)
        else -> Triple(v, p, q)
    }
    return Rgb(u8(r * 255.0), u8(g * 255.0), u8(b * 255.0))
}

internal fun lerp(a: Rgb, b: Rgb, k0: Double): Rgb {
    val k = k0.coerceIn(0.0, 1.0)
    fun m(x: Int, y: Int) = rnd(x + (y - x) * k)
    return Rgb(m(a.r, b.r), m(a.g, b.g), m(a.b, b.b))
}

/** Style for one cell of the cat at art position (x, y), time [t] seconds. */
fun fxStyle(effect: CamoEffect, base: Style, fx: Fx, x: Int, y: Int, t: Double, ch: Char): Style {
    if (effect == CamoEffect.None || ch == ' ') return base
    val bold = base.bold()
    fun paint(c: Rgb): Style? = fx.color(c)?.let { bold.fg(it) }
    return when (effect) {
        CamoEffect.None -> base
        CamoEffect.Gilded -> {
            val band = remEuclid(x + y * 0.5 - t * 10.0, 28.0) < 3.0
            paint(if (band) Rgb(255, 240, 160) else Rgb(222, 170, 40)) ?: if (band) bold.reversed() else bold
        }
        CamoEffect.Opaline -> {
            val twinkle = Integer.remainderUnsigned(fxHash(x, y, (t * 2.0).toLong()), 9) == 0
            val rgb = when {
                twinkle && Integer.remainderUnsigned(fxHash(x, y, 7), 2) == 0 -> Rgb(255, 196, 228)
                twinkle -> Rgb(186, 240, 255)
                else -> Rgb(226, 230, 238)
            }
            paint(rgb) ?: if (twinkle) bold.reversed() else base
        }
        CamoEffect.Prismatic -> {
            val h = x * 0.07 + y * 0.11 - t * 0.3
            paint(hsv(h, 0.6, 1.0)) ?: if (remEuclid(h * 4.0, 2.0) < 1.0) bold else base.dimmed()
        }
        CamoEffect.Nebula -> {
            val sparkle = Integer.remainderUnsigned(fxHash(x, y, (t * 3.0).toLong()), 11) == 0
            val k = 0.5 + 0.5 * sin(x * 0.25 + y * 0.4 + t * 0.6)
            val rgb = when {
                sparkle -> Rgb(255, 255, 255)
                k < 0.5 -> lerp(Rgb(60, 40, 140), Rgb(40, 110, 230), k * 2.0)
                else -> lerp(Rgb(40, 110, 230), Rgb(190, 70, 210), k * 2.0 - 1.0)
            }
            paint(rgb) ?: if (sparkle) bold else base.dimmed()
        }
    }
}
