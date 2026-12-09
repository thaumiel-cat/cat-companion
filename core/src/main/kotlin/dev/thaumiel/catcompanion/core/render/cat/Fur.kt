package dev.thaumiel.catcompanion.core.render.cat

import dev.thaumiel.catcompanion.core.content.CamoEffect
import dev.thaumiel.catcompanion.core.content.CatColors
import dev.thaumiel.catcompanion.core.content.Region
import dev.thaumiel.catcompanion.core.content.Rgb
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/*
 * Fur: which colour region a cell of the cat is in, and the coat marks on it.
 * Everything is worked out from where the cell sits on its part, so marks
 * stay on the tail as it swishes and keep their shape when the cat is shrunk.
 */

enum class Pattern(val key: String) {
    Solid("solid"), Tabby("tabby"), Spots("spots"), Calico("calico"), Tortie("tortie"), Tuxedo("tuxedo"), Points("points"),
    Robo("robo"), Scales("scales"), Stars("stars"), Pinstripe("pinstripe"), Speckle("speckle"), Brindle("brindle"),
    Chevron("chevron"), Crescent("crescent"), Check("check"), Weave("weave"), Marble("marble"), Ocelot("ocelot");

    companion object {
        fun parse(s: String): Pattern? = entries.firstOrNull { it.key == s }
    }
}

/** How a cat is coloured: its colours, coat pattern and any camo effect. */
data class CatPaint(
    val colors: CatColors,
    val pattern: Pattern = Pattern.Solid,
    /** How strongly pattern marks show, 0..1. */
    val strength: Double = 0.85,
    /** A camo pattern drawn over the coat (replaces the coat's own marks). */
    val camo: Pattern? = null,
    val effect: CamoEffect = CamoEffect.None,
    /** 1 opaque; less for a ghost. */
    val alpha: Double = 1.0,
    /** The level-10 variant: sparkling eyes and a sheen. */
    val shiny: Boolean = false,
    val seed: Int = 0,
)

/** Where on the cat a cell is, for patterns. */
class FurPoint(
    val kind: PartKind,
    /** The mask letter. */
    val letter: Char,
    /** On the part, in large-size cells; y doubled so units are square. */
    val x: Double,
    val y: Double,
    /** On the part, 0..1 across and down. */
    val nx: Double,
    val ny: Double,
    /** Along the tail, 0 at the root; -1 elsewhere. */
    val along: Double,
)

/** The colour region of a cell, before marks. */
fun regionAt(paint: CatPaint, f: FurPoint): Region {
    val pat = paint.pattern
    return when (f.letter) {
        'i' -> Region.InnerEar
        'c' -> Region.Chest
        'f' -> when (pat) {
            Pattern.Points -> Region.Points
            Pattern.Tuxedo, Pattern.Calico -> Region.Chest
            else -> Region.Body
        }
        'u' -> if (pat == Pattern.Points) Region.Points else Region.Body
        'p' -> if (pat == Pattern.Points) Region.Points else Region.Body
        else -> when {
            pat == Pattern.Points && f.kind == PartKind.Ear -> Region.Points
            pat == Pattern.Points && f.kind == PartKind.Tail && f.along > 0.4 -> Region.Points
            pat == Pattern.Points && f.kind == PartKind.Paw -> Region.Points
            pat == Pattern.Calico || pat == Pattern.Tortie -> {
                val off = f.kind.ordinal * 17.0
                val a = noise2(f.x * 0.11 + off, f.y * 0.11, paint.seed + 11)
                val b = noise2(f.x * 0.11, f.y * 0.11 + 7.7 + off, paint.seed + 23)
                if (pat == Pattern.Calico) {
                    when {
                        a > 0.6 -> Region.Patch
                        b > 0.6 -> Region.Patch2
                        else -> Region.Body
                    }
                } else {
                    val c = noise2(f.x * 0.35, f.y * 0.35, paint.seed + 5)
                    if (a + 0.4 * c > 0.72) Region.Patch else Region.Patch2
                }
            }
            else -> Region.Body
        }
    }
}

