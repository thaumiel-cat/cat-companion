package dev.thaumiel.catcompanion.core.render.cat

import dev.thaumiel.catcompanion.core.content.CamoEffect
import dev.thaumiel.catcompanion.core.content.CatColors
import dev.thaumiel.catcompanion.core.content.CatStyle
import dev.thaumiel.catcompanion.core.content.Region
import dev.thaumiel.catcompanion.core.content.Rgb
import dev.thaumiel.catcompanion.core.render.Fx
import dev.thaumiel.catcompanion.core.render.Style
import dev.thaumiel.catcompanion.core.render.fxStyle

/*
 * Turning a composed Canvas into characters, like a picture turned into
 * ASCII art: fur is a dense fill whose characters get heavier toward the
 * middle of each part (so parts look rounded), edges get a dotted line, and
 * eyes, nose and mouth get their own characters.
 */

/** Characters and styles for every cell of a canvas; ' ' cells are see-through. */
class CatImage(val w: Int, val h: Int, val chars: CharArray, val styles: Array<Style>)

/** Fill characters from light to heavy. */
private val RAMP = arrayOf(":;", "+=;", "*+=", "xo*", "xoae", "%&$", "#@8%", "@#8")

private fun ramp(tone: Double, h: Double): Char {
    val r = RAMP[(tone.coerceIn(0.0, 0.999) * RAMP.size).toInt()]
    return r[(h * r.length).toInt().coerceIn(0, r.length - 1)]
}

/**
 * Distance from each filled cell to the edge of its part, in cell widths
 * (a cell is about twice as tall as it is wide, so a step down counts 2).
 */
private fun edgeDistance(c: Canvas): FloatArray {
    val big = 1e6f
    val d = FloatArray(c.w * c.h) { i -> if (c.filled(i)) big else 0f }
    fun same(i: Int, j: Int) = c.filled(j) && c.group[j] == c.group[i]
    fun relax(i: Int, x: Int, y: Int, cost: Float) {
        if (!c.inside(x, y)) { d[i] = minOf(d[i], cost); return }
        val j = c.idx(x, y)
        d[i] = minOf(d[i], if (same(i, j)) d[j] + cost else cost)
    }
    for (y in 0 until c.h) for (x in 0 until c.w) {
        val i = c.idx(x, y)
        if (!c.filled(i)) continue
        relax(i, x - 1, y, 1f); relax(i, x, y - 1, 2f); relax(i, x - 1, y - 1, 2.2f); relax(i, x + 1, y - 1, 2.2f)
    }
    for (y in c.h - 1 downTo 0) for (x in c.w - 1 downTo 0) {
        val i = c.idx(x, y)
        if (!c.filled(i)) continue
        relax(i, x + 1, y, 1f); relax(i, x, y + 1, 2f); relax(i, x + 1, y + 1, 2.2f); relax(i, x - 1, y + 1, 2.2f)
    }
    return d
}

/** Whether the cell at (x, y) is outside the part of cell [i] and below it (so [i] shows an edge there). */
private fun outside(c: Canvas, i: Int, x: Int, y: Int): Boolean {
    if (!c.inside(x, y)) return true
    val j = c.idx(x, y)
    if (!c.filled(j)) return true
    if (c.acc[i] != null) return c.acc[j] !== c.acc[i]
    if (c.acc[j] != null) return c.z[j] < c.z[i]
    return c.group[j] != c.group[i] && c.z[j] < c.z[i]
}

/** The outline character for an edge cell, from which sides face outward. */
private fun edgeChar(c: Canvas, i: Int, x: Int, y: Int, fluffy: Boolean, h: Double): Char? {
    val up = outside(c, i, x, y - 1)
    val dn = outside(c, i, x, y + 1)
    val lf = outside(c, i, x - 1, y)
    val rt = outside(c, i, x + 1, y)
    if (!(up || dn || lf || rt)) return null
    return when {
        up && dn -> if (lf || rt) '\'' else '-'
        up && lf -> '/'
        up && rt -> '\\'
        dn && lf -> '\\'
        dn && rt -> '/'
        up -> {
            val ul = outside(c, i, x - 1, y - 1)
            val ur = outside(c, i, x + 1, y - 1)
            when {
                fluffy && h < 0.3 -> '\''
                !ul && ur -> '.'
                ul && !ur -> '.'
                else -> if (h < 0.5) '.' else '-'
            }
        }
        dn -> '_'
        else -> if (fluffy && h < 0.25) (if (lf) '(' else ')') else (if (h < 0.5) ':' else '|')
    }
}

/** A line character for a run of whisker or mouth cells, from its neighbours in the run. */
private fun runChar(c: Canvas, x: Int, y: Int, member: (Char) -> Boolean): Char {
    fun m(dx: Int, dy: Int) = c.inside(x + dx, y + dy) && member(c.reg[c.idx(x + dx, y + dy)])
    return when {
        m(-1, 0) || m(1, 0) -> '-'
        m(1, -1) || m(-1, 1) -> '/'
        m(-1, -1) || m(1, 1) -> '\\'
        m(0, -1) || m(0, 1) -> '|'
        else -> '-'
    }
}

/**
 * Characters and styles for [c]. [fluffy] gives long-haired edges; [t] is
 * the time in seconds, for camo effects and the variant's sparkle.
 */
