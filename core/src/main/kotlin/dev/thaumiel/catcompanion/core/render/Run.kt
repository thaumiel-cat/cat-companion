package dev.thaumiel.catcompanion.core.render

import dev.thaumiel.catcompanion.core.content.Art
import dev.thaumiel.catcompanion.core.content.CatLook
import dev.thaumiel.catcompanion.core.content.Messages
import dev.thaumiel.catcompanion.core.content.OutdoorDef
import dev.thaumiel.catcompanion.core.content.Pose
import dev.thaumiel.catcompanion.core.content.Size
import dev.thaumiel.catcompanion.core.render.cat.PlacedAcc
import dev.thaumiel.catcompanion.core.render.cat.PoseSpec
import kotlin.math.floor

/*
 * The run (Android): during a focus session the cat runs side-on through the
 * outdoors that goes with its scene, towards a goal it reaches as the timer
 * ends. Everything here is worked out from the timer, so pausing freezes the
 * world and nothing needs saving.
 *
 *   message (and its credit)
 *   sky layers, slow to fast, with the scene's particles
 *   the cat, the goal ahead          <- ground line
 *   ground, scrolling at full speed
 *   [=========>·············· o]     <- progress (unless [drawRun]'s track is off)
 */

/** The last seconds of a session, when the cat has arrived and sits by its goal. */
const val ARRIVE = 4.0

/** Seconds between messages; they alternate nudge, quote, nudge... */
const val MESSAGE_EVERY = 90.0

/** Where the timer is, in seconds. [seed] varies which messages a session shows. */
data class RunClock(val elapsed: Double, val target: Double, val remaining: Double, val seed: Int = 0) {
    /** Elapsed time the world has moved for: it stops once the cat arrives. */
    val travelled: Double get() = minOf(elapsed, runTime)
    val runTime: Double get() = maxOf(target - ARRIVE, 0.0)
    val arrived: Boolean get() = target > 0 && remaining <= ARRIVE
    val progress: Double get() = if (runTime <= 0) 1.0 else (travelled / runTime).coerceIn(0.0, 1.0)
}

/** What the run is drawn with when a scene has no outdoors file: a plain meadow. */
val MEADOW = OutdoorDef(
    scene = "",
    goal = "meadow",
    far = Art.parse("*"),
    near = Art.parse(" \\|/ \n--*--\n /|\\ "),
    mark = '*',
    layers = listOf(),
    ground = Art.parse(",.;'.,\n . ' ,"),
    speed = 4.0,
)

/** The message line for [clock]: (text, credit or null). Null when there are no messages. */
fun runMessage(m: Messages, clock: RunClock, catName: String): Pair<String, String?>? {
    val i = floor(maxOf(clock.elapsed, 0.0) / MESSAGE_EVERY).toInt()
    val quote = i % 2 == 1 && m.quotes.isNotEmpty() || m.nudges.isEmpty()
    return if (quote) {
        if (m.quotes.isEmpty()) return null
        val q = m.quotes[Math.floorMod(i / 2 + clock.seed, m.quotes.size)]
        "\u201c${q.text}\u201d" to "\u2014 ${q.credit}"
    } else {
        m.nudges[Math.floorMod(i / 2 + clock.seed, m.nudges.size)].replace("{name}", catName) to null
    }
}

/** The progress track, [width] cells wide: `[=====>····· o]`. */
fun runTrack(progress: Double, width: Int, mark: Char): String {
    val inner = maxOf(width - 4, 1)
    val done = (progress.coerceIn(0.0, 1.0) * inner).toInt().coerceAtMost(inner)
    val head = if (done >= inner) "" else ">"
    val rest = maxOf(inner - done - head.length, 0)
    return "[" + "=".repeat(done) + head + "\u00b7".repeat(rest) + " " + mark + "]"
}

/** Split [s] into lines of at most [w] characters, at spaces where it can. */
internal fun wrap(s: String, w: Int): List<String> {
    if (w <= 0) return emptyList()
    val out = mutableListOf<String>()
    var line = ""
    for (word in s.split(' ')) {
        var wd = word
        while (wd.length > w) {
            if (line.isNotEmpty()) { out += line; line = "" }
            out += wd.take(w)
            wd = wd.drop(w)
        }
        line = when {
            line.isEmpty() -> wd
            line.length + 1 + wd.length <= w -> "$line $wd"
            else -> { out += line; wd }
        }
    }
    if (line.isNotEmpty()) out += line
    return out
}

/** The largest size at which [spec] fits [w] x [h] cells, or [pref] if it does. */
private fun runSize(look: CatLook, spec: PoseSpec, accs: List<PlacedAcc>, w: Int, h: Int, pref: Size?): Size {
    fun fits(s: Size) = cellsOf(catCanvas(look, spec, s, false, accs)).let { (cw, ch) -> cw <= w && ch <= h }
    if (pref != null && fits(pref)) return pref
    return listOf(Size.Large, Size.Medium, Size.Small).firstOrNull(::fits) ?: Size.Small
}

/**
 * Draw the run for [v]'s cat and scene at [clock]. The cat's pose comes from
 * [View.pose] (Run while the timer runs, Sit when paused); it sits once it
 * has arrived. Returns where the cat is, for a speech bubble.
 */
