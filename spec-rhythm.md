# Polyrythm — Sequencing & Rhythm Engine

> Part of the Polyrythm spec. See [`spec.md`](spec.md) for the overview, data models (§7) and document map.

## 5. Sequencing & Rhythm Engine

### Euclidean Math (Bjorklund's Algorithm)
For each ring, compute the binary step pattern $E(K, N, R)$ where:
* $N \in [1, 32]$: Total steps.
* $K \in [0, N]$: Number of active hits distributed as evenly as possible ($K = 0 \implies$ all `0`, $K = N \implies$ all `1`).
* $R \in [0, N-1]$: Clockwise phase rotation offset (`pattern[(i - R + N) % N]`).

### Sample-Accurate Clock & Timing Math
* Master phase advances per audio callback frame:
  $$\text{samplesPerQuarter} = \frac{\text{sampleRate} \times 60.0}{\text{bpm}}$$
* **Master Grid (the meaning of "beat" and "bar"):** The transport keeps one master clock in 4/4: **1 beat = 1 quarter note**, and **1 bar = 4 beats = 16 master 16th-steps**. This is independent of any ring's $N$ or multiplier. Every "bar" or "beat" in this spec means a master bar or beat. That covers quantized scene switches, fills, drift, tempo glides, chord progression, arrangement slot lengths, `CYCLE` evaluation timing and export lengths. A ring's own revolution is called a **loop**, never a bar. (Odd master meters are an open question, [§12](spec.md).)
* Each ring advances at its own rate determined by `clockMultiplier.factor`, with 16th-note base resolution ($\text{stepDuration} = \frac{\text{samplesPerQuarter}}{4 \times \text{factor}}$).
* **Swing ($S \in [0.0, 0.75]$):** Delays odd-numbered steps (`stepIndex % 2 == 1`) by $\Delta_{\text{swing}} = S \times 0.5 \times \text{stepDuration}$ frames.
* **Swing Templates:** `swingTemplate` per ring selects how swing timing is computed:
  * `LINEAR` (default): the formula above, driven by `swing`.
  * `MPC_54`, `MPC_58`, `MPC_62`, `MPC_66`: classic MPC-style swing, where the second 16th of each 8th-note pair lands at `pct` of the pair. Delay = `(2 × pct − 1) × stepDuration` (e.g. 66% → `0.32 × stepDuration`). The `swing` slider is ignored (shown greyed out).
  * `TRIPLET_SHUFFLE`: odd steps land on the last triplet of each pair (delay = `stepDuration / 3`).
  * Swing always acts on **step-index pairs within the ring's own grid**, so polymetric rings swing on their own pulse.
* **Groove Feel Presets:** `feel` per ring adds coordinated micro-timing and velocity shaping on top of swing, all clamped like micro-drift (never crossing into neighbouring steps):
  * `NONE` (default).
  * `TIGHT`: no jitter; velocity variance `±2%`.
  * `LOOSE`: triangular timing jitter `±4ms`, velocity variance `±8%`.
  * `LAZY_BACKBEAT`: hits whose onset falls within half a 16th of master beats 2 and 4 are late by `+6ms` and `+10%` velocity.
  * `PUSHED`: hits on master off-beat 8ths early by `−3ms`, everything else straight.
  * If `microDriftMs` is non-zero it **replaces** the preset's jitter amount (the preset's shape and velocity rules still apply).
* **Micro-Drift ($\pm \text{ms}$):** Optional subtle Gaussian/triangular jitter applied per hit (clamped so it never crosses into the previous/next step).
* **Ratchets / Flams:** On an active hit, if `random() < ratchetChance`, schedule 2x or 4x sub-step triggers evenly spaced across the remaining `stepDuration` with decaying velocity (`1.0 -> 0.7 -> 0.5 -> 0.35`).

### Musical Variation Layers
* **Polymeter & Clock Dividers:** Independent $N$ and `ClockMultiplier` (`0.5x`, `1x`, `1.5x dotted`, `2x`, `3x triplets`) per ring.
* **Ring Link / Ratio Lock:** Rings can join a `linkGroup`. Each follower stores a rational ratio `linkRatioNum / linkRatioDen` relative to the group's leader (lowest ring id). Changing the leader's $N$ sets each follower to `round(N_leader × num / den)` (clamped `1..32`) and scales its $K$ proportionally (rounded, clamped `0..N`). Because the ratio is stored, not re-derived, repeated edits never accumulate rounding drift. Editing a follower's $N$ directly updates its ratio instead. Linked rings show a thin dotted connector between their 12 o'clock anchors.
* **Per-Ring Probability:** $0.0 \to 1.0$ chance for each hit to fire (evaluated on the audio thread using a fast lock-free PRNG like `xorshift32`).
* **Secondary Accent Sub-Ring:** Optional nested Euclidean layer $E(K_{\text{acc}}, K, R_{\text{acc}})$ applied *only* across the $K$ active hits of a ring to distribute velocity accents (`1.0` vs `0.62` ghost notes) or timbral variations (e.g., open vs closed hat decay).

