package dev.thaumiel.catcompanion.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import dev.thaumiel.catcompanion.core.content.Rgb
import dev.thaumiel.catcompanion.core.render.Border
import dev.thaumiel.catcompanion.core.render.Role
import dev.thaumiel.catcompanion.core.render.Style
import dev.thaumiel.catcompanion.core.render.Theme

/** A theme's colours on this phone. The terminal theme uses the system's light or dark colours. */
data class Palette(val fg: Color, val bg: Color, val dim: Color, val accent: Color, val border: Border) {
    fun of(role: Role) = when (role) {
        Role.Base -> fg
        Role.Dim -> dim
        Role.Accent -> accent
    }

    private val fgRgb = rgbOf(fg)
    private val bgRgb = rgbOf(bg)
    private val readable = HashMap<Rgb, Color>()

    /**
     * Foreground colour of a grid cell. Fixed colours (cat fur, eyes, camo
     * effects) are nudged toward the text colour when they would vanish into
     * the background; coat marks keep theirs (see [Style.mark]).
     */
    fun color(s: Style): Color {
        val c = s.rgb?.let { r -> if (s.mark) rgb(r) else readable.getOrPut(r) { rgb(r.readableOn(bgRgb, fgRgb)) } } ?: of(s.role)
        return if (s.dim) c.copy(alpha = c.alpha * 0.55f) else c
    }

    companion object {
        fun rgb(c: Rgb) = Color(c.argb)

        private fun rgbOf(c: Color) = Rgb((c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt())

        fun from(t: Theme, systemDark: Boolean): Palette {
            val fg = t.fg?.let(::rgb) ?: if (systemDark) Color(0xFFE4E4E4) else Color(0xFF1C1C1C)
            val bg = t.bg?.let(::rgb) ?: if (systemDark) Color(0xFF111111) else Color(0xFFFAFAF7)
            return Palette(fg, bg, t.dim?.let(::rgb) ?: fg.copy(alpha = 0.55f), t.accent?.let(::rgb) ?: fg, t.border)
        }
    }
}

/** Draw the cat (the grid's fine layer) as solid blocks of colour instead of characters. */
val LocalSolidCat = staticCompositionLocalOf { false }

val LocalPalette = staticCompositionLocalOf { Palette(Color.White, Color.Black, Color.Gray, Color.White, Border.Plain) }

val Mono = FontFamily.Monospace

@Composable
fun mono(size: Int = 14, color: Color = LocalPalette.current.fg, bold: Boolean = false) =
    TextStyle(fontFamily = Mono, fontSize = size.sp, color = color, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal)
