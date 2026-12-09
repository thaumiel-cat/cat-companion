package dev.thaumiel.catcompanion.core.content

import dev.thaumiel.catcompanion.core.render.cat.BaseArt
import dev.thaumiel.catcompanion.core.render.cat.CatArt
import dev.thaumiel.catcompanion.core.render.cat.CatPaint
import dev.thaumiel.catcompanion.core.render.cat.CellKind
import dev.thaumiel.catcompanion.core.render.cat.EarArt
import dev.thaumiel.catcompanion.core.render.cat.FineArt
import dev.thaumiel.catcompanion.core.render.cat.LINE_CHARS
import dev.thaumiel.catcompanion.core.render.cat.Mask
import dev.thaumiel.catcompanion.core.render.cat.Pattern
import dev.thaumiel.catcompanion.core.render.cat.TailArt
import dev.thaumiel.catcompanion.core.render.cat.TailFrame
import dev.thaumiel.catcompanion.core.render.cat.kindOf

/*
 * Turning parsed TOML into content, ported from the `resolve*` functions in
 * src/content/{cat,items,scene}.rs.
 *
 * Cats (Android): a base holds hand-drawn region masks for the body, heads
 * and raised paws; cat_parts/ holds the ears and tails. A breed picks its
 * ears and tail, and adds its colours and coat pattern. render/cat stacks
 * the parts for each pose and turns them into characters.
 */

private fun parseRgb(id: String, what: String, s: String): Rgb {
    val hex = s.trim().removePrefix("#").takeIf { s.trim().startsWith("#") && it.length == 6 && it.all { c -> c.isDigit() || c.lowercaseChar() in 'a'..'f' } }
        ?: throw ContentError("cat '$id': $what colour '$s' must look like \"#ff8899\"")
    val v = hex.toInt(16)
    return Rgb((v shr 16) and 0xFF, (v shr 8) and 0xFF, v and 0xFF)
}

private fun parseColors(id: String, raw: T?, over: T?): CatColors {
    fun pick(key: String, what: String): Rgb? = (over?.strOrNull(key) ?: raw?.strOrNull(key))?.let { parseRgb(id, what, it) }
    for (t in listOfNotNull(raw, over)) for (k in t.keys()) {
        if (k != "fur" && k != "outline" && Region.ofKey(k) == null) {
            throw ContentError("cat '$id': unknown colour '$k' (use body, patch, patch2, patch3, chest, points, inner_ear, eyes, nose, outline)")
        }
    }
    val fills = linkedMapOf<Region, Rgb>()
    // `fur` is the old name for the body colour.
    pick("fur", "fur")?.let { fills[Region.Body] = it }
    for (r in Region.entries) pick(r.key, r.key.replace('_', ' '))?.let { fills[r] = it }
    return CatColors(fills, pick("outline", "outline"))
}

private fun parseStyle(t: T, key: String): CatStyle? = t.strOrNull(key)?.let { s ->
    CatStyle.entries.firstOrNull { it.name.lowercase() == s } ?: throw ContentError("unknown style `$s`")
}

/** A mask (`mask`) with its anchors (`anchors = { name = [x, y] }`), checking it has [need]. */
private fun parseMask(what: String, t: T, need: List<String>): Mask {
    val anchors = t.tableOrNull("anchors")?.let { a ->
        a.keys().associateWith { k -> a.ints2(k) ?: throw ContentError("$what: anchor '$k' should be [x, y]") }
    } ?: emptyMap()
    val m = try {
        Mask.parse(t.str("mask"), anchors) { kindOf(it) != CellKind.Line || it in LINE_CHARS }
    } catch (e: IllegalArgumentException) {
        throw ContentError("$what: unknown mask letter ${e.message}")
    }
    if (m.w == 0) throw ContentError("$what: empty mask")
    for (k in need) if (k !in anchors) throw ContentError("$what: missing anchor '$k'")
    for ((k, p) in anchors) if (p.first !in -4..m.w + 4 || p.second !in -4..m.h + 4) throw ContentError("$what: anchor '$k' is far outside the mask")
    return m
}

/** Anchors every running frame needs, so the tail and accessories attach (it draws its own ears). */
internal val RUN_ANCHORS = listOf("tail", "hat", "face", "neck", "back")

