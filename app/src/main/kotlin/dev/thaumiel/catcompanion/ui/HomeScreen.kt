package dev.thaumiel.catcompanion.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.thaumiel.catcompanion.GameStore
import dev.thaumiel.catcompanion.core.economy.CAT_MAX_LEVEL
import dev.thaumiel.catcompanion.core.economy.PLAYER_MAX_LEVEL
import dev.thaumiel.catcompanion.core.economy.playerXpToNext
import dev.thaumiel.catcompanion.core.economy.preview
import dev.thaumiel.catcompanion.core.economy.xpToNext
import dev.thaumiel.catcompanion.core.game.NANOS
import dev.thaumiel.catcompanion.core.game.hm
import dev.thaumiel.catcompanion.core.persist.Clock
import dev.thaumiel.catcompanion.core.render.Drawn
import dev.thaumiel.catcompanion.core.render.Grid
import dev.thaumiel.catcompanion.core.render.PLAY_ZOOM
import dev.thaumiel.catcompanion.core.render.Style
import dev.thaumiel.catcompanion.core.render.View
import dev.thaumiel.catcompanion.core.render.drawView
import dev.thaumiel.catcompanion.core.timer.FOCUS_MIN_RANGE
import dev.thaumiel.catcompanion.core.timer.Phase
import kotlin.math.ceil
import kotlinx.coroutines.delay

/** Home: the cat's room and the timer (src/ui/home.rs). */
@Composable
fun HomeScreen(store: GameStore) {
    store.rev.intValue
    val game = store.game
    val sceneName = game.reg.scene(game.save.activeScene)?.meta?.name ?: ""
    Column(Modifier.fillMaxSize()) {
        Panel(sceneName, Modifier.weight(1f).fillMaxWidth()) {
            Scene(store, Modifier.fillMaxSize().semantics { contentDescription = "Your cat's room. Tap to pet the cat." }.clickable(onClickLabel = "Pet the cat") { game.pet() })
        }
        Panel(game.timer.phase.label, Modifier.fillMaxWidth()) { TimerPanel(store) }
        Controls(store)
    }
}

@Composable
internal fun Scene(store: GameStore, modifier: Modifier) {
    store.frame.longValue
    val game = store.game
    // The camera pulls back as a romp starts (it opens with the cat watching, so there's time) and comes back in once
    // it's over. The game eases it in game time; every display frame reads where it is now, so it glides at the
    // screen's own rate whatever the game ticks at and whatever the system's animation scale is.
    val anim = game.anim
    val camera = remember { mutableFloatStateOf(1f) }
    LaunchedEffect(anim) {
        while (true) {
            withFrameNanos { camera.floatValue = anim.camera(store.now() / NANOS.toDouble()).toFloat() }
            if (!anim.cameraMoving(store.now() / NANOS.toDouble())) delay(50)
        }
    }
    val zoomed = anim.zoomed(game.t) || camera.floatValue < 0.999f
    AsciiGrid(store.frame.longValue, modifier, zoomed = zoomed, zoomOut = PLAY_ZOOM.toFloat(), scale = { camera.floatValue }) { g ->
        val v = View.home(game.reg, game.save, game.t, game.pose(), game.particles).copy(romp = game.anim.romp, toyRest = game.anim.toyRest, poseStart = game.anim.poseStart)
        val drawn = drawView(g, g.area, v)
        game.anim.bubble?.let { speechBubble(g, drawn, it) }
    }
}

/** The cat's reaction, above its head. */
fun speechBubble(g: Grid, d: Drawn, text: String) {
    val s = "( $text )"
    val x = (d.cat.x + d.cat.width / 2 - s.length / 2).coerceIn(0, maxOf(0, g.width - s.length))
    val y = maxOf(0, d.cat.y - 3)
    g.text(g.area, x, y, s, Style.ACCENT)
    g.text(g.area, d.cat.x + d.cat.width / 2, y + 1, "o", Style.DIM)
}

