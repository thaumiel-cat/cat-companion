package dev.thaumiel.catcompanion.core

/** Tiny xorshift RNG, the same generator as `src/rng.rs`, so seeded tests match. */
class Rng(seed: Long) {
    // Rust: `seed.max(1)` on a u64, so only 0 becomes 1.
    private var state: Long = if (seed == 0L) 1L else seed

    fun nextU64(): Long {
        var x = state
        x = x xor (x shl 13)
        x = x xor (x ushr 7)
        x = x xor (x shl 17)
        state = x
        return x
    }

    /** Uniform float in `[0, 1)`. */
    fun f32(): Float = (nextU64() ushr 40).toFloat() / (1L shl 24).toFloat()

    /** Uniform float in `[lo, hi)`. */
    fun rangeF32(lo: Float, hi: Float): Float = lo + (hi - lo) * f32()

    fun chance(p: Float): Boolean = f32() < p

    fun index(len: Int): Int =
        if (len <= 0) 0 else java.lang.Long.remainderUnsigned(nextU64(), len.toLong()).toInt()

    /** Pick an index according to integer weights. */
    fun weighted(weights: List<Int>): Int {
        val total = weights.sum()
        if (total == 0) return 0
        var roll = java.lang.Long.remainderUnsigned(nextU64(), total.toLong()).toInt()
        weights.forEachIndexed { i, w ->
            if (roll < w) return i
            roll -= w
        }
        return weights.size - 1
    }

    companion object {
        fun fromTime(): Rng = Rng(System.nanoTime() xor System.currentTimeMillis() xor -0x61c8864680b583ebL)
    }
}
