# Euclidean Polyrhythm Sequencer — Android Technical & Design Specification

## 1. Project Overview
An **offline-first, one-handed, audio-visual Euclidean polyrhythm sequencer** for Android, designed specifically for daily metro commutes. The app prioritizes instant playability, tactile kinetic visuals, and zero-latency audio stability.

### Core Design Pillars
* **Visuals as the Instrument:** Rhythm is represented as morphing inscribed polygons. Users should *see* symmetry, polyrhythmic tension, and convergence before they even tweak a slider.
* **One-Handed Metro UX:** All primary transport and parameter controls live in the bottom 25% of the screen or are manipulated directly on the central rings with one thumb.
* **Audio-First Stability:** The audio thread must never be blocked by UI rendering, garbage collection, or gesture handling.
* **Offline & Instant:** Zero network dependency, sub-second cold start (< 500ms to interactive canvas), instant pause/resume, auto-saved state, and background "Pocket Mode" support.

---

## Document Map
Section numbers are global across files, so `§N` references stay stable.

| File | Sections | Contents |
| :--- | :--- | :--- |
| `spec.md` (this file) | §1, §2, §7, §9, §12 | Overview, architecture, **data models (the shared contract)**, robustness budgets, open questions |
| [`spec-ui.md`](spec-ui.md) | §3, §4 | Visual design system, canvas geometry and animations, screen zones, gestures, haptic vocabulary |
| [`spec-rhythm.md`](spec-rhythm.md) | §5 | Euclidean math, clock and timing, variation layers, scenes, tempo, fills, arrangement |
| [`spec-audio.md`](spec-audio.md) | §6 | Voices and DSP, FX and loudness, scales and tuning, mutate, Pocket Mode, export, projects and sharing |
| [`ROADMAP.md`](ROADMAP.md) | §8, §10, §11 | Phased implementation plan, stretch ideas, tests and performance targets |

**Editing rule:** any change to a model field happens in §7 first, then in the file that describes its behaviour.

---

## 2. Recommended Tech Stack & Architecture

### Core Technologies
* **UI & State:** Kotlin, Jetpack Compose, Compose `Canvas` (`withFrameNanos` / `Animatable` spring physics), Kotlin Coroutines, `kotlinx.serialization` + Jetpack `DataStore` for local persistence.
* **Audio & DSP Engine:** C++17 via Android NDK / JNI with **Google Oboe** (recommended for glitch-free low-latency DSP) *OR* pure Kotlin with `AudioTrack` (`PERFORMANCE_MODE_LOW_LATENCY`) for rapid V1 prototyping.
* **Minimum / Target SDK:** `minSdk = 26` (Android 8.0, required for Oboe AAudio & modern `VibrationEffect`), `targetSdk = 35`.

### Threading & Lock-Free Architecture
Strict **Unidirectional Data Flow (UDF)** with hard isolation between the **UI Thread** and the **Real-Time Audio Thread** (zero heap allocations, zero mutexes, zero JNI calls inside the audio callback):
* **UI -> Audio (Control Plane):**
  * **Double-Buffered Atomic Snapshot** (or lock-free SPSC command ring buffer) holding `EngineSnapshot` (BPM, scale/chord state, active ring parameters, FX XY values, transport state).
  * UI writes to the inactive buffer, then performs an atomic `std::memory_order_release` index swap; audio callback reads via `std::memory_order_acquire`.
* **Audio -> UI (Telemetry Plane):**
  * **Lock-Free SPSC Ring Buffer** streaming `TriggerEvent(ringId, stepIndex, velocity, midiNote, isAccent, isRatchet)` from audio to UI so animations fire in tight visual sync with sound.
  * **Atomic State Block:** Per-ring normalized playhead phase (`0.0f..1.0f`), active chord index, and a downsampled **64-sample RMS / waveform window** refreshed per audio burst for the center hub oscilloscope.