@Composable
private fun TimerPanel(store: GameStore) {
    store.frame.longValue
    val game = store.game
    val timer = game.timer
    val s = game.save
    val p = LocalPalette.current
    var custom by remember { mutableStateOf(false) }
    val secs = if (timer.phase == Phase.Idle) game.nextFocusMin * 60L else ceil(timer.remainingAt(store.now()) / 1e9).toLong()
    val idle = timer.phase == Phase.Idle
    Text(
        mmss(secs),
        style = mono(54, if (timer.running || idle) p.accent else p.dim, bold = true),
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().clickable(enabled = idle, role = Role.Button, onClickLabel = "Set a custom length") { custom = true },
    )
    val state = when {
        idle -> "tap Start to focus · tap the time to change it"
        !timer.running && timer.elapsed == 0L -> "tap Start to begin the break"
        !timer.running -> "paused"
        timer.phase == Phase.Focus -> "focusing... locking the phone is fine"
        else -> "rest your eyes"
    }
    Line(state, Modifier.fillMaxWidth(), dim = true, size = 12, center = true)
    Line("[" + bar(timer.progress(), 30) + "]", Modifier.fillMaxWidth(), size = 12, center = true)

    val cp = s.active()
    val catName = game.reg.catName(s.activeCat)
    val camo = cp.camo?.let { " · ${game.reg.camoName(it)}" } ?: ""
    Row {
        Line(catName, accent = true, size = 13)
        Line("  Lv ${cp.level}$camo", size = 13)
    }
    val need = xpToNext(cp.level)
    Line(if (cp.level >= CAT_MAX_LEVEL) "cat level MAX" else "${bar(cp.xp.toDouble() / need, 16)} ${cp.xp}/$need XP", dim = true, size = 12)
    val pl = s.player
    Line("Player  Lv ${pl.level}", accent = true, size = 13)
    val pneed = playerXpToNext(pl.level)
    Line(if (pl.level >= PLAYER_MAX_LEVEL) "player level MAX: prestige (tap ★)" else "${bar(pl.xp.toDouble() / pneed, 16)} ${pl.xp}/$pneed XP", dim = true, size = 12)
    val len = if (timer.phase == Phase.Focus) timer.target / 60e9 else game.nextFocusMin.toDouble()
    val (coins, xp) = preview(s, game.reg, len)
    Line("Next ${Math.round(len)} min ~ +$coins coins, +$xp XP", size = 12)
    Line("Cycle ${timer.cycle % maxOf(s.settings.longEvery, 1) + 1}/${s.settings.longEvery} · day streak ${s.streak.days} · today ${s.streak.sessionsOn(Clock.now().toLocalDate())}", dim = true, size = 12)
    val extra = buildList {
        game.chain?.let { add("chain ${hm(it.minutes)}") }
        if (s.settings.autoFocus) add("auto-loop on")
        val boosts = buildList {
            if (s.boosts.treats > 0) add("${s.boosts.treats} treat")
            if (s.boosts.catnip > 0) add("${s.boosts.catnip} catnip")
            if (s.boosts.freezes > 0) add("${s.boosts.freezes} freeze")
        }
        if (boosts.isNotEmpty()) add("Boosts: ${boosts.joinToString(", ")}")
    }
    if (extra.isNotEmpty()) Line(extra.joinToString(" · "), dim = true, size = 12)
    if (custom) CustomLength(game.nextFocusMin, onDone = { m -> m?.let { game.setFocusMinutes(it) }; custom = false; store.afterChange() })
}

@Composable
private fun CustomLength(current: Int, onDone: (Int?) -> Unit) {
    var text by remember { mutableStateOf(current.toString()) }
    val p = LocalPalette.current
    val value = text.toIntOrNull()?.takeIf { it in FOCUS_MIN_RANGE }
    AlertDialog(
        onDismissRequest = { onDone(null) },
        containerColor = p.bg,
        title = { Line("Focus length", accent = true) },
        text = {
            OutlinedTextField(
                value = text, onValueChange = { text = it.filter(Char::isDigit).take(3) },
                label = { Text("Minutes (${FOCUS_MIN_RANGE.first}-${FOCUS_MIN_RANGE.last})", style = mono(12, p.dim)) },
                textStyle = mono(18), singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        },
        confirmButton = { Btn("Set", enabled = value != null, primary = true) { onDone(value) } },
        dismissButton = { Btn("Cancel") { onDone(null) } },
    )
}

@Composable
private fun Controls(store: GameStore) {
    store.frame.longValue
    val game = store.game
    val timer = game.timer
    fun act(f: () -> Unit) {
        f()
        store.afterChange()
    }
    val idle = timer.phase == Phase.Idle
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        Btn("-5", enabled = idle) { act { game.adjustFocus(-1) } }
        val label = when {
            idle -> "Start"
            timer.running -> "Pause"
            timer.elapsed == 0L -> "Start break"
            else -> "Resume"
        }
        Btn(label, primary = true) { act { game.toggleTimer(store.now()) } }
        Btn("+5", enabled = idle) { act { game.adjustFocus(1) } }
    }
    Row(Modifier.fillMaxWidth().padding(bottom = 2.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
        when {
            timer.phase == Phase.Focus -> Btn("Abandon") { act { game.askAbandon() } }
            timer.phase.isBreak -> Btn("Skip break") { act { game.skipBreak(store.now()) } }
            else -> Btn("<") { act { game.cycleCat(-1) } }
        }
        Btn("Play") { act { game.playWithCat() } }
        if (idle) Btn(">") { act { game.cycleCat(1) } } else Btn("Pet") { act { game.pet() } }
    }
}
