package dev.thaumiel.catcompanion.core.content

import dev.thaumiel.catcompanion.core.render.cat.CatArt
import dev.thaumiel.catcompanion.core.render.cat.CatPaint
import dev.thaumiel.catcompanion.core.render.cat.FineArt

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

/**
 * Cat poses. [loops] poses cycle their frames for as long as they are held;
 * the others play once and hold their last frame.
 */
enum class Pose(val key: String, val loops: Boolean = true) {
    Sit("sit"), Blink("blink"), Tail("tail"), Play("play"), Sleep("sleep"),
    Yawn("yawn", loops = false), Groom("groom"),

    /** Running through the outdoors during a focus session (Android). */
    Run("run");
}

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

    /** Relative luminance, 0 (black) to 1 (white). */
    val luminance: Double
        get() {
            fun ch(v: Int): Double { val x = v / 255.0; return if (x <= 0.03928) x / 12.92 else Math.pow((x + 0.055) / 1.055, 2.4) }
            return 0.2126 * ch(r) + 0.7152 * ch(g) + 0.0722 * ch(b)
        }

    /** Move toward [o] by [k] (0..1). */
    fun mix(o: Rgb, k: Double): Rgb {
        fun m(a: Int, b: Int) = (a + (b - a) * k).toInt().coerceIn(0, 255)
        return Rgb(m(r, o.r), m(g, o.g), m(b, o.b))
    }

    /** WCAG contrast ratio with [o], 1 (same) to 21 (black on white). */
    fun contrast(o: Rgb): Double {
        val a = luminance
        val b = o.luminance
        return (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
    }

    /**
     * This colour, moved toward [toward] (the theme's text colour) just far
     * enough to reach [min] contrast with [bg], so a black cat stays visible on
     * a dark theme and a white one on a light theme.
     */
    fun readableOn(bg: Rgb, toward: Rgb, min: Double = MIN_CONTRAST): Rgb {
        if (contrast(bg) >= min) return this
        var k = 0.0
        while (k < 1.0) {
            k += 0.05
            val c = mix(toward, k)
            if (c.contrast(bg) >= min) return c
        }
        return toward
    }

    /** Hue (0..360), saturation and value (0..1). */
    fun hsv(): DoubleArray {
        val max = maxOf(r, g, b)
        val d = (max - minOf(r, g, b)).toDouble()
        if (max == 0) return doubleArrayOf(0.0, 0.0, 0.0)
        val h = when {
            d == 0.0 -> 0.0
            max == r -> 60 * (((g - b) / d).let { if (it < 0) it + 6 else it })
            max == g -> 60 * ((b - r) / d + 2)
            else -> 60 * ((r - g) / d + 4)
        }
        return doubleArrayOf(h, d / max, max / 255.0)
    }

    /**
     * This colour for a light background: more saturated, and darkened (hue
     * kept) just far enough to reach [min] contrast with [bg], so pale fur
     * reads as a clear, solid colour instead of washing out. Darkening keeps
     * the HSV saturation, so a white coat becomes a soft grey, not a tan.
     */
    fun vividOn(bg: Rgb, min: Double = LIGHT_CONTRAST, saturate: Double = LIGHT_SATURATION): Rgb {
        val (h, s, v) = hsv()
        val s2 = (s * saturate).coerceAtMost(1.0)
        val c = ofHsv(h, s2, v)
        if (c.contrast(bg) >= min) return c
        // Value only falls, so contrast with a light background only rises.
        var lo = 0.0
        var hi = v
        repeat(18) {
            val mid = (lo + hi) / 2
            if (ofHsv(h, s2, mid).contrast(bg) >= min) lo = mid else hi = mid
        }
        return ofHsv(h, s2, lo)
    }

    /** Whether this is a light background (the cat's colours darken on it rather than lighten). */
    val isLight: Boolean get() = luminance > 0.5

    companion object {
        val BLACK = Rgb(0, 0, 0)
        val WHITE = Rgb(255, 255, 255)

        /** Contrast every cat colour keeps with the background. */
        const val MIN_CONTRAST = 2.4

        /** Contrast cat colours reach on a light background, where pale colours wash out. */
        const val LIGHT_CONTRAST = 3.6

        /** How much more saturated cat colours are on a light background. */
        const val LIGHT_SATURATION = 1.35

        fun ofHsv(h: Double, s: Double, v: Double): Rgb {
            val c = v * s
            val hp = (((h % 360) + 360) % 360) / 60
            val x = c * (1 - Math.abs(hp % 2 - 1))
            val (r1, g1, b1) = when (hp.toInt()) {
                0 -> Triple(c, x, 0.0)
                1 -> Triple(x, c, 0.0)
                2 -> Triple(0.0, c, x)
                3 -> Triple(0.0, x, c)
                4 -> Triple(x, 0.0, c)
                else -> Triple(c, 0.0, x)
            }
            val m = v - c
            fun ch(u: Double) = Math.round((u + m) * 255).toInt().coerceIn(0, 255)
            return Rgb(ch(r1), ch(g1), ch(b1))
        }
    }
}

/** Colour regions of a cat, named by the keys of a cat's `colors` table. */
enum class Region(val key: String) {
    Body("body"), Patch("patch"), Patch2("patch2"), Patch3("patch3"),
    Chest("chest"), Points("points"), InnerEar("inner_ear"), Eye("eyes"), Nose("nose");

    companion object {
        fun ofKey(k: String): Region? = entries.firstOrNull { it.key == k }
    }
}

/**
 * A cat's own colours: a fill per region and the colour its lines are drawn in.
 * Regions without a colour fall back to the body; with no colours at all the
 * cat is a light grey.
 */
