package com.polyrythm.engine

import kotlin.math.roundToInt

/**
 * Resolved ring state after applying scene morphing (t in 0..1) and mute-to-volume fading (§5).
 */
data class EffectiveRingState(
    val ring: RingState,
    val stepHitProbabilities: FloatArray,
    val effectiveVolume: Float,
    val isLockedInMorph: Boolean
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EffectiveRingState) return false
        return ring == other.ring &&
            stepHitProbabilities.contentEquals(other.stepHitProbabilities) &&
            effectiveVolume == other.effectiveVolume &&
            isLockedInMorph == other.isLockedInMorph
    }

    override fun hashCode(): Int {
        var result = ring.hashCode()
        result = 31 * result + stepHitProbabilities.contentHashCode()
        result = 31 * result + effectiveVolume.hashCode()
        result = 31 * result + isLockedInMorph.hashCode()
        return result
    }
}

data class EffectiveSceneState(
    val id: Char,
    val name: String,
    val bpm: Float?,
    val fillStyle: FillStyle,
    val seed: Int,
    val fxX: Float,
    val fxY: Float,
    val rings: List<EffectiveRingState>
)

/**
 * Real-time Scene Morphing (§5) with complete classification of every RingState & SceneState field.
 */
object SceneMorph {

    val continuousRingFields = setOf(
        "probability", "ratchetChance", "swing", "microDriftMs",
        "filterCutoff", "volume", "pan", "duckAmount", "timbre",
        "modDepth", "modDecayMs"
    )

    val discreteSnapRingFields = setOf(
        "steps", "voiceType", "patternSource", "condition",
        "duckSourceRingId", "modSourceRingId", "modTarget", "feel",
        "swingTemplate", "clockMultiplier", "melodicMode", "baseOctave",
        "accentPulses", "accentRotation", "linkGroup",
        "linkRatioNum", "linkRatioDen", "isSoloed"
    )

    val hitMaskBlendedRingFields = setOf(
        "pulses", "rotation", "manualMask"
    )

    val specialRuleRingFields = setOf(
        "isMuted", "isLocked"
    )

    val unmorphedRingFields = setOf("id")

    val continuousSceneFields = setOf("bpm", "fxX", "fxY")
    val unmorphedSceneFields = setOf("id", "name", "seed", "fillStyle", "rings")

    fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t.coerceIn(0f, 1f)

    fun resolveScene(
        sceneA: SceneState,
        sceneB: SceneState?,
        morphAmount: Float,
        globalBpm: Float
    ): EffectiveSceneState {
        val t = if (sceneB == null) 0f else morphAmount.coerceIn(0f, 1f)
        if (sceneB == null || t <= 0.0001f) {
            return EffectiveSceneState(
                id = sceneA.id,
                name = sceneA.name,
                bpm = sceneA.bpm,
                fillStyle = sceneA.fillStyle,
                seed = sceneA.seed,
                fxX = sceneA.fxX,
                fxY = sceneA.fxY,
                rings = sceneA.rings.map { r ->
                    val pat = Bjorklund.patternForRing(r)
                    EffectiveRingState(
                        ring = r,
                        stepHitProbabilities = FloatArray(r.steps.coerceIn(1, 32)) { idx ->
                            if (pat[idx]) r.probability else 0f
                        },
                        effectiveVolume = if (r.isMuted) 0f else r.volume,
                        isLockedInMorph = r.isLocked
                    )
                }
            )
        }

        val effectiveBpm = when {
            sceneA.bpm == null && sceneB.bpm == null -> null
            else -> lerp(sceneA.bpm ?: globalBpm, sceneB.bpm ?: globalBpm, t)
        }

        val count = minOf(sceneA.rings.size, sceneB.rings.size)
        val rings = List(count) { i ->
            morphRing(sceneA.rings[i], sceneB.rings[i], t)
        }

        return EffectiveSceneState(
            id = sceneA.id,
            name = sceneA.name,
            bpm = effectiveBpm,
            fillStyle = sceneA.fillStyle,
            seed = sceneA.seed,
            fxX = lerp(sceneA.fxX, sceneB.fxX, t),
            fxY = lerp(sceneA.fxY, sceneB.fxY, t),
            rings = rings
        )
    }

    fun morphRing(a: RingState, b: RingState, rawT: Float): EffectiveRingState {
        val t = rawT.coerceIn(0f, 1f)
        val pickB = t >= 0.5f
        val snap = if (pickB) b else a

        val stepsOut = snap.steps.coerceIn(1, 32)
        val patA = Bjorklund.patternForRing(a)
        val patB = Bjorklund.patternForRing(b)

        // Match steps by normalized position j / N when N_A != N_B (§5)
        val stepProbs = FloatArray(stepsOut) { j ->
            val norm = j.toFloat() / stepsOut.toFloat()
            val idxA = ((norm * patA.size).roundToInt()).coerceIn(0, patA.size - 1)
            val idxB = ((norm * patB.size).roundToInt()).coerceIn(0, patB.size - 1)
            val hA = if (patA[idxA]) 1f else 0f
            val hB = if (patB[idxB]) 1f else 0f
            lerp(hA * a.probability, hB * b.probability, t).coerceIn(0f, 1f)
        }

        val volA = if (a.isMuted) 0f else a.volume
        val volB = if (b.isMuted) 0f else b.volume
        val effectiveVol = lerp(volA, volB, t)

        val morphedRing = RingState(
            id = a.id,
            steps = stepsOut,
            pulses = snap.pulses,
            rotation = snap.rotation,
            accentPulses = snap.accentPulses,
            accentRotation = snap.accentRotation,
            patternSource = snap.patternSource,
            manualMask = snap.manualMask,
            condition = snap.condition,
            duckSourceRingId = snap.duckSourceRingId,
            duckAmount = lerp(a.duckAmount, b.duckAmount, t),
            timbre = lerp(a.timbre, b.timbre, t),
            swingTemplate = snap.swingTemplate,
            feel = snap.feel,
            modSourceRingId = snap.modSourceRingId,
            modTarget = snap.modTarget,
            modDepth = lerp(a.modDepth, b.modDepth, t),
            modDecayMs = lerp(a.modDecayMs, b.modDecayMs, t),
            linkGroup = snap.linkGroup,
            linkRatioNum = snap.linkRatioNum,
            linkRatioDen = snap.linkRatioDen,
            clockMultiplier = snap.clockMultiplier,
            probability = lerp(a.probability, b.probability, t),
            ratchetChance = lerp(a.ratchetChance, b.ratchetChance, t),
            swing = lerp(a.swing, b.swing, t),
            microDriftMs = lerp(a.microDriftMs, b.microDriftMs, t),
            isMuted = effectiveVol <= 0.0001f,
            isSoloed = snap.isSoloed,
            isLocked = a.isLocked || b.isLocked,
            voiceType = snap.voiceType,
            melodicMode = snap.melodicMode,
            baseOctave = snap.baseOctave,
            filterCutoff = lerp(a.filterCutoff, b.filterCutoff, t),
            pan = lerp(a.pan, b.pan, t),
            volume = lerp(a.volume, b.volume, t)
        )

        return EffectiveRingState(
            ring = morphedRing,
            stepHitProbabilities = stepProbs,
            effectiveVolume = effectiveVol,
            isLockedInMorph = a.isLocked || b.isLocked
        )
    }
}