fun drawRun(
    grid: Grid,
    area: Rect,
    v: View,
    clock: RunClock,
    fx: Fx = if (v.save.settings.camoColors) Fx.Rgb else Fx.Mono,
    track: Boolean = true,
): Drawn {
    if (area.width < 12 || area.height < 8) return Drawn()
    grid.fill(area, Style.BASE)
    grid.fine = null
    val scene = v.reg.scene(v.scene) ?: v.reg.scenes.firstOrNull()
    val out = scene?.let { v.reg.outdoor(it.meta.id) } ?: MEADOW
    val cat = v.reg.cat(v.cat) ?: v.reg.cats.firstOrNull() ?: return Drawn()
    val look = cat.lookFor(v.variant, v.camo?.let { v.reg.camo(it) }?.id)

    // Message, wrapped, with its credit dimmed underneath.
    var y = area.top
    runMessage(v.reg.messages, clock, cat.meta.name)?.let { (text, credit) ->
        val lines = wrap(text, area.width - 2).take(if (area.height >= 18) 3 else 1)
        for (l in lines) grid.text(area, area.x + (area.width - l.length) / 2, y++, l, Style.BASE)
        credit?.let { c -> wrap(c, area.width - 2).firstOrNull()?.let { grid.text(area, area.right - 1 - it.length, y++, it, Style.DIM) } }
        y++
    }

    // Bottom up: the track, then the ground; the sky is what is left.
    // Without the track (the app shows its own) the ground sits on the bottom row.
    val trackY = if (track) area.bottom - 1 else area.bottom
    val groundH = out.ground.height.coerceIn(1, 2)
    val groundTop = trackY - groundH
    val sky = Rect(area.x, y, area.width, maxOf(groundTop - y, 0))
    val moved = clock.travelled

    for (l in out.layers) {
        val ly = if (l.top != null) sky.top + l.top else groundTop - l.lift - l.art.height
        val style = if (l.dim) Style.DIM else Style.BASE
        // A living band is tiled edge to edge (its gap is ignored) so it can ripple.
        // It runs on elapsed time, like the rest of the run, so pausing freezes it.
        if (l.fx != null) grid.tileFx(Rect(sky.left, ly, sky.width, l.art.height).intersection(sky), l.art, l.fx, clock.elapsed, fx, style, rnd(moved * l.speed))
        else grid.strip(sky, ly, l.art, l.gap, rnd(moved * l.speed), style)
    }
    if (scene != null) v.particles?.draw(grid, scene, sky, emptyList(), false, v.t)

    // The cat, about a third of the way across.
    val placed = placedAccessories(v, look)
    val runSpec = PoseSpec(run = true)
    val size = runSize(look, runSpec, placed, area.width * 6 / 10, sky.height - 1, v.sizePref)
    val spec = when {
        clock.arrived -> PoseSpec()
        v.pose == Pose.Run -> poseSpec(Pose.Run, v.t)
        else -> poseSpec(v.pose, v.t, v.t - v.poseStart).takeUnless { it.sleep || it.run } ?: PoseSpec()
    }
    // Sitting is taller than running: it may need a smaller size, leaving room for a bubble.
    val sitSize = if (spec.run) size else runSize(look, spec, placed, area.width * 6 / 10, sky.height - 3, null).let { if (it.ordinal > size.ordinal) size else it }
    val c = catCanvas(look, spec, sitSize, false, placed)
    val (cw, _) = cellsOf(catCanvas(look, runSpec, size, false, placed))
    val catLeft = area.x + maxOf(1, area.width * 3 / 10 - cw / 2)
    val catRight = catLeft + cw
    val (sw, sh) = cellsOf(c)
    val catX = if (spec.run) catLeft else catRight - sw
    val catRect = Rect(catX, groundTop - sh, sw, sh)

    // The goal: on the horizon while far off, then fixed in the world so it
    // slides in with the ground and stops beside the cat as the run ends.
    val ahead = clock.runTime * out.speed - moved * out.speed
    val nearX = catRight + 2 + rnd(ahead)
    if (nearX >= area.right) {
        val lo = area.x + area.width * 6 / 10
        val hi = area.right - out.far.width - 2
        val fx0 = hi - rnd((hi - lo) * clock.progress)
        grid.blit(sky, maxOf(fx0, lo), groundTop - out.far.height, out.far, Style.DIM)
    }
    grid.tileScrolled(Rect(area.x, groundTop, area.width, groundH), out.ground, Style.BASE, rnd(moved * out.speed))
    if (nearX < area.right) grid.blit(area, nearX, groundTop - out.near.height + out.sink, out.near, Style.BASE)

    val img = paintLook(c, look, v.t, fx)
    placeFine(grid, area, FineLayer(catX * 2, groundTop * 2 - c.h, img))

    if (track) {
        val bar = runTrack(clock.progress, minOf(area.width, 48), out.mark)
        grid.text(area, area.x + (area.width - bar.length) / 2, trackY, bar, Style.BASE)
    }

    if (clock.arrived) {
        val s = "( Made it! )"
        val bx = (catRect.x + catRect.width / 2 - s.length / 2).coerceIn(area.x, maxOf(area.x, area.right - s.length))
        val by = maxOf(sky.top, catRect.y - 2)
        grid.text(area, bx, by, s, Style.ACCENT)
    }
    return Drawn(size, catRect)
}
