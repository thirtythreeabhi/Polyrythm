package com.polyrythm.ui.canvas

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Axis-locked direct-manipulation gesture classifier (§4).
 * Pure-Kotlin geometry math so it can be unit-tested with recorded touch traces (§11).
 */
object GestureGeometry {

    enum class DragAxis { NONE, RADIAL_K, TANGENTIAL_R }

    /**
     * Returns the index of the ring closest to touch point (x, y) within [hitBandPx], or -1.
     */
    fun hitTestRing(
        x: Float,
        y: Float,
        centerX: Float,
        centerY: Float,
        ringRadiiPx: FloatArray,
        hitBandPx: Float
    ): Int {
        val dx = x - centerX
        val dy = y - centerY
        val r = hypot(dx, dy)
        var bestIdx = -1
        var bestDist = Float.MAX_VALUE
        for (i in ringRadiiPx.indices) {
            val d = abs(r - ringRadiiPx[i])
            if (d <= hitBandPx && d < bestDist) {
                bestDist = d
                bestIdx = i
            }
        }
        return bestIdx
    }

    /**
     * Classifies drag axis once movement exceeds [touchSlopPx]:
     * - |Δ · θ̂| > |Δ · r̂| => TANGENTIAL_R (Phase Rotation)
     * - |Δ · r̂| >= |Δ · θ̂| => RADIAL_K (Pulse Count)
     */
    fun classifyDragAxis(
        startX: Float,
        startY: Float,
        curX: Float,
        curY: Float,
        centerX: Float,
        centerY: Float,
        touchSlopPx: Float
    ): DragAxis {
        val dx = curX - startX
        val dy = curY - startY
        if (hypot(dx, dy) < touchSlopPx) return DragAxis.NONE

        val rx = startX - centerX
        val ry = startY - centerY
        val rLen = hypot(rx, ry).coerceAtLeast(1f)
        val rHatX = rx / rLen
        val rHatY = ry / rLen
        val tHatX = -rHatY
        val tHatY = rHatX

        val radialProj = abs(dx * rHatX + dy * rHatY)
        val tangentialProj = abs(dx * tHatX + dy * tHatY)

        return if (tangentialProj > radialProj) DragAxis.TANGENTIAL_R else DragAxis.RADIAL_K
    }

    fun angleFromCenter(x: Float, y: Float, centerX: Float, centerY: Float): Float {
        return atan2(y - centerY, x - centerX)
    }

    fun radiusFromCenter(x: Float, y: Float, centerX: Float, centerY: Float): Float {
        return hypot(x - centerX, y - centerY)
    }
}