### Audio Hardware & Latency Configuration
* **Format:** 32-bit float stereo internally, output at native device sample rate (prefer `48000 Hz` to bypass Android AudioFlinger resampling).
* **Oboe Stream Setup:** `Direction::Output`, `PerformanceMode::LowLatency`, `SharingMode::Exclusive` (with automatic fallback to `Shared`), `Usage::Media`, `ContentType::Music`.
* **Buffer Sizing:** Dynamically tuned to `2 * framesPerBurst` (typically 96–192 frames) to balance ultra-low touch-to-sound latency (< 15ms typical wired, hard ceiling 20ms) against metro background CPU spikes.
* **Output Latency Compensation:** Query `oboeStream->calculateLatencyMillis()` and expose a user-adjustable `visualLatencyOffsetMs` (auto-seeded per output device; Bluetooth is typically 100ms+). Visual triggers (plucks, ripples, bridges) are delayed by this offset so they align with what the user *hears*, not when the audio thread rendered it. Offsets are stored per output device in `AppSettings` (§7), not in project state.
* **Audio Focus & Commute Safety:**
  * Listen for `AudioManager.ACTION_AUDIO_BECOMING_NOISY` (e.g., unplugged wired earbuds or disconnected Bluetooth) and **immediately pause playback** so the phone never blasts audio into a quiet train car.
  * Handle `AUDIOFOCUS_LOSS_TRANSIENT` (incoming calls/notifications) with graceful pause & resume.

---

## 7. Core Data Models & Package Structure

### Suggested Package Layout
```text
app/src/main/
├── cpp/
│   ├── CMakeLists.txt
│   ├── AudioEngine.cpp / .h       # Oboe stream, lock-free snapshot/ring buffers
│   ├── DspVoices.cpp / .h         # Percussion, Karplus-Strong, FM, SVF, Delay/Reverb
│   └── JniBridge.cpp              # JNI bindings for UI <-> C++ engine
└── java/com/polyrythm/
    ├── engine/                    # Bjorklund math, Scale/Chord quantizer, Mutator, SceneMorph
    ├── audio/                     # AudioBridge, PocketModeService, MediaSession
    ├── export/                    # OfflineWavRenderer, MidiFileWriter, VideoLoopRenderer
    ├── data/                      # DataStore persistence & preset serialization
    └── ui/
        ├── theme/                 # Drafting Table, Risograph, Zen tokens
        ├── canvas/                # PolyrhythmCanvas, GestureStateMachine, PluckPhysics
        └── controls/              # ThumbZone, SceneSwitcher, XYPad, RingInspector
```

### Kotlin Reference Models
```kotlin
enum class ClockMultiplier(val factor: Float, val label: String) {
    HALF(0.5f, "÷2"),
    NORMAL(1.0f, "1x"),
    DOTTED(1.5f, "1.5x"),
    DOUBLE(2.0f, "2x"),
    TRIPLET(3.0f, "3x")
}

enum class VoiceType {
    KICK, RIM, FM_PERC, NOISE_HAT, CLAP, TOM, SHAKER, WOODBLOCK,
    PLUCK_STRING, ELECTRIC_KEYS, MARIMBA, FM_BELL, AMBIENT_PAD,
    SUB_BASS, KALIMBA, GLASS_HARP, SYNTH_BRASS
}

enum class MelodicMode {
    ASCENDING, PENDULUM, CONTOUR, RANDOM_WALK
}

enum class PatternSource { EUCLIDEAN, GOLDEN, MANUAL }

enum class TuningSystem { EDO_12, JUST_5_LIMIT, EDO_19 }

enum class TrigConditionType { ALWAYS, CYCLE, NEIGHBOR_FIRED, NEIGHBOR_SILENT }

data class TrigCondition(
    val type: TrigConditionType = TrigConditionType.ALWAYS,
    val a: Int = 1,                      // CYCLE: fire on loop a ...
    val b: Int = 1                       // ... of every b (2..8)
)

enum class SwingTemplate { LINEAR, MPC_54, MPC_58, MPC_62, MPC_66, TRIPLET_SHUFFLE }

enum class GrooveFeel { NONE, TIGHT, LOOSE, LAZY_BACKBEAT, PUSHED }

enum class ModTarget { FILTER, PITCH, TIMBRE }

enum class FillStyle { NONE, RATCHET_ROLL, ROTATION_SWEEP, DENSITY_BUILD, DROPOUT }

enum class PocketCueMode { OFF, EARCON, SPEECH }

enum class HapticIntensity { OFF, LOW, FULL }

enum class VisualTheme {
    DRAFTING_TABLE, RISOGRAPH
}

enum class ColorMode {
    SYSTEM, LIGHT, DARK
}

enum class ScaleType {
    DORIAN, MINOR_9TH, PENTATONIC_MINOR, HIRAJOSHI, LYDIAN, PHRYGIAN_DOMINANT, WHOLE_TONE
}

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

data class SequencerState(
    val schemaVersion: Int = 1,          // bump on any persisted-shape change
    val ringCount: Int = 4,              // 1..6 visible rings (global across scenes)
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

// Device-local preferences: stored in their own DataStore, NEVER inside SequencerState or a
// Project, so loading or sharing a project never changes the listener's device settings.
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
    val visualLatencyOffsetMs: Map<String, Float> = emptyMap()  // key = output device type + product name
)

data class ArrangementSlot(
    val sceneIndex: Int,                 // 0..3
    val bars: Int,                       // 1..64
    val fillOverride: FillStyle? = null  // null = use the scene's fillStyle
)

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
    val isRatchet: Boolean
)
```

