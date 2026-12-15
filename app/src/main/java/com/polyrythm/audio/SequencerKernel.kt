package com.polyrythm.audio

import com.polyrythm.engine.*
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Sample-accurate, deterministic sequencer & DSP kernel (§2, §5, §6).
 * Shared by both real-time [AudioEngine] and offline [WavExporter] / tests.
 */
class SequencerKernel(val sampleRate: Float = 48000f) {

    companion object {
        const val MAX_RINGS = 6
        const val TELEMETRY_WAVE_SIZE = 64
    }

    val voicePool = DspVoicePool(sampleRate)
    val masterProcessor = MasterProcessor(sampleRate)

    // Per-ring runtime state (pre-allocated, zero GC in render loop)
    private val ringStepPhase = DoubleArray(MAX_RINGS)
    private val ringStepIndex = IntArray(MAX_RINGS)
    private val ringLoopCount = IntArray(MAX_RINGS)
    private val ringHitOrdinal = IntArray(MAX_RINGS)
    private val ringLastWalkDegree = IntArray(MAX_RINGS)
    private val ringLastFiredSample = LongArray(MAX_RINGS) { -1_000_000L }
    private val ringPrng = Array(MAX_RINGS) { Xorshift32(1) }
    private var driftPrng = Xorshift32(1)

    // Scheduled delayed / ratchet sub-triggers (fixed-size pool)
    private data class PendingTrigger(
        var active: Boolean = false,
        var triggerSample: Long = 0L,
        var ringId: Int = 0,
        var stepIndex: Int = 0,
        var velocity: Float = 0.8f,
        var isAccent: Boolean = false,
        var isRatchet: Boolean = false
    )
    private val pendingPool = Array(64) { PendingTrigger() }

    // Event-driven sidechain ducking & ring-to-ring modulation envelopes
    private val duckGain = FloatArray(MAX_RINGS) { 1.0f }
    private val duckTarget = FloatArray(MAX_RINGS) { 1.0f }
    private val modEnv = FloatArray(MAX_RINGS) { 0.0f }
    private val modEnvDecayCoeff = FloatArray(MAX_RINGS) { 0.999f }

    private val ringEffectiveGains = FloatArray(MAX_RINGS) { 1.0f }
    private val ringEffectiveCutoffs = FloatArray(MAX_RINGS) { 0.8f }
    private val ringEffectiveTimbres = FloatArray(MAX_RINGS) { 0.5f }

    // Master clock state (4/4 grid: 1 beat = 1 quarter, 1 bar = 4 beats)
    var totalSamplesRendered: Long = 0L
        private set
    private var masterBeatPhase: Double = 0.0
    var currentBarIndex: Int = 0
        private set
    var currentBeatInBar: Int = 0
        private set
    private var lastSceneSeed: Int = Int.MIN_VALUE

    // Tempo glide state
    private var currentBpm: Float = 112f
    private var targetBpm: Float = 112f
    private var bpmGlideRemainingSamples: Long = 0L
    private var bpmGlideStart: Float = 112f
    private var bpmGlideTotalSamples: Long = 0L

    // Earcon cue blip state (live Pocket Mode only, never in offline export)
    private var earconSamplesLeft: Int = 0
    private var earconPhase: Double = 0.0
    private var earconFreqHz: Float = 660f
    private var earconBlipsRemaining: Int = 0
    private var earconGapSamples: Int = 0

    // Normalized playhead phases for UI telemetry
    val normalizedRingPhases = FloatArray(MAX_RINGS)
    val waveform64 = FloatArray(TELEMETRY_WAVE_SIZE)

