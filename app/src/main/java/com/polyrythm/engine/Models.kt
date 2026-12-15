package com.polyrythm.engine

import kotlinx.serialization.Serializable

@Serializable
enum class ClockMultiplier(val factor: Float, val label: String) {
    HALF(0.5f, "÷2"),
    NORMAL(1.0f, "1x"),
    DOTTED(1.5f, "1.5x"),
    DOUBLE(2.0f, "2x"),
    TRIPLET(3.0f, "3x")
}

@Serializable
enum class VoiceType(val isPercussive: Boolean, val displayName: String) {
    KICK(true, "Kick"),
    RIM(true, "Rim"),
    FM_PERC(true, "FM Perc"),
    NOISE_HAT(true, "Noise Hat"),
    CLAP(true, "Clap"),
    TOM(true, "Tom"),
    SHAKER(true, "Shaker"),
    WOODBLOCK(true, "Woodblock"),
    PLUCK_STRING(false, "Pluck String"),
    ELECTRIC_KEYS(false, "Electric Keys"),
    MARIMBA(false, "Marimba"),
    FM_BELL(false, "FM Bell"),
    AMBIENT_PAD(false, "Ambient Pad"),
    SUB_BASS(false, "Sub Bass"),
    KALIMBA(false, "Kalimba"),
    GLASS_HARP(false, "Glass Harp"),
    SYNTH_BRASS(false, "Synth Brass")
}

@Serializable
enum class MelodicMode(val displayName: String) {
    ASCENDING("Ascending"),
    PENDULUM("Pendulum"),
    CONTOUR("Contour"),
    RANDOM_WALK("Random Walk")
}

@Serializable
enum class PatternSource { EUCLIDEAN, GOLDEN, MANUAL }

@Serializable
enum class TuningSystem(val displayName: String) {
    EDO_12("12-EDO"),
    JUST_5_LIMIT("Just 5-Limit"),
    EDO_19("19-EDO")
}

@Serializable
enum class TrigConditionType { ALWAYS, CYCLE, NEIGHBOR_FIRED, NEIGHBOR_SILENT }

@Serializable
data class TrigCondition(
    val type: TrigConditionType = TrigConditionType.ALWAYS,
    val a: Int = 1,                      // CYCLE: fire on loop a ...
    val b: Int = 1                       // ... of every b (2..8)
)

@Serializable
enum class SwingTemplate(val displayName: String) {
    LINEAR("Linear"),
    MPC_54("MPC 54%"),
    MPC_58("MPC 58%"),
    MPC_62("MPC 62%"),
    MPC_66("MPC 66%"),
    TRIPLET_SHUFFLE("Triplet")
}

@Serializable
enum class GrooveFeel(val displayName: String) {
    NONE("None"),
    TIGHT("Tight"),
    LOOSE("Loose"),
    LAZY_BACKBEAT("Lazy Backbeat"),
    PUSHED("Pushed")
}

@Serializable
enum class ModTarget { FILTER, PITCH, TIMBRE }

@Serializable
enum class FillStyle(val displayName: String) {
    NONE("None"),
    RATCHET_ROLL("Ratchet Roll"),
    ROTATION_SWEEP("Rotation Sweep"),
    DENSITY_BUILD("Density Build"),
    DROPOUT("Dropout")
}

@Serializable
enum class PocketCueMode { OFF, EARCON, SPEECH }

@Serializable
enum class HapticIntensity { OFF, LOW, FULL }

@Serializable
enum class VisualTheme {
    DRAFTING_TABLE, RISOGRAPH
}

@Serializable
enum class ColorMode {
    SYSTEM, LIGHT, DARK
}

@Serializable
enum class ScaleType(val displayName: String) {
    DORIAN("Dorian"),
    MINOR_9TH("Minor 9th"),
    PENTATONIC_MINOR("Pentatonic Minor"),
    HIRAJOSHI("Hirajoshi"),
    LYDIAN("Lydian"),
    PHRYGIAN_DOMINANT("Phrygian Dominant"),
    WHOLE_TONE("Whole Tone")
}

