package dev.thaumiel.catcompanion.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thaumiel.catcompanion.GameStore
import dev.thaumiel.catcompanion.core.content.Currency
import dev.thaumiel.catcompanion.core.content.Meta
import dev.thaumiel.catcompanion.core.content.Pose
import dev.thaumiel.catcompanion.core.economy.Kind
import dev.thaumiel.catcompanion.core.economy.Lock
import dev.thaumiel.catcompanion.core.economy.VARIANT_LEVEL
import dev.thaumiel.catcompanion.core.economy.hasDresser
import dev.thaumiel.catcompanion.core.economy.isEquipped
import dev.thaumiel.catcompanion.core.economy.isOwned
import dev.thaumiel.catcompanion.core.economy.lockOf
import dev.thaumiel.catcompanion.core.economy.meta
import dev.thaumiel.catcompanion.core.economy.priceOf
import dev.thaumiel.catcompanion.core.economy.roman
import dev.thaumiel.catcompanion.core.economy.slotLevel
import dev.thaumiel.catcompanion.core.game.Entry
import dev.thaumiel.catcompanion.core.game.Game
import dev.thaumiel.catcompanion.core.game.ShopTab
import dev.thaumiel.catcompanion.core.render.DEFAULT_REST
import dev.thaumiel.catcompanion.core.render.ParticleSystem
import dev.thaumiel.catcompanion.core.render.Romp
import dev.thaumiel.catcompanion.core.render.RompKind
import dev.thaumiel.catcompanion.core.render.Theme
import dev.thaumiel.catcompanion.core.render.View
import dev.thaumiel.catcompanion.core.render.drawView

/** Shop: tabs of things to buy, a live preview, and the list (src/ui/shop.rs). */
@Composable
fun ShopScreen(store: GameStore) {
    store.rev.intValue
    val p = LocalPalette.current
    var tab by rememberSaveable { mutableStateOf(ShopTab.Cats) }
    val entries = store.game.shopEntries(tab)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            for (t in ShopTab.entries) {
                val on = t == tab
                Text(
                    " ${t.title} ",
                    style = mono(13, if (on) p.bg else p.dim, bold = on),
                    modifier = Modifier
                        .then(if (on) Modifier.background(p.accent) else Modifier)
                        .clickable(role = Role.Tab) { tab = t }
                        .padding(horizontal = 2.dp, vertical = 10.dp),
                )
                Spacer(Modifier.padding(2.dp))
            }
        }
        EntryBrowser(store, tab.name, entries, Modifier.weight(1f))
    }
}

/** A preview of the selected entry above a list of entries (also the Paw Star shop). */
@Composable
fun EntryBrowser(store: GameStore, key: String, entries: List<Entry>, modifier: Modifier = Modifier) {
    store.rev.intValue
    val game = store.game
    var sel by remember(key) { mutableIntStateOf(0) }
    val entry = entries.getOrNull(sel.coerceAtMost(entries.lastIndex))
    Column(modifier) {
        Preview(store, entry, Modifier.weight(1f).fillMaxWidth())
        Panel(null, Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(Modifier.fillMaxSize()) {
                items(entries.size) { i ->
                    val e = entries[i]
                    val (name, status, look) = row(game, e)
                    EntryRow(name, status, look, selected = i == sel) {
                        if (sel == i) {
                            game.activate(e)
                            store.afterChange()
                        } else {
                            sel = i
                        }
                    }
                }
            }
        }
    }
}

enum class Look { Base, Dim, Accent }