internal fun resolveBase(raw: T): BaseArt {
    val id = raw.str("id")
    val what = "base '$id'"
    fun part(key: String, need: List<String>) = parseMask("$what [$key]", raw.tableOrNull(key) ?: throw ContentError("$what: missing [$key]"), need)
    val headsT = raw.tableOrNull("head") ?: throw ContentError("$what: missing [head.neutral]")
    val heads = headsT.keys().filter { headsT.isTable(it) }.associateWith { k ->
        parseMask("$what [head.$k]", headsT.tableOrNull(k)!!, listOf("neck", "ear_far", "ear_near", "hat", "face"))
    }
    if ("neutral" !in heads) throw ContentError("$what: missing [head.neutral]")
    val pawsT = raw.tableOrNull("paw")
    val paws = pawsT?.keys()?.associateWith { k -> pawsT.tables(k).mapIndexed { i, f -> parseMask("$what paw.$k[$i]", f, listOf("root")) } } ?: emptyMap()
    return BaseArt(
        id = id,
        sit = part("sit", listOf("head", "tail", "paw", "neck", "back")),
        sleep = part("sleep", listOf("tail", "ear_far", "ear_near", "hat", "face", "neck", "back")),
        heads = heads,
        paws = paws,
        fluffy = raw.bool("fluffy", false),
        run = raw.tables("run").mapIndexed { i, f -> parseMask("$what run[$i]", f, RUN_ANCHORS) },
    )
}

/** Anchors every move frame needs: the run's, plus the balance point the game moves the cat by. */
internal val MOVE_ANCHORS = RUN_ANCHORS + "centre"

/** A move (`[[move]]` in cat_parts/moves.toml): side-view frames for playing with toys, shared by every base. */
internal fun resolveMove(raw: T): List<Mask> {
    val id = raw.str("id")
    val frames = raw.tables("frame").mapIndexed { i, f -> parseMask("move '$id' frame $i", f, MOVE_ANCHORS) }
    if (frames.isEmpty()) throw ContentError("move '$id' has no frames")
    return frames
}

/** Ears (`[[ears]]` in cat_parts/ears.toml): a far and a near ear, each anchored at its base. */
internal fun resolveEars(raw: T): EarArt {
    val id = raw.str("id")
    fun ear(k: String) = parseMask("ears '$id' $k", raw.tableOrNull(k) ?: throw ContentError("ears '$id': missing [$k]"), listOf("base"))
    return EarArt(id, ear("far"), ear("near"))
}

/** A tail (`[[tail]]` in cat_parts/tails.toml): swish frames and a sleeping one, anchored at the root. */
internal fun resolveTail(raw: T): TailArt {
    val id = raw.str("id")
    fun frame(what: String, t: T) = TailFrame(parseMask("tail '$id' $what", t, listOf("root")), t.bool("front", false))
    val frames = raw.tables("frame").mapIndexed { i, f -> frame("frame $i", f) }
    if (frames.isEmpty()) throw ContentError("tail '$id' has no frames")
    return TailArt(
        id, frames,
        frame("sleep", raw.tableOrNull("sleep") ?: throw ContentError("tail '$id': missing [tail.sleep]")),
        raw.tableOrNull("run")?.let { frame("run", it) },
    )
}

private fun parsePattern(what: String, s: String?): Pattern? = s?.let {
    Pattern.parse(it) ?: throw ContentError("$what: unknown pattern '$it' (use ${Pattern.entries.joinToString { p -> p.key }})")
}

/** A camo's pattern: its own `pattern`, or one matching the characters it used on the desktop. */
internal fun camoPattern(c: CamoDef): Pattern = c.pattern ?: when (c.subst["F"]) {
    "|" -> Pattern.Pinstripe
    "." -> Pattern.Speckle
    "/" -> Pattern.Brindle
    "^" -> Pattern.Chevron
    ")" -> Pattern.Crescent
    "x" -> Pattern.Check
    "#" -> Pattern.Weave
    "%" -> Pattern.Tortie
    "@" -> Pattern.Marble
    "*" -> Pattern.Stars
    else -> Pattern.Pinstripe
}

