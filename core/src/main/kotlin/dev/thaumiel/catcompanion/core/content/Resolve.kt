package dev.thaumiel.catcompanion.core.content

/*
 * Turning parsed TOML into content, ported from the `resolve*` functions in
 * src/content/{cat,items,scene}.rs.
 *
 * A base holds hand-drawn art per size tier and pose, using placeholder
 * letters that each breed substitutes:
 *   E eyes · N nose · F fur markings · G second patch (defaults to F)
 *   C chest · P points (ears, paws)
 */

private fun parseRgb(id: String, what: String, s: String): Rgb {
    val hex = s.trim().removePrefix("#").takeIf { s.trim().startsWith("#") && it.length == 6 && it.all { c -> c.isDigit() || c.lowercaseChar() in 'a'..'f' } }
        ?: throw ContentError("cat '$id': $what colour '$s' must look like \"#ff8899\"")
    val v = hex.toInt(16)
    return Rgb((v shr 16) and 0xFF, (v shr 8) and 0xFF, v and 0xFF)
}

private fun parseColors(id: String, raw: T?, over: T?): CatColors {
    fun pick(key: String, what: String): Rgb? = (over?.strOrNull(key) ?: raw?.strOrNull(key))?.let { parseRgb(id, what, it) }
    return CatColors(fur = pick("fur", "fur"), eyes = pick("eyes", "eye"))
}

private fun singleChar(id: String, s: String): Char {
    if (s.codePointCount(0, s.length) != 1) throw ContentError("cat '$id': substitution '$s' must be exactly one character")
    return s[0]
}

private fun buildSubst(id: String, map: Map<String, String>): Map<Char, Char> {
    val out = linkedMapOf('E' to 'o', 'N' to 'w', 'F' to ' ', 'C' to ' ', 'P' to ' ')
    var hasG = false
    for ((k, v) in map.toSortedMap()) {
        val kc = singleChar(id, k)
        val vc = singleChar(id, v)
        if (kc !in PLACEHOLDERS) throw ContentError("cat '$id': '$kc' is not a placeholder (use one of E N F G C P)")
        hasG = hasG || kc == 'G'
        out[kc] = vc
    }
    if (!hasG) out['G'] = out.getValue('F')
    return out
}

private fun parseAnchors(id: String, raw: T?): Map<Slot, Cell> {
    if (raw == null) return emptyMap()
    return raw.keys().associate { k ->
        val slot = Slot.parse(k) ?: throw ContentError("base '$id': unknown anchor slot '$k'")
        slot to (raw.ints2(k) ?: throw ContentError("base '$id': anchor '$k' should be [x, y]"))
    }.toSortedMap()
}

private class RawPatch(val tier: String, val pose: String, val row: Int, val text: String)

private fun rawPose(t: T, pose: Pose): String = when (pose) {
    Pose.Sit, Pose.Blink -> t.str("sit")
    Pose.Tail -> t.strOrNull("tail") ?: t.str("sit")
    Pose.Play -> t.strOrNull("play") ?: t.strOrNull("tail") ?: t.str("sit")
    Pose.Sleep -> t.strOrNull("sleep") ?: t.str("sit")
}

private fun buildLook(base: T, patches: List<RawPatch>, subst: Map<Char, Char>, extras: List<String>, style: CatStyle, colors: CatColors): CatLook {
    val baseId = base.str("id")
    val tiersT = base.tableOrNull("tiers") ?: throw ContentError("base '$baseId': missing field `tiers`")
    val tiers = java.util.TreeMap<Size, TierArt>()
    for (tname in tiersT.keys()) {
        val t = tiersT.tableOrNull(tname)!!
        val size = Size.parse(tname) ?: throw ContentError("base '$baseId': unknown tier '$tname'")
        val anchors = parseAnchors(baseId, t.tableOrNull("anchors") ?: throw ContentError("base '$baseId': tier '$tname' has no anchors"))
        // Sleeping poses share the head position with the sitting pose.
        val sleepAnchors = t.tableOrNull("sleep_anchors")?.let { parseAnchors(baseId, it) }
            ?: anchors.filterKeys { it == Slot.Hat || it == Slot.Face }
        val poses = java.util.TreeMap<Pose, Art>()
        val eyes = java.util.TreeMap<Pose, Set<Cell>>()
        for (pose in Pose.entries) {
            var art = Art.parse(rawPose(t, pose))
            for (p in patches) {
                val tierOk = p.tier == "*" || p.tier == tname
                val poseOk = p.pose == "*" || p.pose == pose.key || (pose == Pose.Blink && p.pose == "sit")
                if (tierOk && poseOk) art = art.patchRow(p.row, p.text)
            }
            if (pose != Pose.Blink) {
                val cells = LinkedHashSet<Cell>()
                art.rows.forEachIndexed { y, row -> row.forEachIndexed { x, c -> if (c == 'E') cells += x to y } }
                eyes[pose] = cells
            }
            poses[pose] = if (pose == Pose.Blink) art.substitute(subst + ('E' to '-')) else art.substitute(subst)
        }
        tiers[size] = TierArt(poses, eyes, anchors, sleepAnchors)
    }
    if (tiers.isEmpty()) throw ContentError("base '$baseId' has no tiers")
    return CatLook(tiers, extras, style, colors)
}

