package dev.thaumiel.catcompanion.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.thaumiel.catcompanion.GameStore
import dev.thaumiel.catcompanion.core.render.MEADOW
import dev.thaumiel.catcompanion.core.render.RunClock
import dev.thaumiel.catcompanion.core.render.View
import dev.thaumiel.catcompanion.core.render.drawRun
import dev.thaumiel.catcompanion.core.render.runTrack
import kotlin.math.ceil

/**
 * Shown for the whole of a focus session in place of the normal screens:
 * the cat running to its goal, the time left, and a way out. No header, no tabs.
 */
@Composable
fun FocusScreen(store: GameStore, modifier: Modifier = Modifier) {
    store.rev.intValue
    val game = store.game
    val out = game.reg.outdoor(game.save.activeScene) ?: MEADOW
    val goal = out.goal
    Column(modifier.fillMaxSize()) {
        Panel("Running to the $goal", Modifier.weight(1f).fillMaxWidth()) {
            RunScene(
                store,
                Modifier.fillMaxSize()
                    .semantics { contentDescription = "Your cat is running to the $goal. Tap to pet the cat." }
                    .clickable(onClickLabel = "Pet the cat") { game.pet() },
            )
        }
        RunProgress(store, out.mark)
        FocusTimer(store)
    }
}

/**
 * How far the cat has got, right above the time left. It used to be the
 * scene's bottom row, where it sat under the ground and could be clipped.
 */
@Composable
private fun RunProgress(store: GameStore, mark: Char) {
    store.frame.longValue
    val timer = store.game.timer
    val target = timer.target / 1e9
    val remaining = timer.remainingAt(store.now()) / 1e9
    val clock = RunClock(elapsed = target - remaining, target = target, remaining = remaining)
    val style = mono(16, LocalPalette.current.accent, bold = true)
    val measurer = rememberTextMeasurer()
    val charW = remember(style) { measurer.measure("MMMMMMMMMM", style).size.width / 10f }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 10.dp, start = 8.dp, end = 8.dp)) {
        val width = (constraints.maxWidth / charW).toInt().coerceIn(8, 48)
        val pct = (clock.progress * 100).toInt()
        Text(
            runTrack(clock.progress, width, mark),
            style = style,
            textAlign = TextAlign.Center,
            softWrap = false,
            maxLines = 1,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "$pct% of the way there" },
        )
    }
}

/** The cat running through its scene's outdoors, reaching the goal as the timer ends. */
@Composable
private fun RunScene(store: GameStore, modifier: Modifier) {
    store.frame.longValue
    val game = store.game
    AsciiGrid(store.frame.longValue, modifier) { g ->
        val timer = game.timer
        val target = timer.target / 1e9
        val remaining = timer.remainingAt(store.now()) / 1e9
        val clock = RunClock(elapsed = target - remaining, target = target, remaining = remaining, seed = timer.cycle)
        val v = View.home(game.reg, game.save, game.t, game.pose(), game.particles).copy(poseStart = game.anim.poseStart)
        val drawn = drawRun(g, g.area, v, clock, track = false)
        if (!clock.arrived) game.anim.bubble?.let { speechBubble(g, drawn, it) }
    }
}

@Composable
private fun FocusTimer(store: GameStore) {
    store.frame.longValue
    val game = store.game
    val timer = game.timer
    val p = LocalPalette.current
    val now = store.now()
    // Past its length the session runs on, counting up, until finished.
    val over = timer.overtime
    val text = if (over) "+" + mmss((timer.overtimeAt(now) / 1_000_000_000L)) else mmss(ceil(timer.remainingAt(now) / 1e9).toLong())
    Text(
        text,
        style = mono(64, if (timer.running) p.accent else p.dim, bold = true),
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
    )
    // A focus session can be paused (restored from a paused save); without
    // the normal controls it needs a way to carry on.
    if (!timer.running) Line("paused", Modifier.fillMaxWidth(), dim = true, size = 12, center = true)
    else if (over) Line("time's up: overtime counts too", Modifier.fillMaxWidth(), accent = true, size = 12, center = true)
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
        if (!timer.running) {
            Btn("Resume", primary = !over) {
                game.toggleTimer(store.now())
                store.afterChange()
            }
        }
        if (over) {
            Btn("Finish", primary = true) {
                game.finishFocus(store.now())
                store.afterChange()
            }
        }
        Btn("Abandon") {
            game.askAbandon(store.now())
            store.afterChange()
        }
    }
}
