package dev.thaumiel.catcompanion.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.thaumiel.catcompanion.BuildConfig
import dev.thaumiel.catcompanion.GameStore
import dev.thaumiel.catcompanion.QuietMode
import dev.thaumiel.catcompanion.core.economy.PRESTIGE_LEVEL
import dev.thaumiel.catcompanion.core.economy.ladder
import dev.thaumiel.catcompanion.core.economy.pendingStars
import dev.thaumiel.catcompanion.core.economy.playerLevel
import dev.thaumiel.catcompanion.core.economy.prestigeTitle
import dev.thaumiel.catcompanion.core.economy.progress
import dev.thaumiel.catcompanion.core.game.Setting
import dev.thaumiel.catcompanion.core.game.hm

/** Achievements (src/ui/achievements.rs). */
@Composable
fun AchievementsScreen(store: GameStore) {
    store.rev.intValue
    val game = store.game
    val s = game.save
    val p = LocalPalette.current
    val done = game.reg.achievements.count { it.id in s.achievements }
    Panel("Achievements $done/${game.reg.achievements.size}", Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize()) {
            items(game.reg.achievements) { a ->
                val got = a.id in s.achievements
                val (cur, max) = progress(s, game.reg, a)
                Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (got) "[x] " else "[ ] ", style = mono(13, if (got) p.accent else p.dim))
                        Text(a.name, style = mono(13, if (got) p.accent else p.fg, bold = got), modifier = Modifier.weight(1f))
                        Text("+${a.reward} c", style = mono(12, p.dim))
                    }
                    Text("    ${a.description}", style = mono(11, p.dim))
                    if (!got) Text("    ${bar(cur.toDouble() / maxOf(max, 1), 16)} $cur/$max", style = mono(11, p.dim))
                }
            }
        }
    }
}

/** Prestige: reset the run for Paw Stars, and the Paw Star shop (src/ui/prestige.rs). */
@Composable
fun PrestigeScreen(store: GameStore) {
    store.rev.intValue
    val game = store.game
    val s = game.save
    val level = playerLevel(s)
    Column(Modifier.fillMaxSize()) {
        Panel("Prestige ${s.prestigeCount} · ${prestigeTitle(s.prestigeCount)}", Modifier.fillMaxWidth()) {
            Line("Paw Stars: ★ ${s.pawStars}", accent = true)
            if (level >= PRESTIGE_LEVEL) {
                Line("Prestige now for ★ ${pendingStars(s)} (5, +1 per 10 h focused this run)", size = 12)
            } else {
                Line("Prestige unlocks at player level $PRESTIGE_LEVEL (you have $level). This run: ${hm(s.stats.runFocusSecs / 60)}", dim = true, size = 12)
            }
            ladder(game.reg).filter { it.first > s.prestigeCount }.take(2).forEach { (n, what) -> Line("Prestige $n: $what", dim = true, size = 11) }
            Btn("Prestige", enabled = level >= PRESTIGE_LEVEL, primary = true) {
                game.askPrestige()
                store.afterChange()
            }
        }
        Line("Paw Star shop", accent = true, modifier = Modifier.padding(top = 4.dp))
        EntryBrowser(store, "stars", game.starEntries(), Modifier.weight(1f))
    }
}

/** Settings (src/ui/settings.rs), plus export/import and about. */
@Composable
fun SettingsScreen(store: GameStore) {
    store.rev.intValue
    val game = store.game
    val ctx = LocalContext.current
    var message by remember { mutableStateOf<String?>(null) }
    var pendingImport by remember { mutableStateOf<String?>(null) }
    var taps by remember { mutableIntStateOf(0) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) message = writeTo(ctx, uri, store.exportText())
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { ctx.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() } }
                .onSuccess { pendingImport = it }
                .onFailure { message = "Could not read the file: ${it.message}" }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Panel("Settings", Modifier.fillMaxWidth()) {
            for (setting in Setting.entries) {
                if (setting == Setting.QuietFocus && !QuietMode.supported) continue
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(setting.label, style = mono(13), modifier = Modifier.weight(1f))
                    Btn("<") {
                        game.adjust(setting, -1)
                        store.afterChange()
                    }
                    Text(game.settingValue(setting), style = mono(13, LocalPalette.current.accent, bold = true))
                    Btn(">") {
                        game.adjust(setting, 1)
                        store.afterChange()
                    }
                }
            }
            if (game.save.settings.quietFocus && QuietMode.supported && !QuietMode.hasAccess(ctx)) {
                Line("To silence other apps during focus, allow Do Not Disturb access for Cat Companion. Alarms, media and repeat callers still get through.", dim = true, size = 11)
                Btn("Allow Do Not Disturb access") { QuietMode.requestAccess(ctx) }
            }
            val am = ctx.getSystemService(android.app.AlarmManager::class.java)
            if (android.os.Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                Line("Sessions end on time while the app is open. Allow exact alarms so they also end on time when it's closed.", dim = true, size = 11)
                Btn("Allow exact alarms") {
                    ctx.startActivity(
                        android.content.Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, android.net.Uri.fromParts("package", ctx.packageName, null)),
                    )
                }
            }
            Line("Locking the phone during focus is fine. Switching apps starts the grace countdown; stay away longer and the session is abandoned.", dim = true, size = 11)
        }
        Panel("Your save", Modifier.fillMaxWidth()) {
            Line("save.json has the same format as the desktop version's: copy it either way.", dim = true, size = 11)
            Row {
                Btn("Export") { export.launch("cat-companion-save.json") }
                Btn("Import") { import.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
            }
            message?.let { Line(it, accent = true, size = 12) }
        }
        Panel("About", Modifier.fillMaxWidth()) {
            Text(
                "cat-companion ${BuildConfig.VERSION_NAME}",
                style = mono(13),
                modifier = Modifier.clickable {
                    // Debug builds: tap seven times for fast mode (the desktop's --fast).
                    if (BuildConfig.DEBUG && ++taps >= 7) {
                        taps = 0
                        store.setFast(!store.fast)
                        message = "Fast mode ${if (store.fast) "on (60x)" else "off"}"
                    }
                },
            )
            Line("Content from desktop commit ${store.upstreamCommit.take(10)}", dim = true, size = 11)
            Line("${game.reg.cats.size} cats · ${game.reg.scenes.size} scenes · ${game.reg.achievements.size} achievements", dim = true, size = 11)
            if (store.fast) Line("Fast mode: time runs 60x", accent = true, size = 12)
            if (game.reg.errors.isEmpty()) {
                Line("Content: no problems", dim = true, size = 11)
            } else {
                game.reg.errors.forEach { Line(it, size = 11) }
            }
        }
    }
    pendingImport?.let { text ->
        ConfirmDialog(
            "Import save?",
            listOf("This replaces your progress on this phone.", "The current save is kept as save.json.before-import."),
        ) { yes ->
            pendingImport = null
            if (yes) message = store.import(text).fold({ it }, { "Import failed: ${it.message}" })
        }
    }
}

private fun writeTo(ctx: Context, uri: Uri, text: String): String = runCatching {
    ctx.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) }
    "Exported"
}.getOrElse { "Export failed: ${it.message}" }
