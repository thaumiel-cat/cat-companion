package dev.thaumiel.catcompanion.core.content

/*
 * Content types, ported from src/content/{mod,cat,items,scene,camo,meta}.rs.
 * Everything here is built from the TOML files in assets/ by Registry.
 */

enum class Currency { Coins, Stars }

/** Fields shared by every purchasable thing. */
data class Meta(
    val id: String,
    val name: String,
    val description: String = "",
    val price: Long = 0,
    val currency: Currency = Currency.Coins,
    /** Shop tier (1-4), gated by player level. Ignored for Paw Star items. */
    val tier: Int = 1,
    /** Unlocked (free) once the player has prestiged this many times. */
    val prestigeReq: Int = 0,
    /** Not sold in the shop (built-in extras such as a robot's antenna). */
    val hidden: Boolean = false,
) {
    companion object {
        /** Shop order: coins before stars, then prestige, tier, price, name. */
        val ORDER: Comparator<Meta> = compareBy<Meta>({ if (it.currency == Currency.Stars) 1 else 0 }, { it.prestigeReq }, { it.tier }, { it.price }, { it.name })
    }
}

enum class Size(val key: String) {
    Small("small"), Medium("medium"), Large("large");

    /** Sizes ordered by closeness to this one (itself first, then smaller, then larger). */
    fun nearest(): List<Size> = when (this) {
        Small -> listOf(Small, Medium, Large)
        Medium -> listOf(Medium, Small, Large)
        Large -> listOf(Large, Medium, Small)
    }

    companion object {
        fun parse(s: String): Size? = entries.firstOrNull { it.key == s }
    }
}

enum class Pose(val key: String) { Sit("sit"), Blink("blink"), Tail("tail"), Play("play"), Sleep("sleep") }

/** Accessory slots. Declaration order is the save file's key order (Rust's derived Ord). */
enum class Slot(val key: String) {
    Hat("hat"), Neck("neck"), Face("face"), Back("back");

    val displayName: String get() = key

    companion object {
        fun parse(s: String): Slot? = if (s == "head") Hat else entries.firstOrNull { it.key == s }
    }
}

enum class CatStyle { Normal, Dim, Bold }

data class Rgb(val r: Int, val g: Int, val b: Int) {
    val argb: Long get() = 0xFF000000L or (r.toLong() shl 16) or (g.toLong() shl 8) or b.toLong()
}

/** A cat's own colours. null keeps the theme's. */
data class CatColors(val fur: Rgb? = null, val eyes: Rgb? = null)

typealias Cell = Pair<Int, Int>

class TierArt(
    val poses: Map<Pose, Art>,
    /** Cells drawn from the E placeholder in each pose (open eyes only). */
    val eyes: Map<Pose, Set<Cell>>,
    val anchors: Map<Slot, Cell>,
    val sleepAnchors: Map<Slot, Cell>,
) {
    fun pose(pose: Pose): Art = poses[pose] ?: poses.getValue(Pose.Sit)

    fun isEye(pose: Pose, x: Int, y: Int): Boolean {
        val p = if (poses.containsKey(pose)) pose else Pose.Sit
        return eyes[p]?.contains(x to y) == true
    }

    fun anchor(pose: Pose, slot: Slot): Cell? = if (pose == Pose.Sleep) sleepAnchors[slot] else anchors[slot]
}

class CatLook(
    val tiers: java.util.TreeMap<Size, TierArt>,
    val extras: List<String>,
    val style: CatStyle,
    val colors: CatColors,
) {
    /** The requested tier, or the nearest one this look has. */
    fun tier(size: Size): Pair<Size, TierArt> {
        for (s in size.nearest()) tiers[s]?.let { return s to it }
        return tiers.firstEntry().let { it.key to it.value }
    }
}

class CatDef(
    val meta: Meta,
    val starter: Boolean,
    val look: CatLook,
    val variantName: String,
    val variant: CatLook,
    private val buildCamoLook: (String) -> Pair<CatLook, CatLook>?,
) {
    private val camoCache = HashMap<String, Pair<CatLook, CatLook>?>()

    /** (normal look, variant look) with a camo's pattern applied. Built on first use: there are a lot of them. */
    fun camoLooks(camo: String): Pair<CatLook, CatLook>? = synchronized(camoCache) { camoCache.getOrPut(camo) { buildCamoLook(camo) } }

    /** The look to draw for a variant toggle and an optional camo. */
    fun lookFor(variant: Boolean, camo: String?): CatLook {
        val c = camo?.let { camoLooks(it) }
        return when {
            c != null -> if (variant) c.second else c.first
            variant -> this.variant
            else -> look
        }
    }
}

enum class Layer { Front, Behind }

