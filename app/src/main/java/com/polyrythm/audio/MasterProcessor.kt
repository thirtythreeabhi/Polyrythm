package com.polyrythm.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Master FX & safety chain (§6):
 * - Global XY Performance Pad (DJ resonant LPF/HPF on X, tempo-synced ping-pong delay + reverb on Y)
 * - Short-term (3s) K-weighted loudness auto-gain before limiter
 * - Earbud-safe ceiling (-20 LUFS short-term, -6 dBFS peak)
 * - Output soft-clipper / brickwall limiter at -1.0 dBFS
 */
class MasterProcessor(private val sampleRate: Float = 48000f) {

    // DJ Filter (X axis) stereo SVF
    private var lpfL = 0f; private var bandL = 0f
    private var lpfR = 0f; private var bandR = 0f

    // Ping-pong delay with 30ms tap crossfade on tempo changes (§5)
    private val maxDelaySamples = (sampleRate * 2.0f).toInt()
    private val delayBufL = FloatArray(maxDelaySamples)
    private val delayBufR = FloatArray(maxDelaySamples)
    private var delayWriteIdx = 0
    private var currentTapSamples = (sampleRate * 0.375f)
    private var targetTapSamples = currentTapSamples
    private var tapXfadeSamplesLeft = 0
    private val tapXfadeTotal = (sampleRate * 0.030f).toInt().coerceAtLeast(1)

    // Simple 4-tap Schroeder comb reverb
    private val combDelays = intArrayOf(
        (sampleRate * 0.0297f).toInt(),
        (sampleRate * 0.0371f).toInt(),
        (sampleRate * 0.0411f).toInt(),
        (sampleRate * 0.0437f).toInt()
    )
    private val combBufL = Array(4) { FloatArray(combDelays[it]) }
    private val combBufR = Array(4) { FloatArray(combDelays[it]) }
    private val combIdx = IntArray(4)

    // K-weighting shelf/HPF simplified state + 3s energy EMA for ITU-R BS.1770 style metering
    private var kPrevInL = 0f; private var kPrevOutL = 0f
    private var kPrevInR = 0f; private var kPrevOutR = 0f
    private var meanSquareEma = 0.01f
    private val loudnessAlpha = (1.0 - exp(-1.0 / (sampleRate * 3.0))).toFloat()
    private var autoGainLinear = 1.0f

    var currentShortTermLufs: Float = -16f
        private set

    fun updateTempo(bpm: Float) {
        val dotted8thSec = (60.0 / bpm.coerceIn(40f, 240f)) * 0.75
        val nextTap = (dotted8thSec * sampleRate).toFloat().coerceIn(64f, (maxDelaySamples - 4).toFloat())
        if (abs(nextTap - targetTapSamples) > 4f) {
            targetTapSamples = nextTap
            tapXfadeSamplesLeft = tapXfadeTotal
        }
    }

