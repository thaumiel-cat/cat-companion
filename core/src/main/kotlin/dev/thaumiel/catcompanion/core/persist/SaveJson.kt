@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package dev.thaumiel.catcompanion.core.persist

import dev.thaumiel.catcompanion.core.content.Registry
import dev.thaumiel.catcompanion.core.content.RoomSlot
import dev.thaumiel.catcompanion.core.content.Size
import dev.thaumiel.catcompanion.core.content.Slot
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.FileOutputStream
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.TreeMap
import java.util.TreeSet

/*
 * save.json reading and writing: the job serde does in the Rust version.
 *
 * Output matches serde_json's to_string_pretty exactly: fields in the order
 * the Rust structs declare them, unknown fields after them sorted by key,
 * 2-space indent, floats in Rust's shortest form ("25.0", "1e16"), times in
 * chrono's RFC 3339 form ("...T10:25:03.120+01:00", "Z" for UTC). So a save
 * written on the desktop and loaded and saved here comes back byte for byte.
 *
 * Reading is lenient where serde would fail (a null or a wrong type takes the
 * default), because a phone has no terminal to explain a broken save.
 */

/** A float written the way Rust writes an f64. */
fun f64(x: Double): JsonElement = JsonUnquotedLiteral(formatF64(x))

/** Rust's (ryu's) shortest round-tripping form of a double. */
fun formatF64(x: Double): String {
    if (x.isNaN() || x.isInfinite()) return "null"
    if (x == 0.0) return if (1.0 / x < 0) "-0.0" else "0.0"
    var bd = BigDecimal(x)
    for (p in 1..17) {
        val r = bd.round(MathContext(p, RoundingMode.HALF_EVEN))
        if (r.toDouble() == x) {
            bd = r
            break
        }
    }
    bd = bd.stripTrailingZeros()
    val neg = bd.signum() < 0
    val digits = bd.unscaledValue().abs().toString()
    val length = digits.length
    val k = -bd.scale() // value = digits * 10^k
    val kk = length + k // position of the decimal point
    val body = when {
        k >= 0 && kk <= 16 -> digits + "0".repeat(k) + ".0"
        kk in 1..16 -> digits.substring(0, kk) + "." + digits.substring(kk)
        kk in -4..0 -> "0." + "0".repeat(-kk) + digits
        length == 1 -> "${digits}e${kk - 1}"
        else -> "${digits[0]}.${digits.substring(1)}e${kk - 1}"
    }
    return if (neg) "-$body" else body
}

/** chrono's RFC 3339 form: fraction digits in groups of 3 as needed, "Z" for UTC. */
fun formatTime(t: OffsetDateTime): String {
    val base = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss").format(t)
    val n = t.nano
    val frac = when {
        n == 0 -> ""
        n % 1_000_000 == 0 -> String.format(java.util.Locale.ROOT, ".%03d", n / 1_000_000)
        n % 1_000 == 0 -> String.format(java.util.Locale.ROOT, ".%06d", n / 1_000)
        else -> String.format(java.util.Locale.ROOT, ".%09d", n)
    }
    val off = t.offset.totalSeconds
    val zone = if (off == 0) "Z" else {
        val a = kotlin.math.abs(off)
        String.format(java.util.Locale.ROOT, "%s%02d:%02d", if (off < 0) "-" else "+", a / 3600, a / 60 % 60)
    }
    return base + frac + zone
}

fun parseTime(s: String): OffsetDateTime? = try {
    OffsetDateTime.parse(s)
} catch (e: Exception) {
    null
}

object SaveJson {
    private val json = Json { isLenient = false }

    fun parse(text: String): JsonObject = json.parseToJsonElement(text) as? JsonObject ?: throw IllegalArgumentException("a save must be a JSON object")

    fun decode(text: String): Save = decodeSave(parse(text))

    fun encode(save: Save): String = pretty(encodeSave(save))

    // ----- Reading -----

