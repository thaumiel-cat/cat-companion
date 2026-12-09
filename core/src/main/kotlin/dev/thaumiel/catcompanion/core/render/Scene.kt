package dev.thaumiel.catcompanion.core.render

import dev.thaumiel.catcompanion.core.content.AccessoryDef
import dev.thaumiel.catcompanion.core.content.Anchor
import dev.thaumiel.catcompanion.core.content.CatLook
import dev.thaumiel.catcompanion.core.content.Layer
import dev.thaumiel.catcompanion.core.content.Placement
import dev.thaumiel.catcompanion.core.content.Pose
import dev.thaumiel.catcompanion.core.content.Registry
import dev.thaumiel.catcompanion.core.content.RoomItemDef
import dev.thaumiel.catcompanion.core.content.RoomSlot
import dev.thaumiel.catcompanion.core.content.SceneDef
import dev.thaumiel.catcompanion.core.content.Size
import dev.thaumiel.catcompanion.core.content.Slot
import dev.thaumiel.catcompanion.core.persist.Save
import dev.thaumiel.catcompanion.core.render.cat.PlacedAcc
import dev.thaumiel.catcompanion.core.render.cat.PoseSpec
import java.time.LocalTime

/*
 * Scene composition (src/render/mod.rs): wall, features, particles, room,
 * cat, toy. Draws into a Grid; the app paints the Grid with Compose.
 */

/** Everything needed to draw one view of the room. Shop previews override parts. */
data class View(
    val reg: Registry,
    val save: Save,
    val t: Double,
    val night: Boolean,
    val hhmm: String,
    val pose: Pose,
    val particles: ParticleSystem?,
    val scene: String,
    val cat: String,
    val variant: Boolean,
    val camo: String?,
    val accessories: List<String>,
    val room: Boolean = true,
    val roomOverride: Pair<RoomSlot, String>? = null,
    val toy: String?,
    val romp: Romp? = null,
    val toyRest: Double = DEFAULT_REST,
    val sizePref: Size?,
    /** When [pose] began, so one-off poses (a yawn) play from their first frame. */
    val poseStart: Double = 0.0,
) {
    companion object {
        /** The player's own room as it is now. */
        fun home(reg: Registry, save: Save, t: Double, pose: Pose, particles: ParticleSystem?, now: LocalTime = LocalTime.now()): View {
            val p = save.active()
            return View(
                reg, save, t,
                night = now.hour !in 7 until 19,
                hhmm = "%02d:%02d".format(now.hour, now.minute),
                pose = pose, particles = particles,
                scene = save.activeScene, cat = save.activeCat, variant = p.variant, camo = p.camo,
                accessories = p.equipped.values.toList(), toy = save.activeToy, sizePref = save.settings.artSize,
            )
        }
    }
}

data class Drawn(val size: Size? = null, val cat: Rect = Rect(0, 0, 0, 0))

private fun anchorPos(area: Rect, floorY: Int, w: Int, h: Int, anchor: Anchor, dx: Int, dy: Int): Pair<Int, Int> {
    val l = area.left
    val r = area.right
    val t = area.top
    val cx = l + (area.width - w) / 2
    val (x, y) = when (anchor) {
        Anchor.TopLeft -> l to t
        Anchor.TopCenter -> cx to t
        Anchor.TopRight -> (r - w) to t
        Anchor.BottomLeft -> l to (floorY - h)
        Anchor.BottomCenter -> cx to (floorY - h)
        Anchor.BottomRight -> (r - w) to (floorY - h)
        Anchor.Center -> cx to (t + (floorY - t - h) / 2)
    }
    return (x + dx) to (y + dy)
}

/** Left edge of the napping cat: centred where it sits, inside [area], moved to the least-covered spot. */
internal fun napX(area: Rect, sitX: Int, sitW: Int, sleepW: Int, covers: (Int) -> Int): Int {
    val lo = area.left
    val hi = area.right - sleepW
    val x = maxOf(minOf(sitX - (sleepW - sitW) / 2, hi), lo)
    return (lo..maxOf(hi, lo)).minWithOrNull(compareBy<Int>({ covers(it) }, { kotlin.math.abs(it - x) })) ?: x
}

