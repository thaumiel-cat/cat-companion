package dev.thaumiel.catcompanion.core.render

import dev.thaumiel.catcompanion.core.Rng
import dev.thaumiel.catcompanion.core.content.Pose

/* The cat's idle behaviour (src/render/anim.rs), plus Android's reactions. */

data class AnimCtx(
    val onBreak: Boolean = false,
    val focusing: Boolean = false,
    val tailUnlocked: Boolean = false,
    val toyPlay: Boolean = false,
    val romp: RompKind? = null,
    val napSpot: Boolean = false,
    /** A focus session is on hold: the runner stops and sits. */
    val focusPaused: Boolean = false,
)

class Animator(private val rng: Rng) {
    var pose: Pose = Pose.Sit
        private set(v) {
            if (v != field) poseStart = lastT
            field = v
        }

    /** When the current pose began, for playing its frames from the start. */
    var poseStart = 0.0
        private set
    private var lastT = 0.0
    private var until = 0.0
    var romp: Romp? = null
        private set
    var toyRest = DEFAULT_REST
        private set

    /** A short reaction (Android): a speech bubble and a pose, until [reactionUntil]. */
    var bubble: String? = null
        private set
    private var reactionUntil = 0.0

    fun startRomp(t: Double, ctx: AnimCtx): Boolean {
        val kind = ctx.romp ?: return false
        // Toys are for between sessions: breaks are for napping, focus for running.
        if (ctx.onBreak || ctx.focusing || ctx.focusPaused) return false
        lastT = t
        stopRomp(t)
        val r = Romp.new(kind, t, toyRest, rng)
        pose = Pose.Sit
        until = r.end
        romp = r
        return true
    }

    private fun stopRomp(t: Double) {
        val r = romp ?: return
        romp = null
        if (r.kind != RompKind.Dangle) toyRest = r.toyAt(minOf(t, r.end))
    }

    val romping: Boolean get() = romp != null

    /** The cat reacts: shows [text] in a bubble and holds [pose] for [secs]. */
    fun react(t: Double, text: String, pose: Pose, secs: Double = 2.5) {
        lastT = t
        stopRomp(t)
        bubble = text
        this.pose = pose
        reactionUntil = t + secs
        until = t + secs
    }

    fun update(t: Double, ctx: AnimCtx) {
        lastT = t
        if (bubble != null && t >= reactionUntil) bubble = null
        // Focusing: the cat runs the whole session (a pat only adds a bubble), and sits while it is paused.
        if (ctx.focusing || ctx.focusPaused) {
            stopRomp(t)
            pose = if (ctx.focusing) Pose.Run else Pose.Sit
            until = t
            return
        }
        if (bubble != null) return
        if (ctx.onBreak) {
            stopRomp(t)
            pose = Pose.Sleep
            until = t
            return
        }
        if (romp?.let { it.kind != ctx.romp } == true) {
            stopRomp(t)
            until = t
        }
        // A romp lasts as long as its choreography turns out to in the room it is drawn in.
        romp?.let { if (t < it.end) return }
        if (t < until) return
        if (romp != null) {
            stopRomp(t)
            pose = Pose.Sit
            until = t + 2.0
            return
        }
        val weights = listOf(
            6,
            3,
            if (ctx.tailUnlocked) 3 else 0,
            if (ctx.toyPlay || ctx.romp != null) 2 else 0,
            if (ctx.napSpot) 1 else 0,
            1,
            1,
        )
        val (next, dur) = when (rng.weighted(weights)) {
            0 -> Pose.Sit to rng.rangeF32(2f, 5f)
            1 -> Pose.Blink to 0.25f
            2 -> Pose.Tail to rng.rangeF32(1f, 2f)
            3 -> if (ctx.romp != null) {
                startRomp(t, ctx)
                return
            } else Pose.Play to rng.rangeF32(2f, 3.5f)
            4 -> Pose.Sleep to rng.rangeF32(6f, 12f)
            5 -> Pose.Yawn to 2.6f
            else -> Pose.Groom to rng.rangeF32(2f, 3.5f)
        }
        pose = if (next == pose && next != Pose.Sit) Pose.Sit else next
        until = t + dur
    }

    /** Poses that animate: the app redraws faster while one is showing. */
    fun busy(): Boolean = romp != null || pose in setOf(Pose.Tail, Pose.Play, Pose.Yawn, Pose.Groom, Pose.Sleep, Pose.Run)

    fun displayPose(@Suppress("UNUSED_PARAMETER") t: Double): Pose = pose
}
