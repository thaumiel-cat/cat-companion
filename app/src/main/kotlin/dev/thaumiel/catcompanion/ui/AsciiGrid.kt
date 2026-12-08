package dev.thaumiel.catcompanion.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import dev.thaumiel.catcompanion.core.render.Grid
import dev.thaumiel.catcompanion.core.render.Style

/**
 * A grid of monospace cells filling the available space: the phone's
 * terminal. [draw] fills a Grid of the size that fits; the cells are drawn as
 * one block of styled text. [frame] changes whenever it should be redrawn.
 */
@Composable
fun AsciiGrid(frame: Long, modifier: Modifier = Modifier, fontSize: TextUnit = 12.sp, draw: (Grid) -> Unit) {
    val palette = LocalPalette.current
    val measurer = rememberTextMeasurer()
    val style = remember(fontSize) {
        TextStyle(
            fontFamily = Mono,
            fontSize = fontSize,
            lineHeight = fontSize * 1.18f,
            lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
            platformStyle = PlatformTextStyle(includeFontPadding = false),
        )
    }
    val density = LocalDensity.current
    val cell = remember(style, density) {
        val m = measurer.measure("MMMMMMMMMM", style)
        m.size.width / 10f to with(density) { style.lineHeight.toPx() }
    }
    BoxWithConstraints(modifier) {
        val cols = (constraints.maxWidth / cell.first).toInt().coerceAtLeast(1)
        val rows = (constraints.maxHeight / cell.second).toInt().coerceAtLeast(1)
        val grid = remember(cols, rows, frame, draw) { Grid(cols, rows).also(draw) }
        BasicText(text = annotate(grid, palette), style = style.copy(color = palette.fg), softWrap = false, maxLines = rows)
    }
}

fun annotate(grid: Grid, palette: Palette): AnnotatedString = buildAnnotatedString {
    for (y in 0 until grid.height) {
        var x = 0
        while (x < grid.width) {
            val s = grid.style(x, y)
            var end = x + 1
            while (end < grid.width && grid.style(end, y) == s) end++
            val text = String(grid.chars, y * grid.width + x, end - x)
            if (s == Style.BASE) append(text) else withStyle(span(s, palette)) { append(text) }
            x = end
        }
        if (y < grid.height - 1) append('\n')
    }
}

private fun span(s: Style, p: Palette): SpanStyle {
    val fg = p.color(s)
    return if (s.reversed) SpanStyle(color = p.bg, background = fg, fontWeight = if (s.bold) FontWeight.Bold else null)
    else SpanStyle(color = fg, fontWeight = if (s.bold) FontWeight.Bold else null)
}
