# Polyrythm — Roadmap, Stretch Ideas & Verification

> Part of the Polyrythm spec. See [`spec.md`](spec.md) for the overview, data models (§7) and document map.

## 8. Phased Implementation Roadmap (Agent Execution Plan)

### Phase 0: Design Sketches & Reference Fixtures
1. Low-fi wireframes for: the main screen (all three zones), the long-press popover, the bottom sheet (voice / scale / mix / arrangement), the XY pad, the undo scrub and the export dialog. Validate thumb reach on a 6.7" phone held one-handed.
2. Commit the **canonical reference scene** `REF-1` (§11) as `app/src/test/resources/ref_scene_1.json`. All later DSP, UI and latency tests use it.

### Phase 1: Core Engine & Minimalist Prototype
1. Implement Bjorklund's Euclidean algorithm with unit tests (`E(3,8)`, `E(5,16)`, `E(7,12)`, edge cases `K=0`, `K=N`, plus rotation $R$).
2. Build the low-latency audio engine (Oboe C++ with `AudioTrack` fallback) with a sample-accurate master clock, soft-clip limiter, and 4 basic synthesized voices (`KICK`, `NOISE_HAT`, `PLUCK_STRING`, `FM_BELL`).
3. Wire up the lock-free state bridge (double-buffered `EngineSnapshot` + SPSC `AudioTriggerEvent` ring buffer) and `ACTION_AUDIO_BECOMING_NOISY` safety pause.
4. Build the basic Jetpack Compose `Canvas` drawing 4 concentric rings, active nodes, inscribed polygons, and a sweeping playhead.

### Phase 2: Kinetic Visuals & One-Handed Gestures
1. Implement the **Drafting Table** theme (paper background, millimeter tick marks, ink lines, tabular monospace HUD).
2. Add spring-animated polygon morphing, string-pluck edge vibrations, velocity ink-ripples, and **Convergence Bridges**.
3. Implement the audio-reactive center waveform scope using the 64-sample telemetry buffer.
4. Implement the axis-locked direct-manipulation gesture state machine (tap select, tangential spin for $R$ with haptics, radial drag for $K$, double-tap mute, long-press popover for $N$/multiplier/solo/lock).
5. Add the **phase-trail comet**, **symmetry badge**, and volume-driven node radius/edge alpha.
6. Implement the **haptic vocabulary** table (with API fallbacks and `hapticIntensity`), the **stereo position tick**, **idle dimming**, and the deterministic animation-state model (required later for video export).

### Phase 3: Musicality, Scenes & FX
1. Add Scale Lock, `MelodicMode` note assignment, and the 4-bar Auto-Advancing Chord Progression engine.
2. Add remaining voices (`RIM`, `FM_PERC`, `ELECTRIC_KEYS`, `MARIMBA`, `AMBIENT_PAD`), per-ring probability, accent sub-ring, ratchets, swing, and clock multipliers.
3. Build the 4-slot Scene system (`A/B/C/D`) with quantized bar switching and real-time morph slider.
4. Add the slide-up **XY Performance FX Pad** (Resonant DJ Filter + Ping-Pong Delay/Reverb) and **Smart Mutate + Undo stack**.
5. Add **conditional triggers**, **pattern sources** (Euclidean / Golden / Manual), **sidechain ducking**, **pattern drift**, and **microtuning** (`TuningSystem`). Add live **scene thumbnails** to the switcher. Doing the `RingState` additions here, before persistence ships, avoids a `schemaVersion` migration.
6. Add the **per-ring timbre macro**, **ring-to-ring modulation**, **swing templates** and **groove feel presets**, **ring link / ratio lock**, **per-scene tempo with glides**, **fills**, and the **arrangement lane**.

### Phase 4: Commute Polish, Persistence & Export
1. Add **Risograph** theme (paper grain, multiply blend, velocity misregistration) and **Zen / Watch Mode**.
2. Implement debounced `DataStore` auto-save & instant state restoration on cold start. Persisted state carries `schemaVersion`; unknown/older versions go through explicit migrations, and a corrupt or unreadable store falls back to a factory preset instead of crashing.
3. Implement **Pocket Mode** (Android Foreground Service + `MediaSessionCompat` for screen-off playback and earbud controls).
4. Implement offline loop rendering to `.wav` (with tail-wrap) and `.mid` (SMF Type 1) files via Android `MediaStore` / Share Sheet (tuned pitch-bend and seeded realized pass included).
5. Add optional **haptic rhythm mirroring** with device-latency caveats documented in Settings.
6. Add **loudness normalization** and the **earbud-safe ceiling**, **Pocket Mode audio cues**, and **lock-screen polygon art**.
7. Add the **undo scrub**, **projects & setlists**, the **pattern history timeline**, and **Euclidean notation import / copy-as-text**.
8. Add **video loop export** (`MediaCodec` + `MediaMuxer`).