### Conditional Triggers (per ring)
Each ring has a `TrigCondition` evaluated on the audio thread **before** probability, using a per-ring loop counter that resets on transport reset:
* `ALWAYS` (default).
* `CYCLE(a, b)`: fire only on loop `a` of every `b` loops (`b ∈ 2..8`, `a ∈ 1..b`), e.g. `CYCLE(4,4)` for a fill on every 4th pass. A "loop" is one full revolution of that ring (its own $N$ and multiplier).
* `NEIGHBOR_FIRED` / `NEIGHBOR_SILENT`: fire only if the next-lower ring id did / did not fire within the same `12ms` coincidence window. Rings are evaluated in ascending id order each tick, so ring 0 cannot use neighbor conditions (UI hides them).
Conditions apply to hits only (not to the playhead), and a suppressed hit renders as a hollow node pulse so the user can still see "it would have fired".

### Pattern Sources (per ring)
`PatternSource` selects how the base hit mask is produced; everything downstream (rotation, probability, accents, conditions, scene morph step-matching) works on the resulting mask:
* `EUCLIDEAN` (default): Bjorklund $E(K,N,R)$. *Clough-Douthett maximal evenness is equivalent up to rotation, so it is not a separate source.*
* `GOLDEN`: Golden-ratio spacing. Hit $i \in [0,K)$ lands on step $\lfloor N \cdot \text{frac}(i \cdot \varphi^{-1}) \rfloor$, with collisions advanced to the next free step. Gives organic, never-quite-repeating spacing; rotation $R$ still applies.
* `MANUAL`: 32-bit `manualMask`. With a ring already selected, **tapping a node toggles it** (plain taps still select rings, so no new accidental-edit path). Entering MANUAL copies the pattern **as currently heard (after rotation)** into the mask and sets $R = 0$, so nothing changes audibly and $R$ is never applied twice. After that, tangential spin rotates the mask as usual. $K$ becomes derived (popcount). "Reset to Euclidean" sets $K$ = popcount and $R = 0$. A radial drag on a MANUAL ring offers "reset to Euclidean" instead of silently overwriting the mask.

### Pattern Drift (live mutation amount)
A single `drift` knob (`0.0..1.0`, bottom sheet) makes unlocked rings mutate **on bar boundaries**: with probability `drift`, one unlocked ring gets a small bounded perturbation ($K \pm 1$ or $R \pm 1$, never leaving valid ranges; melodic rings may also shift contour). Runs on the control thread using the seeded PRNG and publishes through the normal snapshot path. Locked rings are never touched. One undo snapshot is pushed when drift first leaves `0` (not per bar), so a single Undo returns to the pre-drift state; scene switches reset the drifted overlay to the saved scene.

