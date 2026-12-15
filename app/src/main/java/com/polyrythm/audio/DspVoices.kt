package com.polyrythm.audio

import com.polyrythm.engine.VoiceType
import com.polyrythm.engine.Xorshift32
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.tan
import kotlin.math.tanh

/**
 * 24-voice polyphonic DSP synthesizer pool with 5ms oldest-voice stealing (§6).
 * Allocation-free during audio rendering once initialized.
 */
class DspVoicePool(
    private val sampleRate: Float = 48000f,
    private val maxPolyphony: Int = 24
) {
    private val voices = Array(maxPolyphony) { SynthVoice(sampleRate) }
    private var noteCounter = 0L

    fun trigger(
        ringId: Int,
        voiceType: VoiceType,
        freqHz: Float,
        velocity: Float,
        isAccent: Boolean,
        timbre: Float,
        pan: Float,
        filterCutoff: Float,
        volume: Float
    ) {
        val slot = findSlot()
        slot.start(
            order = ++noteCounter,
            ringId = ringId,
            voiceType = voiceType,
            freqHz = freqHz,
            velocity = velocity,
            isAccent = isAccent,
            timbre = timbre.coerceIn(0f, 1f),
            pan = pan.coerceIn(-1f, 1f),
            filterCutoff = filterCutoff.coerceIn(0f, 1f),
            volume = volume.coerceIn(0f, 1f)
        )
    }

    /**
     * Renders [numFrames] into per-ring stereo buffers or summed stereo buffers,
     * applying per-ring sidechain ducking gains.
     */
    fun render(
        outLeft: FloatArray,
        outRight: FloatArray,
        numFrames: Int,
        ringGains: FloatArray,
        ringCutoffs: FloatArray,
        ringTimbres: FloatArray
    ) {
        outLeft.fill(0f, 0, numFrames)
        outRight.fill(0f, 0, numFrames)
        for (v in voices) {
            if (v.active) {
                val rId = v.ringId.coerceIn(0, ringGains.lastIndex)
                v.renderInto(
                    outLeft,
                    outRight,
                    numFrames,
                    ringGain = ringGains[rId],
                    ringCutoff = ringCutoffs[rId],
                    ringTimbre = ringTimbres[rId]
                )
            }
        }
    }

    fun reset() {
        for (v in voices) v.active = false
        noteCounter = 0L
    }

    private fun findSlot(): SynthVoice {
        var oldest: SynthVoice? = null
        for (v in voices) {
            if (!v.active) return v
            if (oldest == null || v.order < oldest.order) {
                oldest = v
            }
        }
        val target = oldest!!
        target.steal()
        return target
    }
}

private class SynthVoice(private val sampleRate: Float) {
    var active: Boolean = false
    var order: Long = 0L
    var ringId: Int = 0
    private var voiceType: VoiceType = VoiceType.KICK
    private var freqHz: Float = 220f
    private var velocity: Float = 0.8f
    private var isAccent: Boolean = false
    private var timbre: Float = 0.5f
    private var panL: Float = 0.707f
    private var panR: Float = 0.707f
    private var baseCutoff: Float = 0.8f
    private var volume: Float = 0.8f

    private var ageSamples: Int = 0
    private var stealSamplesLeft: Int = 0
    private val stealFadeTotal: Int = (sampleRate * 0.005f).toInt().coerceAtLeast(1)

    // Oscillator & envelope state
    private var phase1: Double = 0.0
    private var phase2: Double = 0.0
    private var env: Float = 0f
    private var envDecay: Float = 0.999f
    private var modEnv: Float = 0f
    private var modDecay: Float = 0.999f
    private var noisePrng = Xorshift32(0x1234567)

    // SVF state
    private var svfLow: Float = 0f
    private var svfBand: Float = 0f

    // Karplus-Strong ring buffer (supports down to ~30Hz at 48kHz -> 1600 samples)
    private val ksBuffer = FloatArray(2048)
    private var ksSize: Int = 200
    private var ksIndex: Int = 0
    private var ksLast: Float = 0f

    fun steal() {
        stealSamplesLeft = stealFadeTotal
    }

