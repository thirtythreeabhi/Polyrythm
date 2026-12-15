package com.polyrythm.engine

import kotlin.math.floor

/**
 * Euclidean (Bjorklund), Golden-ratio, Manual hit-mask generation and symmetry analysis (§5, §3).
 */
object Bjorklund {
    private const val INV_PHI = 0.6180339887498949 // (sqrt(5) - 1) / 2

    /**
     * Generates a binary step pattern of length [steps] with [pulses] hits rotated clockwise by [rotation].
     */
    fun generate(steps: Int, pulses: Int, rotation: Int = 0): BooleanArray {
        val n = steps.coerceIn(1, 32)
        val k = pulses.coerceIn(0, n)
        if (k == 0) return BooleanArray(n) { false }
        if (k == n) return BooleanArray(n) { true }

        // Bjorklund's algorithm
        val pattern = MutableList(k) { listOf(true) }
        val remainder = MutableList(n - k) { listOf(false) }

        while (remainder.size > 1) {
            val minSize = minOf(pattern.size, remainder.size)
            val newPattern = ArrayList<List<Boolean>>(minSize)
            for (i in 0 until minSize) {
                newPattern.add(pattern[i] + remainder[i])
            }
            val newRemainder = if (pattern.size > remainder.size) {
                pattern.subList(minSize, pattern.size).toMutableList()
            } else {
                remainder.subList(minSize, remainder.size).toMutableList()
            }
            pattern.clear()
            pattern.addAll(newPattern)
            remainder.clear()
            remainder.addAll(newRemainder)
            if (remainder.isEmpty()) break
        }

        val flat = ArrayList<Boolean>(n)
        for (chunk in pattern) flat.addAll(chunk)
        for (chunk in remainder) flat.addAll(chunk)

        val r = ((rotation % n) + n) % n
        return BooleanArray(n) { i ->
            flat[(i - r + n) % n]
        }
    }

    /**
     * Golden-ratio spacing (§5): hit i in [0, K) lands on floor(N * frac(i * phi^-1)),
     * with collisions advanced to the next free step, then rotated by [rotation].
     */
    fun generateGolden(steps: Int, pulses: Int, rotation: Int = 0): BooleanArray {
        val n = steps.coerceIn(1, 32)
        val k = pulses.coerceIn(0, n)
        if (k == 0) return BooleanArray(n) { false }
        if (k == n) return BooleanArray(n) { true }

        val base = BooleanArray(n)
        for (i in 0 until k) {
            val frac = (i * INV_PHI) - floor(i * INV_PHI)
            var idx = floor(n * frac).toInt().coerceIn(0, n - 1)
            while (base[idx]) {
                idx = (idx + 1) % n
            }
            base[idx] = true
        }
        val r = ((rotation % n) + n) % n
        return BooleanArray(n) { i -> base[(i - r + n) % n] }
    }

    /**
     * Manual mask pattern (§5): bit j = step j, rotated clockwise by [rotation].
     */
    fun generateManual(steps: Int, manualMask: Int, rotation: Int = 0): BooleanArray {
        val n = steps.coerceIn(1, 32)
        val r = ((rotation % n) + n) % n
        return BooleanArray(n) { i ->
            val src = (i - r + n) % n
            ((manualMask ushr src) and 1) == 1
        }
    }

    /**
     * Produces the final step hit mask for a [RingState] according to its [PatternSource].
     */
    fun patternForRing(ring: RingState): BooleanArray {
        return when (ring.patternSource) {
            PatternSource.EUCLIDEAN -> generate(ring.steps, ring.pulses, ring.rotation)
            PatternSource.GOLDEN -> generateGolden(ring.steps, ring.pulses, ring.rotation)
            PatternSource.MANUAL -> generateManual(ring.steps, ring.manualMask, ring.rotation)
        }
    }

    /**
     * Packs a boolean pattern into a 32-bit mask (bit j = step j).
     */
    fun toBitmask(pattern: BooleanArray): Int {
        var mask = 0
        for (i in pattern.indices) {
            if (i < 32 && pattern[i]) {
                mask = mask or (1 shl i)
            }
        }
        return mask
    }

    /**
     * Computes accent boolean array of length [steps] where only active hits can be accented
     * using secondary Euclidean layer E(accentPulses, K, accentRotation).
     */
    fun accentMaskForPattern(
        pattern: BooleanArray,
        accentPulses: Int,
        accentRotation: Int
    ): BooleanArray {
        val activeIndices = ArrayList<Int>()
        for (i in pattern.indices) {
            if (pattern[i]) activeIndices.add(i)
        }
        val k = activeIndices.size
        val accents = BooleanArray(pattern.size)
        if (k == 0 || accentPulses <= 0) return accents

        val sub = generate(k, accentPulses.coerceIn(0, k), accentRotation)
        for (idx in 0 until k) {
            if (sub[idx]) {
                accents[activeIndices[idx]] = true
            }
        }
        return accents
    }

    /**
     * Computes rotational/dihedral symmetry order (§3):
     * returns e.g. "D4", "C3", or null if no rotational symmetry (n <= 1) or K == 0.
     */
    fun symmetryLabel(pattern: BooleanArray): String? {
        val n = pattern.size
        if (n <= 1) return null
        val k = pattern.count { it }
        if (k == 0) return null

        var maxOrder = 1
        for (order in n downTo 2) {
            if (n % order != 0) continue
            val shift = n / order
            var invariant = true
            for (i in 0 until n) {
                if (pattern[i] != pattern[(i + shift) % n]) {
                    invariant = false
                    break
                }
            }
            if (invariant) {
                maxOrder = order
                break
            }
        }
        if (maxOrder <= 1) return null

        // Check mirror symmetry about any axis (through vertex or midpoint of edge):
        // Reflection axis sum s in 0 until 2*n: i reflects to (s - i) mod n.
        var hasMirror = false
        for (s in 0 until 2 * n) {
            var ok = true
            for (i in 0 until n) {
                val j = ((s - i) % n + n) % n
                if (pattern[i] != pattern[j]) {
                    ok = false
                    break
                }
            }
            if (ok) {
                hasMirror = true
                break
            }
        }
        return if (hasMirror) "D$maxOrder" else "C$maxOrder"
    }
}