class AccessoryDef(
    val meta: Meta,
    val slot: Slot,
    val layer: Layer,
    /** Art per tier plus the cell of the art that lands on the cat's anchor. */
    val art: Map<Size, Pair<Art, Cell>>,
) {
    fun artFor(size: Size): Pair<Art, Cell>? = size.nearest().firstNotNullOfOrNull { art[it] }
}

/** Room slots, in save-file key order. */
enum class RoomSlot(val key: String, val displayName: String) {
    Ceiling("ceiling", "ceiling"),
    WallLeft("wall_left", "wall (left)"),
    WallCenter("wall_center", "wall (centre)"),
    WallRight("wall_right", "wall (right)"),
    Rug("rug", "floor (rug)"),
    FloorFarLeft("floor_far_left", "floor (far left)"),
    FloorLeft("floor_left", "floor (left)"),
    FloorRight("floor_right", "floor (right)"),
    FloorFarRight("floor_far_right", "floor (far right)");

    companion object {
        fun parse(s: String): RoomSlot? = entries.firstOrNull { it.key == s }
    }
}

fun frameIndex(len: Int, fps: Float, t: Double): Int = if (len <= 1) 0 else ((t * fps).toLong() % len).toInt()

class RoomItemDef(
    val meta: Meta,
    val slot: RoomSlot,
    val frames: List<Art>,
    val rawFrames: List<String>,
    val night: Art?,
    val fps: Float,
    val clock: Boolean,
    val tile: Boolean,
    val napSpot: Boolean,
) {
    /** The art to draw at time [t]. Clock items have HH:MM replaced with [hhmm]. */
    fun artAt(t: Double, night: Boolean, hhmm: String): Art {
        if (night && this.night != null) return this.night
        val i = frameIndex(frames.size, fps, t)
        return if (clock) Art.parse(rawFrames[i].replace("HH:MM", hhmm)) else frames[i]
    }
}

enum class Placement { Beside, Front, Roam, Dangle }

class ToyDef(val meta: Meta, val frames: List<Art>, val fps: Float, val placement: Placement, val play: Boolean) {
    fun artAt(t: Double): Art = frames[frameIndex(frames.size, fps, t)]
    val maxWidth: Int get() = frames.maxOfOrNull { it.width } ?: 0
}

enum class Anchor(val key: String) {
    TopLeft("top-left"), TopCenter("top-center"), TopRight("top-right"),
    BottomLeft("bottom-left"), BottomCenter("bottom-center"), BottomRight("bottom-right"),
    Center("center");

    val bottom: Boolean get() = this == BottomLeft || this == BottomCenter || this == BottomRight
}

class Feature(
    val anchor: Anchor,
    val dx: Int,
    val dy: Int,
    val frames: List<Art>,
    val fps: Float,
    val night: Art?,
    val dim: Boolean,
) {
    fun artAt(t: Double, night: Boolean): Art = if (night && this.night != null) this.night else frames[frameIndex(frames.size, fps, t)]
}

enum class ParticleKind { Fall, Rise, Drift, Twinkle }

data class ParticleDef(
    val kind: ParticleKind,
    val glyphs: String,
    /** Spawns per second (twinkle: blink speed, 10 = one step per second). */
    val rate: Float = 10f,
    /** Number of points for twinkle emitters. */
    val count: Int = 30,
    /** Velocity in region-widths / region-heights per second. */
    val vx: Float = 0f,
    val vy: Float = 0f,
    val wobble: Float = 0f,
    /** Region as fractions of the wall area: x0, y0, x1, y1. */
    val area: List<Float> = listOf(0f, 0f, 1f, 1f),
    /** Clip to the inside of this feature (index into features). */
    val clip: Int? = null,
    val dim: Boolean = false,
)

class SceneDef(
    val meta: Meta,
    val wall: Art,
    val floor: Art,
    val features: List<Feature>,
    val particles: List<ParticleDef>,
    val blocks: List<RoomSlot>,
)

class ThemeDef(
    val meta: Meta,
    /** "reset" (the system's own colour), "#rrggbb" or a colour name. */
    val fg: String,
    val bg: String,
    /** "dim" dims the foreground instead of using a colour. */
    val dim: String,
    val accent: String,
)

enum class PerkEffect(val key: String) {
    CoinMult("coin_mult"), XpMult("xp_mult"), StartCoins("start_coins"), KeepLevel("keep_level"),
    Dresser("dresser"), RebuyDiscount("rebuy_discount"), TreatChance("treat_chance"), StreakShield("streak_shield"),
}