@Composable
private fun EntryRow(name: String, status: String, look: Look, selected: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    val c = when (look) {
        Look.Base -> p.fg
        Look.Dim -> p.dim
        Look.Accent -> p.accent
    }
    val fg = if (selected) p.bg else c
    Row(
        Modifier.fillMaxWidth().then(if (selected) Modifier.background(c) else Modifier)
            .clickable(onClickLabel = if (selected) "Buy or equip" else "Select", onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, style = mono(14, fg, bold = look == Look.Accent), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text(" $status", style = mono(13, fg), maxLines = 1)
    }
}

private fun priceLabel(game: Game, kind: Kind, m: Meta): String {
    val p = priceOf(game.save, game.reg, kind, m)
    return when {
        p == 0L -> "free"
        m.currency == Currency.Coins -> "${"%,d".format(p)} c"
        else -> "★ $p"
    }
}

private sealed class Standing {
    data object Equipped : Standing()
    data object Owned : Standing()
    data class NotOwned(val lock: Lock) : Standing()
}

private fun standing(game: Game, kind: Kind, id: String, m: Meta): Standing = when {
    !isOwned(game.save, game.reg, kind, id) -> Standing.NotOwned(lockOf(game.save, m))
    isEquipped(game.save, kind, id) -> Standing.Equipped
    else -> Standing.Owned
}

/** Name, status column and look for one list row. */
fun row(game: Game, e: Entry): Triple<String, String, Look> {
    val s = game.save
    return when (e) {
        is Entry.Item -> {
            val m = meta(game.reg, e.kind, e.id) ?: return Triple(e.id, "?", Look.Dim)
            var name = m.name
            if (e.kind == Kind.Cat && e.id in s.silhouettes && !s.cats.containsKey(e.id)) name += " (rebuy)"
            when (val st = standing(game, e.kind, e.id, m)) {
                Standing.Equipped -> Triple(name, "* equipped", Look.Accent)
                Standing.Owned -> Triple(name, "owned", Look.Base)
                is Standing.NotOwned -> when (val l = st.lock) {
                    Lock.Open -> Triple(name, priceLabel(game, e.kind, m), Look.Base)
                    is Lock.Tier -> Triple(name, "Tier ${roman(l.tier)}", Look.Dim)
                    is Lock.Prestige -> Triple(name, "prestige ${l.count}", Look.Dim)
                }
            }
        }
        is Entry.Treat -> Triple(e.c.displayName, "x${e.c.held(s)}  ${e.c.price} c", Look.Base)
        is Entry.Perk -> {
            val perk = game.reg.perk(e.id) ?: return Triple(e.id, "?", Look.Dim)
            val rank = s.perk(e.id)
            if (rank >= perk.maxRank) {
                Triple(perk.name, "$rank/${perk.maxRank} max", Look.Accent)
            } else {
                Triple(perk.name, "$rank/${perk.maxRank}  ★ ${perk.cost(rank)}", Look.Base)
            }
        }
    }
}

fun describe(game: Game, e: Entry): List<String> {
    val s = game.save
    val reg = game.reg
    return when (e) {
        is Entry.Item -> {
            val m = meta(reg, e.kind, e.id) ?: return emptyList()
            val out = mutableListOf(m.name)
            if (m.description.isNotEmpty()) out += m.description
            when (e.kind) {
                Kind.Accessory -> reg.accessory(e.id)?.let { out += "Slot: ${it.slot.displayName} (cat level ${slotLevel(it.slot, hasDresser(s, reg))}+)" }
                Kind.Room -> reg.roomItem(e.id)?.let { out += "Goes in: ${it.slot.displayName}" }
                Kind.Cat -> reg.cat(e.id)?.let { out += "Level $VARIANT_LEVEL look: ${it.variantName}" }
                else -> {}
            }
            out += when (val st = standing(game, e.kind, e.id, m)) {
                Standing.Equipped -> "Equipped · tap again to take off"
                Standing.Owned -> "Owned · tap again to equip"
                is Standing.NotOwned -> when (val l = st.lock) {
                    Lock.Open -> "${priceLabel(game, e.kind, m)} · tap again to buy"
                    is Lock.Tier -> "Needs shop Tier ${roman(l.tier)} (player level ${l.level})"
                    is Lock.Prestige -> "Unlocks free at prestige ${l.count}"
                }
            }
            out
        }
        is Entry.Treat -> listOf(e.c.displayName, e.c.description, "You have ${e.c.held(s)} · ${e.c.price} coins · tap again to buy")
        is Entry.Perk -> {
            val perk = reg.perk(e.id) ?: return emptyList()
            val rank = s.perk(e.id)
            listOf(perk.name, perk.description, "Rank $rank/${perk.maxRank}") +
                if (rank < perk.maxRank) listOf("Next rank: ★ ${perk.cost(rank)} · tap again to buy") else emptyList()
        }
    }
}

/** State for previews: a looping romp for playable toys, particles for scenes. */
private class PreviewState {
    val particles = ParticleSystem()
    var romp: Romp? = null
    var lastT = 0.0
}

@Composable
private fun Preview(store: GameStore, entry: Entry?, modifier: Modifier) {
    store.frame.longValue
    val game = store.game
    val state = remember { PreviewState() }
    val dark = isSystemInDarkTheme()
    // Theme previews are drawn in the theme being previewed.
    val themed = (entry as? Entry.Item)?.takeIf { it.kind == Kind.Theme }
    val palette = themed?.let { Palette.from(Theme.resolve(it.id, game.reg, dark, game.save.prestigeCount), dark) } ?: LocalPalette.current
    CompositionLocalProvider(LocalPalette provides palette) {
        Panel("Preview", modifier.background(palette.bg)) {
            val text = entry?.let { describe(game, it) }.orEmpty()
            val view = entry?.let { previewView(game, it, state) }
            if (view != null) {
                AsciiGrid(store.frame.longValue, Modifier.weight(1f).fillMaxWidth()) { g -> drawView(g, g.area, view) }
            } else {
                Spacer(Modifier.weight(1f))
            }
            text.forEachIndexed { i, l -> Line(l, accent = i == 0, dim = i in 1 until text.lastIndex, size = 12) }
        }
    }
}

private fun previewView(game: Game, e: Entry, st: PreviewState): View? {
    val item = e as? Entry.Item ?: return null
    val awake = game.pose().let { if (it in PREVIEW_POSES) it else Pose.Sit }
    val v = View.home(game.reg, game.save, game.t, awake, null).copy(sizePref = null)
    val dt = (game.t - st.lastT).coerceIn(0.0, 0.5).toFloat()
    st.lastT = game.t
    return when (item.kind) {
        Kind.Cat -> v.copy(cat = item.id, variant = false, camo = null, accessories = emptyList(), room = false, toy = null)
        Kind.Accessory -> {
            val slot = game.reg.accessory(item.id)?.slot ?: return null
            v.copy(room = false, toy = null, accessories = v.accessories.filter { game.reg.accessory(it)?.slot != slot } + item.id)
        }
        Kind.Room -> {
            val slot = game.reg.roomItem(item.id)?.slot ?: return null
            v.copy(roomOverride = slot to item.id)
        }
        Kind.Toy -> {
            val toy = game.reg.toy(item.id) ?: return null
            val kind = RompKind.forToy(toy.placement, toy.play)
            if (kind != null) {
                val r = st.romp
                if (r == null || r.kind != kind || game.t >= r.end + 1.0) st.romp = Romp.new(kind, game.t, DEFAULT_REST, game.rng)
                v.copy(toy = item.id, romp = st.romp)
            } else {
                v.copy(toy = item.id, pose = if ((game.t * 3).toLong() % 2 == 0L) Pose.Play else Pose.Tail)
            }
        }
        Kind.Scene -> {
            game.reg.scene(item.id)?.let { st.particles.update(it, dt, game.rng) }
            v.copy(scene = item.id, particles = st.particles)
        }
        Kind.Theme -> v.copy(particles = game.particles)
    }
}

/** Poses the shop and collection previews mirror from the live cat; anything else shows it sitting. */
internal val PREVIEW_POSES = setOf(Pose.Sit, Pose.Blink, Pose.Tail, Pose.Play)
