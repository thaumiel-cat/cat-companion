package dev.thaumiel.catcompanion.core.render

import dev.thaumiel.catcompanion.core.content.Art
import dev.thaumiel.catcompanion.core.content.CatLook
import dev.thaumiel.catcompanion.core.content.Rgb
import dev.thaumiel.catcompanion.core.content.Size
import dev.thaumiel.catcompanion.core.content.TRANSPARENT
import dev.thaumiel.catcompanion.core.content.mirrorChar

/*
 * A grid of character cells: what ratatui's Buffer is to the desktop version.
 * Sprite drawing is ported from src/render/sprite.rs. The app draws a Grid
 * with Compose, mapping each style role to the theme's colours.
 */

/** Which theme colour a cell uses (the theme's base(), dim() and accent() styles). */
enum class Role { Base, Dim, Accent }

data class Style(
    val role: Role = Role.Base,
    /** Overrides the role's colour: cat fur and eyes, camo effects. */
    val rgb: Rgb? = null,
    val bold: Boolean = false,
    val dim: Boolean = false,
    val reversed: Boolean = false,
    /**
     * A coat mark: its colour only needs to stand out from the fur around it
     * (the outline separates it from the background), so the app doesn't
     * lift it the way it lifts fur that would vanish into the background.
     */
    val mark: Boolean = false,
) {
    fun bold() = copy(bold = true)
    fun dimmed() = copy(dim = true)
    fun reversed() = copy(reversed = true)
    fun fg(c: Rgb) = copy(rgb = c)

    companion object {
        val BASE = Style()
        val DIM = Style(Role.Dim)
        val ACCENT = Style(Role.Accent, bold = true)
    }
}

/** A rectangle of cells (ratatui's Rect, with Ints). */
data class Rect(val x: Int, val y: Int, val width: Int, val height: Int) {
    val left get() = x
    val top get() = y
    val right get() = x + width
    val bottom get() = y + height
    val area get() = width * height

    fun intersection(o: Rect): Rect {
        val x1 = maxOf(x, o.x)
        val y1 = maxOf(y, o.y)
        val x2 = minOf(right, o.right)
        val y2 = minOf(bottom, o.bottom)
        return Rect(x1, y1, maxOf(0, x2 - x1), maxOf(0, y2 - y1))
    }

    fun intersects(o: Rect) = x < o.right && right > o.x && y < o.bottom && bottom > o.y
    fun contains(px: Int, py: Int) = px >= x && px < right && py >= y && py < bottom
}

class Grid(val width: Int, val height: Int) {
    val chars = CharArray(width * height) { ' ' }
    val styles = Array(width * height) { Style.BASE }

    /** The cat, drawn in finer text over the cells (Android). */
    var fine: FineLayer? = null

    /**
     * How far the camera has zoomed out (Android): below 1 this grid has more
     * cells than fit and is shown shrunk, so the room looks bigger around a
     * cat of its usual size. Things are sized for the grid it stands in for.
     */
    var zoom: Double = 1.0

    val area get() = Rect(0, 0, width, height)

    fun char(x: Int, y: Int) = chars[y * width + x]
    fun style(x: Int, y: Int) = styles[y * width + x]
    fun row(y: Int) = String(chars, y * width, width)

    fun put(clip: Rect, x: Int, y: Int, ch: Char, style: Style) {
        if (Character.isISOControl(ch)) return
        if (x < clip.left || x >= clip.right || y < clip.top || y >= clip.bottom) return
        if (x < 0 || y < 0 || x >= width || y >= height) return
        chars[y * width + x] = ch
        styles[y * width + x] = style
    }

    fun text(clip: Rect, x: Int, y: Int, s: String, style: Style) {
        var i = 0
        for (ch in s) {
            if (Character.isISOControl(ch)) continue
            put(clip, x + i, y, ch, style)
            i++
        }
    }

    fun fill(r: Rect, style: Style) {
        for (y in r.top until r.bottom) for (x in r.left until r.right) put(r, x, y, ' ', style)
    }