    fun reset(seed: Int, bpm: Float) {
        totalSamplesRendered = 0L
        masterBeatPhase = 0.0
        currentBarIndex = 0
        currentBeatInBar = 0
        currentBpm = bpm
        targetBpm = bpm
        bpmGlideRemainingSamples = 0L
        for (i in 0 until MAX_RINGS) {
            ringStepPhase[i] = 0.0
            ringStepIndex[i] = 0
            ringLoopCount[i] = 0
            ringHitOrdinal[i] = 0
            ringLastWalkDegree[i] = 0
            ringLastFiredSample[i] = -1_000_000L
            duckGain[i] = 1.0f
            duckTarget[i] = 1.0f
            modEnv[i] = 0.0f
            normalizedRingPhases[i] = 0f
        }
        for (p in pendingPool) p.active = false
        reseedStreams(seed)
        voicePool.reset()
        masterProcessor.reset()
        masterProcessor.updateTempo(bpm)
    }

    fun reseedStreams(seed: Int) {
        lastSceneSeed = seed
        for (i in 0 until MAX_RINGS) {
            ringPrng[i].reseed(Xorshift32.streamSeed(seed, i))
        }
        driftPrng.reseed(Xorshift32.streamSeed(seed, 999))
    }

    fun setTempoTarget(newBpm: Float, glideBars: Int) {
        val clamped = newBpm.coerceIn(40f, 240f)
        if (abs(clamped - targetBpm) < 0.01f) return
        targetBpm = clamped
        if (glideBars <= 0) {
            currentBpm = clamped
            bpmGlideRemainingSamples = 0L
            masterProcessor.updateTempo(currentBpm)
        } else {
            val samplesPerBar = (sampleRate * 60.0 / currentBpm) * 4.0
            bpmGlideStart = currentBpm
            bpmGlideTotalSamples = (samplesPerBar * glideBars).toLong().coerceAtLeast(1L)
            bpmGlideRemainingSamples = bpmGlideTotalSamples
        }
    }

    fun triggerSceneEarcon(sceneIndex: Int, rootMidi: Int, scale: ScaleType, tuning: TuningSystem) {
        earconBlipsRemaining = (sceneIndex + 1).coerceIn(1, 4)
        earconFreqHz = ScaleQuantizer.frequencyHz(rootMidi, 4, scale, tuning, sceneIndex)
        earconSamplesLeft = (sampleRate * 0.045f).toInt()
        earconGapSamples = 0
        earconPhase = 0.0
    }

    fun beatsRemainingInBar(): Float = (4.0 - (currentBeatInBar + masterBeatPhase)).toFloat().coerceIn(0f, 4f)

