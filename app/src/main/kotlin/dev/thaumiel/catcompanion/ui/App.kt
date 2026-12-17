package dev.thaumiel.catcompanion.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.thaumiel.catcompanion.GameStore
import dev.thaumiel.catcompanion.core.economy.playerLevel
import dev.thaumiel.catcompanion.core.economy.roman
import dev.thaumiel.catcompanion.core.economy.shopTier
import dev.thaumiel.catcompanion.core.game.Screen
import dev.thaumiel.catcompanion.core.render.Theme
import kotlinx.coroutines.delay

/** Ticks while visible: ~30 fps while the cat plays, 12 while it animates in place, 10 otherwise (the desktop's TICK and ROMP_TICK). */
@Composable
private fun Ticker(store: GameStore) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                store.animate()
                delay(if (store.game.anim.romping) 33 else if (store.game.anim.busy()) 80 else 100)
            }
        }
    }
}

@Composable
fun CatCompanionApp(store: GameStore) {
    store.rev.intValue
    val game = store.game
    val dark = isSystemInDarkTheme()
    val palette = Palette.from(Theme.resolve(game.save.theme, game.reg, dark, game.save.prestigeCount), dark)
    var screen by rememberSaveable { mutableStateOf(Screen.Home) }
    Ticker(store)
    val focusing = game.timer.focusing
    BackHandler(enabled = screen != Screen.Home && !focusing) { screen = Screen.Home }
    // In a focus session Back would send the app to the background and start
    // the leave countdown; the way out is the Abandon button.
    BackHandler(enabled = focusing) { }
    // Solid blocks need the cat's colours; without them every region would be one flat shape.
    val solid = game.save.settings.solidCats && game.save.settings.camoColors
    CompositionLocalProvider(LocalPalette provides palette, LocalSolidCat provides solid) {
        Box(Modifier.fillMaxSize().background(palette.bg)) {
            if (focusing) {
                Box(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 6.dp)) {
                    FocusScreen(store)
                    Toast(store, Modifier.align(Alignment.BottomCenter))
                }
            } else Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 6.dp)) {
                Header(store, onPrestige = { screen = Screen.Prestige })
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when (screen) {
                        Screen.Home -> HomeScreen(store)
                        Screen.Collection -> CollectionScreen(store, onShop = { screen = Screen.Shop })
                        Screen.Shop -> ShopScreen(store)
                        Screen.Achievements -> AchievementsScreen(store)
                        Screen.Settings -> SettingsScreen(store)
                        Screen.Prestige -> PrestigeScreen(store)
                        Screen.Stats -> StatsScreen(store)
                    }
                    Toast(store, Modifier.align(Alignment.BottomCenter))
                }
                BottomNav(screen) { screen = it }
            }
            game.popups.firstOrNull()?.let { PopupView(store, it) }
        }
    }
}

@Composable
private fun Header(store: GameStore, onPrestige: () -> Unit) {
    store.rev.intValue
    val s = store.game.save
    val p = LocalPalette.current
    val level = playerLevel(s)
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("=^.^= ", style = mono(14, p.accent, bold = true))
        Text("${"%,d".format(s.coins)} coins", style = mono(14, p.accent, bold = true))
        Spacer(Modifier.weight(1f))
        Text(
            "Lv $level · Tier ${roman(shopTier(level))}",
            style = mono(12, p.dim), maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Text(
            "  ★ ${s.pawStars}",
            style = mono(14, p.fg, bold = true),
            modifier = Modifier.clickable(role = Role.Button, onClickLabel = "Prestige", onClick = onPrestige).padding(4.dp),
        )
    }
}

@Composable
private fun Toast(store: GameStore, modifier: Modifier) {
    store.frame.longValue
    val msg = store.game.toast?.first ?: return
    val p = LocalPalette.current
    Text(
        msg, style = mono(13, p.bg, bold = true), maxLines = 3,
        modifier = modifier.fillMaxWidth().padding(4.dp).background(p.accent).padding(horizontal = 8.dp, vertical = 6.dp),
    )
}

@Composable
private fun BottomNav(current: Screen, onSelect: (Screen) -> Unit) {
    val p = LocalPalette.current
    val tabs = listOf(Screen.Home to "Home", Screen.Collection to "Cats", Screen.Shop to "Shop", Screen.Stats to "Stats", Screen.Achievements to "Awards", Screen.Settings to "Settings")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        for ((s, label) in tabs) {
            val on = s == current
            Text(
                if (on) "[$label]" else " $label ",
                // Six tabs: 12sp and no side padding so they fit a 360dp-wide phone.
                style = mono(12, if (on) p.accent else p.dim, bold = on),
                maxLines = 1,
                softWrap = false,
                modifier = Modifier
                    .clickable(role = Role.Tab, onClickLabel = s.title) { onSelect(s) }
                    .padding(vertical = 12.dp),
            )
        }
    }
}