    fun start(
        order: Long,
        ringId: Int,
        voiceType: VoiceType,
        freqHz: Float,
        velocity: Float,
        isAccent: Boolean,
        timbre: Float,
        pan: Float,
        filterCutoff: Float,
        volume: Float
    ) {
        this.active = true
        this.order = order
        this.ringId = ringId
        this.voiceType = voiceType
        this.freqHz = freqHz.coerceIn(30f, 12000f)
        this.velocity = velocity.coerceIn(0f, 1f)
        this.isAccent = isAccent
        this.timbre = timbre
        val angle = (pan + 1f) * 0.25f * PI.toFloat()
        this.panL = cos(angle)
        this.panR = sin(angle)
        this.baseCutoff = filterCutoff
        this.volume = volume

        this.ageSamples = 0
        this.stealSamplesLeft = 0
        this.phase1 = 0.0
        this.phase2 = 0.0
        this.svfLow = 0f
        this.svfBand = 0f
        this.env = 1.0f
        this.modEnv = 1.0f

        when (voiceType) {
            VoiceType.KICK -> {
                envDecay = exp(-1.0 / (sampleRate * (0.18 + timbre * 0.08))).toFloat()
                modDecay = exp(-1.0 / (sampleRate * 0.055)).toFloat()
            }
            VoiceType.RIM -> {
                envDecay = exp(-1.0 / (sampleRate * 0.045)).toFloat()
                modDecay = exp(-1.0 / (sampleRate * 0.012)).toFloat()
            }
            VoiceType.FM_PERC -> {
                envDecay = exp(-1.0 / (sampleRate * (0.10 + timbre * 0.12))).toFloat()
                modDecay = exp(-1.0 / (sampleRate * (0.025 + timbre * 0.04))).toFloat()
            }
            VoiceType.NOISE_HAT -> {
                val baseSec = if (isAccent) 0.16 else 0.035
                val decaySec = baseSec * (0.6 + timbre * 1.1)
                envDecay = exp(-1.0 / (sampleRate * decaySec)).toFloat()
            }
            VoiceType.CLAP -> {
                envDecay = exp(-1.0 / (sampleRate * (0.09 + timbre * 0.08))).toFloat()
                modDecay = exp(-1.0 / (sampleRate * 0.018)).toFloat()
            }
            VoiceType.TOM -> {
                envDecay = exp(-1.0 / (sampleRate * (0.22 + timbre * 0.14))).toFloat()
                modDecay = exp(-1.0 / (sampleRate * 0.065)).toFloat()
            }
            VoiceType.SHAKER -> {
                envDecay = exp(-1.0 / (sampleRate * (0.065 + timbre * 0.06))).toFloat()
                modDecay = exp(-1.0 / (sampleRate * 0.02)).toFloat()
            }
            VoiceType.WOODBLOCK -> {
                envDecay = exp(-1.0 / (sampleRate * 0.06)).toFloat()
                modDecay = exp(-1.0 / (sampleRate * 0.012)).toFloat()
            }
            VoiceType.PLUCK_STRING -> {
                val period = (sampleRate / this.freqHz).toInt().coerceIn(8, ksBuffer.size - 1)
                ksSize = period
                ksIndex = 0
                ksLast = 0f
                var lp = 0f
                val burstColor = 0.35f + timbre * 0.55f
                for (i in 0 until ksSize) {
                    val white = noisePrng.nextFloat() * 2f - 1f
                    lp += burstColor * (white - lp)
                    ksBuffer[i] = lp * this.velocity
                }
                envDecay = exp(-1.0 / (sampleRate * (0.8 + timbre * 1.2))).toFloat()
            }
            VoiceType.ELECTRIC_KEYS -> {
                envDecay = exp(-1.0 / (sampleRate * 0.45)).toFloat()
                modDecay = exp(-1.0 / (sampleRate * 0.08)).toFloat()
            }
            VoiceType.MARIMBA -> {
                envDecay = exp(-1.0 / (sampleRate * 0.32)).toFloat()
                modDecay = exp(-1.0 / (sampleRate * 0.015)).toFloat()
            }
            VoiceType.FM_BELL -> {
                envDecay = exp(-1.0 / (sampleRate * (0.7 + timbre * 1.2))).toFloat()
                modDecay = exp(-1.0 / (sampleRate * (0.15 + timbre * 0.45))).toFloat()
            }
            VoiceType.AMBIENT_PAD -> {
                envDecay = exp(-1.0 / (sampleRate * 1.4)).toFloat()
            }
            VoiceType.SUB_BASS -> {
                envDecay = exp(-1.0 / (sampleRate * (0.35 + timbre * 0.25))).toFloat()
                modDecay = exp(-1.0 / (sampleRate * 0.08)).toFloat()
            }
            VoiceType.KALIMBA -> {
                envDecay = exp(-1.0 / (sampleRate * (0.38 + timbre * 0.25))).toFloat()
                modDecay = exp(-1.0 / (sampleRate * 0.018)).toFloat()
            }
            VoiceType.GLASS_HARP -> {
                envDecay = exp(-1.0 / (sampleRate * (1.0 + timbre * 0.6))).toFloat()
                modDecay = exp(-1.0 / (sampleRate * 0.25)).toFloat()
            }
            VoiceType.SYNTH_BRASS -> {
                envDecay = exp(-1.0 / (sampleRate * 0.42)).toFloat()
                modDecay = exp(-1.0 / (sampleRate * (0.12 + timbre * 0.18))).toFloat()
            }
        }
    }