@Serializable
data class RingState(
    val id: Int,
    val steps: Int = 16,                 // N (1..32)
    val pulses: Int = 4,                 // K (0..N)
    val rotation: Int = 0,               // R (0..N-1)
    val accentPulses: Int = 0,           // Secondary Euclidean accent layer (0..K)
    val accentRotation: Int = 0,
    val patternSource: PatternSource = PatternSource.EUCLIDEAN,
    val manualMask: Int = 0,             // bit j = step j (used when MANUAL)
    val condition: TrigCondition = TrigCondition(),
    val duckSourceRingId: Int? = null,   // sidechain source ring
    val duckAmount: Float = 0.0f,        // 0.0..1.0
    val timbre: Float = 0.5f,            // 0.0..1.0 per-voice macro
    val swingTemplate: SwingTemplate = SwingTemplate.LINEAR,
    val feel: GrooveFeel = GrooveFeel.NONE,
    val modSourceRingId: Int? = null,    // ring-to-ring modulation source
    val modTarget: ModTarget = ModTarget.FILTER,
    val modDepth: Float = 0.0f,          // -1.0..1.0
    val modDecayMs: Float = 120f,        // 30..400
    val linkGroup: Int? = null,          // ratio-lock group id
    val linkRatioNum: Int = 1,           // follower N = round(leaderN * num / den)
    val linkRatioDen: Int = 1,
    val clockMultiplier: ClockMultiplier = ClockMultiplier.NORMAL,
    val probability: Float = 1.0f,       // 0.0..1.0
    val ratchetChance: Float = 0.0f,     // 0.0..1.0
    val swing: Float = 0.0f,             // 0.0..0.75
    val microDriftMs: Float = 0.0f,      // 0.0..8.0 ms
    val isMuted: Boolean = false,
    val isSoloed: Boolean = false,
    val isLocked: Boolean = false,
    val voiceType: VoiceType = VoiceType.PLUCK_STRING,
    val melodicMode: MelodicMode = MelodicMode.CONTOUR,
    val baseOctave: Int = 3,             // 2..5
    val filterCutoff: Float = 0.8f,      // 0.0..1.0
    val pan: Float = 0.0f,               // -1.0..1.0
    val volume: Float = 0.8f             // 0.0..1.0
)

@Serializable
data class SceneState(
    val id: Char,                        // 'A', 'B', 'C', 'D'
    val name: String = id.toString(),    // shown in notification / cues
    val bpm: Float? = null,              // null = use global bpm
    val fillStyle: FillStyle = FillStyle.NONE,
    val seed: Int,                       // PRNG seed; random at scene creation, copied on duplicate
    val rings: List<RingState>,
    val fxX: Float = 0.5f,               // 0.0..1.0 (0.5 = filter bypass)
    val fxY: Float = 0.2f                // 0.0..1.0 (delay/reverb wet)
)

@Serializable
data class SequencerState(
    val schemaVersion: Int = 1,          // bump on any persisted-shape change
    val ringCount: Int = 4,              // 3..6 visible rings (global across scenes)
    val isPlaying: Boolean = false,
    val bpm: Float = 112f,
    val activeSceneIndex: Int = 0,
    val morphTargetSceneIndex: Int? = null,
    val morphAmount: Float = 0.0f,       // 0.0..1.0
    val scenes: List<SceneState>,
    val selectedRingId: Int = 0,
    val scale: ScaleType = ScaleType.DORIAN,
    val rootNoteMidi: Int = 60,          // Middle C
    val tuning: TuningSystem = TuningSystem.EDO_12,
    val drift: Float = 0.0f,             // 0.0..1.0 live mutation amount (bar-quantized)
    val tempoGlideBars: Int = 0,         // 0..4
    val arrangement: List<ArrangementSlot> = emptyList(),
    val arrangementEnabled: Boolean = false,
    val arrangementLoop: Boolean = true,
    val chordProgressionEnabled: Boolean = true,
    val chordBarsPerStep: Int = 4
)

@Serializable
data class AppSettings(
    val schemaVersion: Int = 1,
    val theme: VisualTheme = VisualTheme.DRAFTING_TABLE,
    val colorMode: ColorMode = ColorMode.SYSTEM,
    val isZenMode: Boolean = false,
    val hapticMirroring: Boolean = false,
    val hapticIntensity: HapticIntensity = HapticIntensity.FULL,
    val loudnessNormalization: Boolean = true,
    val loudnessTargetLufs: Float = -16f,
    val earbudSafe: Boolean = true,
    val pocketCueMode: PocketCueMode = PocketCueMode.EARCON,
    val idleDimSeconds: Int = 45,        // 0 = off
    val visualLatencyOffsetMs: Map<String, Float> = emptyMap(),
    val hasSeenTutorial: Boolean = false
)

@Serializable
data class ArrangementSlot(
    val sceneIndex: Int,                 // 0..3
    val bars: Int,                       // 1..64
    val fillOverride: FillStyle? = null  // null = use the scene's fillStyle
)

@Serializable
data class Project(
    val id: String,                      // UUID
    val name: String,
    val setlist: String? = null,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val state: SequencerState
)

data class AudioTriggerEvent(
    val ringId: Int,
    val stepIndex: Int,
    val midiNote: Int,                   // -1 for percussive voices
    val velocity: Float,
    val isAccent: Boolean,
    val isRatchet: Boolean,
    val timestampSample: Long = 0L,
    val isSuppressed: Boolean = false
)