---

## 9. Robustness, Accessibility & Budgets
* **Process death / recovery:** After a process kill or crash the app restores the last saved state **paused** (never auto-plays). Audio stream errors (`onErrorAfterClose`, device disconnect) trigger a stream reopen with state preserved.
* **Battery & thermal:** Target < 5% CPU on one big core for audio at 6 rings / 24 voices; < 4% battery per hour with screen off in Pocket Mode. Under `PowerManager` thermal status `MODERATE`+, drop to 60fps visuals and disable shimmer reverb before touching audio quality.
* **Accessibility:** Colorblind-safe ring identity (each ring also gets a distinct node marker shape and dash pattern, not color alone); configurable hit-band (20–40dp); optional haptic-only feedback mode; respect system font scale for HUD text and "reduce motion" (disables pluck vibration and ripples, keeps polygon morphing minimal).
* **First-run:** Launch into a playable factory preset (e.g. Afro-Cuban 12/8, Reich-style 3-over-4 phasing, 7-over-4) with a skippable 3-step gesture tutorial (spin = rotate, drag radially = pulses, long-press = more).

---

## 12. Open Questions
Decide these explicitly before the phase that needs them, rather than by accident during implementation:
1. **Audio backend for V1:** Oboe C++ from day one, or Kotlin `AudioTrack` first? This affects Phase 1 and everything lock-free.
2. **Manual pattern source:** ship in v1, or after the gesture model has been validated on real commutes?
3. **Default ring count:** 3 (cleaner first impression) or 4 (current default)?
4. **Risograph theme:** v1 or post-v1?
5. **Per-scene BPM:** keep it optional (`null` = global), or make every scene own its tempo?
6. **Loudness defaults:** `−16` vs `−14 LUFS` target; is earbud-safe on by default for Bluetooth speakers as well as headphones?
7. **Speech cues:** is depending on an installed offline TTS voice acceptable, or should cues be earcon-only?
8. **Video export:** v1 or stretch? (`MediaCodec` encoding is a significant chunk of work.)
9. **Project storage:** JSON files vs Room. Revisit if history and setlist queries grow.
10. **Haptics on low-end devices:** with no amplitude control and no composition primitives (`minSdk 26`), keep the vocabulary at duration-only, or disable mirroring on those devices?
11. **Master meter:** fixed 4/4 master grid in v1, or a selectable meter (e.g. 3/4, 7/8)? It affects bar boundaries everywhere ([§5](spec-rhythm.md)).