data class CatColors(val fills: Map<Region, Rgb> = emptyMap(), val outline: Rgb? = null) {
    val fur: Rgb? get() = fills[Region.Body]
    val eyes: Rgb? get() = fills[Region.Eye]
    val body: Rgb get() = fills[Region.Body] ?: DEFAULT_BODY

    fun fill(r: Region): Rgb = fills[r] ?: when (r) {
        Region.Eye -> DEFAULT_EYES
        Region.Nose -> DEFAULT_NOSE
        Region.InnerEar -> fills[Region.Points]?.mix(DEFAULT_NOSE, 0.4) ?: body.mix(DEFAULT_NOSE, 0.55)
        Region.Patch2, Region.Patch3 -> fills[Region.Patch] ?: body
        else -> body
    }

    /** Lines: the outline colour, or the body shaded away from itself so they show on the fill. */
    fun line(): Rgb = outline ?: shade(body, 0.55)

    companion object {
        val DEFAULT_BODY = Rgb(0xb4, 0xae, 0xa4)
        val DEFAULT_EYES = Rgb(0xd8, 0xc0, 0x3c)
        val DEFAULT_NOSE = Rgb(0xe0, 0x8c, 0x96)
        val PUPIL = Rgb(0x14, 0x12, 0x10)

        /** Darker for light colours, lighter for dark ones. */
        fun shade(c: Rgb, k: Double): Rgb = if (c.luminance > 0.12) c.mix(Rgb.BLACK, k) else c.mix(Rgb.WHITE, k)
    }
}

typealias Cell = Pair<Int, Int>

/**
 * How a cat looks: the parts it is drawn from (render/cat), its coat and
 * colours.
 */
class CatLook(
    val art: CatArt,
    val paint: CatPaint,
    val extras: List<String>,
    val style: CatStyle,
) {
    val colors: CatColors get() = paint.colors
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
    /** Art for the fine-text cat (Android). */
    val fine: FineArt? = null,
)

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

/**
 * A living wall: rows ripple sideways and the colour pulses in slow waves.
 * Set on a scene's wall (`[wall_fx]`) or on an outdoor sky layer (`fx`).
 */
data class WallFx(
    /** How far rows ripple sideways, in cells. */
    val warp: Double = 0.0,
    /** Overall speed of the ripple and the pulse; 1 is a slow breath. */
    val speed: Double = 1.0,
    /** How much the whole wall brightens and darkens together, 0 to 1. */
    val pulse: Double = 0.0,
    /** Chance (0 to 1) that a band of rows tears sideways for a moment. */
    val glitch: Double = 0.0,
    /** Strength (0 to 1) of surges: something pressing from behind bulges the wall out and lights it up. */
    val surge: Double = 0.0,
    /** Share of columns (0 to 1) where the pattern streams downward like falling code. */
    val cascade: Double = 0.0,
    /** Chance (0 to 1) that a stretch of a row or column smears into one stretched character. */
    val smear: Double = 0.0,
    /** Chance (0 to 1) that a block of the wall drops out to black for a moment. */
    val dropout: Double = 0.0,
    /** Colour at rest, at the bright crest of each wave, and at the hottest flare. */
    val color: Rgb? = null,
    val glow: Rgb? = null,
    val hot: Rgb? = null,
)

class SceneDef(
    val meta: Meta,
    val wall: Art,
    val floor: Art,
    val features: List<Feature>,
    val particles: List<ParticleDef>,
    val blocks: List<RoomSlot>,
    val wallFx: WallFx? = null,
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
    /** The coat pattern it puts on the cat; null picks one from [subst]. */
    val pattern: dev.thaumiel.catcompanion.core.render.cat.Pattern? = null,
) {
    fun xpReward(): Long = xp ?: when (category) {
        CamoCategory.Base -> 300
        CamoCategory.Special -> 600
        CamoCategory.Mastery -> 1500
    }
}

/** Placeholders a camo may recolour (never eyes or nose). */
val CAMO_KEYS = listOf("F", "G", "C", "P")

/*
 * The outdoors (Android): where the cat runs during a focus session. One per
 * scene, in assets/outdoors/<scene>.toml, plus the messages shown above it.
 */

/** A scrolling band of scenery. Repeats every [Art.width] + [gap] cells. */
data class OutdoorLayer(
    val art: Art,
    /** Cells per second the band moves left. */
    val speed: Double,
    /** Rows above the ground (0 sits on it). */
    val lift: Int = 0,
    /** Rows from the top of the sky instead, when set. */
    val top: Int? = null,
    val gap: Int = 0,
    val dim: Boolean = false,
    val fx: WallFx? = null,
)

data class OutdoorDef(
    val scene: String,
    /** What the cat is running to, as it reads after "Running to": "the koi pond". */
    val goal: String,
    /** The goal far off, on the horizon. */
    val far: Art,
    /** The goal up close, on the ground. */
    val near: Art,
    /** One character for the goal at the end of the progress track. */
    val mark: Char,
    /** Rows the near goal sinks into the ground (a pond lies in it; a sign stands on it). */
    val sink: Int = 0,
    /** Back to front. */
    val layers: List<OutdoorLayer>,
    /** Tiled along the bottom; scrolls at [speed]. */
    val ground: Art,
    val speed: Double,
)

/** A motivational quote, credited to whoever said or wrote it. */
data class Quote(val text: String, val who: String, val source: String? = null) {
    val credit: String get() = if (source != null) "$who, $source" else who
}

/** What the run screen says: nudges to put the phone down ({name} is the cat), and quotes. */
data class Messages(val nudges: List<String>, val quotes: List<Quote>) {
    companion object {
        val EMPTY = Messages(emptyList(), emptyList())
    }
}
