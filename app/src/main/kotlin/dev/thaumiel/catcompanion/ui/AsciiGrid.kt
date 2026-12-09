package dev.thaumiel.catcompanion.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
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
import dev.thaumiel.catcompanion.core.render.FineLayer
import dev.thaumiel.catcompanion.core.render.Grid
import dev.thaumiel.catcompanion.core.render.Style

/**
 * A grid of monospace cells filling the available space: the phone's
 * terminal. [draw] fills a Grid of the size that fits; the cells are drawn as
 * one block of styled text, and the cat (the grid's fine layer) as a second
 * block at half the size on top. [frame] changes whenever it should be redrawn.
 *
 * The camera: while [zoomed], the grid has room for 1/[zoomOut] as many cells
 * each way and is shown at [scale] about its bottom middle (the floor under
 * the cat). At scale 1 it looks as it does close up, cropped to the space; at
 * [zoomOut] all of it fits. Animating [scale] between them is a smooth zoom,
 * since the grid itself stays the same.
 */
@Composable
fun AsciiGrid(
    frame: Long,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 12.sp,
    zoomed: Boolean = false,
    zoomOut: Float = 1f,
    scale: () -> Float = { 1f },
    draw: (Grid) -> Unit,
) {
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
    // The cat's text: half the size, spaced so two of its cells fill one room cell exactly.
    val fineStyle = remember(style, density, cell) {
        val half = style.copy(fontSize = fontSize / 2, lineHeight = fontSize * (1.18f / 2))
        val w = measurer.measure("MMMMMMMMMM", half).size.width / 10f
        half.copy(letterSpacing = with(density) { (cell.first / 2 - w).toSp() })
    }
    BoxWithConstraints(modifier.clipToBounds()) {
        val z = if (zoomed) zoomOut.coerceIn(0.2f, 1f) else 1f
        // Zoomed, a bigger grid of the same cells; its width keeps the parity of the close-up one, so the middle stays put.
        val baseCols = (constraints.maxWidth / cell.first).toInt().coerceAtLeast(1)
        val cols = if (z < 1f) (baseCols / z).toInt().let { if ((it - baseCols) % 2 != 0) it + 1 else it } else baseCols
        val rows = (constraints.maxHeight / z / cell.second).toInt().coerceAtLeast(1)
        val grid = remember(cols, rows, frame, draw, z) { Grid(cols, rows).also { it.zoom = z.toDouble() }.also(draw) }
        val density = LocalDensity.current
        val w = with(density) { (cols * cell.first).toDp() }
        val h = with(density) { (rows * cell.second).toDp() }
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .wrapContentSize(Alignment.BottomCenter, unbounded = true)
                .requiredSize(w, h)
                .graphicsLayer {
                    val s = if (z < 1f) scale() else 1f
                    scaleX = s
                    scaleY = s
                    transformOrigin = TransformOrigin(0.5f, 1f)
                },
        ) {
            BasicText(text = annotate(grid, palette), style = style.copy(color = palette.fg), softWrap = false, maxLines = rows)
            val solid = LocalSolidCat.current
            grid.fine?.let { layer ->
                if (solid) SolidLayer(layer, palette, cell.first / 2, cell.second / 2)
                else BasicText(
                    text = annotate(layer, palette),
                    style = fineStyle.copy(color = palette.fg),
                    softWrap = false,
                    maxLines = layer.h,
                    modifier = Modifier.offset { IntOffset((layer.x * cell.first / 2).roundToInt(), (layer.y * cell.second / 2).roundToInt()) },
                )
            }
        }
    }
}

/**
 * The cat as pixel art: each of its cells is a solid rectangle in the cell's
 * colour (the same colours the text mode prints in), so outline, fur, marks
 * and eyes read as flat blocks. Runs of one colour are drawn as one rectangle.
 */
@Composable
private fun SolidLayer(layer: FineLayer, palette: Palette, cw: Float, ch: Float) {
    val density = LocalDensity.current
    val w = with(density) { (layer.w * cw).toDp() }
    val h = with(density) { (layer.h * ch).toDp() }
    Canvas(
        Modifier
            .offset { IntOffset((layer.x * cw).roundToInt(), (layer.y * ch).roundToInt()) }
            .size(w, h),
    ) {
        for (y in 0 until layer.h) {
            var x = 0
            while (x < layer.w) {
                if (layer.char(x, y) == ' ') { x++; continue }
                val s = layer.style(x, y)
                var end = x + 1
                while (end < layer.w && layer.char(end, y) != ' ' && layer.style(end, y) == s) end++
                // A hair of overlap hides seams between neighbouring rectangles.
                drawRect(
                    color = if (s.reversed) palette.bg else palette.color(s),
                    topLeft = Offset(x * cw, y * ch),
                    size = Size((end - x) * cw + 0.6f, ch + 0.6f),
                )
                x = end
            }
        }
    }
}

fun annotate(layer: FineLayer, palette: Palette): AnnotatedString = buildAnnotatedString {
    for (y in 0 until layer.h) {
        var x = 0
        while (x < layer.w) {
            val s = layer.style(x, y)
            var end = x + 1
            while (end < layer.w && layer.style(end, y) == s) end++
            val text = String(layer.img.chars, y * layer.w + x, end - x)
            if (s == Style.BASE) append(text) else withStyle(span(s, palette)) { append(text) }
            x = end
        }
        if (y < layer.h - 1) append('\n')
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
