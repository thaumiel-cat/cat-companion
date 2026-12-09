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
 * Turning a composed Canvas into characters in the flat "sticker" style:
 * every fur cell is one dense character in its region's flat colour, the
 * silhouette is a solid line in the theme's text colour, and coat marks are
 * big, bold and in a strong ink. Without colour (Fx.Mono) each region and
 * the marks get their own character instead, so patterns still show.
 */

/** Characters and styles for every cell of a canvas; ' ' cells are see-through. */
class CatImage(val w: Int, val h: Int, val chars: CharArray, val styles: Array<Style>)

/** The one fill character for fur in colour. */
internal const val FUR = '@'

/** Fill characters without colour, by region, and for marks. */
internal fun monoFill(region: Region): Char = when (region) {
    Region.Chest -> ':'
    Region.Points -> '%'
    Region.Patch -> 'x'
    Region.Patch2, Region.Patch3 -> '&'
    else -> 'o'
}

internal const val MONO_MARK = '#'

/** Whether the cell at (x, y) is outside the part of cell [i] and below it (so [i] shows an edge there). */
private fun outside(c: Canvas, i: Int, x: Int, y: Int): Boolean {
    if (!c.inside(x, y)) return true
    val j = c.idx(x, y)
    if (!c.filled(j)) return true
    if (c.acc[i] != null) return c.acc[j] !== c.acc[i]
    if (c.acc[j] != null) return c.z[j] < c.z[i]
    return c.group[j] != c.group[i] && c.z[j] < c.z[i]
}

/** The outline character for an edge cell, from which sides face outward: a solid line. */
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
        up -> if (fluffy && h < 0.3) '\'' else '-'
        dn -> '_'
        else -> if (fluffy && h < 0.25) (if (lf) '(' else ')') else '|'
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
    // The silhouette is a solid line in the theme's own text colour (light on
    // dark themes, dark on light ones); lines inside the cat (mouth, legs,
    // toes) are in the breed's line colour.
    val edgeStyle = if (paint.alpha < 1.0) Style.BASE.dimmed() else Style.BASE
    val lineStyle = if (fx == Fx.Mono) Style.DIM else st(line, bold = false)
    val mono = fx == Fx.Mono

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
                else -> if (mono) '%' else '#'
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
                val rgb = colors.fill(region)
                val edge = edgeChar(c, i, x, y, fluffy, h)
                if (edge != null && region != Region.InnerEar) {
                    chars[i] = edge
                    styles[i] = edgeStyle
                    continue
                }
                if (region == Region.InnerEar) {
                    chars[i] = '='
                    styles[i] = st(rgb, bold = false)
                    continue
                }
                // Camos keep their own marks; breed coats get the big, bold ones.
                val mark = if (paint.camo != null) markAt(pattern, f, paint.seed) * strength else markBold(pattern, f, paint.seed)
                var s = if (mark >= 0.5) {
                    chars[i] = if (mono) MONO_MARK else FUR
                    st(inkBold(pattern, rgb, colors, region), bold = true).copy(mark = true)
                } else {
                    chars[i] = if (mono) monoFill(region) else FUR
                    st(rgb, bold = false)
                }
                if (paint.effect != CamoEffect.None) s = fxStyle(paint.effect, s, fx, x, y, t, chars[i])
                if (paint.shiny && hash3(x / 2, y, (t * 2).toInt(), paint.seed) < 0.025) {
                    chars[i] = '*'
                    s = st(Rgb.WHITE.mix(rgb, 0.2), bold = true)
                }
                styles[i] = s
            }
            CellKind.Empty -> {}
        }
    }
    return CatImage(c.w, c.h, chars, styles)
}
