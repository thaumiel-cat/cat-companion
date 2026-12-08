package dev.thaumiel.catcompanion.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.thaumiel.catcompanion.GameStore
import kotlin.math.ceil

/**
 * Shown for the whole of a focus session in place of the normal screens:
 * the room with the cat, the time left, and a way out. No header, no tabs.
 */
@Composable
fun FocusScreen(store: GameStore, modifier: Modifier = Modifier) {
    store.rev.intValue
    val game = store.game
    val sceneName = game.reg.scene(game.save.activeScene)?.meta?.name ?: ""
    Column(modifier.fillMaxSize()) {
        Panel(sceneName, Modifier.weight(1f).fillMaxWidth()) {
            Scene(
                store,
                Modifier.fillMaxSize()
                    .semantics { contentDescription = "Your cat's room. Tap to pet the cat." }
                    .clickable(onClickLabel = "Pet the cat") { game.pet() },
            )
        }
        FocusTimer(store)
    }
}

@Composable
private fun FocusTimer(store: GameStore) {
    store.frame.longValue
    val game = store.game
    val timer = game.timer
    val p = LocalPalette.current
    val secs = ceil(timer.remainingAt(store.now()) / 1e9).toLong()
    Text(
        mmss(secs),
        style = mono(64, if (timer.running) p.accent else p.dim, bold = true),
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
    )
    // A focus session can be paused (restored from a paused save); without
    // the normal controls it needs a way to carry on.
    if (!timer.running) Line("paused", Modifier.fillMaxWidth(), dim = true, size = 12, center = true)
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
        if (!timer.running) {
            Btn("Resume", primary = true) {
                game.toggleTimer(store.now())
                store.afterChange()
            }
        }
        Btn("Abandon") {
            game.askAbandon()
            store.afterChange()
        }
    }
}
