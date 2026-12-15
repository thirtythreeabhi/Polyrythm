package com.polyrythm.engine

import kotlin.math.roundToInt
import kotlin.random.Random

enum class MutateMode { RHYTHM, PITCH, FULL }

/**
 * Smart Mutate (unseeded), bar-boundary Drift (seeded), Ring Link / Ratio Lock,
 * and 20-snapshot Undo/Redo ring buffer (§5, §6).
 */
object SmartMutator {

    fun mutate(
        scene: SceneState,
        ringCount: Int,
        mode: MutateMode,
        random: Random = Random.Default
    ): SceneState {
        val updatedRings = scene.rings.mapIndexed { idx, ring ->
            if (idx >= ringCount || ring.isLocked) {
                ring
            } else {
                var r = ring
                if (mode == MutateMode.RHYTHM || mode == MutateMode.FULL) {
                    val deltaK = random.nextInt(-2, 3)
                    val newK = (r.pulses + deltaK).coerceIn(1.coerceAtMost(r.steps), r.steps)
                    val deltaR = random.nextInt(-2, 3)
                    val newR = ((r.rotation + deltaR) % r.steps + r.steps) % r.steps
                    val newRatchet = (r.ratchetChance + (random.nextFloat() - 0.45f) * 0.15f).coerceIn(0f, 0.6f)
                    val newSwing = (r.swing + (random.nextFloat() - 0.5f) * 0.12f).coerceIn(0f, 0.55f)
                    r = r.copy(
                        pulses = newK,
                        rotation = newR,
                        ratchetChance = newRatchet,
                        swing = newSwing
                    )
                }
                if ((mode == MutateMode.PITCH || mode == MutateMode.FULL) && !r.voiceType.isPercussive) {
                    val modes = MelodicMode.entries
                    val newMode = modes[random.nextInt(modes.size)]
                    val newOctave = (r.baseOctave + random.nextInt(-1, 2)).coerceIn(2, 5)
                    r = r.copy(melodicMode = newMode, baseOctave = newOctave)
                }
                r
            }
        }
        return scene.copy(rings = updatedRings)
    }

    /**
     * Bar-boundary Pattern Drift (§5): with probability [drift], one unlocked ring gets a small
     * bounded perturbation using the seeded [prng].
     */
    fun applyBarDrift(
        scene: SceneState,
        ringCount: Int,
        drift: Float,
        prng: Xorshift32
    ): SceneState {
        if (drift <= 0f || prng.nextFloat() >= drift) return scene
        val unlockedIndices = scene.rings
            .take(ringCount)
            .mapIndexedNotNull { idx, r -> if (!r.isLocked) idx else null }
        if (unlockedIndices.isEmpty()) return scene

        val targetIdx = unlockedIndices[(prng.nextInt().ushr(1)) % unlockedIndices.size]
        val target = scene.rings[targetIdx]

        val mutated = if (prng.nextFloat() < 0.5f) {
            val dk = if (prng.nextFloat() < 0.5f) 1 else -1
            val newK = (target.pulses + dk).coerceIn(0, target.steps)
            target.copy(pulses = newK)
        } else {
            val dr = if (prng.nextFloat() < 0.5f) 1 else -1
            val newR = ((target.rotation + dr) % target.steps + target.steps) % target.steps
            target.copy(rotation = newR)
        }

        val newRings = scene.rings.toMutableList()
        newRings[targetIdx] = mutated
        return scene.copy(rings = newRings)
    }

    /**
     * Applies Ring Link / Ratio Lock (§5): changing a leader's N updates all followers in the
     * same linkGroup without accumulating rounding drift. Editing a follower's N updates its ratio.
     */
    fun updateStepsWithLink(
        rings: List<RingState>,
        editedRingId: Int,
        newSteps: Int
    ): List<RingState> {
        val clampedN = newSteps.coerceIn(1, 32)
        val edited = rings.firstOrNull { it.id == editedRingId } ?: return rings
        val group = edited.linkGroup
        if (group == null) {
            return rings.map { r ->
                if (r.id == editedRingId) {
                    r.copy(
                        steps = clampedN,
                        pulses = r.pulses.coerceIn(0, clampedN),
                        rotation = r.rotation.coerceIn(0, clampedN - 1)
                    )
                } else r
            }
        }

        val leader = rings.filter { it.linkGroup == group }.minByOrNull { it.id } ?: return rings
        if (leader.id == editedRingId) {
            // Leader edited -> update leader and recompute all followers from stored ratios
            return rings.map { r ->
                when {
                    r.id == leader.id -> r.copy(
                        steps = clampedN,
                        pulses = r.pulses.coerceIn(0, clampedN),
                        rotation = r.rotation.coerceIn(0, clampedN - 1)
                    )
                    r.linkGroup == group -> {
                        val followerN = ((clampedN.toFloat() * r.linkRatioNum) / r.linkRatioDen.coerceAtLeast(1))
                            .roundToInt().coerceIn(1, 32)
                        val oldN = r.steps.coerceAtLeast(1)
                        val scaledK = ((r.pulses.toFloat() / oldN) * followerN).roundToInt().coerceIn(0, followerN)
                        r.copy(
                            steps = followerN,
                            pulses = scaledK,
                            rotation = r.rotation.coerceIn(0, followerN - 1)
                        )
                    }
                    else -> r
                }
            }
        } else {
            // Follower edited -> update its stored ratio relative to leader
            val g = gcd(clampedN, leader.steps.coerceAtLeast(1))
            return rings.map { r ->
                if (r.id == editedRingId) {
                    r.copy(
                        steps = clampedN,
                        pulses = r.pulses.coerceIn(0, clampedN),
                        rotation = r.rotation.coerceIn(0, clampedN - 1),
                        linkRatioNum = clampedN / g,
                        linkRatioDen = leader.steps.coerceAtLeast(1) / g
                    )
                } else r
            }
        }
    }

    private fun gcd(a: Int, b: Int): Int {
        var x = kotlin.math.abs(a)
        var y = kotlin.math.abs(b)
        while (y != 0) {
            val t = x % y
            x = y
            y = t
        }
        return x.coerceAtLeast(1)
    }
}

/**
 * In-memory 20-snapshot Undo/Redo stack (§6) supporting visual scrub.
 */
class UndoHistoryStack(private val maxCapacity: Int = 20) {
    private val snapshots = ArrayList<SequencerState>(maxCapacity)
    private var cursor: Int = -1

    val count: Int get() = snapshots.size
    val currentCursor: Int get() = cursor
    val canUndo: Boolean get() = cursor > 0
    val canRedo: Boolean get() = cursor in 0 until (snapshots.size - 1)

    fun reset(initial: SequencerState) {
        snapshots.clear()
        snapshots.add(initial)
        cursor = 0
    }

    fun push(state: SequencerState) {
        if (cursor < snapshots.size - 1) {
            snapshots.subList(cursor + 1, snapshots.size).clear()
        }
        if (snapshots.size >= maxCapacity) {
            snapshots.removeAt(0)
            cursor--
        }
        snapshots.add(state)
        cursor = snapshots.lastIndex
    }

    fun undo(): SequencerState? {
        if (!canUndo) return null
        cursor--
        return snapshots[cursor]
    }

    fun redo(): SequencerState? {
        if (!canRedo) return null
        cursor++
        return snapshots[cursor]
    }

    fun peekAt(index: Int): SequencerState? = snapshots.getOrNull(index)

    fun commitAt(index: Int): SequencerState? {
        if (index !in snapshots.indices) return null
        cursor = index
        return snapshots[cursor]
    }
}