    fun renderBlock(
        state: SequencerState,
        settings: AppSettings,
        outLeft: FloatArray,
        outRight: FloatArray,
        numFrames: Int,
        includeLoudnessNorm: Boolean = settings.loudnessNormalization,
        includeEarbudSafe: Boolean = settings.earbudSafe,
        includeEarcons: Boolean = true,
        activeFillStyle: FillStyle = FillStyle.NONE,
        onTrigger: ((AudioTriggerEvent) -> Unit)? = null,
        onBarBoundary: ((Int) -> Unit)? = null
    ) {
        val scenes = state.scenes
        if (scenes.isEmpty()) {
            outLeft.fill(0f, 0, numFrames)
            outRight.fill(0f, 0, numFrames)
            return
        }

        val activeScene = scenes[state.activeSceneIndex.coerceIn(0, scenes.lastIndex)]
        val morphScene = state.morphTargetSceneIndex?.let { scenes.getOrNull(it) }
        val effectiveScene = SceneMorph.resolveScene(activeScene, morphScene, state.morphAmount, state.bpm)
        val desiredBpm = effectiveScene.bpm ?: state.bpm
        if (abs(desiredBpm - targetBpm) > 0.05f) {
            setTempoTarget(desiredBpm, state.tempoGlideBars)
        }

        val activeRingCount = state.ringCount.coerceIn(1, minOf(MAX_RINGS, effectiveScene.rings.size))
        val anySolo = effectiveScene.rings.take(activeRingCount).any { it.ring.isSoloed }
        val coincidenceWindowSamples = (sampleRate * 0.012f).toLong()

        // Advance sample-accurate clock across the block
        for (s in 0 until numFrames) {
            if (bpmGlideRemainingSamples > 0L) {
                bpmGlideRemainingSamples--
                val frac = 1f - (bpmGlideRemainingSamples.toFloat() / bpmGlideTotalSamples.toFloat())
                currentBpm = bpmGlideStart + (targetBpm - bpmGlideStart) * frac
                if (bpmGlideRemainingSamples == 0L || s % 128 == 0) {
                    masterProcessor.updateTempo(currentBpm)
                }
            }

            val samplesPerQuarter = (sampleRate * 60.0) / currentBpm.coerceIn(40f, 240f)
            masterBeatPhase += 1.0 / samplesPerQuarter
            if (masterBeatPhase >= 1.0) {
                masterBeatPhase -= 1.0
                currentBeatInBar = (currentBeatInBar + 1) % 4
                if (currentBeatInBar == 0) {
                    currentBarIndex++
                    onBarBoundary?.invoke(currentBarIndex)
                }
            }

            val chordIndex = if (state.chordProgressionEnabled) {
                (currentBarIndex / state.chordBarsPerStep.coerceAtLeast(1)) % 4
            } else 0

            // Advance each ring in ascending id order (needed for NEIGHBOR_FIRED / NEIGHBOR_SILENT)
            for (rIdx in 0 until activeRingCount) {
                val eff = effectiveScene.rings[rIdx]
                val ring = eff.ring
                val nSteps = ring.steps.coerceIn(1, 32)
                val stepDuration = samplesPerQuarter / (4.0 * ring.clockMultiplier.factor)

                // Initialize phase trigger on sample 0 if step 0 hasn't fired yet
                if (totalSamplesRendered == 0L) {
                    scheduleStepIfHit(
                        rIdx = rIdx,
                        stepIdx = 0,
                        eff = eff,
                        anySolo = anySolo,
                        stepDuration = stepDuration,
                        coincidenceWindowSamples = coincidenceWindowSamples,
                        state = state,
                        chordIndex = chordIndex,
                        activeFillStyle = activeFillStyle,
                        onTrigger = onTrigger
                    )
                }

                ringStepPhase[rIdx] += 1.0 / stepDuration
                if (ringStepPhase[rIdx] >= 1.0) {
                    ringStepPhase[rIdx] -= 1.0
                    val nextStep = (ringStepIndex[rIdx] + 1) % nSteps
                    ringStepIndex[rIdx] = nextStep
                    if (nextStep == 0) {
                        ringLoopCount[rIdx]++
                    }
                    scheduleStepIfHit(
                        rIdx = rIdx,
                        stepIdx = nextStep,
                        eff = eff,
                        anySolo = anySolo,
                        stepDuration = stepDuration,
                        coincidenceWindowSamples = coincidenceWindowSamples,
                        state = state,
                        chordIndex = chordIndex,
                        activeFillStyle = activeFillStyle,
                        onTrigger = onTrigger
                    )
                }

                normalizedRingPhases[rIdx] =
                    ((ringStepIndex[rIdx] + ringStepPhase[rIdx]) / nSteps).toFloat().coerceIn(0f, 1f)
            }

            // Fire any due scheduled triggers (swung hits, feel offsets, ratchets)
            for (p in pendingPool) {
                if (p.active && p.triggerSample <= totalSamplesRendered) {
                    p.active = false
                    val eff = effectiveScene.rings.getOrNull(p.ringId) ?: continue
                    fireVoice(
                        eff = eff,
                        effectiveRings = effectiveScene.rings,
                        stepIndex = p.stepIndex,
                        velocity = p.velocity,
                        isAccent = p.isAccent,
                        isRatchet = p.isRatchet,
                        state = state,
                        chordIndex = chordIndex,
                        onTrigger = onTrigger
                    )
                }
            }

            // Update ducking & ring-to-ring modulation envelopes (per sample)
            val duckAttack = 1f - exp(-1.0 / (sampleRate * 0.002)).toFloat()
            val duckRelease = 1f - exp(-1.0 / (sampleRate * 0.140)).toFloat()
            for (i in 0 until activeRingCount) {
                val coeff = if (duckTarget[i] < duckGain[i]) duckAttack else duckRelease
                duckGain[i] += coeff * (duckTarget[i] - duckGain[i])
                if (abs(duckGain[i] - duckTarget[i]) < 0.001f && duckTarget[i] < 1f) {
                    duckTarget[i] = 1.0f // Release back to 1.0 after 2ms attack dip
                }
                modEnv[i] *= modEnvDecayCoeff[i]
            }

            totalSamplesRendered++
        }

        // Compute per-ring effective gains, cutoffs, and timbres for this block
        for (i in 0 until activeRingCount) {
            val eff = effectiveScene.rings[i]
            val r = eff.ring
            val audibleBySolo = !anySolo || r.isSoloed
            ringEffectiveGains[i] = if (audibleBySolo) duckGain[i].coerceIn(0f, 1f) else 0f

            var cutoff = r.filterCutoff
            var timbre = r.timbre
            val modSrc = r.modSourceRingId
            if (modSrc != null && modSrc in 0 until activeRingCount && modSrc != i) {
                val m = modEnv[modSrc] * r.modDepth
                when (r.modTarget) {
                    ModTarget.FILTER -> cutoff = (cutoff + m).coerceIn(0f, 1f)
                    ModTarget.TIMBRE -> timbre = (timbre + m).coerceIn(0f, 1f)
                    ModTarget.PITCH -> Unit // Applied at next note-on
                }
            }
            ringEffectiveCutoffs[i] = cutoff
            ringEffectiveTimbres[i] = timbre
        }

        voicePool.render(
            outLeft = outLeft,
            outRight = outRight,
            numFrames = numFrames,
            ringGains = ringEffectiveGains,
            ringCutoffs = ringEffectiveCutoffs,
            ringTimbres = ringEffectiveTimbres
        )

        // Mix optional Pocket Mode earcon blips at -18 dB before limiter
        if (includeEarcons && earconBlipsRemaining > 0) {
            mixEarcon(outLeft, outRight, numFrames)
        }

        masterProcessor.process(
            left = outLeft,
            right = outRight,
            numFrames = numFrames,
            fxX = effectiveScene.fxX,
            fxY = effectiveScene.fxY,
            loudnessNormalization = includeLoudnessNorm,
            loudnessTargetLufs = settings.loudnessTargetLufs,
            earbudSafe = includeEarbudSafe
        )

        // Downsample 64-sample waveform window for center hub oscilloscope
        val step = (numFrames / TELEMETRY_WAVE_SIZE).coerceAtLeast(1)
        for (i in 0 until TELEMETRY_WAVE_SIZE) {
            val idx = (i * step).coerceIn(0, numFrames - 1)
            waveform64[i] = 0.5f * (outLeft[idx] + outRight[idx])
        }
    }