    fun renderInto(
        outL: FloatArray,
        outRight: FloatArray,
        numFrames: Int,
        ringGain: Float,
        ringCutoff: Float,
        ringTimbre: Float
    ) {
        val effTimbre = ((timbre + (ringTimbre - 0.5f)) .coerceIn(0f, 1f))
        val cutoffNorm = ((baseCutoff * 0.5f + ringCutoff * 0.5f).coerceIn(0.02f, 0.99f))
        val cutoffHz = 140f * exp(cutoffNorm * 4.7f) // ~140Hz .. ~15.4kHz
        val f = (2.0 * sin(PI * cutoffHz.coerceAtMost(sampleRate * 0.42f) / sampleRate)).toFloat()
        val q = 0.75f

        for (i in 0 until numFrames) {
            var sample = generateSample(effTimbre)

            // Per-ring SVF low-pass
            svfLow += f * svfBand
            val high = sample - svfLow - q * svfBand
            svfBand += f * high
            sample = svfLow

            var gain = velocity * volume * ringGain
            if (stealSamplesLeft > 0) {
                gain *= stealSamplesLeft.toFloat() / stealFadeTotal
                stealSamplesLeft--
                if (stealSamplesLeft == 0) {
                    active = false
                    break
                }
            }

            val out = sample * gain * 0.55f
            outL[i] += out * panL
            outRight[i] += out * panR

            ageSamples++
            if (env < 0.0005f && voiceType != VoiceType.PLUCK_STRING) {
                active = false
                break
            }
            if (voiceType == VoiceType.PLUCK_STRING && ageSamples > sampleRate * 2.5f) {
                active = false
                break
            }
        }
    }