/** Strength (0..1) of a pattern mark at [f]. */
fun markAt(pat: Pattern, f: FurPoint, seed: Int): Double {
    val x = f.x
    val y = f.y
    val head = f.kind == PartKind.Head
    val tail = f.kind == PartKind.Tail
    // Marks don't go on chests and muzzles, and only patterns that cover everything go on paws.
    if (f.letter == 'c' || f.letter == 'i') return 0.0
    return when (pat) {
        Pattern.Solid, Pattern.Calico, Pattern.Tuxedo, Pattern.Points -> 0.0
        Pattern.Tabby -> when {
            tail -> if (f.along > 0.88 || sin(f.along * 19) > 0.35) 1.0 else 0.0
            head -> when {
                // Forehead: the classic "M", a centre stripe with a pair either side.
                f.ny < 0.32 && abs(f.nx - 0.45) < 0.22 && cos((f.nx - 0.45) * 42) > 0.55 -> 1.0
                (f.nx < 0.16 || f.nx > 0.86) && f.ny in 0.45..0.8 && sin(f.ny * 38) > 0.4 -> 1.0
                else -> 0.0
            }
            f.kind == PartKind.Ear || f.kind == PartKind.Paw || f.letter == 'f' -> 0.0
            else -> {
                val stripe = sin(0.42 * x + 1.4 * sin(0.12 * y) + 2.0 * noise2(x * 0.08, y * 0.08, seed))
                if (stripe > 0.5) 1.0 else 0.0
            }
        }
        Pattern.Spots -> {
            if (tail) return if (sin(f.along * 17) > 0.45 || f.along > 0.9) 1.0 else 0.0
            if (f.letter == 'f') return 0.0
            val k = if (head) 0.45 else 0.2
            val d = cells2(x * k, y * k, seed + 3)
            when {
                d < 0.2 -> 0.55
                d < 0.36 -> 1.0
                else -> 0.0
            }
        }
        Pattern.Tortie -> if (noise2(x * (if (head) 0.5 else 0.3), y * (if (head) 0.5 else 0.3), seed + 9) > 0.64) 1.0 else 0.0
        Pattern.Robo -> if (head) (if (abs(f.ny - 0.3) < 0.05 || abs(f.nx - 0.45) < 0.03 && f.ny < 0.3) 1.0 else 0.0)
        else if (fract(x / 7.0) < 0.12 || fract(y / 7.0) < 0.12) 1.0 else 0.0
        Pattern.Scales -> {
            val k = if (head) 0.6 else 0.36
            val row = floor(y * k)
            val dx = fract(x * k + 0.5 * row) - 0.5
            val dy = fract(y * k)
            if (abs(dy - (1 - 4 * dx * dx)) < 0.2) 1.0 else 0.0
        }
        Pattern.Stars, Pattern.Speckle -> {
            val k = if (head) 0.8 else 0.5
            val d = cells2(x * k, y * k, seed + 31)
            if (d < (if (pat == Pattern.Stars) 0.17 else 0.23)) 1.0 else 0.0
        }
        Pattern.Pinstripe -> if (sin(x * 1.1) > 0.8) 1.0 else 0.0
        Pattern.Brindle -> if (sin((x + y) * 0.7 + 3 * noise2(x * 0.15, y * 0.15, seed)) > 0.55) 1.0 else 0.0
        Pattern.Chevron -> if (sin(abs(x - 16) * 0.7 - y * 0.5) > 0.7) 1.0 else 0.0
        Pattern.Crescent -> {
            val d = cells2(x * 0.22, y * 0.22, seed + 13)
            if (d in 0.28..0.4) 1.0 else 0.0
        }
        Pattern.Check -> {
            val k = 0.3
            if ((floor(x * k).toInt() + floor(y * k).toInt()) % 2 == 0) 1.0 else 0.0
        }
        Pattern.Weave -> if ((sin(x * 0.9) > 0.5) != (sin(y * 0.9) > 0.5)) 1.0 else 0.0
        Pattern.Marble -> if (sin(x * 0.35 + 5 * noise2(x * 0.09, y * 0.09, seed + 2)) > 0.55) 1.0 else 0.0
        Pattern.Ocelot -> ocelot(f, seed, bold = false)
    }
}

/**
 * An ocelot's coat: open rosettes (dark rims, fur showing through) stretched
 * and linked into chains down the body, solid stripes on the neck, bold lines
 * from the eyes and across the forehead, small spots on the feet, and a
 * ringed tail with a dark tip. [bold] gives fewer, bigger marks.
 */
