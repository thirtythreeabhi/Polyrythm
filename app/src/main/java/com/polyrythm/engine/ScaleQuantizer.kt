package com.polyrythm.engine

import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Scale definitions, microtuning cent offsets, chord progressions, and MelodicMode mapping (§5, §6).
 */
object ScaleQuantizer {

    // Semitone intervals for 12-EDO reference; cent offsets are derived from TuningSystem.
    private val scaleSemitones: Map<ScaleType, IntArray> = mapOf(
        ScaleType.DORIAN to intArrayOf(0, 2, 3, 5, 7, 9, 10),
        ScaleType.MINOR_9TH to intArrayOf(0, 2, 3, 7, 10),
        ScaleType.PENTATONIC_MINOR to intArrayOf(0, 3, 5, 7, 10),
        ScaleType.HIRAJOSHI to intArrayOf(0, 2, 3, 7, 8),
        ScaleType.LYDIAN to intArrayOf(0, 2, 4, 6, 7, 9, 11),
        ScaleType.PHRYGIAN_DOMINANT to intArrayOf(0, 1, 4, 5, 7, 8, 10),
        ScaleType.WHOLE_TONE to intArrayOf(0, 2, 4, 6, 8, 10)
    )

    // 5-limit just intonation cent offsets for each chromatic semitone 0..11
    private val just5LimitCents = doubleArrayOf(
        0.0,     // 1/1
        111.73,  // 16/15
        203.91,  // 9/8
        315.64,  // 6/5
        386.31,  // 5/4
        498.04,  // 4/3
        590.22,  // 45/32
        701.96,  // 3/2
        813.69,  // 8/5
        884.36,  // 5/3
        996.09,  // 9/5
        1088.27  // 15/8
    )

    // 4-chord progression root degree offsets within the scale: i - VI - III - VII (0-based scale degrees)
    private val chordRootDegrees = intArrayOf(0, 5, 2, 6)

    // Chord tone offsets above chord root (1, 3, 5, 7, 9 in scale degrees -> 0, 2, 4, 6, 8)
    private val chordToneDegreeOffsets = intArrayOf(0, 2, 4, 6, 8)

    fun scaleDegreesCount(scale: ScaleType): Int = scaleSemitones.getValue(scale).size

    /**
     * Returns the cent offset from [rootNoteMidi] (at octave 0 relative to baseOctave) for a given
     * [scale], [tuning], and scale [degreeIndex] (can span multiple octaves).
     */
    fun centOffsetForDegree(
        scale: ScaleType,
        tuning: TuningSystem,
        degreeIndex: Int
    ): Double {
        val intervals = scaleSemitones.getValue(scale)
        val count = intervals.size
        val oct = Math.floorDiv(degreeIndex, count)
        val deg = Math.floorMod(degreeIndex, count)
        val semitone = intervals[deg]

        val baseCents = when (tuning) {
            TuningSystem.EDO_12 -> semitone * 100.0
            TuningSystem.JUST_5_LIMIT -> just5LimitCents[semitone]
            TuningSystem.EDO_19 -> {
                // Quantize 12-EDO semitone to nearest 19-EDO step (1 step = 1200/19 ≈ 63.1579 cents)
                val step19 = ((semitone / 12.0) * 19.0).roundToInt()
                step19 * (1200.0 / 19.0)
            }
        }
        return oct * 1200.0 + baseCents
    }

    /**
     * Computes frequency in Hz for a root MIDI note, base octave, scale, tuning, and degree index.
     */
    fun frequencyHz(
        rootNoteMidi: Int,
        baseOctave: Int,
        scale: ScaleType,
        tuning: TuningSystem,
        degreeIndex: Int
    ): Float {
        // rootNoteMidi is typically 60 (C4); shift by (baseOctave - 4) octaves
        val shiftedRootMidi = rootNoteMidi + (baseOctave - 4) * 12
        val cents = centOffsetForDegree(scale, tuning, degreeIndex)
        val midiFloat = shiftedRootMidi + (cents / 100.0)
        return (440.0 * 2.0.pow((midiFloat - 69.0) / 12.0)).toFloat()
    }

    /**
     * Maps a frequency in Hz to nearest integer MIDI note + 14-bit pitch bend (±2 semitones, center 8192)
     * for SMF .mid export (§6).
     */
    fun midiNoteAndPitchBend(freqHz: Float): Pair<Int, Int> {
        val midiExact = 69.0 + 12.0 * kotlin.math.log2(freqHz.toDouble() / 440.0)
        val note = midiExact.roundToInt().coerceIn(0, 127)
        val semitoneDiff = (midiExact - note).coerceIn(-2.0, 2.0)
        val bend = (8192.0 + (semitoneDiff / 2.0) * 8191.0).roundToInt().coerceIn(0, 16383)
        return note to bend
    }

    /**
     * Selects a scale degree for a hit on a melodic ring using [MelodicMode] and optional 4-chord quantization.
     */
    fun degreeForStep(
        ring: RingState,
        stepIndex: Int,
        hitOrdinal: Int,
        chordIndex: Int,
        chordProgressionEnabled: Boolean,
        scale: ScaleType,
        prng: Xorshift32?,
        lastWalkDegree: Int
    ): Int {
        val scaleLen = scaleDegreesCount(scale)
        val rawDegree = when (ring.melodicMode) {
            MelodicMode.ASCENDING -> hitOrdinal % (scaleLen * 2)
            MelodicMode.PENDULUM -> {
                val span = (scaleLen * 2 - 2).coerceAtLeast(1)
                val pos = hitOrdinal % (span * 2)
                if (pos < span) pos else (span * 2 - pos)
            }
            MelodicMode.CONTOUR -> {
                // Euclidean contour: map normalized step position onto a 1.5-octave arch
                val norm = stepIndex.toFloat() / ring.steps.coerceAtLeast(1)
                val arch = kotlin.math.sin(norm * Math.PI).toFloat()
                (arch * scaleLen).roundToInt()
            }
            MelodicMode.RANDOM_WALK -> {
                val delta = if (prng != null) {
                    val r = prng.nextFloat()
                    when {
                        r < 0.35f -> -1
                        r < 0.70f -> 1
                        else -> 0
                    }
                } else 0
                (lastWalkDegree + delta).coerceIn(0, scaleLen * 2 - 1)
            }
        }

        if (!chordProgressionEnabled) return rawDegree

        // Quantize to nearest chord tone (1, 3, 5, 7, 9) of the active chord
        val chordRoot = chordRootDegrees[chordIndex.mod(4)] % scaleLen
        val candidates = chordToneDegreeOffsets.map { chordRoot + it }
        return candidates.minByOrNull { kotlin.math.abs(it - rawDegree) } ?: rawDegree
    }
}
