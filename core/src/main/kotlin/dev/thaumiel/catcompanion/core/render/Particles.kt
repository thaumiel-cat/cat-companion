package dev.thaumiel.catcompanion.core.render

import dev.thaumiel.catcompanion.core.Rng
import dev.thaumiel.catcompanion.core.content.ParticleDef
import dev.thaumiel.catcompanion.core.content.ParticleKind
import dev.thaumiel.catcompanion.core.content.SceneDef
import kotlin.math.floor
import kotlin.math.sin

/* Ambient particles (src/render/particles.rs), in region-relative coordinates. */

private const val MAX_PER_EMITTER = 300

private class Particle(var x: Float, var y: Float, val vx: Float, val vy: Float, val glyph: Char, val phase: Float)

private class Emitter(val parts: MutableList<Particle> = mutableListOf(), var acc: Float = 0f)

private fun spawn(def: ParticleDef, rng: Rng): Particle {
    val speed = rng.rangeF32(0.7f, 1.3f)
    val (x, y) = when (def.kind) {
        ParticleKind.Fall -> rng.rangeF32(-0.2f, 1.2f) to 0f
        ParticleKind.Rise -> rng.f32() to 1f
        ParticleKind.Drift -> (if (def.vx < 0f) 1f else 0f) to rng.f32()
        ParticleKind.Twinkle -> rng.f32() to rng.f32()
    }
    val glyph = def.glyphs.getOrElse(rng.index(def.glyphs.length)) { '.' }
    return Particle(x, y, def.vx * speed, def.vy * speed, glyph, rng.rangeF32(0f, 10f))
}

class ParticleSystem {
    var sceneId = ""
        private set
    private var emitters = listOf<Emitter>()
    private var time = 0f

    private fun reset(scene: SceneDef, rng: Rng) {
        sceneId = scene.meta.id
        emitters = scene.particles.map { def ->
            Emitter(if (def.kind == ParticleKind.Twinkle) MutableList(minOf(def.count, MAX_PER_EMITTER)) { spawn(def, rng) } else mutableListOf())
        }
        repeat(40) { step(scene, 0.1f, rng) }
    }

    fun update(scene: SceneDef, dt: Float, rng: Rng) {
        if (sceneId != scene.meta.id || emitters.size != scene.particles.size) reset(scene, rng)
        step(scene, minOf(dt, 0.5f), rng)
    }

    private fun step(scene: SceneDef, dt: Float, rng: Rng) {
        time += dt
        scene.particles.zip(emitters).forEach { (def, em) ->
            if (def.kind == ParticleKind.Twinkle) return@forEach
            em.acc += def.rate * dt
            while (em.acc >= 1f) {
                em.acc -= 1f
                if (em.parts.size < MAX_PER_EMITTER) em.parts += spawn(def, rng)
            }
            for (p in em.parts) {
                p.x += p.vx * dt + sin(time * 2f + p.phase) * def.wobble * dt
                p.y += p.vy * dt
            }
            em.parts.removeAll { it.x !in -0.3f..1.3f || it.y !in -0.05f..1.05f }
        }
    }

    /** Draw emitters bound to a feature ([clipped]) or free in the wall area. */
    internal fun draw(grid: Grid, scene: SceneDef, wall: Rect, featureRects: List<Rect>, clipped: Boolean, t: Double) {
        if (sceneId != scene.meta.id) return
        scene.particles.zip(emitters).forEach { (def, em) ->
            if ((def.clip != null) != clipped) return@forEach
            val region = when (val clip = def.clip) {
                null -> {
                    val (x0, y0, x1, y1) = def.area
                    fun fx(f: Float) = wall.x + (wall.width * f.coerceIn(0f, 1f)).toInt()
                    fun fy(f: Float) = wall.y + (wall.height * f.coerceIn(0f, 1f)).toInt()
                    val ax = fx(x0)
                    val ay = fy(y0)
                    Rect(ax, ay, maxOf(0, fx(x1) - ax), maxOf(0, fy(y1) - ay))
                }
                else -> {
                    val r = featureRects.getOrNull(clip) ?: return@forEach
                    if (r.width <= 2 || r.height <= 2) return@forEach
                    Rect(r.x + 1, r.y + 1, r.width - 2, r.height - 2)
                }
            }
            if (region.width == 0 || region.height == 0) return@forEach
            val style = if (def.dim) Style.DIM else Style.BASE
            for (p in em.parts) {
                val glyph = if (def.kind == ParticleKind.Twinkle) {
                    val i = (t.toFloat() * def.rate / 10f + p.phase).toInt() % (def.glyphs.length + 2)
                    def.glyphs.getOrNull(i) ?: continue
                } else p.glyph
                val cx = region.x + floor(p.x * region.width).toInt()
                val cy = region.y + floor(p.y * region.height).toInt()
                if (!region.contains(cx, cy) || cx >= grid.width || cy >= grid.height || cx < 0 || cy < 0) continue
                if (grid.char(cx, cy) == ' ') grid.put(region, cx, cy, glyph, style)
            }
        }
    }
}