    private class R(val o: JsonObject, known: Set<String>) {
        val unknown: Unknown = Unknown().apply { o.forEach { (k, v) -> if (k !in known) put(k, v) } }
        private fun p(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }
        fun long(k: String, d: Long) = p(k)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() } ?: d
        fun int(k: String, d: Int) = long(k, d.toLong()).toInt()
        fun double(k: String, d: Double) = p(k)?.doubleOrNull ?: d
        fun doubleOrNull(k: String) = p(k)?.doubleOrNull
        fun bool(k: String, d: Boolean) = p(k)?.booleanOrNull ?: d
        fun boolOrNull(k: String) = p(k)?.booleanOrNull
        fun str(k: String, d: String) = p(k)?.takeIf { it.isString }?.content ?: d
        fun strOrNull(k: String) = p(k)?.takeIf { it.isString }?.content
        fun date(k: String): LocalDate? = strOrNull(k)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        fun time(k: String): OffsetDateTime? = strOrNull(k)?.let(::parseTime)
        fun obj(k: String) = o[k] as? JsonObject
        fun arr(k: String) = (o[k] as? JsonArray) ?: JsonArray(emptyList())
        fun strings(k: String) = arr(k).mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
        fun stringSet(k: String) = TreeSet(strings(k))
        fun <K : Comparable<K>, V> map(k: String, key: (String) -> K?, value: (JsonElement) -> V?): TreeMap<K, V> {
            val out = TreeMap<K, V>()
            obj(k)?.forEach { (kk, v) -> val kx = key(kk); val vx = value(v); if (kx != null && vx != null) out[kx] = vx }
            return out
        }
    }

    private fun str(e: JsonElement) = (e as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun slotMap(e: JsonElement): TreeMap<Slot, String>? = (e as? JsonObject)?.let { o ->
        TreeMap<Slot, String>().apply { o.forEach { (k, v) -> val s = Slot.entries.firstOrNull { it.key == k }; val id = str(v); if (s != null && id != null) put(s, id) } }
    }

    private val CAT_STATS = setOf("sessions", "focus_secs", "longest_session_min", "long_sessions", "best_chain_min", "early_sessions", "late_sessions", "day", "day_sessions", "best_day_sessions")
    private fun decodeCatStats(o: JsonObject?): CatStats {
        val r = R(o ?: JsonObject(emptyMap()), CAT_STATS)
        return CatStats(r.long("sessions", 0), r.double("focus_secs", 0.0), r.double("longest_session_min", 0.0), r.long("long_sessions", 0), r.double("best_chain_min", 0.0), r.long("early_sessions", 0), r.long("late_sessions", 0), r.date("day"), r.int("day_sessions", 0), r.int("best_day_sessions", 0), r.unknown)
    }

    private val CAT = setOf("level", "xp", "equipped", "variant", "stats", "camos", "camo")
    private fun decodeCat(o: JsonObject?): CatProgress {
        val r = R(o ?: JsonObject(emptyMap()), CAT)
        return CatProgress(r.int("level", 1), r.long("xp", 0), r.obj("equipped")?.let { slotMap(it) } ?: TreeMap(), r.bool("variant", false), decodeCatStats(r.obj("stats")), r.stringSet("camos"), r.strOrNull("camo"), r.unknown)
    }

    private val PLAYER = setOf("level", "xp")
    private val SETTINGS = setOf("focus_min", "short_min", "long_min", "long_every", "auto_breaks", "auto_focus", "bell", "notifications", "camo_colors", "art_size")
    private val STATS = setOf("lifetime_focus_secs", "run_focus_secs", "sessions_completed", "sessions_abandoned", "coins_earned", "stars_earned", "max_streak", "longest_session_min", "night_owl", "early_bird", "treats_used", "purchases")
    private val STREAK = setOf("last_day", "days", "today_sessions")
    private val BOOSTS = setOf("treats", "catnip", "freezes")
    private val EVENT = setOf("at", "kind", "item", "cat", "coins", "stars", "xp", "removed", "details")
    private val DORMANT = setOf("cats", "room", "equipped")
    private val RECORD = setOf("at", "started_at", "minutes", "planned_min", "completed", "paused", "chain_min", "coins", "xp", "cat", "boosts_used")
    private val SAVE = setOf("version", "coins", "paw_stars", "prestige_count", "player", "cats", "silhouettes", "active_cat", "owned", "perm", "room", "active_toy", "active_scene", "theme", "perks", "achievements", "stats", "streak", "boosts", "settings", "history", "events", "dormant", "app_version")

    private fun empty() = JsonObject(emptyMap())

    private fun decodeEvent(o: JsonObject): Event {
        val r = R(o, EVENT)
        return Event(r.time("at") ?: EPOCH, r.str("kind", ""), r.strOrNull("item"), r.strOrNull("cat"), r.long("coins", 0), r.long("stars", 0), r.long("xp", 0), r.strings("removed").toMutableList(), TreeMap(r.obj("details") ?: empty()), r.unknown)
    }

    private fun decodeRecord(o: JsonObject): SessionRecord {
        val r = R(o, RECORD)
        return SessionRecord(r.time("at") ?: EPOCH, r.time("started_at"), r.double("minutes", 0.0), r.doubleOrNull("planned_min"), r.bool("completed", false), r.boolOrNull("paused"), r.doubleOrNull("chain_min"), r.long("coins", 0), r.long("xp", 0), r.str("cat", ""), r.strings("boosts_used").toMutableList(), r.unknown)
    }

    fun decodeSave(o: JsonObject): Save {
        val r = R(o, SAVE)
        val pl = R(r.obj("player") ?: empty(), PLAYER)
        val se = R(r.obj("settings") ?: empty(), SETTINGS)
        val st = R(r.obj("stats") ?: empty(), STATS)
        val sk = R(r.obj("streak") ?: empty(), STREAK)
        val bo = R(r.obj("boosts") ?: empty(), BOOSTS)
        val dm = R(r.obj("dormant") ?: empty(), DORMANT)
        return Save(
            version = r.int("version", SAVE_VERSION),
            coins = r.long("coins", 0),
            pawStars = r.long("paw_stars", 0),
            prestigeCount = r.int("prestige_count", 0),
            player = PlayerProgress(pl.int("level", 1), pl.long("xp", 0), pl.unknown),
            cats = r.map("cats", { it }, { decodeCat(it as? JsonObject) }),
            silhouettes = r.stringSet("silhouettes"),
            activeCat = r.str("active_cat", ""),
            owned = r.stringSet("owned"),
            perm = r.stringSet("perm"),
            room = r.map("room", RoomSlot::parse, ::str),
            activeToy = r.strOrNull("active_toy"),
            activeScene = r.str("active_scene", ""),
            theme = r.str("theme", "terminal"),
            perks = r.map("perks", { it }, { (it as? JsonPrimitive)?.longOrNull?.toInt() }),
            achievements = r.stringSet("achievements"),
            stats = Stats(st.double("lifetime_focus_secs", 0.0), st.double("run_focus_secs", 0.0), st.long("sessions_completed", 0), st.long("sessions_abandoned", 0), st.long("coins_earned", 0), st.long("stars_earned", 0), st.int("max_streak", 0), st.double("longest_session_min", 0.0), st.bool("night_owl", false), st.bool("early_bird", false), st.long("treats_used", 0), st.long("purchases", 0), st.unknown),
            streak = Streak(sk.date("last_day"), sk.int("days", 0), sk.int("today_sessions", 0), sk.unknown),
            boosts = Boosts(bo.int("treats", 0), bo.int("catnip", 0), bo.int("freezes", 0), bo.unknown),
            settings = Settings(se.int("focus_min", 25), se.int("short_min", 5), se.int("long_min", 15), se.int("long_every", 4), se.bool("auto_breaks", true), se.bool("auto_focus", false), se.bool("bell", true), se.bool("notifications", true), se.bool("camo_colors", true), se.strOrNull("art_size")?.let(Size::parse), se.unknown),
            history = r.arr("history").mapNotNull { (it as? JsonObject)?.let(::decodeRecord) }.toMutableList(),
            events = r.arr("events").mapNotNull { (it as? JsonObject)?.let(::decodeEvent) }.toMutableList(),
            dormant = Dormant(dm.map("cats", { it }, { decodeCat(it as? JsonObject) }), dm.map("room", RoomSlot::parse, ::str), dm.map("equipped", { it }, ::slotMap), dm.unknown),
            appVersion = r.str("app_version", ""),
            unknown = r.unknown,
        )
    }

    // ----- Writing -----

    /** Builds an object in insertion order, the way serde writes a struct. */
    private class W {
        val m = LinkedHashMap<String, JsonElement>()
        fun put(k: String, v: JsonElement) = apply { m[k] = v }
        fun int(k: String, v: Long) = put(k, JsonPrimitive(v))
        fun int(k: String, v: Int) = put(k, JsonPrimitive(v))
        fun f(k: String, v: Double) = put(k, f64(v))
        fun bool(k: String, v: Boolean) = put(k, JsonPrimitive(v))
        fun str(k: String, v: String?) = put(k, v?.let(::JsonPrimitive) ?: JsonNull)
        fun strings(k: String, v: Collection<String>) = put(k, JsonArray(v.map(::JsonPrimitive)))
        fun unknown(u: Unknown) = apply { u.forEach { (k, v) -> m[k] = normalize(v) } }
        fun build() = JsonObject(m)
    }

    /** What serde_json makes of a Value it read: object keys sorted, floats in Rust form. */
    private fun normalize(e: JsonElement): JsonElement = when (e) {
        is JsonObject -> JsonObject(e.entries.sortedBy { it.key }.associateTo(LinkedHashMap()) { it.key to normalize(it.value) })
        is JsonArray -> JsonArray(e.map(::normalize))
        is JsonNull -> e
        is JsonPrimitive -> if (!e.isString && e.booleanOrNull == null && e.content.any { it == '.' || it == 'e' || it == 'E' }) e.doubleOrNull?.let(::f64) ?: e else e
    }

    private fun slots(m: Map<Slot, String>) = JsonObject(m.entries.associate { it.key.key to JsonPrimitive(it.value) })

    private fun encodeCatStats(s: CatStats) = W().int("sessions", s.sessions).f("focus_secs", s.focusSecs).f("longest_session_min", s.longestSessionMin)
        .int("long_sessions", s.longSessions).f("best_chain_min", s.bestChainMin).int("early_sessions", s.earlySessions).int("late_sessions", s.lateSessions)
        .str("day", s.day?.toString()).int("day_sessions", s.daySessions).int("best_day_sessions", s.bestDaySessions).unknown(s.unknown).build()

    private fun encodeCat(p: CatProgress) = W().int("level", p.level).int("xp", p.xp).put("equipped", slots(p.equipped)).bool("variant", p.variant)
        .put("stats", encodeCatStats(p.stats)).strings("camos", p.camos).str("camo", p.camo).unknown(p.unknown).build()

    private fun encodeEvent(e: Event): JsonObject {
        val w = W().str("at", formatTime(e.at)).str("kind", e.kind)
        e.item?.let { w.str("item", it) }
        e.cat?.let { w.str("cat", it) }
        if (e.coins != 0L) w.int("coins", e.coins)
        if (e.stars != 0L) w.int("stars", e.stars)
        if (e.xp != 0L) w.int("xp", e.xp)
        if (e.removed.isNotEmpty()) w.strings("removed", e.removed)
        if (e.details.isNotEmpty()) w.put("details", normalize(JsonObject(e.details)))
        return w.unknown(e.unknown).build()
    }

    private fun encodeRecord(r: SessionRecord): JsonObject {
        val w = W().str("at", formatTime(r.at))
        r.startedAt?.let { w.str("started_at", formatTime(it)) }
        w.f("minutes", r.minutes)
        r.plannedMin?.let { w.f("planned_min", it) }
        w.bool("completed", r.completed)
        r.paused?.let { w.bool("paused", it) }
        r.chainMin?.let { w.f("chain_min", it) }
        w.int("coins", r.coins).int("xp", r.xp).str("cat", r.cat)
        if (r.boostsUsed.isNotEmpty()) w.strings("boosts_used", r.boostsUsed)
        return w.unknown(r.unknown).build()
    }

    fun encodeSave(s: Save): JsonObject {
        val w = W().int("version", s.version).int("coins", s.coins).int("paw_stars", s.pawStars).int("prestige_count", s.prestigeCount)
            .put("player", W().int("level", s.player.level).int("xp", s.player.xp).unknown(s.player.unknown).build())
            .put("cats", JsonObject(s.cats.entries.associate { it.key to encodeCat(it.value) }))
            .strings("silhouettes", s.silhouettes)
            .str("active_cat", s.activeCat)
            .strings("owned", s.owned)
            .strings("perm", s.perm)
            .put("room", JsonObject(s.room.entries.associate { it.key.key to JsonPrimitive(it.value) }))
            .str("active_toy", s.activeToy)
            .str("active_scene", s.activeScene)
            .str("theme", s.theme)
            .put("perks", JsonObject(s.perks.entries.associate { it.key to JsonPrimitive(it.value) }))
            .strings("achievements", s.achievements)
            .put("stats", with(s.stats) {
                W().f("lifetime_focus_secs", lifetimeFocusSecs).f("run_focus_secs", runFocusSecs).int("sessions_completed", sessionsCompleted)
                    .int("sessions_abandoned", sessionsAbandoned).int("coins_earned", coinsEarned).int("stars_earned", starsEarned).int("max_streak", maxStreak)
                    .f("longest_session_min", longestSessionMin).bool("night_owl", nightOwl).bool("early_bird", earlyBird).int("treats_used", treatsUsed)
                    .int("purchases", purchases).unknown(unknown).build()
            })
            .put("streak", W().str("last_day", s.streak.lastDay?.toString()).int("days", s.streak.days).int("today_sessions", s.streak.todaySessions).unknown(s.streak.unknown).build())
            .put("boosts", W().int("treats", s.boosts.treats).int("catnip", s.boosts.catnip).int("freezes", s.boosts.freezes).unknown(s.boosts.unknown).build())
            .put("settings", with(s.settings) {
                W().int("focus_min", focusMin).int("short_min", shortMin).int("long_min", longMin).int("long_every", longEvery).bool("auto_breaks", autoBreaks)
                    .bool("auto_focus", autoFocus).bool("bell", bell).bool("notifications", notifications).bool("camo_colors", camoColors)
                    .str("art_size", artSize?.key).unknown(unknown).build()
            })
            .put("history", JsonArray(s.history.map(::encodeRecord)))
            .put("events", JsonArray(s.events.map(::encodeEvent)))
        if (!s.dormant.isEmpty) {
            w.put("dormant", W().put("cats", JsonObject(s.dormant.cats.entries.associate { it.key to encodeCat(it.value) }))
                .put("room", JsonObject(s.dormant.room.entries.associate { it.key.key to JsonPrimitive(it.value) }))
                .put("equipped", JsonObject(s.dormant.equipped.entries.associate { it.key to slots(it.value) }))
                .unknown(s.dormant.unknown).build())
        }
        return w.str("app_version", s.appVersion).unknown(s.unknown).build()
    }

    // ----- serde_json's pretty printer -----

    fun pretty(e: JsonElement): String = StringBuilder().also { writePretty(e, it, 0) }.toString()

    private fun writePretty(e: JsonElement, out: StringBuilder, depth: Int) {
        fun indent(d: Int) = repeat(d) { out.append("  ") }
        when (e) {
            is JsonObject -> {
                if (e.isEmpty()) return run { out.append("{}") }
                out.append("{\n")
                e.entries.forEachIndexed { i, (k, v) ->
                    indent(depth + 1)
                    writeString(k, out)
                    out.append(": ")
                    writePretty(v, out, depth + 1)
                    out.append(if (i < e.size - 1) ",\n" else "\n")
                }
                indent(depth)
                out.append('}')
            }
            is JsonArray -> {
                if (e.isEmpty()) return run { out.append("[]") }
                out.append("[\n")
                e.forEachIndexed { i, v ->
                    indent(depth + 1)
                    writePretty(v, out, depth + 1)
                    out.append(if (i < e.size - 1) ",\n" else "\n")
                }
                indent(depth)
                out.append(']')
            }
            is JsonNull -> out.append("null")
            is JsonPrimitive -> if (e.isString) writeString(e.content, out) else out.append(e.content)
        }
    }

    private fun writeString(s: String, out: StringBuilder) {
        out.append('"')
        for (c in s) {
            when (c) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                else -> if (c < ' ') out.append("\\u00").append("0123456789abcdef"[c.code shr 4]).append("0123456789abcdef"[c.code and 15]) else out.append(c)
            }
        }
        out.append('"')
    }
}

