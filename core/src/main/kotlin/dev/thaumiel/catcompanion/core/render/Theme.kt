package dev.thaumiel.catcompanion.core.render

import dev.thaumiel.catcompanion.core.content.Registry
import dev.thaumiel.catcompanion.core.content.Rgb

/*
 * Themes (src/theme/mod.rs). A null colour means "the system's own": the
 * terminal theme follows the phone's light or dark colours, as the desktop
 * version follows the terminal's. dim == null means "faded base colour".
 */

enum class Border { Plain, Rounded, Double, Thick }

data class Theme(
    val id: String,
    val name: String,
    val fg: Rgb?,
    val bg: Rgb?,
    val dim: Rgb?,
    val accent: Rgb?,
    val border: Border = Border.Plain,
) {
    companion object {
        val TERMINAL = Theme("terminal", "Terminal", null, null, null, null)

        fun borderFor(prestige: Int) = when (prestige) {
            0 -> Border.Plain
            1 -> Border.Rounded
            2 -> Border.Double
            else -> Border.Thick
        }

        /** Resolve the saved theme id; "auto" picks mono-dark or mono-light from the system. */
        fun resolve(id: String, reg: Registry, systemDark: Boolean, prestige: Int): Theme {
            val real = if (id == "auto") (if (systemDark) "mono-dark" else "mono-light") else id
            val def = reg.themes.firstOrNull { it.meta.id == real }
            val t = if (def == null) TERMINAL else Theme(
                def.meta.id, def.meta.name, parseColor(def.fg), parseColor(def.bg),
                if (def.dim.trim().equals("dim", ignoreCase = true)) null else parseColor(def.dim),
                parseColor(def.accent),
            )
            return t.copy(border = borderFor(prestige))
        }

        /** "#rrggbb", or null for the system default ("reset", "default", "terminal", ""). */
        fun parseColor(s: String): Rgb? {
            val v = s.trim()
            if (!v.startsWith("#") || v.length != 7) return null
            val n = v.substring(1).toIntOrNull(16) ?: return null
            return Rgb((n shr 16) and 0xff, (n shr 8) and 0xff, n and 0xff)
        }
    }
}
