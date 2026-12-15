# Polyrythm — Sound Engine, Pocket Mode, Export & Sharing

> Part of the Polyrythm spec. See [`spec.md`](spec.md) for the overview, data models (§7) and document map.

## 6. Sound Engine & Musicality

### Hybrid Voice Pool & DSP Specification
Max polyphony of **24 simultaneous voices** with oldest-voice stealing (using a `5ms` linear fade-out to prevent clicks). Each ring can be assigned a **Percussive** or **Melodic** synthesized voice:
* **Percussion:**
  * `KICK`: Sine oscillator with exponential pitch sweep (`160Hz -> 46Hz` over `55ms`), click transient, and soft-clip drive.
  * `RIM`: Dual-bandpass resonant wood-click + short triangle body.
  * `FM_PERC`: 2-operator FM percussion with exponential modulator index decay.
  * `NOISE_HAT`: White/metallic-XOR noise through a resonant high-pass SVF (decay modulated by accent sub-ring for closed/open hat feel).
  * `CLAP`: Multi-burst staggered noise transient (`3x` micro-bursts) + resonant bandpass tail.
  * `TOM`: Tuned membrane drum (`180Hz -> 82Hz` pitch drop) with warm 2nd harmonic.
  * `SHAKER`: Grain-modulated filtered noise burst with crisp high-pass envelope.
  * `WOODBLOCK`: Dual-mode resonant woody partials (`1 : 1.58`) with fast mallet click.
* **Melodic:**
  * `PLUCK_STRING`: Karplus-Strong plucked string (filtered noise burst into fractional-delay ring buffer with one-pole lowpass damping).
  * `ELECTRIC_KEYS`: 2-op FM tine + warm fundamental sine with velocity-sensitive brightness.
  * `MARIMBA`: Fundamental + 4th harmonic tuned sine partials with fast mallet transient.
  * `FM_BELL`: Inharmonic FM ratio (`1 : 1.414` or `1 : 2.756`) with long shimmer decay.
  * `AMBIENT_PAD`: Detuned dual-oscillator (triangle/sine) with slow attack (`120ms`) and gentle low-pass.
  * `SUB_BASS`: Warm sine + soft-saturated 2nd/3rd harmonics with punchy low-pass envelope.
  * `KALIMBA`: Plucked thumb-piano tine with octave harmonic transient and warm decay.
  * `GLASS_HARP`: Bowed sine + shimmering 3rd/5th partials with smooth `60ms` attack.
  * `SYNTH_BRASS`: Bandlimited 4-harmonic stack with velocity-swept resonant envelope.