---

## 10. Stretch Ideas (post-v1, unscheduled)
* **Shake-to-mutate** (opt-in, with threshold + lock-out so train bumps don't trigger it) and **tilt-to-XY-FX** for a free second hand.
* **Share codes:** Compact share code / QR for a scene. It builds on `SceneState.seed` and the [§6](spec-audio.md) notation grammar.
* **Ghost polygon:** Faint outline of the morph-target scene while the morph slider moves.
* **Cycle readout:** Display the LCM length until all rings realign, with an optional phase-reset flash on convergence.
* **Retroactive capture:** Always-on rolling 30s buffer, savable to `.wav`/`.mid` after the fact.
* **Cadence sync:** Optional tempo lock to walking cadence via step detector.
* **Generative mode:** Slow automatic mutation/scene-morph for ambient Pocket Mode listening.
* **Sync:** USB MIDI clock out and Ableton Link.

---

## 11. Testing & Verification Targets
* **Unit Tests (JVM):** Bjorklund algorithm invariants, rotation wrap-around, swing/ratchet frame calculations, scale/chord quantization, trigger-condition evaluation (`CYCLE` loop counting, neighbor ordering), `GOLDEN` collision handling, `MANUAL` mask toggling, symmetry-order computation (`Cₙ`/`Dₙ`) for known patterns, tuning cent offsets, swing-template delay math (`MPC_66` → `0.32 × stepDuration`), feel-preset clamping, ratio-lock rounding stability over repeated edits, arrangement slot sequencing with live override, fill deferral timing, notation-parser accept/reject cases, scene morph interpolation, and SMF `.mid` byte-level validity.
* **DSP / Audio Tests:** Offline C++ render test verifying zero `NaN`/`Inf` samples, peak output $\le -1.0\text{ dBFS}$, seamless loop boundary continuity, and zero heap allocations on the audio callback, and ducking envelopes staying within `[1 - duckAmount, 1]` with no clicks. Tempo ramps must have no phase discontinuities or double-triggers. Loudness auto-gain must settle within `±1 LU` of target on `REF-1`, and the earbud-safe ceiling must never be exceeded.
* **Export Sync:** Video loop export must have audio/frame drift `< 1 frame` over 8 bars, a loop seam with no visual jump, and audio identical to the `.wav` export of the same seed.
* **UI & Gesture Tests:** Compose UI tests verifying axis-locked drag disambiguation (radial vs tangential), Zen Mode HUD hiding, and `DataStore` state restoration.
* **Canonical Reference Scene `REF-1`:** A fixed scene every test uses, so results are comparable across builds:
  * Global: BPM `112`, Dorian on C, `EDO_12`, loudness normalization on. Scene A `seed = 0xC0FFEE`.
  * Ring 0: `KICK E(4,16,0)`.
  * Ring 1: `NOISE_HAT E(7,16,2)`, accent `E(3,7)`, probability `0.85`, swing `0.2`.
  * Ring 2: `PLUCK_STRING E(5,12,0)` at `1.5x`, `CONTOUR`.
  * Ring 3: `FM_BELL E(3,8,1)` at `0.5x`, ducked by ring 0 at `0.4`.

  Golden DSP renders, UI screenshot tests and latency measurements are all taken from this scene.
* **Gesture Robustness:** Replay recorded bumpy-ride touch traces through the gesture state machine and assert zero unintended $K$/$R$ changes.
* **Soak & Lifecycle:** 1h+ screen-off playback checking for xruns and memory growth; simulated headphone unplug (`ACTION_AUDIO_BECOMING_NOISY`) and incoming-call focus loss/gain; process-kill restore comes back paused.
* **Performance Targets:** Cold start `< 500ms`, UI frame time `< 8.3ms` (120fps capable), and wired touch-to-sound latency `< 15ms` typical and `< 20ms` worst case (matches [§2](spec.md)).