internal fun resolveCat(raw: T, bases: Map<String, BaseArt>, ears: Map<String, EarArt>, tails: Map<String, TailArt>, camos: List<CamoDef>, moves: Map<String, List<Mask>> = emptyMap()): CatDef {
    val meta = raw.meta()
    val id = meta.id
    val baseName = raw.str("base")
    val base = bases[baseName] ?: throw ContentError("cat '$id': unknown base '$baseName'")
    val earName = raw.strOrNull("ears") ?: "pointed"
    val tailName = raw.strOrNull("tail") ?: "slim"
    val art = CatArt(
        base,
        ears[earName] ?: throw ContentError("cat '$id': unknown ears '$earName' (use ${ears.keys.joinToString()})"),
        tails[tailName] ?: throw ContentError("cat '$id': unknown tail '$tailName' (use ${tails.keys.joinToString()})"),
        (raw.doubleOrNull("size") ?: 1.0).also { if (it !in 0.7..1.3) throw ContentError("cat '$id': size should be 0.7 to 1.3") },
        moves,
    )
    val extras = raw.strings("extras")
    val style = parseStyle(raw, "style") ?: CatStyle.Normal
    val rawColors = raw.tableOrNull("colors")
    val colors = parseColors(id, rawColors, null)
    val pattern = parsePattern("cat '$id'", raw.strOrNull("pattern")) ?: Pattern.Solid
    val strength = raw.doubleOrNull("pattern_strength") ?: 0.85
    val seed = id.fold(7) { h, c -> h * 31 + c.code } and 0xffff
    val alpha = if (style == CatStyle.Dim) 0.62 else 1.0
    val paint = CatPaint(colors, pattern, strength, alpha = alpha, seed = seed)
    val look = CatLook(art, paint, extras, style)

    // The variant: its colours, pattern and style layered over the breed's own, and a shine.
    val v = raw.tableOrNull("variant")
    val variantName = v?.str("name") ?: "Shiny ${meta.name}"
    val vStyle = v?.let { parseStyle(it, "style") } ?: CatStyle.Bold
    val vPaint = CatPaint(
        parseColors(id, rawColors, v?.tableOrNull("colors")),
        parsePattern("cat '$id' variant", v?.strOrNull("pattern")) ?: pattern,
        strength,
        alpha = if (vStyle == CatStyle.Dim) 0.62 else 1.0,
        shiny = true,
        seed = seed,
    )
    val variant = CatLook(art, vPaint, extras + (v?.strings("extras") ?: emptyList()), vStyle)

    val camoIds = camos.associateBy { it.id }
    val buildCamo = { camoId: String ->
        camoIds[camoId]?.let { camo ->
            fun with(l: CatLook) = CatLook(l.art, l.paint.copy(camo = camoPattern(camo), effect = camo.effect), l.extras, l.style)
            with(look) to with(variant)
        }
    }
    return CatDef(meta, raw.bool("starter", false), look, variantName, variant, buildCamo)
}

/** Accessory art for the fine-text cat: palette letters, optional pinned characters, and the anchor cell. */
private fun parseFine(id: String, t: T?): FineArt? {
    if (t == null) return null
    val palette = t.tableOrNull("palette")?.let { p ->
        p.keys().associate { k ->
            if (k.length != 1) throw ContentError("accessory '$id': palette key '$k' must be one character")
            k[0] to parseRgb(id, "palette", p.str(k))
        }
    } ?: throw ContentError("accessory '$id': [fine] needs a palette")
    val glyphs = t.tableOrNull("glyphs")?.let { g ->
        g.keys().associate { k ->
            val v = g.str(k)
            if (k.length != 1 || v.length != 1) throw ContentError("accessory '$id': glyphs map one letter to one character")
            k[0] to v[0]
        }
    } ?: emptyMap()
    val mask = try {
        Mask.parse(t.str("art"), emptyMap()) { it in palette }
    } catch (e: IllegalArgumentException) {
        throw ContentError("accessory '$id': ${e.message} is not in the palette")
    }
    val anchor = t.ints2("anchor") ?: (mask.w / 2 to mask.h - 1)
    return FineArt(mask, palette, glyphs, anchor)
}

internal fun resolveAccessory(raw: T): AccessoryDef {
    val meta = raw.meta()
    val id = meta.id
    val slot = raw.enum("slot", Slot::parse, null) ?: throw ContentError("accessory '$id': missing field `slot`")
    val layer = raw.enum("layer", { s -> Layer.entries.firstOrNull { it.name.lowercase() == s } }, null)
        ?: if (slot == Slot.Back) Layer.Behind else Layer.Front
    val artT = raw.tableOrNull("art") ?: throw ContentError("accessory '$id' has no art")
    val art = java.util.TreeMap<Size, Pair<Art, Cell>>()
    for (tier in artT.keys()) {
        val a = artT.tableOrNull(tier)!!
        val size = Size.parse(tier) ?: throw ContentError("accessory '$id': unknown tier '$tier'")
        val parsed = Art.parse(a.str("text"))
        if (parsed.isEmpty) throw ContentError("accessory '$id': empty art for tier '$tier'")
        // Without an explicit anchor, hats sit on their bottom row and everything else hangs from its centre.
        val anchor = a.ints2("anchor") ?: if (slot == Slot.Hat) (parsed.width / 2) to (parsed.height - 1) else (parsed.width / 2) to (parsed.height / 2)
        art[size] = parsed to anchor
    }
    if (art.isEmpty()) throw ContentError("accessory '$id' has no art")
    return AccessoryDef(meta, slot, layer, art, parseFine(id, raw.tableOrNull("fine")))
}