data class PerkDef(
    val id: String,
    val name: String,
    val description: String,
    val effect: PerkEffect,
    val perRank: Double,
    val maxRank: Int,
    val costBase: Long,
    val costStep: Long,
) {
    /** Paw Star cost of buying the rank after [current]. */
    fun cost(current: Int): Long = costBase + costStep * current
}

/** Achievement metrics, in declaration order (achievements are sorted by it). */
enum class Metric(val key: String) {
    SessionsCompleted("sessions_completed"), FocusHours("focus_hours"), DayStreak("day_streak"),
    CatsOwned("cats_owned"), AccessoriesOwned("accessories_owned"), RoomOwned("room_owned"),
    ToysOwned("toys_owned"), ScenesOwned("scenes_owned"), ThemesOwned("themes_owned"),
    PlayerLevel("player_level"), PrestigeCount("prestige_count"), MaxCatLevel("max_cat_level"),
    CoinsEarned("coins_earned"), LongestSession("longest_session"), NightOwl("night_owl"),
    EarlyBird("early_bird"), Abandoned("abandoned"), TreatsUsed("treats_used"), Purchases("purchases"),
    CamosUnlocked("camos_unlocked"), MasteryCamos("mastery_camos"),
    /** Longest uninterrupted chain on any cat, in minutes. */
    LongestChain("longest_chain");

    companion object {
        fun parse(s: String): Metric? = if (s == "total_level") PlayerLevel else entries.firstOrNull { it.key == s }
    }
}

data class AchievementDef(val id: String, val name: String, val description: String, val metric: Metric, val threshold: Long, val reward: Long)

enum class CamoCategory(val key: String, val title: String) { Base("base", "Base"), Special("special", "Special"), Mastery("mastery", "Mastery") }

enum class CamoEffect { None, Gilded, Opaline, Prismatic, Nebula }

/** Per-cat statistic a challenge tracks. */
enum class CatMetric(val key: String) {
    Sessions("sessions"), FocusHours("focus_hours"), LongestSession("longest_session"),
    LongSessions("long_sessions"), ChainMinutes("chain_minutes"), EarlySessions("early_sessions"),
    LateSessions("late_sessions"), DaySessions("day_sessions"), Level("level");

    /** "Complete 5 sessions", "Do 5 hours of uninterrupted work", ... */
    fun describe(n: Long): String {
        fun s(w: String) = if (n == 1L) w else "${w}s"
        return when (this) {
            Sessions -> "Complete $n ${s("session")}"
            FocusHours -> "Focus for $n ${s("hour")}"
            LongestSession -> "Finish a $n+ minute session"
            LongSessions -> "Finish $n ${s("session")} of 50+ minutes"
            ChainMinutes -> if (n % 60 == 0L) {
                val h = n / 60
                "Do $h ${if (h == 1L) "hour" else "hours"} of uninterrupted work"
            } else "Do $n minutes of uninterrupted work"
            EarlySessions -> "Finish $n ${s("session")} before 9am"
            LateSessions -> "Finish $n ${s("session")} after 9pm"
            DaySessions -> "Finish $n sessions in one day"
            Level -> "Reach level $n"
        }
    }

    /** Short unit for progress readouts ("3/5 sessions"). */
    val unit: String
        get() = when (this) {
            Sessions, LongSessions, EarlySessions, LateSessions -> "sessions"
            DaySessions -> "today's best"
            FocusHours -> "hours"
            LongestSession, ChainMinutes -> "min"
            Level -> "level"
        }
}

data class Challenge(val metric: CatMetric, val threshold: Long)

/** "Have camo X on at least N cats." */
data class RequiresCats(val camo: String, val count: Int)

data class CamoDef(
    val id: String,
    val name: String,
    val description: String,
    val category: CamoCategory,
    /** Display order inside the category. */
    val order: Int,
    /** Placeholder overrides: keys F, G, C or P, single-character values. */
    val subst: Map<String, String>,
    val effect: CamoEffect,
    val challenge: Challenge?,
    /** Camos this cat must already have. */
    val requires: List<String>,
    /** Every base camo on this cat first. */
    val requiresAllBase: Boolean,
    /** A camo needed on several cats (collection-wide mastery). */
    val requiresCats: RequiresCats?,
    /** Player XP paid when unlocked; defaults by category. */
    val xp: Long?,
) {
    fun xpReward(): Long = xp ?: when (category) {
        CamoCategory.Base -> 300
        CamoCategory.Special -> 600
        CamoCategory.Mastery -> 1500
    }
}

/** Placeholders a camo may recolour (never eyes or nose). */
val CAMO_KEYS = listOf("F", "G", "C", "P")

/** Cat art placeholders: E eyes, N nose, F/G markings, C chest, P points. */
val PLACEHOLDERS = listOf('E', 'N', 'F', 'G', 'C', 'P')