    private fun scheduleStepIfHit(
        rIdx: Int,
        stepIdx: Int,
        eff: EffectiveRingState,
        anySolo: Boolean,
        stepDuration: Double,
        coincidenceWindowSamples: Long,
        state: SequencerState,
        chordIndex: Int,
        activeFillStyle: FillStyle,
        onTrigger: ((AudioTriggerEvent) -> Unit)?
    ) {
        var ring = eff.ring
        if (eff.effectiveVolume <= 0.0001f || (anySolo && !ring.isSoloed)) return

        // Transient Fill overlay (§5)
        var stepProb = eff.stepHitProbabilities.getOrElse(stepIdx) { 0f }
        var effectiveRatchetChance = ring.ratchetChance
        var force4xRatchet = false
        if (activeFillStyle != FillStyle.NONE) {
            if (activeFillStyle == FillStyle.DROPOUT) {
                if (rIdx > 0) return
            } else if (ring.voiceType.isPercussive) {
                val barProg = ((currentBeatInBar + masterBeatPhase) / 4.0).toFloat().coerceIn(0f, 1f)
                when (activeFillStyle) {
                    FillStyle.RATCHET_ROLL -> {
                        effectiveRatchetChance = (ring.ratchetChance + (1f - ring.ratchetChance) * barProg).coerceIn(0f, 1f)
                        force4xRatchet = true
                    }
                    FillStyle.ROTATION_SWEEP -> {
                        val sweptR = (ring.rotation + currentBeatInBar) % ring.steps
                        ring = ring.copy(rotation = sweptR)
                        val pat = Bjorklund.patternForRing(ring)
                        stepProb = if (pat[stepIdx]) ring.probability else 0f
                    }
                    FillStyle.DENSITY_BUILD -> {
                        val boostedK = (ring.pulses + ((ring.steps - ring.pulses) * barProg).roundToInt()).coerceIn(0, ring.steps)
                        ring = ring.copy(pulses = boostedK)
                        val pat = Bjorklund.patternForRing(ring)
                        stepProb = if (pat[stepIdx]) ring.probability else 0f
                    }
                    else -> Unit
                }
            }
        }
        if (stepProb <= 0f) return

        // 1. Evaluate TrigCondition BEFORE probability (§5)
        val condPassed = when (ring.condition.type) {
            TrigConditionType.ALWAYS -> true
            TrigConditionType.CYCLE -> {
                val b = ring.condition.b.coerceIn(2, 8)
                val a = ring.condition.a.coerceIn(1, b)
                (ringLoopCount[rIdx] % b) == (a - 1)
            }
            TrigConditionType.NEIGHBOR_FIRED -> {
                if (rIdx == 0) true
                else (totalSamplesRendered - ringLastFiredSample[rIdx - 1]) <= coincidenceWindowSamples
            }
            TrigConditionType.NEIGHBOR_SILENT -> {
                if (rIdx == 0) true
                else (totalSamplesRendered - ringLastFiredSample[rIdx - 1]) > coincidenceWindowSamples
            }
        }

        if (!condPassed) {
            onTrigger?.invoke(
                AudioTriggerEvent(
                    ringId = ring.id,
                    stepIndex = stepIdx,
                    midiNote = -1,
                    velocity = 0f,
                    isAccent = false,
                    isRatchet = false,
                    timestampSample = totalSamplesRendered,
                    isSuppressed = true
                )
            )
            return
        }

        // 2. Probability check
        val prng = ringPrng[rIdx]
        if (stepProb < 1.0f && prng.nextFloat() >= stepProb) return

        // 3. Accent sub-ring check
        val basePat = Bjorklund.patternForRing(ring)
        val accentMask = Bjorklund.accentMaskForPattern(basePat, ring.accentPulses, ring.accentRotation)
        val isAccent = accentMask.getOrElse(stepIdx) { false }
        var velocity = if (isAccent) 1.0f else if (ring.accentPulses > 0) 0.62f else 0.85f

        // 4. Swing delay + GrooveFeel + MicroDrift (clamped within +-0.45 * stepDuration)
        var delaySamples = 0.0
        if (stepIdx % 2 == 1) {
            delaySamples += when (ring.swingTemplate) {
                SwingTemplate.LINEAR -> ring.swing.coerceIn(0f, 0.75f) * 0.5 * stepDuration
                SwingTemplate.MPC_54 -> (2.0 * 0.54 - 1.0) * stepDuration
                SwingTemplate.MPC_58 -> (2.0 * 0.58 - 1.0) * stepDuration
                SwingTemplate.MPC_62 -> (2.0 * 0.62 - 1.0) * stepDuration
                SwingTemplate.MPC_66 -> (2.0 * 0.66 - 1.0) * stepDuration
                SwingTemplate.TRIPLET_SHUFFLE -> stepDuration / 3.0
            }
        }

        val msToSamples = sampleRate / 1000.0
        when (ring.feel) {
            GrooveFeel.NONE -> Unit
            GrooveFeel.TIGHT -> {
                velocity = (velocity * (1f + prng.nextTriangular() * 0.02f)).coerceIn(0.1f, 1f)
            }
            GrooveFeel.LOOSE -> {
                val jitterMs = if (ring.microDriftMs > 0f) ring.microDriftMs else 4.0f
                delaySamples += prng.nextTriangular() * jitterMs * msToSamples
                velocity = (velocity * (1f + prng.nextTriangular() * 0.08f)).coerceIn(0.1f, 1f)
            }
            GrooveFeel.LAZY_BACKBEAT -> {
                if (currentBeatInBar == 1 || currentBeatInBar == 3) {
                    delaySamples += 6.0 * msToSamples
                    velocity = (velocity * 1.10f).coerceIn(0.1f, 1f)
                }
            }
            GrooveFeel.PUSHED -> {
                if (masterBeatPhase >= 0.4 && masterBeatPhase <= 0.6) {
                    delaySamples -= 3.0 * msToSamples
                }
            }
        }
        if (ring.microDriftMs > 0f && ring.feel != GrooveFeel.LOOSE) {
            delaySamples += prng.nextTriangular() * ring.microDriftMs * msToSamples
        }

        val maxOffset = stepDuration * 0.45
        val clampedDelay = delaySamples.coerceIn(-maxOffset, maxOffset).roundToInt().coerceAtLeast(0)
        val primarySample = totalSamplesRendered + clampedDelay

        if (clampedDelay == 0) {
            fireVoice(eff, state.scenes[state.activeSceneIndex].rings.map {
                EffectiveRingState(it, FloatArray(0), if (it.isMuted) 0f else it.volume, it.isLocked)
            }, stepIdx, velocity, isAccent, isRatchet = false, state = state, chordIndex = chordIndex, onTrigger = onTrigger)
        } else {
            enqueueTrigger(primarySample, rIdx, stepIdx, velocity, isAccent, isRatchet = false)
        }

        // 5. Ratchets / Flams
        if (effectiveRatchetChance > 0f && prng.nextFloat() < effectiveRatchetChance) {
            val subCount = if (force4xRatchet || prng.nextFloat() >= 0.5f) 4 else 2
            val subSpacing = (stepDuration / subCount).roundToInt().coerceAtLeast(64)
            val ratchetVels = floatArrayOf(1.0f, 0.7f, 0.5f, 0.35f)
            for (sub in 1 until subCount) {
                enqueueTrigger(
                    triggerSample = primarySample + sub * subSpacing,
                    ringId = rIdx,
                    stepIndex = stepIdx,
                    velocity = (velocity * ratchetVels[sub]).coerceIn(0.1f, 1f),
                    isAccent = false,
                    isRatchet = true
                )
            }
        }
    }

