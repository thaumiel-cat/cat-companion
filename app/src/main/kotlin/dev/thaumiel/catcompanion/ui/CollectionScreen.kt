package dev.thaumiel.catcompanion.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thaumiel.catcompanion.GameStore
import dev.thaumiel.catcompanion.core.content.Pose
import dev.thaumiel.catcompanion.core.content.Slot
import dev.thaumiel.catcompanion.core.economy.CAT_MAX_LEVEL
import dev.thaumiel.catcompanion.core.economy.VARIANT_LEVEL
import dev.thaumiel.catcompanion.core.economy.challengeProgress
import dev.thaumiel.catcompanion.core.economy.challengeText
import dev.thaumiel.catcompanion.core.economy.hasDresser
import dev.thaumiel.catcompanion.core.economy.missingRequirements
import dev.thaumiel.catcompanion.core.economy.slotLevel
import dev.thaumiel.catcompanion.core.economy.xpToNext
import dev.thaumiel.catcompanion.core.game.Game
import dev.thaumiel.catcompanion.core.game.hm
import dev.thaumiel.catcompanion.core.render.View
import dev.thaumiel.catcompanion.core.render.drawView

/** Collection: your cats, their accessories and camos (src/ui/collection.rs). */
@Composable
fun CollectionScreen(store: GameStore, onShop: () -> Unit) {
    store.rev.intValue
    val game = store.game
    val s = game.save
    val p = LocalPalette.current
    val cats = game.collectionCats()
    var selId by rememberSaveable { mutableStateOf(s.activeCat) }
    val (cat, owned) = cats.firstOrNull { it.first == selId } ?: cats.firstOrNull() ?: return
    fun act(f: () -> Unit) {
        f()
        store.afterChange()
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            for ((id, own) in cats) {
                val on = id == cat
                val name = game.reg.catName(id) + if (id == s.activeCat) " *" else ""
                Text(
                    " $name ",
                    style = mono(13, if (on) p.bg else if (own) p.fg else p.dim, bold = on),
                    modifier = Modifier.then(if (on) Modifier.background(p.accent) else Modifier)
                        .clickable(role = Role.Tab) { selId = id }
                        .padding(horizontal = 2.dp, vertical = 10.dp),
                )
            }
        }
        Panel(game.reg.catName(cat), Modifier.fillMaxWidth().height(190.dp)) {
            CatPreview(store, cat)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            val cp = s.cats[cat]
            if (!owned || cp == null) {
                Line("Silhouette from an earlier run. Buy it again at a discount.", dim = true)
                Btn("Find in Shop", primary = true, onClick = onShop)
                return@Column
            }
            val need = xpToNext(cp.level)
            Line("Lv ${cp.level}  " + if (cp.level >= CAT_MAX_LEVEL) "MAX" else "${bar(cp.xp.toDouble() / need, 14)} ${cp.xp}/$need XP", size = 13)
            val st = cp.stats
            Line("${st.sessions} sessions · ${hm(st.focusSecs / 60)} focused · best chain ${hm(st.bestChainMin)}", dim = true, size = 12)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (cat == s.activeCat) {
                    Line("Your companion", accent = true, size = 12)
                } else {
                    Btn("Make companion", primary = true) { act { game.setActiveCat(cat) } }
                }
                val variantName = game.reg.cat(cat)?.variantName ?: "Variant"
                Btn(if (cp.variant) "$variantName: on" else "$variantName: off", enabled = cp.level >= VARIANT_LEVEL) { act { game.toggleVariant(cat) } }
            }
            if (cp.level < VARIANT_LEVEL) Line("The variant look unlocks at level $VARIANT_LEVEL", dim = true, size = 12)

            Line("Accessories", accent = true, modifier = Modifier.padding(top = 8.dp))
            val dresser = hasDresser(s, game.reg)
            for (slot in Slot.entries) {
                val opts = listOf<String?>(null) + game.ownedForSlot(slot)
                val cur = cp.equipped[slot]
                val needLevel = slotLevel(slot, dresser)
                val name = cur?.let { game.reg.accessory(it)?.meta?.name ?: it } ?: "none"
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${slot.displayName.padEnd(5)} ", style = mono(13, p.dim))
                    if (cp.level < needLevel) {
                        Line("unlocks at level $needLevel", dim = true, size = 13)
                    } else {
                        Btn("<", enabled = opts.size > 1) { act { game.setCatAccessory(cat, slot, Game.cycle(opts, cur, -1)) } }
                        Text(name, style = mono(13), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Btn(">", enabled = opts.size > 1) { act { game.setCatAccessory(cat, slot, Game.cycle(opts, cur, 1)) } }
                    }
                }
            }

            Line("Camos", accent = true, modifier = Modifier.padding(top = 8.dp))
            if (cp.camo != null) Btn("Take camo off") { act { game.setCamo(cat, null) } }
            var category: String? = null
            for (camo in game.reg.camos) {
                if (camo.category.title != category) {
                    category = camo.category.title
                    Line("-- $category --", dim = true, size = 12, modifier = Modifier.padding(top = 4.dp))
                }
                val have = camo.id in cp.camos
                val on = cp.camo == camo.id
                val status = when {
                    on -> "* worn"
                    have -> "tap to wear"
                    else -> missingRequirements(s, game.reg, cp, camo).firstOrNull() ?: challengeProgress(cp, camo).let { (a, b) -> "$a/$b" }
                }
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(enabled = have && !on, onClickLabel = "Wear camo") { act { game.setCamo(cat, camo.id) } }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(camo.name, style = mono(13, if (on) p.accent else if (have) p.fg else p.dim, bold = on))
                        if (!have) Text(challengeText(camo), style = mono(11, p.dim))
                    }
                    Text(status, style = mono(12, if (have) p.fg else p.dim), maxLines = 2)
                }
            }
        }
    }
}

@Composable
private fun CatPreview(store: GameStore, cat: String) {
    store.frame.longValue
    val game = store.game
    AsciiGrid(store.frame.longValue, Modifier.fillMaxSize()) { g ->
        val cp = game.save.cats[cat]
        val pose = game.pose().let { if (it in PREVIEW_POSES) it else Pose.Sit }
        val v = View.home(game.reg, game.save, game.t, pose, null).copy(
            cat = cat, variant = cp?.variant == true, camo = cp?.camo,
            accessories = cp?.equipped?.values?.toList().orEmpty(), room = false, toy = null, sizePref = null,
        )
        drawView(g, g.area, v)
    }
}
