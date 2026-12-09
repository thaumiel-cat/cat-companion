package dev.thaumiel.catcompanion.core.render

import dev.thaumiel.catcompanion.core.content.CatLook
import dev.thaumiel.catcompanion.core.content.Pose
import dev.thaumiel.catcompanion.core.content.Size
import dev.thaumiel.catcompanion.core.render.cat.Canvas
import dev.thaumiel.catcompanion.core.render.cat.CatImage
import dev.thaumiel.catcompanion.core.render.cat.Eyes
import dev.thaumiel.catcompanion.core.render.cat.PlacedAcc
import dev.thaumiel.catcompanion.core.render.cat.PoseSpec
import dev.thaumiel.catcompanion.core.render.cat.compose
import dev.thaumiel.catcompanion.core.render.cat.mirror
import dev.thaumiel.catcompanion.core.render.cat.paintCat
import dev.thaumiel.catcompanion.core.render.cat.resample
import kotlin.math.ceil
import kotlin.math.sin

/*
 * The cat on the grid: picking the parts for a pose at a moment, building
 * (and caching) the canvas at a size, and the fine text layer it is drawn in.
 * Fine cells are half a room cell each way.
 */

/** A cat drawn in fine cells, its top-left at fine cell ([x], [y]) of the grid. */
class FineLayer(val x: Int, val y: Int, val img: CatImage) {
    val w get() = img.w
    val h get() = img.h

    fun char(fx: Int, fy: Int): Char = img.chars[fy * img.w + fx]
    fun style(fx: Int, fy: Int): Style = img.styles[fy * img.w + fx]

    /** The rows as plain text, for tests and previews. */
    override fun toString(): String = (0 until h).joinToString("\n") { String(img.chars, it * w, w).trimEnd() }
}

/** How much smaller than the drawn (large) art each size is. */
fun tierScale(size: Size): Double = when (size) {
    Size.Large -> 1.0
    Size.Medium -> 0.68
    Size.Small -> 0.45
}

/** The parts for [pose] at time [t]; [local] is how long the pose has been held. */
fun poseSpec(pose: Pose, t: Double, local: Double = t): PoseSpec = when (pose) {
    Pose.Sit -> PoseSpec()
    Pose.Blink -> PoseSpec(eyes = Eyes.Closed)
    Pose.Tail -> PoseSpec(tailFrame = (t * 6).toInt())
    Pose.Play -> {
        val up = (t * 3).toLong() % 2 == 0L
        PoseSpec(paw = if (up) "play" else null, pawFrame = (t * 6).toInt(), tailFrame = (t * 8).toInt())
    }
    Pose.Sleep -> PoseSpec(sleep = true, breath = if (sin(t * 2.1) > 0.2) 1 else 0)
    Pose.Yawn -> when {
        local < 0.35 -> PoseSpec(eyes = Eyes.Half)
        local < 1.9 -> PoseSpec(head = "yawn")
        local < 2.25 -> PoseSpec(eyes = Eyes.Half)
        else -> PoseSpec()
    }
    Pose.Groom -> PoseSpec(head = "groom", paw = "groom", pawFrame = (local * 2.5).toInt())
    // About ten strides a second: a full gallop every 0.4 s.
    Pose.Run -> PoseSpec(run = true, runFrame = (t * 10).toInt())
}

private data class CanvasKey(val look: CatLook, val pose: PoseSpec, val size: Size, val mirrored: Boolean, val accs: List<PlacedAcc>)

private val canvasCache = object : LinkedHashMap<CanvasKey, Canvas>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CanvasKey, Canvas>?) = size > 96
}

/** The cat's canvas for a pose and size, built once and reused. */
fun catCanvas(look: CatLook, pose: PoseSpec, size: Size, mirrored: Boolean = false, accs: List<PlacedAcc> = emptyList()): Canvas {
    val key = CanvasKey(look, pose, size, mirrored, accs)
    synchronized(canvasCache) { canvasCache[key]?.let { return it } }
    // Never drawn bigger than the art: growing a mask doubles its lines. Big breeds only shrink less.
    val c = resample(compose(look.art, pose, accs), minOf(1.0, tierScale(size) * look.art.size)).let { if (mirrored) mirror(it) else it }
    synchronized(canvasCache) { canvasCache[key] = c }
    return c
}

/** Paint [c] in [look]'s colours. */
fun paintLook(c: Canvas, look: CatLook, t: Double, fx: Fx): CatImage = paintCat(c, look.paint, look.style, t, fx, look.art.base.fluffy)

/** Room cells (width, height) the sitting cat takes up at [size]. */
fun footprint(look: CatLook, size: Size): Pair<Int, Int> = cellsOf(catCanvas(look, PoseSpec(), size))

/** Room cells a canvas covers. */
fun cellsOf(c: Canvas): Pair<Int, Int> = ceil(c.w / 2.0).toInt() to ceil(c.h / 2.0).toInt()
