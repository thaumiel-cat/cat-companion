package dev.thaumiel.catcompanion.core.content

import org.tomlj.Toml
import org.tomlj.TomlArray
import org.tomlj.TomlTable
import java.io.File

/*
 * Content registry, ported from src/content/mod.rs: everything purchasable or
 * drawable is data, read from the TOML files in assets/. A file is a relative
 * path ("cats/tabby.toml") and its text; the app reads them from the APK's
 * assets, the tests straight from the repo's assets/ folder.
 */

/** One content file: its path relative to the content root, a label for errors, and its text. */
data class SourceFile(val rel: String, val label: String, val text: String)

/** A problem in one file, reported in the UI instead of crashing (Rust: a String error). */
class ContentError(message: String) : Exception(message)

/** Typed access to a TOML table, with Rust-like errors for missing or wrong fields. */
internal class T(val table: TomlTable, private val what: String) {
    fun has(key: String) = table.get(listOf(key)) != null
    fun isTable(key: String) = table.get(listOf(key)) is TomlTable
    private fun raw(key: String): Any? = table.get(listOf(key))
    private fun missing(key: String): Nothing = throw ContentError("$what: missing field `$key`")
    private fun wrong(key: String, want: String): Nothing = throw ContentError("$what: `$key` should be $want")

    fun str(key: String): String = strOrNull(key) ?: missing(key)
    fun strOrNull(key: String): String? = when (val v = raw(key)) {
        null -> null
        is String -> v
        else -> wrong(key, "a string")
    }

    fun long(key: String): Long = longOrNull(key) ?: missing(key)
    fun longOrNull(key: String): Long? = when (val v = raw(key)) {
        null -> null
        is Long -> v
        else -> wrong(key, "an integer")
    }

    fun int(key: String): Int = long(key).toInt()
    fun intOrNull(key: String): Int? = longOrNull(key)?.toInt()

    /** A float field; TOML integers are accepted, as serde does for f64. */
    fun doubleOrNull(key: String): Double? = when (val v = raw(key)) {
        null -> null
        is Double -> v
        is Long -> v.toDouble()
        else -> wrong(key, "a number")
    }

    fun bool(key: String, default: Boolean): Boolean = when (val v = raw(key)) {
        null -> default
        is Boolean -> v
        else -> wrong(key, "true or false")
    }

    fun tableOrNull(key: String): T? = when (val v = raw(key)) {
        null -> null
        is TomlTable -> T(v, "$what.$key")
        else -> wrong(key, "a table")
    }

    fun arrayOrEmpty(key: String): List<Any> = when (val v = raw(key)) {
        null -> emptyList()
        is TomlArray -> (0 until v.size()).map { v.get(it) }
        else -> wrong(key, "an array")
    }

    fun strings(key: String): List<String> = arrayOrEmpty(key).map { it as? String ?: wrong(key, "a list of strings") }

    fun tables(key: String): List<T> = arrayOrEmpty(key).mapIndexed { i, it -> T(it as? TomlTable ?: wrong(key, "an array of tables"), "$what.$key[$i]") }

    /** A table of strings, like `subst = { E = "o" }`. */
    fun stringMap(key: String): Map<String, String> {
        val t = tableOrNull(key) ?: return emptyMap()
        return t.table.keySet().sorted().associateWith { t.str(it) }
    }

    fun <E> enum(key: String, parse: (String) -> E?, default: E): E {
        val s = strOrNull(key) ?: return default
        return parse(s) ?: throw ContentError("$what: unknown $key `$s`")
    }

    fun keys(): List<String> = table.keySet().sorted()

    fun ints2(key: String): Pair<Int, Int>? {
        val a = arrayOrEmpty(key)
        if (!has(key)) return null
        if (a.size != 2 || a.any { it !is Long }) wrong(key, "[x, y]")
        return (a[0] as Long).toInt() to (a[1] as Long).toInt()
    }

    fun meta(): Meta = Meta(
        id = str("id"),
        name = str("name"),
        description = strOrNull("description") ?: "",
        price = longOrNull("price") ?: 0,
        currency = enum("currency", { s -> Currency.entries.firstOrNull { it.name.lowercase() == s } }, Currency.Coins),
        tier = intOrNull("tier") ?: 1,
        prestigeReq = intOrNull("prestige_req") ?: 0,
        hidden = bool("hidden", false),
    )
}

