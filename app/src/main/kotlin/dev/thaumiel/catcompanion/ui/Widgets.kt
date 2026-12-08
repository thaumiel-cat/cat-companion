package dev.thaumiel.catcompanion.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.thaumiel.catcompanion.core.render.Border

/** A panel with the theme's border (it gets fancier with each prestige) and a title in the top edge. */
@Composable
fun Panel(title: String?, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val p = LocalPalette.current
    val shape = if (p.border == Border.Rounded) RoundedCornerShape(10.dp) else RectangleShape
    val width = when (p.border) {
        Border.Thick -> 2.5.dp
        else -> 1.dp
    }
    var m = modifier.padding(top = 8.dp).border(BorderStroke(width, p.dim), shape)
    if (p.border == Border.Double) m = m.padding(3.dp).border(BorderStroke(1.dp, p.dim), shape)
    Box(modifier) {
        Column(m.padding(start = 6.dp, end = 6.dp, top = 10.dp, bottom = 6.dp), content = content)
        if (title != null) {
            Text(" $title ", style = mono(13, p.accent, bold = true), modifier = Modifier.padding(start = 14.dp).background(p.bg))
        }
    }
}

/** A text button drawn like the terminal version: [ Label ]. */
@Composable
fun Btn(label: String, modifier: Modifier = Modifier, enabled: Boolean = true, primary: Boolean = false, onClick: () -> Unit) {
    val p = LocalPalette.current
    val color = when {
        !enabled -> p.dim
        primary -> p.accent
        else -> p.fg
    }
    Text(
        "[ $label ]",
        style = mono(15, color, bold = primary),
        textAlign = TextAlign.Center,
        modifier = modifier
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 10.dp),
    )
}

@Composable
fun Line(text: String, modifier: Modifier = Modifier, dim: Boolean = false, accent: Boolean = false, size: Int = 14, center: Boolean = false) {
    val p = LocalPalette.current
    Text(
        text,
        style = mono(size, if (accent) p.accent else if (dim) p.dim else p.fg, bold = accent),
        textAlign = if (center) TextAlign.Center else null,
        modifier = modifier,
    )
}

/** "#####-----" progress bar, ASCII so every font draws it the same width. */
fun bar(ratio: Double, width: Int): String {
    val w = width.coerceAtLeast(1)
    val filled = Math.round(ratio.coerceIn(0.0, 1.0) * w).toInt().coerceAtMost(w)
    return "#".repeat(filled) + "-".repeat(w - filled)
}

fun mmss(secs: Long): String = "${secs / 60}:${"%02d".format(secs % 60)}"

@Composable
fun Centered(content: @Composable () -> Unit) = Box(Modifier, contentAlignment = Alignment.Center) { content() }