    private fun generateSample(t: Float): Float {
        return when (voiceType) {
            VoiceType.KICK -> {
                val sweepDepth = 95.0 + t * 50.0
                val f = 46.0 + sweepDepth * modEnv
                phase1 += f / sampleRate
                if (phase1 >= 1.0) phase1 -= 1.0
                val body = sin(phase1 * 2.0 * PI).toFloat()
                val click = if (ageSamples < 64) (1f - ageSamples / 64f) * (noisePrng.nextFloat() * 0.4f) else 0f
                val driven = tanh(((body + click) * (1.2f + t * 1.1f)).toDouble()).toFloat()
                val out = driven * env
                env *= envDecay
                modEnv *= modDecay
                out
            }
            VoiceType.RIM -> {
                val f1 = 420.0 + t * 380.0
                val f2 = 1150.0 + t * 650.0
                phase1 += f1 / sampleRate
                phase2 += f2 / sampleRate
                if (phase1 >= 1.0) phase1 -= 1.0
                if (phase2 >= 1.0) phase2 -= 1.0
                val tri = (2.0 * kotlin.math.abs(2.0 * phase1 - 1.0) - 1.0).toFloat()
                val click = sin(phase2 * 2.0 * PI).toFloat() * modEnv
                val out = (tri * 0.45f + click * 0.75f) * env
                env *= envDecay
                modEnv *= modDecay
                out
            }
            VoiceType.FM_PERC -> {
                val modIdx = (0.8 + t * 3.8) * modEnv
                phase2 += (190.0 * 1.414) / sampleRate
                if (phase2 >= 1.0) phase2 -= 1.0
                val mod = sin(phase2 * 2.0 * PI) * modIdx
                phase1 += 190.0 / sampleRate
                if (phase1 >= 1.0) phase1 -= 1.0
                val out = sin(phase1 * 2.0 * PI + mod).toFloat() * env
                env *= envDecay
                modEnv *= modDecay
                out
            }
            VoiceType.NOISE_HAT -> {
                val white = noisePrng.nextFloat() * 2f - 1f
                // High-pass metallic texture
                val hpf = white - ksLast * (0.65f + t * 0.25f)
                ksLast = white
                val out = hpf * env * 0.65f
                env *= envDecay
                out
            }
            VoiceType.CLAP -> {
                val white = noisePrng.nextFloat() * 2f - 1f
                val bp = white - ksLast * 0.45f
                ksLast = white
                val ms = ageSamples / (sampleRate / 1000f)
                // 3 staggered 10ms micro-bursts before the reverb-like tail
                val burst = when {
                    ms < 10f -> 1.0f
                    ms < 16f -> 0.2f
                    ms < 26f -> 0.95f
                    ms < 32f -> 0.2f
                    ms < 42f -> 0.9f
                    else -> 0.55f
                }
                val out = bp * env * burst * (0.7f + t * 0.3f)
                env *= envDecay
                out
            }
            VoiceType.TOM -> {
                val baseHz = 78.0 + t * 48.0
                val f = baseHz + 100.0 * modEnv
                phase1 += f / sampleRate
                phase2 += (f * 2.0) / sampleRate
                if (phase1 >= 1.0) phase1 -= 1.0
                if (phase2 >= 1.0) phase2 -= 1.0
                val body = sin(phase1 * 2.0 * PI).toFloat()
                val over = sin(phase2 * 2.0 * PI).toFloat() * (0.12f + t * 0.18f) * modEnv
                val out = (body + over) * env * 0.85f
                env *= envDecay
                modEnv *= modDecay
                out
            }
            VoiceType.SHAKER -> {
                val white = noisePrng.nextFloat() * 2f - 1f
                val hpf = white - ksLast * (0.55f + t * 0.3f)
                ksLast = white
                phase1 += 18.0 / sampleRate
                if (phase1 >= 1.0) phase1 -= 1.0
                val grain = 0.55f + 0.45f * sin(phase1 * 2.0 * PI).toFloat()
                val out = hpf * grain * env * 0.6f
                env *= envDecay
                out
            }
            VoiceType.WOODBLOCK -> {
                val f1 = 620.0 + t * 340.0
                val f2 = f1 * 1.58
                phase1 += f1 / sampleRate
                phase2 += f2 / sampleRate
                if (phase1 >= 1.0) phase1 -= 1.0
                if (phase2 >= 1.0) phase2 -= 1.0
                val s1 = sin(phase1 * 2.0 * PI).toFloat()
                val s2 = sin(phase2 * 2.0 * PI).toFloat() * 0.45f * modEnv
                val out = (s1 + s2) * env * 0.8f
                env *= envDecay
                modEnv *= modDecay
                out
            }
            VoiceType.PLUCK_STRING -> {
                val cur = ksBuffer[ksIndex]
                val nextIdx = (ksIndex + 1) % ksSize
                val damp = 0.38f + t * 0.11f // ~0.49 max for stability
                val filtered = damp * (cur + ksBuffer[nextIdx]) * 0.996f
                ksBuffer[ksIndex] = filtered
                ksIndex = nextIdx
                cur
            }
            VoiceType.ELECTRIC_KEYS -> {
                val modIdx = (0.4 + t * 2.2) * velocity * modEnv
                phase2 += (freqHz * 7.0) / sampleRate
                if (phase2 >= 1.0) phase2 -= 1.0
                val tine = sin(phase2 * 2.0 * PI) * modIdx
                phase1 += freqHz / sampleRate
                if (phase1 >= 1.0) phase1 -= 1.0
                val out = (sin(phase1 * 2.0 * PI + tine) * 0.7 + sin(phase1 * 2.0 * PI) * 0.3).toFloat() * env
                env *= envDecay
                modEnv *= modDecay
                out
            }
            VoiceType.MARIMBA -> {
                phase1 += freqHz / sampleRate
                phase2 += (freqHz * 4.0) / sampleRate
                if (phase1 >= 1.0) phase1 -= 1.0
                if (phase2 >= 1.0) phase2 -= 1.0
                val fund = sin(phase1 * 2.0 * PI).toFloat()
                val fourth = sin(phase2 * 2.0 * PI).toFloat() * (0.15f + t * 0.35f) * modEnv
                val out = (fund + fourth) * env
                env *= envDecay
                modEnv *= modDecay
                out
            }
            VoiceType.FM_BELL -> {
                val ratio = 1.414 + (t * 1.342) // 1.414 -> 2.756
                val modIdx = 2.6 * modEnv
                phase2 += (freqHz * ratio) / sampleRate
                if (phase2 >= 1.0) phase2 -= 1.0
                val mod = sin(phase2 * 2.0 * PI) * modIdx
                phase1 += freqHz / sampleRate
                if (phase1 >= 1.0) phase1 -= 1.0
                val out = sin(phase1 * 2.0 * PI + mod).toFloat() * env * 0.85f
                env *= envDecay
                modEnv *= modDecay
                out
            }
            VoiceType.AMBIENT_PAD -> {
                val detune = 1.0 + (0.002 + t * 0.008)
                phase1 += freqHz / sampleRate
                phase2 += (freqHz * detune) / sampleRate
                if (phase1 >= 1.0) phase1 -= 1.0
                if (phase2 >= 1.0) phase2 -= 1.0
                val attackSamples = (sampleRate * 0.12f).coerceAtLeast(1f)
                val attackEnv = (ageSamples / attackSamples).coerceIn(0f, 1f)
                val osc1 = sin(phase1 * 2.0 * PI).toFloat()
                val osc2 = (2.0 * kotlin.math.abs(2.0 * phase2 - 1.0) - 1.0).toFloat()
                val out = (osc1 * 0.6f + osc2 * 0.4f) * attackEnv * env * 0.65f
                env *= envDecay
                out
            }
            VoiceType.SUB_BASS -> {
                val f = (freqHz * 0.5).coerceAtLeast(32.0) // Sub octave
                phase1 += f / sampleRate
                phase2 += (f * 2.0) / sampleRate
                if (phase1 >= 1.0) phase1 -= 1.0
                if (phase2 >= 1.0) phase2 -= 1.0
                val fund = sin(phase1 * 2.0 * PI).toFloat()
                val harm2 = sin(phase2 * 2.0 * PI).toFloat() * (0.15f + t * 0.35f) * modEnv
                val out = tanh(((fund + harm2) * (1.1 + t * 0.9))).toFloat() * env * 0.85f
                env *= envDecay
                modEnv *= modDecay
                out
            }
            VoiceType.KALIMBA -> {
                phase1 += freqHz / sampleRate
                phase2 += (freqHz * 2.0) / sampleRate
                if (phase1 >= 1.0) phase1 -= 1.0
                if (phase2 >= 1.0) phase2 -= 1.0
                val fund = sin(phase1 * 2.0 * PI).toFloat()
                val oct = sin(phase2 * 2.0 * PI).toFloat() * (0.25f + t * 0.35f) * modEnv
                val click = if (ageSamples < 48) (1f - ageSamples / 48f) * (noisePrng.nextFloat() * 0.3f) else 0f
                val out = (fund + oct + click) * env * 0.8f
                env *= envDecay
                modEnv *= modDecay
                out
            }
            VoiceType.GLASS_HARP -> {
                phase1 += freqHz / sampleRate
                phase2 += (freqHz * 3.0) / sampleRate
                if (phase1 >= 1.0) phase1 -= 1.0
                if (phase2 >= 1.0) phase2 -= 1.0
                val attackSamples = (sampleRate * 0.06f).coerceAtLeast(1f)
                val attackEnv = (ageSamples / attackSamples).coerceIn(0f, 1f)
                val fund = sin(phase1 * 2.0 * PI).toFloat()
                val third = sin(phase2 * 2.0 * PI).toFloat() * (0.12f + t * 0.28f)
                val out = (fund * 0.8f + third) * attackEnv * env * 0.7f
                env *= envDecay
                out
            }
            VoiceType.SYNTH_BRASS -> {
                phase1 += freqHz / sampleRate
                if (phase1 >= 1.0) phase1 -= 1.0
                val attackSamples = (sampleRate * 0.025f).coerceAtLeast(1f)
                val attackEnv = (ageSamples / attackSamples).coerceIn(0f, 1f)
                val p = phase1 * 2.0 * PI
                val h1 = sin(p).toFloat()
                val h2 = sin(2.0 * p).toFloat() * (0.5f * (0.3f + t * 0.7f * modEnv))
                val h3 = sin(3.0 * p).toFloat() * (0.33f * (0.2f + t * 0.8f * modEnv))
                val h4 = sin(4.0 * p).toFloat() * (0.25f * t * modEnv)
                val out = (h1 + h2 + h3 + h4) * 0.45f * attackEnv * env
                env *= envDecay
                modEnv *= modDecay
                out
            }
        }
    }
}