private fun collectFrames(id: String, t: T): List<String> {
    val all = listOfNotNull(t.strOrNull("art")) + t.strings("frames")
    if (all.isEmpty()) throw ContentError("item '$id' has no art or frames")
    return all
}

internal fun resolveRoom(raw: T): RoomItemDef {
    val meta = raw.meta()
    val frames = collectFrames(meta.id, raw)
    return RoomItemDef(
        meta = meta,
        slot = raw.enum("slot", RoomSlot::parse, null) ?: throw ContentError("room item '${meta.id}': missing field `slot`"),
        frames = frames.map(Art::parse),
        rawFrames = frames,
        night = raw.strOrNull("night")?.let(Art::parse),
        fps = (raw.doubleOrNull("fps") ?: 2.0).toFloat(),
        clock = raw.bool("clock", false),
        tile = raw.bool("tile", false),
        napSpot = raw.bool("nap_spot", false),
    )
}

internal fun resolveToy(raw: T): ToyDef {
    val meta = raw.meta()
    return ToyDef(
        meta = meta,
        frames = collectFrames(meta.id, raw).map(Art::parse),
        fps = (raw.doubleOrNull("fps") ?: 2.0).toFloat(),
        placement = raw.enum("placement", { s -> Placement.entries.firstOrNull { it.name.lowercase() == s } }, Placement.Beside),
        play = raw.bool("play", true),
    )
}

internal fun resolveScene(raw: T): SceneDef {
    val meta = raw.meta()
    val id = meta.id
    val features = raw.tables("features").mapIndexed { i, f ->
        val frames = listOfNotNull(f.strOrNull("art")).map(Art::parse) + f.strings("frames").map(Art::parse)
        if (frames.isEmpty()) throw ContentError("scene '$id': feature $i has no art")
        Feature(
            anchor = f.enum("anchor", { s -> Anchor.entries.firstOrNull { it.key == s } }, Anchor.TopLeft),
            dx = f.intOrNull("dx") ?: 0,
            dy = f.intOrNull("dy") ?: 0,
            frames = frames,
            fps = (f.doubleOrNull("fps") ?: 1.0).toFloat(),
            night = f.strOrNull("night")?.let(Art::parse),
            dim = f.bool("dim", false),
        )
    }
    val particles = raw.tables("particles").mapIndexed { i, p ->
        val glyphs = p.str("glyphs").let { g -> buildString { g.codePoints().forEach { append(cleanChar(it)) } } }
        if (glyphs.isEmpty()) throw ContentError("scene '$id': particle emitter $i has no glyphs")
        val clip = p.intOrNull("clip")
        if (clip != null && clip >= features.size) throw ContentError("scene '$id': particle emitter $i clips to missing feature $clip")
        val area = p.arrayOrEmpty("area").map { (it as? Number)?.toFloat() ?: throw ContentError("scene '$id': area must be numbers") }
        ParticleDef(
            kind = p.enum("kind", { s -> ParticleKind.entries.firstOrNull { it.name.lowercase() == s } }, null) ?: throw ContentError("scene '$id': particle emitter $i has no kind"),
            glyphs = glyphs,
            rate = (p.doubleOrNull("rate") ?: 10.0).toFloat(),
            count = p.intOrNull("count") ?: 30,
            vx = (p.doubleOrNull("vx") ?: 0.0).toFloat(),
            vy = (p.doubleOrNull("vy") ?: 0.0).toFloat(),
            wobble = (p.doubleOrNull("wobble") ?: 0.0).toFloat(),
            area = if (p.has("area")) area.also { if (it.size != 4) throw ContentError("scene '$id': area needs 4 numbers") } else listOf(0f, 0f, 1f, 1f),
            clip = clip,
            dim = p.bool("dim", false),
        )
    }
    val blocks = raw.strings("blocks").map { RoomSlot.parse(it) ?: throw ContentError("scene '$id': unknown room slot '$it'") }
    val floorSrc = raw.strOrNull("floor") ?: ""
    val floor = if (floorSrc.isBlank()) Art.parse("=") else Art.parse(floorSrc)
    val wallFx = raw.tableOrNull("wall_fx")?.let { resolveWallFx(it, "scene '$id'") }
    return SceneDef(meta, Art.parse(raw.strOrNull("wall") ?: ""), floor, features, particles, blocks, wallFx)
}