private fun rectOf(x: Int, y: Int, w: Int, h: Int) = Rect(maxOf(x, 0), maxOf(y, 0), w, h)

private fun inside(area: Rect, x: Int, y: Int, w: Int, h: Int) =
    x >= area.left && y >= area.top && x + w <= area.right && y + h <= area.bottom

fun drawView(grid: Grid, area: Rect, v: View, fx: Fx = if (v.save.settings.camoColors) Fx.Rgb else Fx.Mono): Drawn {
    if (area.width < 6 || area.height < 4) return Drawn()
    grid.fill(area, Style.BASE)
    grid.fine = null
    val scene = v.reg.scene(v.scene) ?: v.reg.scenes.firstOrNull() ?: return Drawn()

    val floorH = scene.floor.height.coerceIn(1, maxOf(area.height / 4, 1))
    val floorY = area.bottom - floorH
    val wall = Rect(area.x, area.y, area.width, floorY - area.y)
    val wallFx = scene.wallFx
    if (wallFx != null) grid.tileFx(wall, scene.wall, wallFx, v.t, fx) else grid.tile(wall, scene.wall, Style.DIM)
    grid.tile(Rect(area.x, floorY, area.width, floorH), scene.floor, Style.BASE)

    v.particles?.draw(grid, scene, wall, emptyList(), false, v.t)
    val featureRects = drawFeatures(grid, area, wall, floorY, scene, v)
    v.particles?.draw(grid, scene, wall, featureRects, true, v.t)

    val cat = v.reg.cat(v.cat) ?: v.reg.cats.firstOrNull() ?: return Drawn()
    val camo = v.camo?.let { v.reg.camo(it) }
    val look = cat.lookFor(v.variant, camo?.id)
    // Zoomed out, the cat keeps the size it has close up.
    val size = chooseSize(look, (area.width * grid.zoom).toInt(), (wall.height * grid.zoom).toInt(), v.sizePref)
    val sitC = catCanvas(look, PoseSpec(), size)
    val (sitW, sitH) = cellsOf(sitC)

    val toy = v.toy?.let { v.reg.toy(it) }
    val besideW = if (toy?.placement == Placement.Beside) toy.maxWidth + 2 else 0
    val catX0 = area.x + (area.width - sitW - besideW) / 2
    val catRect = rectOf(catX0, floorY - sitH, sitW, sitH)
    val drawn = Drawn(size, catRect)
    val headRoom = Rect(catRect.x, maxOf(catRect.y - 4, 0), catRect.width, catRect.height + 4)
    val occupied = mutableListOf(headRoom)
    occupied += featureRects
    val toyW = toy?.maxWidth ?: 0
    val toyH = toy?.let { t -> t.frames.maxOfOrNull { it.height } ?: 1 } ?: 0
    val fixedToy = when (toy?.placement) {
        Placement.Beside -> rectOf(catRect.right + 2, floorY - toyH, toyW, toyH)
        Placement.Front -> rectOf(catX0 + (sitW - toyW) / 2, floorY - toyH, toyW, toyH)
        else -> null
    }
    if (fixedToy != null) occupied += fixedToy

    if (v.room) drawRoom(grid, area, wall, floorY, scene, catRect, occupied, v)

    // The face is the cat's centre: poses keep it in place, and mirroring turns about it.
    val faceX = sitC.anchors["face"]?.first ?: (sitC.w / 2.0)
    val head = (faceX / 2).toInt()
    val kind = toy?.let { RompKind.of(it) }
    val romp = v.romp?.takeIf { it.kind == kind }
    val g = Geometry(
        left = area.left, right = area.right, top = area.top, floor = floorY,
        home = catX0 + head, catHw = maxOf(head, sitW - head), catTop = catRect.y,
        toyW = toyW, toyH = toyH,
    ).let { if (romp != null) sideOn(it, look, size) else it }
    val frame = romp?.frameAt(v.t, g) ?: Frame.resting(g, v.pose, v.toyRest)

    val placed = placedAccessories(v, look)
    val spec = frame.spec ?: poseSpec(frame.pose, v.t, v.t - v.poseStart)
    val c = catCanvas(look, spec, size, frame.facingLeft, placed)
    val floorAt = c.anchors["floor"]?.second ?: c.h.toDouble()
    val fy = floorY * 2 - rnd(floorAt) - rnd(frame.lift)
    val fx0 = if (spec.sleep) {
        // Napping: centred where it sits, moved to the least-covered spot inside the room.
        val (sleepW, sleepH) = cellsOf(c)
        val napY = floorY - sleepH
        napX(area, catX0, sitW, sleepW) { x ->
            val r = rectOf(x, napY, sleepW, sleepH)
            occupied.drop(1).sumOf { it.intersection(r).area }
        } * 2
    } else if (frame.spec != null) {
        // Side on: the balance point follows the cat's path.
        rnd(frame.x - (c.anchors["centre"] ?: c.anchors["back"])!!.first)
    } else {
        rnd(frame.x) + 1 - rnd(c.anchors["face"]?.first ?: (c.w / 2.0))
    }

    val lure = if (toy?.placement == Placement.Dangle) lureAt(v.t, romp, g) else null
    if (lure != null) drawRodAndString(grid, area, g, lure)
    val img = paintLook(c, look, v.t, fx)
    placeFine(grid, area, FineLayer(fx0, fy, img))

    if (toy != null) {
        val tart = toy.artAt(v.t)
        when (toy.placement) {
            Placement.Beside, Placement.Front -> fixedToy?.let { grid.blit(area, it.x, it.y, tart, Style.BASE) }
            Placement.Roam -> if (frame.toyShown) {
                val x = frame.toy - toyW / 2
                val style = if (kind == RompKind.Laser) Style.ACCENT else Style.BASE
                grid.blitFlipped(area, x, floorY - tart.height - rnd(frame.toyLift / 2), tart, if (frame.toyRight) frame.toy else null) { _, _, _ -> style }
            }
            Placement.Dangle -> lure?.let { grid.blit(area, it.end.first - tart.width / 2, it.end.second, tart, Style.BASE) }
        }
    }

    if (spec.sleep) {
        val z = listOf("z", "zZ", "zZz", " Zz", "  z")[(v.t * 1.5).toLong().toInt() % 5]
        val b = c.bounds()
        grid.text(area, (fx0 + b[2]) / 2 - 1, (fy + b[1]) / 2 - 1, z, Style.DIM)
    }
    return drawn
}