    private fun enqueueTrigger(
        triggerSample: Long,
        ringId: Int,
        stepIndex: Int,
        velocity: Float,
        isAccent: Boolean,
        isRatchet: Boolean
    ) {
        for (p in pendingPool) {
            if (!p.active) {
                p.active = true
                p.triggerSample = triggerSample
                p.ringId = ringId
                p.stepIndex = stepIndex
                p.velocity = velocity
                p.isAccent = isAccent
                p.isRatchet = isRatchet
                return
            }
        }
    }

    private fun fireVoice(
        eff: EffectiveRingState,
        effectiveRings: List<EffectiveRingState>,
        stepIndex: Int,
        velocity: Float,
        isAccent: Boolean,
        isRatchet: Boolean,
        state: SequencerState,
        chordIndex: Int,
        onTrigger: ((AudioTriggerEvent) -> Unit)?
    ) {
        val ring = eff.ring
        val rIdx = ring.id.coerceIn(0, MAX_RINGS - 1)
        ringLastFiredSample[rIdx] = totalSamplesRendered

        var midiNote = -1
        var freqHz = 220f
        if (!ring.voiceType.isPercussive) {
            val degree = ScaleQuantizer.degreeForStep(
                ring = ring,
                stepIndex = stepIndex,
                hitOrdinal = ringHitOrdinal[rIdx]++,
                chordIndex = chordIndex,
                chordProgressionEnabled = state.chordProgressionEnabled,
                scale = state.scale,
                prng = ringPrng[rIdx],
                lastWalkDegree = ringLastWalkDegree[rIdx]
            )
            ringLastWalkDegree[rIdx] = degree
            freqHz = ScaleQuantizer.frequencyHz(state.rootNoteMidi, ring.baseOctave, state.scale, state.tuning, degree)

            // Ring-to-ring PITCH modulation applied at note-on (±200 cents * modDepth)
            val modSrc = ring.modSourceRingId
            if (modSrc != null && modSrc in 0 until MAX_RINGS && modSrc != rIdx && ring.modTarget == ModTarget.PITCH) {
                val centsShift = 200.0 * modEnv[modSrc] * ring.modDepth
                freqHz = (freqHz * Math.pow(2.0, centsShift / 1200.0)).toFloat()
            }
            midiNote = ScaleQuantizer.midiNoteAndPitchBend(freqHz).first
        }

        // Trigger sidechain ducking on any ring that names rIdx as duckSourceRingId
        for (other in effectiveRings) {
            val targetRing = other.ring
            if (targetRing.duckSourceRingId == rIdx && targetRing.duckAmount > 0f) {
                val tIdx = targetRing.id.coerceIn(0, MAX_RINGS - 1)
                if (tIdx != rIdx) {
                    duckTarget[tIdx] = (1f - targetRing.duckAmount).coerceIn(0.05f, 1f)
                }
            }
        }

        // Trigger ring-to-ring modulation envelope on this source ring
        modEnv[rIdx] = 1.0f
        modEnvDecayCoeff[rIdx] = exp(-1.0 / (sampleRate * (ring.modDecayMs.coerceIn(30f, 400f) / 1000.0))).toFloat()

        // Subtle auto-pan spread across rings + user pan
        val autoSpread = ((rIdx - 1.5f) * 0.08f)
        val effPan = (ring.pan + autoSpread).coerceIn(-1f, 1f)

        voicePool.trigger(
            ringId = rIdx,
            voiceType = ring.voiceType,
            freqHz = freqHz,
            velocity = velocity,
            isAccent = isAccent,
            timbre = ring.timbre,
            pan = effPan,
            filterCutoff = ring.filterCutoff,
            volume = eff.effectiveVolume
        )

        onTrigger?.invoke(
            AudioTriggerEvent(
                ringId = rIdx,
                stepIndex = stepIndex,
                midiNote = midiNote,
                velocity = velocity,
                isAccent = isAccent,
                isRatchet = isRatchet,
                timestampSample = totalSamplesRendered,
                isSuppressed = false
            )
        )
    }

    private fun mixEarcon(outL: FloatArray, outR: FloatArray, numFrames: Int) {
        val blipGain = 0.125f // ~ -18 dB
        val blipLen = (sampleRate * 0.045f).toInt()
        val gapLen = (sampleRate * 0.065f).toInt()
        for (i in 0 until numFrames) {
            if (earconBlipsRemaining <= 0) break
            if (earconGapSamples > 0) {
                earconGapSamples--
                if (earconGapSamples == 0) {
                    earconSamplesLeft = blipLen
                    earconPhase = 0.0
                }
                continue
            }
            if (earconSamplesLeft > 0) {
                val env = (earconSamplesLeft.toFloat() / blipLen)
                earconPhase += earconFreqHz / sampleRate
                if (earconPhase >= 1.0) earconPhase -= 1.0
                val s = sin(earconPhase * 2.0 * Math.PI).toFloat() * env * blipGain
                outL[i] += s
                outR[i] += s
                earconSamplesLeft--
                if (earconSamplesLeft == 0) {
                    earconBlipsRemaining--
                    if (earconBlipsRemaining > 0) {
                        earconGapSamples = gapLen
                    }
                }
            }
        }
    }
}
