package com.polyrythm.engine

/**
 * Fast lock-free xorshift32 PRNG for deterministic audio-thread & control-thread playback.
 * Never yields 0 internal state.
 */
class Xorshift32(initialSeed: Int) {
    private var state: Int = if (initialSeed == 0) 0x6D2B79F5 else initialSeed

    fun reseed(newSeed: Int) {
        state = if (newSeed == 0) 0x6D2B79F5 else newSeed
    }

    fun nextInt(): Int {
        var x = state
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        state = x
        return x
    }

    /** Returns float in [0.0f, 1.0f). */
    fun nextFloat(): Float {
        return (nextInt() ushr 8) * (1.0f / 16777216.0f)
    }

    /** Returns triangular-distributed float in [-1.0f, 1.0f]. */
    fun nextTriangular(): Float = nextFloat() - nextFloat()

    companion object {
        fun streamSeed(sceneSeed: Int, streamKey: Int): Int {
            // Mix sceneSeed and streamKey with Murmur3 finalizer
            var h = sceneSeed xor (streamKey * 0x9E3779B9.toInt())
            h = h xor (h ushr 16)
            h *= 0x85EBCA6B.toInt()
            h = h xor (h ushr 13)
            h *= 0xC2B2AE35.toInt()
            h = h xor (h ushr 16)
            return if (h == 0) 0x6D2B79F5 else h
        }
    }
}