### Randomness & Seeding
* All stochastic *playback* decisions (probability, ratchets, groove-feel jitter, micro-drift, `RANDOM_WALK` melodies, pattern drift) draw from `xorshift32` streams seeded from `SceneState.seed`: one stream per ring plus one for drift, derived as `seed ⊕ hash(ringId)`.
* Streams are reseeded **only** at transport start, at a quantized scene switch (from the new scene's seed) and at the start of an offline export. Morphing never reseeds; it keeps using the current scene's streams.
* So pressing Play on the same scene always produces the same performance, and `.wav` / `.mid` / video exports are reproducible.
* **Smart Mutate** uses a separate, *unseeded* generator. Otherwise pressing Dice twice from the same state would give the same mutation.

### 4-Slot Scene Morphing (A / B / C / D)
* Save up to 4 complete pattern snapshots (`SceneState`).
* **Quantized Switch:** Tapping a scene slot queues the switch to occur cleanly on the next bar boundary (or immediately if paused).
* **Real-Time Morph Slider ($t \in [0.0, 1.0]$ between Scene $X$ and Scene $Y$):**
  * **Continuous Parameters** (`probability`, `ratchetChance`, `swing`, `microDriftMs`, `filterCutoff`, `volume`, `pan`, `duckAmount`, `timbre`, `modDepth`, `modDecayMs`, `fxX`, `fxY`, and scene `bpm`): Linearly interpolated (`lerp(a, b, t)`).
  * **Discrete Parameters** (explicit rule per field, so UI and audio agree):
    * `steps` ($N$), `voiceType`, `patternSource`, `condition`, `duckSourceRingId`, `modSourceRingId`, `modTarget`, `feel`, `swingTemplate`, `clockMultiplier`, `melodicMode`, `baseOctave`, `accentPulses`, `accentRotation`, `linkGroup`, `linkRatioNum` / `linkRatioDen` and `isSoloed`: **snap** at $t = 0.5$ (never blended — a half-length pattern or half a condition is meaningless).
    * When `steps` or `clockMultiplier` snaps, the ring keeps its **normalized phase** (`0..1` around the ring) continuous, so the playhead never jumps.
    * `isMuted` is treated as `volume = 0` for interpolation, so a ring muted in one scene fades in or out across the morph rather than popping.
    * `isLocked` is a protection flag, not a sound parameter: during a morph a ring counts as locked if it is locked in **either** scene.
    * `pulses` ($K$), `rotation` ($R$) and `manualMask`: the final hit masks of both scenes are computed (each from its own `patternSource` and $N$, after rotation), and each step fires with effective probability $\text{lerp}(h_A \cdot p_A, h_B \cdot p_B, t)$, where $h_X \in \{0,1\}$ is the hit bit from scene $X$ and $p_X$ its probability. Steps are matched by normalized position ($j/N$) when $N_A \ne N_B$.
    * UI polygons interpolate vertices continuously with the same $t$, so the visuals never lag the audio.
  * Starting a new scene switch while a morph is active cancels the morph and re-targets from the current effective state.
  * **Not morphed** (identity and metadata): `RingState.id`, `SceneState.id`, `name`, `seed` (see Randomness & Seeding), `fillStyle` (used only when switching *into* a scene) and the `rings` list itself.
  * **Completeness rule:** every `RingState` / `SceneState` field must appear in exactly one of the lists above. Any new field must be added here in the same change that adds it to [§7](spec.md). A unit test enumerates the data-class properties and fails if one is unclassified.

### Per-Scene Tempo & Tempo Ramps
* `SceneState.bpm` is optional (`null` = use the global BPM). Scene switches change tempo on the bar boundary, gliding over `tempoGlideBars` (`0..4`, `0` = instant).
* Morphing between scenes with different BPMs interpolates tempo with $t$.
* **Phase continuity:** The clock integrates phase per sample from the *current* tempo (`phase += 1 / samplesPerStep(t)`). It never recomputes position from absolute time, so ramps cause no jumps or double-triggers.
* Tempo-synced delay follows tempo changes by **crossfading between delay taps** (`~30ms`), not by modulating delay time, so ramps don't cause pitch warble.
* `.mid` export writes a tempo meta-event at each change; ramps are written as one event per beat.

### Fills & Transitions
* Each scene has a `fillStyle` that plays as a transition **into** it:
  * `NONE` (default).
  * `RATCHET_ROLL`: ratchet chance on non-muted percussive rings ramps to 1.0 with 4x subdivisions.
  * `ROTATION_SWEEP`: $R$ advances one step per beat.
  * `DENSITY_BUILD`: $K$ climbs linearly toward $N$.
  * `DROPOUT`: everything except the lowest-id ring mutes.
* **Timing:** When a quantized switch is queued, the fill plays for the rest of the current bar. If less than one beat remains, the switch is deferred one bar and the fill plays that full bar. The deferral is shown on the queued slot as a small countdown.
* Fills are **transient performance overlays**: they never modify saved state, never push undo snapshots, and ignore `isLocked` (locking protects against mutation, not performance). Pad / melodic rings are excluded except under `DROPOUT`.

### Arrangement Lane
* A simple ordered list of `ArrangementSlot(sceneIndex, bars, fillOverride)` (max 16 slots) shown as a horizontal strip in the bottom sheet. At the end it either loops or stops (`arrangementLoop`).
* Toggling **Arrange mode** makes the transport follow the list. Slot changes go through the normal quantized-switch path, including fills and tempo glides.
* Tapping a scene manually while arranging enters **Live override**: the arrangement pauses at its current slot, and a "Resume arrangement" chip appears.
* In Pocket Mode with Arrange mode on, earbud `NEXT` / `PREVIOUS` skip arrangement slots instead of cycling scenes.