private fun parseStyle(t: T, key: String): CatStyle? = t.strOrNull(key)?.let { s ->
    CatStyle.entries.firstOrNull { it.name.lowercase() == s } ?: throw ContentError("unknown style `$s`")
}

internal fun resolveCat(raw: T, bases: Map<String, T>, camos: List<CamoDef>): CatDef {
    val meta = raw.meta()
    val id = meta.id
    val baseName = raw.str("base")
    val base = bases[baseName] ?: throw ContentError("cat '$id': unknown base '$baseName'")
    val patches = raw.tables("patch").map { RawPatch(it.strOrNull("tier") ?: "*", it.strOrNull("pose") ?: "*", it.int("row"), it.str("text")) }
    val rawSubst = raw.stringMap("subst")
    val extras = raw.strings("extras")
    val style = parseStyle(raw, "style") ?: CatStyle.Normal
    val rawColors = raw.tableOrNull("colors")
    val colors = parseColors(id, rawColors, null)
    val look = buildLook(base, patches, buildSubst(id, rawSubst), extras, style, colors)

    // The variant's substitutions and style, layered over the breed's own.
    val v = raw.tableOrNull("variant")
    val variantName: String
    val variantMap: Map<String, String>
    val variantExtras: List<String>
    val variantStyle: CatStyle
    val variantColors: CatColors
    if (v != null) {
        variantName = v.str("name")
        variantMap = rawSubst + v.stringMap("subst")
        variantExtras = extras + v.strings("extras")
        variantStyle = parseStyle(v, "style") ?: CatStyle.Bold
        variantColors = parseColors(id, rawColors, v.tableOrNull("colors"))
    } else {
        // Default level-10 variant: sparkly eyes, drawn bold.
        variantName = "Shiny ${meta.name}"
        variantMap = rawSubst + ("E" to "*")
        variantExtras = extras
        variantStyle = CatStyle.Bold
        variantColors = colors
    }
    val variant = buildLook(base, patches, buildSubst(id, variantMap), variantExtras, variantStyle, variantColors)

    val camoIds = camos.associateBy { it.id }
    val buildCamo = { camoId: String ->
        camoIds[camoId]?.let { camo ->
            fun with(map: Map<String, String>): Map<Char, Char> {
                val m = (map + camo.subst).toMutableMap()
                // A camo sets both markings; G follows F unless the camo sets it.
                if ("F" in camo.subst && "G" !in camo.subst) m["G"] = camo.subst.getValue("F")
                return buildSubst(id, m)
            }
            buildLook(base, patches, with(rawSubst), extras, style, colors) to
                buildLook(base, patches, with(variantMap), variantExtras, variantStyle, variantColors)
        }
    }
    return CatDef(meta, raw.bool("starter", false), look, variantName, variant, buildCamo)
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
    return AccessoryDef(meta, slot, layer, art)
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
    return SceneDef(meta, Art.parse(raw.strOrNull("wall") ?: ""), floor, features, particles, blocks)
}

internal fun resolveTheme(raw: T): ThemeDef = ThemeDef(
    meta = raw.meta(),
    fg = raw.strOrNull("fg") ?: "reset",
    bg = raw.strOrNull("bg") ?: "reset",
    dim = raw.strOrNull("dim") ?: "dim",
    accent = raw.strOrNull("accent") ?: "reset",
)