/** [g] with the cat's size side on, which a romp plans its leaps and runs by. */
private fun sideOn(g: Geometry, look: CatLook, size: Size): Geometry {
    if (look.art.moves.isEmpty()) return g
    val walk = catCanvas(look, PoseSpec(move = "walk"), size)
    val rear = catCanvas(look, PoseSpec(move = "rear"), size)
    val len = (walk.anchors["face"]?.first ?: walk.w.toDouble()) - (walk.anchors["tail"]?.first ?: 0.0)
    val floorAt = walk.anchors["floor"]?.second ?: walk.h.toDouble()
    val rearFloor = rear.anchors["floor"]?.second ?: rear.h.toDouble()
    return g.copy(
        bodyLen = maxOf(rnd(len), 6),
        bodyH = maxOf(rnd(floorAt - walk.bounds()[1]), 4),
        reachH = maxOf(rnd(rearFloor - rear.bounds()[1]), 6),
    )
}

/** The accessories the cat wears in [v] (its breed's extras first), one per slot. */
internal fun placedAccessories(v: View, look: CatLook): List<PlacedAcc> {
    val accs = mutableListOf<AccessoryDef>()
    for (id in look.extras + v.accessories) {
        val a = v.reg.accessory(id) ?: continue
        accs.removeAll { it.slot == a.slot }
        accs += a
    }
    return accs.mapNotNull { a -> a.fine?.let { PlacedAcc(it, a.slot.key, a.layer == Layer.Behind) } }
}

/**
 * Put the cat's fine layer on the grid, trimmed to [area]: room cells under
 * any of its characters are cleared so the two layers don't mix.
 */