    fun process(
        left: FloatArray,
        right: FloatArray,
        numFrames: Int,
        fxX: Float,
        fxY: Float,
        loudnessNormalization: Boolean,
        loudnessTargetLufs: Float,
        earbudSafe: Boolean
    ) {
        val wet = fxY.coerceIn(0f, 1f)
        val filterX = fxX.coerceIn(0f, 1f)
        val isLpf = filterX < 0.45f
        val isHpf = filterX > 0.55f

        val cutoffHz = when {
            isLpf -> 180f * exp((filterX / 0.45f) * 4.5f)
            isHpf -> 80f * exp(((filterX - 0.55f) / 0.45f) * 4.7f)
            else -> 18000f
        }.coerceAtMost(sampleRate * 0.42f)

        val f = (2.0 * sin(PI * cutoffHz / sampleRate)).toFloat()
        val q = 0.65f
        val peakCeiling = if (earbudSafe) 0.501187f else 0.89125f // -6 dBFS vs -1 dBFS

        for (i in 0 until numFrames) {
            var inL = left[i]
            var inR = right[i]

            // 1. DJ Filter (X-axis)
            if (isLpf || isHpf) {
                lpfL += f * bandL
                val hpL = inL - lpfL - q * bandL
                bandL += f * hpL

                lpfR += f * bandR
                val hpR = inR - lpfR - q * bandR
                bandR += f * hpR

                if (isLpf) {
                    inL = lpfL
                    inR = lpfR
                } else {
                    inL = hpL
                    inR = hpR
                }
            }

            // 2. Ping-Pong Delay + Shimmer Comb Reverb (Y-axis)
            val tapNow = readTap(delayBufR, currentTapSamples.toInt())
            val tapNext = readTap(delayBufR, targetTapSamples.toInt())
            val dOutL = if (tapXfadeSamplesLeft > 0) {
                val mix = 1f - (tapXfadeSamplesLeft.toFloat() / tapXfadeTotal)
                tapNow * (1f - mix) + tapNext * mix
            } else tapNow

            val tapNowR = readTap(delayBufL, currentTapSamples.toInt())
            val tapNextR = readTap(delayBufL, targetTapSamples.toInt())
            val dOutR = if (tapXfadeSamplesLeft > 0) {
                val mix = 1f - (tapXfadeSamplesLeft.toFloat() / tapXfadeTotal)
                tapNowR * (1f - mix) + tapNextR * mix
            } else tapNowR

            if (tapXfadeSamplesLeft > 0) {
                tapXfadeSamplesLeft--
                if (tapXfadeSamplesLeft == 0) currentTapSamples = targetTapSamples
            }

            delayBufL[delayWriteIdx] = inL + dOutL * 0.38f
            delayBufR[delayWriteIdx] = inR + dOutR * 0.38f
            delayWriteIdx = (delayWriteIdx + 1) % maxDelaySamples

            var revL = 0f
            var revR = 0f
            for (c in 0 until 4) {
                val idx = combIdx[c]
                val bufL = combBufL[c]
                val bufR = combBufR[c]
                val yL = bufL[idx]
                val yR = bufR[idx]
                bufL[idx] = (inL + dOutL * 0.3f) + yL * 0.72f
                bufR[idx] = (inR + dOutR * 0.3f) + yR * 0.72f
                combIdx[c] = (idx + 1) % bufL.size
                revL += yL
                revR += yR
            }
            revL *= 0.25f
            revR *= 0.25f

            var sigL = inL + wet * (dOutL * 0.45f + revL * 0.40f)
            var sigR = inR + wet * (dOutR * 0.45f + revR * 0.40f)

            // 3. Short-term K-weighted loudness meter (3s EMA)
            val hpKL = sigL - kPrevInL + 0.985f * kPrevOutL
            kPrevInL = sigL; kPrevOutL = hpKL
            val hpKR = sigR - kPrevInR + 0.985f * kPrevOutR
            kPrevInR = sigR; kPrevOutR = hpKR

            val energy = 0.5f * (hpKL * hpKL + hpKR * hpKR)
            meanSquareEma += loudnessAlpha * (energy - meanSquareEma)
            val lufs = (-0.691f + 10f * log10((meanSquareEma + 1e-9f).toDouble()).toFloat())
            currentShortTermLufs = lufs

            // 4. Auto-gain toward target LUFS (clamped +-6 dB) and Earbud-Safe cap (-20 LUFS)
            var targetGain = 1.0f
            if (loudnessNormalization) {
                val diffDb = (loudnessTargetLufs - lufs).coerceIn(-6f, 6f)
                targetGain = 10.0.pow(diffDb / 20.0).toFloat()
            }
            if (earbudSafe) {
                val effectiveLufs = lufs + 20f * log10(targetGain.toDouble()).toFloat()
                if (effectiveLufs > -20f) {
                    val cutDb = -20f - effectiveLufs
                    targetGain *= 10.0.pow(cutDb / 20.0).toFloat()
                }
            }
            autoGainLinear += loudnessAlpha * (targetGain - autoGainLinear)

            sigL *= autoGainLinear
            sigR *= autoGainLinear

            // 5. Smooth tanh soft-clipper + brickwall ceiling (-1.0 dBFS or -6.0 dBFS earbud-safe)
            sigL = (tanh((sigL / peakCeiling).toDouble()) * peakCeiling).toFloat()
                .coerceIn(-peakCeiling, peakCeiling)
            sigR = (tanh((sigR / peakCeiling).toDouble()) * peakCeiling).toFloat()
                .coerceIn(-peakCeiling, peakCeiling)

            left[i] = sigL
            right[i] = sigR
        }
    }

    private fun readTap(buf: FloatArray, delaySamples: Int): Float {
        val idx = ((delayWriteIdx - delaySamples) % maxDelaySamples + maxDelaySamples) % maxDelaySamples
        return buf[idx]
    }

    fun reset() {
        lpfL = 0f; bandL = 0f; lpfR = 0f; bandR = 0f
        delayBufL.fill(0f); delayBufR.fill(0f)
        for (c in 0 until 4) {
            combBufL[c].fill(0f)
            combBufR[c].fill(0f)
            combIdx[c] = 0
        }
        meanSquareEma = 0.01f
        autoGainLinear = 1.0f
    }
}