fun paintCat(c: Canvas, paint: CatPaint, style: CatStyle, t: Double, fx: Fx, fluffy: Boolean = false): CatImage {
    val n = c.w * c.h
    val chars = CharArray(n) { ' ' }
    val styles = Array(n) { Style.BASE }
    val colors = paint.colors
    val dist = edgeDistance(c)
    val line = colors.line()
    val pattern = paint.camo ?: paint.pattern
    val strength = if (paint.camo != null) 0.9 else paint.strength
    val base = when (style) {
        CatStyle.Normal -> Style.ACCENT.copy(bold = false)
        CatStyle.Bold -> Style.ACCENT
        CatStyle.Dim -> Style.DIM
    }.let { if (paint.alpha < 1.0) it.dimmed() else it }
    fun st(rgb: Rgb?, bold: Boolean = base.bold): Style {
        val col = rgb?.let { fx.color(it) }
        return if (col != null) base.copy(rgb = col, bold = bold) else base.copy(bold = bold)
    }
    // The silhouette is drawn in the theme's own text colour (light on dark
    // themes, dark on light ones), like a dotted outline; lines inside the
    // cat (mouth, legs, toes) in the breed's line colour.
    val edgeStyle = if (paint.alpha < 1.0) Style.BASE.dimmed() else Style.BASE
    val lineStyle = if (fx == Fx.Mono) Style.DIM else st(line, bold = false)
    // Thickness that counts as "the middle" of a part, in this canvas's cells.
    val depth = 6.5 / c.unit

    for (y in 0 until c.h) for (x in 0 until c.w) {
        val i = c.idx(x, y)
        val ch = c.reg[i]
        if (ch == ' ') continue
        val h = hash3(c.lx[i].toInt(), c.ly[i].toInt(), c.kind[i].ordinal * 7 + (c.along[i] * 50).toInt(), paint.seed)
        val accArt = c.acc[i]
        if (accArt != null) {
            // Accessories: punctuation keys print as themselves; near-black is an outline in the theme's
            // colour (it would vanish on a dark background); other colours are a dense fill.
            val rgb = accArt.palette[ch]
            val dark = rgb == null || rgb.luminance < 0.03
            chars[i] = accArt.glyphs[ch] ?: when {
                !ch.isLetterOrDigit() -> ch
                dark -> edgeChar(c, i, x, y, false, h) ?: '%'
                else -> ramp(0.55 + 0.4 * smooth(dist[i] / depth), h)
            }
            styles[i] = if (dark) edgeStyle else st(rgb, bold = false)
            continue
        }
        when (kindOf(ch)) {
            CellKind.Whisker -> {
                chars[i] = runChar(c, x, y) { it == 'w' }
                styles[i] = if (fx == Fx.Mono) Style.DIM else st(colors.body.mix(Rgb.WHITE, 0.55), bold = false).dimmed()
            }
            CellKind.Line -> {
                chars[i] = ch
                styles[i] = lineStyle
            }
            CellKind.Feature -> when (ch) {
                'e' -> {
                    val eye = colors.fill(Region.Eye)
                    chars[i] = if (paint.shiny && hash3(x, y, (t * 3).toInt(), 99) < 0.2) '*' else '0'
                    styles[i] = st(eye, bold = true)
                }
                'k' -> {
                    // The pupil, with a glint in its first cell.
                    val glint = !c.inside(x - 1, y - 1) || c.reg[c.idx(x - 1, y)] != 'k' && (y == 0 || c.reg[c.idx(x, y - 1)] != 'k')
                    chars[i] = if (glint) '*' else '@'
                    styles[i] = if (glint) st(Rgb.WHITE, bold = true) else st(colors.fill(Region.Eye).mix(CatColors.PUPIL, 0.8), bold = true)
                }
                'n' -> {
                    chars[i] = 'v'
                    styles[i] = st(colors.fill(Region.Nose), bold = true)
                }
                'm' -> {
                    chars[i] = '#'
                    styles[i] = st(colors.fill(Region.Nose).mix(CatColors.PUPIL, 0.7), bold = false)
                }
                else -> {
                    chars[i] = '='
                    styles[i] = st(colors.fill(Region.Nose).mix(Rgb.WHITE, 0.15), bold = true)
                }
            }
            CellKind.Fill -> {
                val f = FurPoint(c.kind[i], ch, c.lx[i].toDouble(), c.ly[i] * 2.0, c.nx[i].toDouble(), c.ny[i].toDouble(), c.along[i].toDouble())
                val region = regionAt(paint, f)
                var rgb = colors.fill(region)
                val mark = markAt(pattern, f, paint.seed) * strength
                if (mark > 0) rgb = rgb.mix(inkFor(pattern, rgb, colors, region), mark)
                val edge = edgeChar(c, i, x, y, fluffy, h)
                if (edge != null && region != Region.InnerEar) {
                    chars[i] = edge
                    styles[i] = edgeStyle
                    continue
                }
                // Rounded: heavier characters toward the middle of each part, a little darker low down.
                val shade = smooth(dist[i] / depth)
                // Coat marks are drawn in lighter characters as well as their own colour, so stripes read as bands.
                val tone = (0.18 + 0.72 * shade + 0.1 * h - 0.12 * c.ny[i]) * (1 - 0.45 * mark)
                var cell = rgb.mix(Rgb.BLACK, 0.2 * (1 - shade)).mix(Rgb.WHITE, 0.1 * shade * (1 - c.ny[i]))
                if (region == Region.InnerEar) cell = rgb
                chars[i] = if (region == Region.InnerEar) ramp(0.35 + 0.2 * h, h) else ramp(tone, hash3(x, y, 3, paint.seed))
                var s = st(cell)
                if (paint.effect != CamoEffect.None) s = fxStyle(paint.effect, s, fx, x, y, t, chars[i])
                if (paint.shiny && hash3(x / 2, y, (t * 2).toInt(), paint.seed) < 0.025) {
                    chars[i] = '*'
                    s = st(Rgb.WHITE.mix(cell, 0.2), bold = true)
                }
                styles[i] = s
            }
            CellKind.Empty -> {}
        }
    }
    return CatImage(c.w, c.h, chars, styles)
}
