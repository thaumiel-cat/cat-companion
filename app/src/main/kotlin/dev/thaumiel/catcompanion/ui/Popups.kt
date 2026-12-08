package dev.thaumiel.catcompanion.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.thaumiel.catcompanion.GameStore
import dev.thaumiel.catcompanion.core.Rng
import dev.thaumiel.catcompanion.core.game.Popup

/** The front popup: results, level-ups (with confetti), or a yes/no question. */
@Composable
fun PopupView(store: GameStore, popup: Popup) {
    when (popup) {
        is Popup.Info -> InfoDialog(store, popup)
        is Popup.Ask -> ConfirmDialog(popup.title, popup.lines) { yes ->
            store.game.answer(yes, store.now())
            store.afterChange()
        }
    }
}

@Composable
private fun InfoDialog(store: GameStore, p: Popup.Info) {
    val close = {
        store.game.answer(false, store.now())
        store.afterChange()
    }
    Dialog(onDismissRequest = close) {
        Panel(p.title, Modifier.fillMaxWidth().background(LocalPalette.current.bg).padding(4.dp)) {
            Box {
                if (p.confetti) Confetti(store, Modifier.matchParentSize())
                Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                    p.lines.forEach { Line(it, size = 13) }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Btn("OK", primary = true, onClick = close)
            }
        }
    }
}

/** Glyphs scattered at random, re-rolled four times a second (widgets::popup). */
@Composable
private fun Confetti(store: GameStore, modifier: Modifier) {
    store.frame.longValue
    val pal = LocalPalette.current
    val t = store.game.t
    Canvas(modifier) {
        val rng = Rng(((t * 4).toLong() * 2654435761L) or 1L)
        val glyphs = "*+.'o~"
        val paint = Paint().apply {
            color = pal.dim.copy(alpha = pal.dim.alpha * 0.5f).toArgb()
            textSize = 34f
            typeface = Typeface.MONOSPACE
        }
        drawIntoCanvas { c ->
            repeat((size.width * size.height / 9000f).toInt().coerceIn(8, 80)) {
                val x = rng.f32() * size.width
                val y = rng.f32() * size.height
                c.nativeCanvas.drawText(glyphs[rng.index(glyphs.length)].toString(), x, y, paint)
            }
        }
    }
}

@Composable
fun ConfirmDialog(title: String, lines: List<String>, onAnswer: (Boolean) -> Unit) {
    Dialog(onDismissRequest = { onAnswer(false) }) {
        Panel(title, Modifier.fillMaxWidth().background(LocalPalette.current.bg).padding(4.dp)) {
            lines.forEach { Line(it, size = 13) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                Btn("No") { onAnswer(false) }
                Btn("Yes", primary = true) { onAnswer(true) }
            }
        }
    }
}