internal fun resolveWallFx(t: T, what: String): WallFx {
    fun color(key: String): Rgb? = t.strOrNull(key)?.let { s ->
        val hex = s.trim().removePrefix("#").takeIf { s.trim().startsWith("#") && it.length == 6 && it.all { c -> c.isDigit() || c.lowercaseChar() in 'a'..'f' } }
            ?: throw ContentError("$what: wall fx $key '$s' must look like \"#ff8899\"")
        val v = hex.toInt(16)
        Rgb((v shr 16) and 0xFF, (v shr 8) and 0xFF, v and 0xFF)
    }
    val fx = WallFx(
        warp = t.doubleOrNull("warp") ?: 0.0,
        speed = t.doubleOrNull("speed") ?: 1.0,
        pulse = t.doubleOrNull("pulse") ?: 0.0,
        glitch = t.doubleOrNull("glitch") ?: 0.0,
        surge = t.doubleOrNull("surge") ?: 0.0,
        cascade = t.doubleOrNull("cascade") ?: 0.0,
        smear = t.doubleOrNull("smear") ?: 0.0,
        dropout = t.doubleOrNull("dropout") ?: 0.0,
        color = color("color"),
        glow = color("glow"),
        hot = color("hot"),
    )
    if (fx.warp < 0 || fx.speed < 0) throw ContentError("$what: wall fx warp and speed can't be negative")
    val unit = listOf("pulse" to fx.pulse, "glitch" to fx.glitch, "surge" to fx.surge, "cascade" to fx.cascade, "smear" to fx.smear, "dropout" to fx.dropout)
    unit.firstOrNull { it.second !in 0.0..1.0 }?.let { throw ContentError("$what: wall fx ${it.first} goes from 0 to 1") }
    return fx
}

internal fun resolveTheme(raw: T): ThemeDef = ThemeDef(
    meta = raw.meta(),
    fg = raw.strOrNull("fg") ?: "reset",
    bg = raw.strOrNull("bg") ?: "reset",
    dim = raw.strOrNull("dim") ?: "dim",
    accent = raw.strOrNull("accent") ?: "reset",
)

/** An outdoors file (Android): the run strip for one scene. */
internal fun resolveOutdoor(raw: T): OutdoorDef {
    val scene = raw.str("scene")
    val what = "outdoors '$scene'"
    fun art(t: T, key: String) = Art.parse(t.str(key)).also { if (it.width == 0) throw ContentError("$what: `$key` is empty") }
    val goal = raw.tableOrNull("goal") ?: throw ContentError("$what: missing [goal]")
    val mark = goal.strOrNull("mark") ?: "*"
    if (mark.codePointCount(0, mark.length) != 1) throw ContentError("$what: goal mark should be one character")
    val layers = raw.tables("sky").map { l ->
        OutdoorLayer(
            art = art(l, "art"),
            speed = l.doubleOrNull("speed") ?: 0.0,
            lift = l.intOrNull("lift") ?: 0,
            top = l.intOrNull("top"),
            gap = l.intOrNull("gap") ?: 0,
            dim = l.bool("dim", false),
            fx = l.tableOrNull("fx")?.let { resolveWallFx(it, what) },
        )
    }
    val speed = raw.doubleOrNull("speed") ?: 4.0
    if (speed <= 0) throw ContentError("$what: speed should be above 0")
    return OutdoorDef(
        scene = scene,
        goal = goal.str("name"),
        far = art(goal, "far"),
        near = art(goal, "near"),
        mark = mark[0],
        sink = (goal.intOrNull("sink") ?: 0).coerceIn(0, 2),
        layers = layers,
        ground = art(raw, "ground"),
        speed = speed,
    )
}

/** outdoors/messages.toml: nudges and credited quotes for the run screen. */
internal fun resolveMessages(raw: T): Messages = Messages(
    nudges = raw.tables("nudge").map { it.str("text") },
    quotes = raw.tables("quote").map { q ->
        Quote(q.str("text"), q.str("who").also { if (it.isBlank()) throw ContentError("messages: a quote has no `who`") }, q.strOrNull("source"))
    },
)