internal fun ocelot(f: FurPoint, seed: Int, bold: Boolean): Double {
    val x = f.x
    val y = f.y
    return when (f.kind) {
        PartKind.Tail -> if (f.along > 0.86 || sin(f.along * (if (bold) 15.0 else 19.0)) > 0.25) 1.0 else 0.0
        PartKind.Head -> when {
            // Two lines up the forehead and a cheek line from each eye.
            f.ny < 0.34 && listOf(0.41, 0.51).any { abs(f.nx - it) < (if (bold) 0.035 else 0.025) } -> 1.0
            (f.nx < 0.22 || f.nx > 0.8) && f.ny in 0.42..0.52 -> 1.0
            (f.nx < 0.17 || f.nx > 0.85) && f.ny in 0.6..0.68 -> 1.0
            else -> 0.0
        }
        PartKind.Ear -> if (f.ny > 0.55 && f.letter != 'i') 1.0 else 0.0
        PartKind.Paw -> if (cells2(x * 0.4, y * 0.4, seed + 17) < 0.22) 1.0 else 0.0
        else -> {
            if (f.letter == 'f') return if (cells2(x * 0.4, y * 0.4, seed + 17) < 0.22) 1.0 else 0.0
            // The neck: a few solid stripes running down from the head.
            if (f.ny < 0.2) return if (sin(x * (if (bold) 0.55 else 0.75) + 0.8) > 0.45) 1.0 else 0.0
            // Rosettes stretched down the body (which runs top to bottom when
            // sitting), so they line up in chains; only the rim is dark.
            val k = if (bold) 0.11 else 0.15
            val d = cells2(x * k * 1.5, y * k, seed + 41)
            if (d in (if (bold) 0.17..0.36 else 0.2..0.33)) 1.0 else 0.0
        }
    }
}

/** The colour of a mark on [base]: darker on light fur, lighter on dark, sparkly for stars. */
fun inkFor(pat: Pattern, base: Rgb, colors: CatColors, region: Region): Rgb = when (pat) {
    Pattern.Stars -> base.mix(Rgb(255, 250, 220), 0.8)
    Pattern.Tortie -> colors.fills[Region.Patch] ?: base.mix(Rgb(200, 110, 40), 0.7)
    else -> if (region == Region.Body && colors.outline != null && colors.outline.luminance < base.luminance) {
        base.mix(colors.outline, 0.75)
    } else CatColors.shade(base, 0.45)
}

/**
 * Coat marks for the flat style: fewer and bigger than [markAt], so they read
 * at a glance. 0 or 1. Patterns without a bold form fall back to [markAt].
 */
fun markBold(pat: Pattern, f: FurPoint, seed: Int): Double {
    val head = f.kind == PartKind.Head
    val tail = f.kind == PartKind.Tail
    if (f.letter == 'c' || f.letter == 'i') return 0.0
    return when (pat) {
        Pattern.Tabby -> when {
            tail -> if (f.along > 0.82 || sin(f.along * 13) > 0.2) 1.0 else 0.0
            f.letter == 'f' -> 0.0
            head -> when {
                // A bold "M": three short bars on the forehead, and a cheek stripe each side.
                f.ny < 0.3 && listOf(0.37, 0.45, 0.53).any { abs(f.nx - it) < 0.035 } -> 1.0
                (f.nx < 0.2 || f.nx > 0.82) && f.ny in 0.5..0.62 -> 1.0
                else -> 0.0
            }
            f.kind != PartKind.Body -> 0.0
            // A few wide bands down the body.
            else -> if (sin(0.36 * f.x + 0.9 * sin(0.09 * f.y) + 0.6) > 0.35) 1.0 else 0.0
        }
        Pattern.Ocelot -> ocelot(f, seed, bold = true)
        Pattern.Spots -> when {
            tail -> if (sin(f.along * 12) > 0.3 || f.along > 0.85) 1.0 else 0.0
            f.letter == 'f' -> 0.0
            else -> {
                val k = if (head) 0.3 else 0.13
                if (cells2(f.x * k, f.y * k, seed + 3) < 0.3) 1.0 else 0.0
            }
        }
        else -> if (markAt(pat, f, seed) >= 0.5) 1.0 else 0.0
    }
}

/** A mark colour well away from the fur it sits on: dark ink on light fur, light on dark. */
fun inkBold(pat: Pattern, base: Rgb, colors: CatColors, region: Region): Rgb = when (pat) {
    Pattern.Stars, Pattern.Tortie -> inkFor(pat, base, colors, region)
    else -> if (base.luminance > 0.12) base.mix(colors.line().mix(Rgb.BLACK, 0.3), 0.85) else base.mix(Rgb.WHITE, 0.35)
}