/** Keys whose string values (at any depth below them) are drawn as art. */
private val ART_KEYS = setOf("art", "text", "sit", "tail", "play", "sleep", "frames", "night", "wall", "floor", "subst", "glyphs", "far", "near", "ground")
private const val MAX_ART_PROBLEMS = 4

class Registry(
    val cats: List<CatDef>,
    val accessories: List<AccessoryDef>,
    val room: List<RoomItemDef>,
    val toys: List<ToyDef>,
    val scenes: List<SceneDef>,
    val themes: List<ThemeDef>,
    val perks: List<PerkDef>,
    val achievements: List<AchievementDef>,
    /** Sorted by category, then order. */
    val camos: List<CamoDef>,
    /** Problems found while loading; shown in the UI instead of crashing. */
    val errors: List<String>,
    /** Where the cat runs during focus, by scene (Android). */
    val outdoors: List<OutdoorDef> = emptyList(),
    val messages: Messages = Messages.EMPTY,
) {
    fun outdoor(scene: String) = outdoors.firstOrNull { it.scene == scene }

    fun camo(id: String) = camos.firstOrNull { it.id == id }
    fun cat(id: String) = cats.firstOrNull { it.meta.id == id }
    fun accessory(id: String) = accessories.firstOrNull { it.meta.id == id }
    fun roomItem(id: String) = room.firstOrNull { it.meta.id == id }
    fun toy(id: String) = toys.firstOrNull { it.meta.id == id }
    fun scene(id: String) = scenes.firstOrNull { it.meta.id == id }
    fun theme(id: String) = themes.firstOrNull { it.meta.id == id }
    fun perk(id: String) = perks.firstOrNull { it.id == id }
    fun perkByEffect(effect: PerkEffect) = perks.firstOrNull { it.effect == effect }

    /** A cat's display name, or its id if the cat no longer exists. */
    fun catName(id: String): String = cat(id)?.meta?.name ?: id

    /** A camo's display name, or its id if the camo no longer exists. */
    fun camoName(id: String): String = camo(id)?.name ?: id

    fun starter(): String = cats.firstOrNull { it.starter }?.meta?.id ?: "tabby"

    fun defaultScene(): String =
        (scenes.firstOrNull { it.meta.price == 0L && it.meta.prestigeReq == 0 } ?: scenes.firstOrNull())?.meta?.id ?: "apartment"

    companion object {
        /** Every .toml file under [root], for tests and tools. */
        fun filesIn(root: File, labelPrefix: String = "builtin:"): List<SourceFile> =
            root.walkTopDown().filter { it.isFile && it.extension == "toml" }.sortedBy { it.path }.map {
                val rel = it.relativeTo(root).invariantSeparatorsPath
                SourceFile(rel, "$labelPrefix$rel", it.readText())
            }.toList()

        fun fromFiles(files: List<SourceFile>, initialErrors: List<String> = emptyList()): Registry {
            val errors = initialErrors.toMutableList()
            val bases = sortedMapOf<String, T>()
            val ears = sortedMapOf<String, T>()
            val tails = sortedMapOf<String, T>()
            val moves = sortedMapOf<String, T>()
            val cats = sortedMapOf<String, T>()
            val accessories = sortedMapOf<String, T>()
            val room = sortedMapOf<String, T>()
            val toys = sortedMapOf<String, T>()
            val scenes = sortedMapOf<String, T>()
            val themes = sortedMapOf<String, T>()
            val perks = sortedMapOf<String, PerkDef>()
            val achievements = sortedMapOf<String, AchievementDef>()
            val camos = sortedMapOf<String, CamoDef>()
            val outdoors = sortedMapOf<String, OutdoorDef>()
            var messages = Messages.EMPTY

            fun <R> attempt(label: String, f: () -> R): R? = try {
                f()
            } catch (e: ContentError) {
                errors += "$label: ${e.message}"
                null
            } catch (e: ClassCastException) {
                errors += "$label: ${e.message}"
                null
            }

            for (f in files) {
                if (!f.rel.endsWith(".toml")) continue
                val parsed = Toml.parse(f.text)
                if (parsed.hasErrors()) {
                    errors += "${f.label}: ${parsed.errors().joinToString("; ") { it.toString() }}"
                    continue
                }
                val top = f.rel.substringBefore('/')
                val t = T(parsed, f.label.substringAfterLast('/').removeSuffix(".toml"))
                val ok = attempt(f.label) {
                    when (top) {
                        "perks.toml" -> t.tables("perk").forEach { p -> parsePerk(p).let { perks[it.id] = it } }
                        "achievements.toml" -> t.tables("achievement").forEach { a -> parseAchievement(a).let { achievements[it.id] = it } }
                        "camos.toml" -> t.tables("camo").forEach { c -> parseCamo(c).let { camos[it.id] = it } }
                        "bases" -> bases[t.str("id")] = t
                        "cat_parts" -> {
                            t.tables("ears").forEach { ears[it.str("id")] = it }
                            t.tables("tail").forEach { tails[it.str("id")] = it }
                            t.tables("move").forEach { moves[it.str("id")] = it }
                        }
                        "cats" -> cats[t.str("id")] = t.also { it.str("name"); it.str("base") }
                        "accessories" -> accessories[t.str("id")] = t
                        "room" -> room[t.str("id")] = t
                        "toys" -> toys[t.str("id")] = t
                        "scenes" -> scenes[t.str("id")] = t
                        "themes" -> themes[t.str("id")] = t.also { it.meta() }
                        "outdoors" -> if (f.rel.endsWith("/messages.toml")) messages = resolveMessages(t) else resolveOutdoor(t).let { outdoors[it.scene] = it }
                        else -> throw ContentError("unknown content folder '$top'")
                    }
                }
                if (ok != null) artProblems(f, parsed, errors)
            }

            val camoList = camos.values.sortedWith(compareBy<CamoDef>({ it.category }, { it.order }, { it.name })).filter { c ->
                val e = camoSubstError(c)
                if (e != null) errors += e
                e == null
            }

            fun <D> finish(raw: Map<String, T>, resolve: (T) -> D, meta: (D) -> Meta): List<D> =
                raw.values.mapNotNull { r ->
                    try {
                        resolve(r)
                    } catch (e: ContentError) {
                        errors += e.message ?: "error"
                        null
                    }
                }.sortedWith(compareBy(Meta.ORDER, meta))

            fun <D> parts(raw: Map<String, T>, resolve: (T) -> D): Map<String, D> = raw.mapNotNull { (k, r) ->
                try {
                    k to resolve(r)
                } catch (e: ContentError) {
                    errors += e.message ?: "error"
                    null
                }
            }.toMap()
            val baseArt = parts(bases, ::resolveBase)
            val earArt = parts(ears, ::resolveEars)
            val tailArt = parts(tails, ::resolveTail)
            val moveArt = parts(moves, ::resolveMove)

            val reg = Registry(
                cats = finish(cats, { resolveCat(it, baseArt, earArt, tailArt, camoList, moveArt) }, { it.meta }),
                accessories = finish(accessories, ::resolveAccessory, { it.meta }),
                room = finish(room, ::resolveRoom, { it.meta }),
                toys = finish(toys, ::resolveToy, { it.meta }),
                scenes = finish(scenes, ::resolveScene, { it.meta }),
                themes = finish(themes, ::resolveTheme, { it.meta }),
                perks = perks.values.toList(),
                achievements = achievements.values.sortedWith(compareBy({ it.metric.ordinal }, { it.threshold })),
                camos = camoList,
                errors = emptyList(),
            )
            reg.validate(errors)
            for (o in outdoors.keys) if (reg.scene(o) == null) errors += "outdoors '$o': no scene with that id"
            for (sc in reg.scenes) if (sc.meta.id !in outdoors) errors += "scene '${sc.meta.id}': no outdoors (add outdoors/${sc.meta.id}.toml)"
            return Registry(reg.cats, reg.accessories, reg.room, reg.toys, reg.scenes, reg.themes, reg.perks, reg.achievements, reg.camos, errors, outdoors.values.toList(), messages)
        }

        /** Report art that loading had to change (tabs, control characters, wide characters). */
        private fun artProblems(f: SourceFile, root: TomlTable, errors: MutableList<String>) {
            fun walk(v: Any?, path: String, inArt: Boolean) {
                when (v) {
                    is String -> if (inArt) {
                        val found = artProblems(v).fold(mutableListOf<Pair<Int, ArtProblem>>()) { acc, p -> if (acc.lastOrNull() != p) acc += p; acc }
                        if (found.isEmpty()) return
                        val multiline = v.contains('\n')
                        val parts = found.take(MAX_ART_PROBLEMS).map { (line, p) -> if (multiline) "line $line: $p" else p.toString() }.toMutableList()
                        if (found.size > MAX_ART_PROBLEMS) parts += "and ${found.size - MAX_ART_PROBLEMS} more"
                        errors += "${f.label}: $path: ${parts.joinToString("; ")}"
                    }
                    is TomlArray -> for (i in 0 until v.size()) {
                        val item = v.get(i)
                        val id = (item as? TomlTable)?.get(listOf("id")) as? String
                        walk(item, if (id != null) "$path '$id'" else "$path[$i]", inArt)
                    }
                    is TomlTable -> for (k in v.keySet().sorted()) {
                        walk(v.get(listOf(k)), if (path.isEmpty()) k else "$path.$k", inArt || k in ART_KEYS)
                    }
                }
            }
            walk(root, "", false)
        }

        private fun camoSubstError(c: CamoDef): String? {
            for ((k, v) in c.subst) {
                if (k !in CAMO_KEYS) return "camo '${c.id}': can only change F, G, C or P, not '$k'"
                if (v.codePointCount(0, v.length) != 1) return "camo '${c.id}': '$k' must map to exactly one character"
            }
            return null
        }

        private fun parsePerk(p: T) = PerkDef(
            id = p.str("id"),
            name = p.str("name"),
            description = p.strOrNull("description") ?: "",
            effect = p.enum("effect", { s -> PerkEffect.entries.firstOrNull { it.key == s } }, null) ?: throw ContentError("perk: missing field `effect`"),
            perRank = p.doubleOrNull("per_rank") ?: 0.0,
            maxRank = p.int("max_rank"),
            costBase = p.long("cost_base"),
            costStep = p.longOrNull("cost_step") ?: 0,
        )

        private fun parseAchievement(a: T) = AchievementDef(
            id = a.str("id"),
            name = a.str("name"),
            description = a.strOrNull("description") ?: "",
            metric = a.enum("metric", Metric::parse, null) ?: throw ContentError("achievement: missing field `metric`"),
            threshold = a.long("threshold"),
            reward = a.longOrNull("reward") ?: 0,
        )

        private fun parseCamo(c: T): CamoDef {
            val ch = c.tableOrNull("challenge")?.let {
                Challenge(it.enum("metric", { s -> CatMetric.entries.firstOrNull { m -> m.key == s } }, null) ?: throw ContentError("camo: challenge needs a metric"), it.long("threshold"))
            }
            return CamoDef(
                id = c.str("id"),
                name = c.str("name"),
                description = c.strOrNull("description") ?: "",
                category = c.enum("category", { s -> CamoCategory.entries.firstOrNull { it.key == s } }, null) ?: throw ContentError("camo: missing field `category`"),
                order = c.intOrNull("order") ?: 100,
                subst = c.stringMap("subst"),
                effect = c.enum("effect", { s -> CamoEffect.entries.firstOrNull { it.name.lowercase() == s } }, CamoEffect.None),
                challenge = ch,
                requires = c.strings("requires"),
                requiresAllBase = c.bool("requires_all_base", false),
                requiresCats = c.tableOrNull("requires_cats")?.let { RequiresCats(it.str("camo"), it.int("count")) },
                xp = c.longOrNull("xp"),
                pattern = c.strOrNull("pattern")?.let {
                    dev.thaumiel.catcompanion.core.render.cat.Pattern.parse(it) ?: throw ContentError("camo: unknown pattern '$it'")
                },
            )
        }
    }

    private fun validate(errors: MutableList<String>) {
        if (cats.none { it.starter }) errors += "no starter cat defined (set `starter = true` on one cat)"
        if (scenes.isEmpty()) errors += "no scenes defined"
        for (c in camos) {
            for (r in c.requires + listOfNotNull(c.requiresCats?.camo)) {
                if (camo(r) == null) errors += "camo '${c.id}': requires unknown camo '$r'"
            }
            if (c.challenge == null && c.requires.isEmpty() && !c.requiresAllBase && c.requiresCats == null) {
                errors += "camo '${c.id}': needs a challenge or a requirement"
            }
        }
        for (c in cats) {
            for (look in listOf(c.look, c.variant)) {
                for (extra in look.extras) {
                    if (accessory(extra) == null) errors += "cat '${c.meta.id}': unknown extra accessory '$extra'"
                }
            }
        }
    }
}