### Per-Ring Timbre Macro
Each ring has one `timbre` macro (`0.0..1.0`, default `0.5` = the voice's reference sound), mapped per voice so scene morphs change *sound*, not just pattern:

| Voice | `timbre` 0 → 1 |
| :--- | :--- |
| `KICK` | pitch-sweep depth + drive (round → punchy) |
| `RIM` | bandpass frequency + resonance (woody → clacky) |
| `FM_PERC` | modulator index (soft → metallic) |
| `NOISE_HAT` | HPF cutoff + decay length (tight → washy) |
| `PLUCK_STRING` | damping (muted → bright, long) |
| `ELECTRIC_KEYS` | tine FM index (warm → bell-like) |
| `MARIMBA` | 4th-harmonic level + mallet hardness |
| `FM_BELL` | index decay time (short → shimmering) |
| `AMBIENT_PAD` | detune + low-pass opening |

The macro is smoothed per block (`~10ms`) to avoid zipper noise. It is evaluated at note-on for parameters that only make sense per note (e.g. Karplus-Strong excitation).

### Master FX & Safety Limiter
* **Per-Ring:** State-Variable Filter (LPF) controlled by `filterCutoff`, plus stereo panner (subtle auto-pan spread across rings for headphone depth).
* **Sidechain Ducking (per ring):** A ring may name another ring as `duckSourceRingId` with `duckAmount` (`0.0..1.0`). Each trigger on the source drives an event-based gain envelope on the target (`2ms` attack to `1 - duckAmount`, `80–250ms` tempo-aware release), so a KICK can carve space from a pad or bass for small earbud speakers. Event-driven (not an audio-rate detector), allocation-free, and a ring cannot duck itself or form a cycle (UI enforces).
* **Ring-to-Ring Modulation (per ring):** A ring may name a `modSourceRingId`. Each trigger on the source fires a decaying envelope (`modDecayMs`, `30..400ms`) that modulates the target ring's `modTarget`:
  * `FILTER`: cutoff, `±modDepth` of its range.
  * `PITCH`: `±200 cents × modDepth`, applied at the target's next note-on, not mid-note.
  * `TIMBRE`: the timbre macro.
* Like ducking, it is event-driven and allocation-free. Self-modulation is disallowed. Cycles are harmless (modulation never creates triggers) and allowed.
* **Global XY Performance Pad:**
  * **X-Axis (`fxX`):** Dj-style resonant macro filter (`0.0..0.45` = LPF sweep, `0.45..0.55` = neutral bypass, `0.55..1.0` = HPF sweep).
  * **Y-Axis (`fxY`):** Tempo-synced stereo ping-pong delay + Schroeder/FDN shimmer reverb wet mix.
* **Loudness Normalization:** A short-term (`3s`) K-weighted loudness meter (ITU-R BS.1770 style) on the master drives a slow auto-gain (`±6dB` range, `~3s` time constant) toward `loudnessTargetLufs` (default `−16 LUFS`), placed **before** the limiter. Scene switches, ring mutes and morphs therefore don't cause big level jumps. It can be switched off for "raw" mixing, and offline export can bypass it.
* **Earbud-Safe Ceiling:** When `earbudSafe` is on (default **on** whenever headphones / Bluetooth audio are connected), the app caps its own output at `−20 LUFS` short-term and `−6 dBFS` peak, independent of the system volume. This complements the noisy-audio pause in [§2](spec.md).
* **Output Limiter:** Master bus ends with a smooth `tanh` soft-clipper / lookahead brickwall limiter at `-1.0 dBFS` so multi-ring convergence never clips earbuds.

### Scale & Chord-Progression Lock
* **Global Scale Selector:** *Dorian*, *Minor 9th*, *Pentatonic Minor*, *Hirajoshi*, *Lydian*, *Phrygian Dominant*, *Whole Tone*.
* **Microtuning:** Scales are defined as cent offsets from the root and rendered through a global `TuningSystem` (`EDO_12` default, `JUST_5_LIMIT`, `EDO_19`; `Hirajoshi` and `Whole Tone` already sit awkwardly in 12-EDO, so just intonation is a natural fit). Voices take a frequency in Hz, not a MIDI note, so tuning costs nothing in the DSP. Chord-tone quantization works on scale degrees, independent of tuning. `.mid` export writes the tuned pitch as note + per-channel pitch-bend (±2 semitones, one MIDI channel per ring so bends don't collide).
* **Melodic Note Mapping:** Each melodic ring maps its active step index to a scale degree using a selectable `MelodicMode` (*Ascending*, *Pendulum*, *Euclidean Contour*, *Random Walk*) within a configurable octave range (`2..5`).
* **Auto-Advancing 4-Chord Progression:** Optional toggle advancing every 4 or 8 master bars ([§5](spec-rhythm.md)) (e.g., `i - VI - III - VII` in Dorian/Minor). Melodic rings quantize to the active chord tones (`1, 3, 5, 7, 9`) or scale degrees.

### Smart Mutate, Pocket Mode & Export
* **Smart Mutate & Lock:**
  * Padlock toggle (`isLocked`) per ring protects favorite grooves from mutation.
  * Mutate modes: *Rhythm Only* (perturbs $K \pm 1..2$, $R$, `ratchetChance`, `swing`), *Pitch Only* (rotates melodic contour / octave), *Full Mutate*.
  * **Undo Stack:** In-memory ring buffer of last 20 `SequencerState` snapshots. A snapshot is pushed on each Mutate, on gesture *completion* (not per tick) for K/R/N edits, and on scene overwrite. Scene *switching* and morph-slider movement are performance actions and are **not** undoable. Undo is disabled while a morph is in progress.
  * **Visual Scrub:** Holding Undo and sliding horizontally scrubs through the 20 snapshots. The canvas spring-morphs polygons between states, with a haptic tick per snapshot. Audio keeps playing the *current* state until release, which commits the scrubbed-to snapshot as a normal undo; sliding back to the start cancels. Redo is the forward direction of the same scrub (snapshots after the cursor are kept until a new edit).
* **Pocket Mode:**
  * Android Foreground Service (`FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK`) with `MediaSessionCompat` integration.
  * Screen-off playback with partial wake lock only while `isPlaying == true`.
  * Maps earbud media buttons (`NEXT` / `PREVIOUS`) to cycle Scenes `A -> B -> C -> D` or trigger subtle mutations.
  * **Audio Cues (screen-off feedback):** With the screen off, a scene change (from earbuds, an arrangement or a queued switch landing) plays a short **earcon**: 1–4 soft pitched blips for A–D, drawn from the current scale, mixed at `−18 dB` before the limiter and quantized to the next beat. An optional `pocketCueMode = SPEECH` uses Android `TextToSpeech` ("Scene B") only if an offline voice is installed; otherwise it falls back to earcons. Cues are never recorded into exports.
  * **Lock-Screen / Notification Art:** `MediaSession` metadata uses the active scene's **polygon thumbnail** (512×512, rendered with the same thumbnail renderer as the scene switcher) as `METADATA_KEY_ART`. The title is the scene name, and the subtitle shows BPM plus a compact pattern summary (e.g. `E(4,16) · E(7,16) · E(5,12)`). It is refreshed on scene change only.
* **DAW Export (Offline Render):**
  * **`.wav` Export:** Offline non-real-time bounce of 2, 4, or 8 bars at `48kHz / 24-bit PCM` (stereo master + optional per-ring stems) with tail-wrap pass for seamless looping.
  * **`.mid` Export:** Standard MIDI File (Type 1, `480 PPQN`), one track per ring, tempo meta-event, written via `MediaStore` and shareable via Android Share Sheet. Because probability, conditions and drift are stochastic, export renders one **realized** pass with the scene's seed, so the file is reproducible.

### Projects, History & Sharing
* **Projects & Setlists:** A `Project` is a named, saved `SequencerState` (all 4 scenes + arrangement). Projects can be grouped into named **setlists** (e.g. "Morning commute", "Focus"). The current session still auto-saves via `DataStore`. Projects are stored as versioned JSON files in app-private storage, because `DataStore` isn't suited to many large blobs. Each file carries `schemaVersion` and uses the same migrations.
* **Pattern History Timeline:** Separate from the 20-step undo stack, each project keeps a persistent history of scene snapshots. A snapshot is taken when a scene changes **substantially**: hit-mask Hamming distance ≥ 25% across rings, or any voice / scale / tuning change. Snapshots are coalesced to at most one per `30s`, capped at 200 per project (oldest pruned). Each entry has a thumbnail, and any entry can be restored into a scene slot. This protects against accidental overwrites that happened long ago.
* **Euclidean Notation Import:** A paste dialog (and `ACTION_SEND` `text/plain` receiver) accepts:
  * `E(k,n)` or `E(k,n,r)` terms, one per ring (up to 6), separated by commas, `+` or newlines.
  * Literal step strings (`x..x..x.`, `1001001010`), which become `MANUAL` rings.
  * Optional voice prefixes (`kick: E(4,16)`).
  * Invalid terms are highlighted inline and never partially applied.
  * The same grammar is used for the notification subtitle and for "Copy as text".
* **Video Loop Export:** Renders 2 / 4 / 8 bars as a **seamlessly looping** square video (1080×1080, 60fps, H.264 + AAC 48kHz). It uses `MediaCodec` + `MediaMuxer`, the offline audio renderer and the deterministic animation path ([§3](spec-ui.md)). Audio and frames are therefore derived from the same seeded realized pass and are sample-locked. Theme and Zen mode follow the user's current choice, and a small optional `E(...)` caption can be burned in. Shared via the Share Sheet.