internal fun placeFine(grid: Grid, area: Rect, layer: FineLayer) {
    val img = layer.img
    val chars = img.chars.copyOf()
    for (y in 0 until img.h) for (x in 0 until img.w) {
        val i = y * img.w + x
        if (chars[i] == ' ') continue
        val gx = layer.x + x
        val gy = layer.y + y
        if (gx < area.left * 2 || gx >= area.right * 2 || gy < area.top * 2 || gy >= area.bottom * 2) {
            chars[i] = ' '
            continue
        }
        grid.put(area, gx / 2, gy / 2, ' ', Style.BASE)
    }
    grid.fine = FineLayer(layer.x, layer.y, dev.thaumiel.catcompanion.core.render.cat.CatImage(img.w, img.h, chars, img.styles))
}

private fun drawFeatures(grid: Grid, area: Rect, wall: Rect, floorY: Int, scene: SceneDef, v: View): List<Rect> =
    scene.features.map { f ->
        val art = f.artAt(v.t, v.night)
        val (x, y) = anchorPos(wall, floorY, art.width, art.height, f.anchor, f.dx, f.dy)
        grid.blit(area, x, y, art, if (f.dim) Style.DIM else Style.BASE)
        rectOf(x, y, art.width, art.height).intersection(area)
    }

private val NEAR_ORDER = listOf(
    RoomSlot.Ceiling, RoomSlot.Rug, RoomSlot.FloorLeft, RoomSlot.FloorRight, RoomSlot.FloorFarLeft,
    RoomSlot.FloorFarRight, RoomSlot.WallLeft, RoomSlot.WallRight, RoomSlot.WallCenter,
)

private fun drawRoom(grid: Grid, area: Rect, wall: Rect, floorY: Int, scene: SceneDef, cat: Rect, occupied: MutableList<Rect>, v: View) {
    fun itemFor(slot: RoomSlot): RoomItemDef? {
        v.roomOverride?.let { (s, id) -> if (s == slot) return v.reg.roomItem(id) }
        return v.save.room[slot]?.let { v.reg.roomItem(it) }
    }
    val ceiling = itemFor(RoomSlot.Ceiling) != null && RoomSlot.Ceiling !in scene.blocks
    val wallY = wall.y + 1 + if (ceiling) 1 else 0
    for (slot in NEAR_ORDER) {
        if (slot in scene.blocks) continue
        val item = itemFor(slot) ?: continue
        val art = item.artAt(v.t, v.night, v.hhmm)
        val w = art.width
        val h = art.height
        val floor = floorY
        when (slot) {
            RoomSlot.Ceiling -> {
                if (item.tile) grid.tile(Rect(wall.x, wall.y, wall.width, minOf(h, wall.height)), art, Style.BASE)
                else grid.blit(area, wall.x + (wall.width - w) / 2, wall.y, art, Style.BASE)
                continue
            }
            RoomSlot.Rug -> {
                grid.blit(area, cat.x + (cat.width - w) / 2, floor, art, Style.BASE)
                continue
            }
            else -> {}
        }
        val (x, y) = when (slot) {
            RoomSlot.WallLeft -> (wall.x + 2) to wallY
            RoomSlot.WallCenter -> (wall.x + (wall.width - w) / 2) to wallY
            RoomSlot.WallRight -> (wall.right - 2 - w) to wallY
            RoomSlot.FloorFarLeft -> (area.x + 1) to (floor - h)
            RoomSlot.FloorLeft -> (cat.x - 3 - w) to (floor - h)
            RoomSlot.FloorRight -> {
                val after = occupied.filter { it.y + it.height == floorY && it.x >= cat.right }.maxOfOrNull { it.right }
                ((after ?: cat.right) + 3) to (floor - h)
            }
            RoomSlot.FloorFarRight -> (area.right - 1 - w) to (floor - h)
            RoomSlot.Ceiling, RoomSlot.Rug -> error("handled above")
        }
        if (!inside(area, x, y, w, h)) continue
        val r = rectOf(x, y, w, h)
        if (occupied.any { it.intersects(r) }) continue
        if (slot in setOf(RoomSlot.WallLeft, RoomSlot.WallRight, RoomSlot.WallCenter) && y + h > floor) continue
        occupied += r
        grid.blit(area, x, y, art, Style.BASE)
    }
}