    /** Draw art; inner spaces are opaque, outer spaces and backticks transparent. */
    fun blit(clip: Rect, x: Int, y: Int, art: Art, style: Style, sparse: Boolean = false) {
        art.rows.forEachIndexed { ry, row ->
            val (a, b) = Art.opaqueSpan(row) ?: return@forEachIndexed
            for (cx in a..b) {
                val ch = row[cx]
                if (ch == TRANSPARENT || (sparse && ch == ' ')) continue
                put(clip, x + cx, y + ry, ch, style)
            }
        }
    }

    /** Draw art, optionally mirrored about column [flipAbout], styling each cell by its art position. */
    fun blitFlipped(clip: Rect, x: Int, y: Int, art: Art, flipAbout: Int?, style: (Int, Int, Char) -> Style) {
        art.rows.forEachIndexed { ry, row ->
            val (a, b) = Art.opaqueSpan(row) ?: return@forEachIndexed
            for (cx in a..b) {
                val ch = row[cx]
                if (ch == TRANSPARENT) continue
                val s = style(cx, ry, ch)
                if (flipAbout != null) put(clip, 2 * flipAbout - (x + cx), y + ry, mirrorChar(ch), s) else put(clip, x + cx, y + ry, ch, s)
            }
        }
    }

    /** Repeat a pattern across a rectangle; spaces in the pattern stay transparent. */
    fun tile(rect: Rect, pattern: Art, style: Style) {
        if (pattern.width == 0 || pattern.height == 0) return
        for (y in rect.top until rect.bottom) {
            val row = pattern.rows[(y - rect.top) % pattern.height]
            if (row.isEmpty()) continue
            for (x in rect.left until rect.right) {
                val ch = row.getOrElse((x - rect.left) % pattern.width) { ' ' }
                if (ch != ' ' && ch != TRANSPARENT) put(rect, x, y, ch, style)
            }
        }
    }

    /**
     * Repeat [art] along a row band starting at [y], one copy every
     * `art.width + gap` cells, shifted left by [offset] cells. Outer spaces
     * stay transparent, as in [blit].
     */
    fun strip(clip: Rect, y: Int, art: Art, gap: Int, offset: Int, style: Style) {
        val period = art.width + maxOf(gap, 0)
        if (period <= 0) return
        var x = clip.left - Math.floorMod(offset, period)
        while (x < clip.right) {
            blit(clip, x, y, art, style)
            x += period
        }
    }

    /** [tile], with the pattern shifted left by [dx] cells. */
    fun tileScrolled(rect: Rect, pattern: Art, style: Style, dx: Int) {
        if (pattern.width == 0 || pattern.height == 0) return
        for (y in rect.top until rect.bottom) {
            val row = pattern.rows[(y - rect.top) % pattern.height]
            if (row.isEmpty()) continue
            for (x in rect.left until rect.right) {
                val ch = row.getOrElse(Math.floorMod(x - rect.left + dx, pattern.width)) { ' ' }
                if (ch != ' ' && ch != TRANSPARENT) put(rect, x, y, ch, style)
            }
        }
    }

    override fun toString(): String = (0 until height).joinToString("\n") { row(it).trimEnd() }
}

/** The largest cat tier that fits, or the preferred one if it does. */
fun chooseSize(look: CatLook, availW: Int, availH: Int, pref: Size?): Size {
    fun fits(s: Size) = footprint(look, s).let { (w, h) -> h + 3 <= availH && w + 4 <= availW }
    if (pref != null && fits(pref)) return pref
    return listOf(Size.Large, Size.Medium, Size.Small).firstOrNull(::fits) ?: Size.Small
}

/** Rust's f64::round (halves away from zero) as an Int. */
internal fun rnd(x: Double): Int = if (x < 0) -kotlin.math.floor(-x + 0.5).toInt() else kotlin.math.floor(x + 0.5).toInt()