/** Outcome of loading: the save plus a note if something had to be recovered. */
class Loaded(
    val save: Save,
    val note: String?,
    /** False when the file couldn't be read or moved aside: writing would replace progress we failed to load. */
    val writable: Boolean,
)

object SaveFile {
    private val STAMP = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")

    fun load(file: File, reg: Registry): Loaded {
        fun fresh(note: String, writable: Boolean) = Loaded(Save.new(reg), note, writable)
        if (!file.exists()) return Loaded(Save.new(reg), null, true)
        val bytes = try {
            if (file.isDirectory) throw java.io.IOException("Is a directory")
            file.readBytes()
        } catch (e: Exception) {
            return fresh("Could not read save (${e.message}); progress this run won't be saved", false)
        }
        val parsed = runCatching {
            val text = java.nio.charset.StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
            SaveJson.decode(text)
        }
        parsed.getOrNull()?.let {
            it.sanitize(reg)
            return Loaded(it, null, true)
        }
        val err = parsed.exceptionOrNull()?.message ?: "unreadable"
        val backup = File(file.parentFile, "${file.nameWithoutExtension}.json.corrupt-${STAMP.format(java.time.LocalDateTime.now())}")
        return if (file.renameTo(backup)) {
            fresh("Save was unreadable ($err); backed up to ${backup.name}", true)
        } else {
            fresh("Save was unreadable ($err) and couldn't be backed up; progress this run won't be saved", false)
        }
    }

    /** Write atomically: to save.json.tmp, flushed to disk, then renamed over save.json. */
    fun store(file: File, save: Save) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.nameWithoutExtension}.json.tmp")
        val bytes = SaveJson.encode(save).toByteArray(Charsets.UTF_8)
        try {
            FileOutputStream(tmp).use {
                it.write(bytes)
                it.fd.sync()
            }
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
        if (!tmp.renameTo(file)) {
            // Windows (tests) won't rename over an existing file.
            java.nio.file.Files.move(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
