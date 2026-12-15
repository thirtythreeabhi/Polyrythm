# Polyrythm — Visual Design, Screen Layout & Gestures

> Part of the Polyrythm spec. See [`spec.md`](spec.md) for the overview, data models (§7) and document map.

## 3. Visual Design System & Kinetic Feedback

### Aesthetic Direction
Avoid generic dark-mode neon synth UIs. Use a **high-contrast, light-mode tactile aesthetic** inspired by matte drafting paper, Risograph print ink, and precision mechanical instruments.

### Color Themes
1. **Drafting Table (Default):**
   * Background: Warm off-white paper (`#F4F1EA`) with subtle millimeter tick marks (`#1A1A1A` at 8% alpha).
   * Ink / Primary Lines: India-ink black (`#1A1A1A`).
   * Ring Accents: Terracotta (`#D9534F`), Cobalt (`#2B59C3`), Ochre (`#D4A017`), Forest (`#2E6F40`), Plum (`#7D4E7D`), Slate (`#4A6B82`).
   * Typography: Crisp monospace (e.g., `JetBrains Mono` / `Roboto Mono`) with `tabular-nums` for all numeric parameters ($K$, $N$, $R$, BPM).
2. **Risograph:**
   * Subtle procedural paper-grain shader/overlay (`2–4%` opacity).
   * High-velocity hits (`velocity > 0.75`) trigger a brief chromatic/misregistered ink-channel shadow offset (`2dp–4dp` decay over `120ms`).
   * Overlapping polygons use `BlendMode.Multiply` for authentic overprint ink darkening.
3. **Zen / Watch Mode** (a display *mode*, orthogonal to the theme — it is the `isZenMode` flag, not a `VisualTheme` value):
   * Toggled by the Zen icon in the Top Bar, or by a **2-finger tap** anywhere on the canvas (a 2-finger tap can't be confused with the 1-finger ring-select tap in §4). Exit with another 2-finger tap, or by tapping the top 10% zone, which reveals the Top Bar for `3s`. Entering Zen mode hides all HUD elements, leaving only the morphing polygons, ripples, and center scope full-screen.

### Canvas Geometry & Ring Layout
* **Coordinate Space:** Centered square bounding box $S = \min(\text{width}, \text{height}) - 24\text{dp}$ padding.
* **Center Hub Radius:** $r_{\text{hub}} = 0.14 \cdot S$ (reserved for the audio-reactive Lissajous/radial scope).
* **Concentric Ring Radii:** For $M$ = `ringCount` $\in [3..6]$ active rings (default 4; changed via +/− ring controls in the bottom sheet; rings beyond `ringCount` keep their state but are hidden and silent; removing a ring requires confirmation unless it is empty/muted), ring $i$ sits at evenly spaced radii from $r_{\text{inner}} = 0.22 \cdot S$ to $r_{\text{outer}} = 0.46 \cdot S$.
* **Step Node Placement:** Step $j \in [0, N-1]$ sits at angle $\theta_j = -\frac{\pi}{2} + \frac{2\pi j}{N}$ (12 o'clock = step 0, progressing clockwise).

### Core Visual Mechanics & Animation Budgets
* **Concentric Rings:** 3 to 4 concentric rings by default (expandable up to 6). Each ring represents one voice/track.
* **Inscribed Polygons:** Connect all active hit nodes on a ring in angular order with straight lines (e.g., 3 hits = triangle, 5 hits = pentagon; 1 hit = radial spoke to hub; 2 hits = diameter chord). When $K$, $N$, or $R$ changes, vertices smoothly interpolate using spring physics (`stiffness = Spring.StiffnessMediumLow`, `dampingRatio = 0.72f`).
* **Physical "Pluck" Animations:**
  * A sweeping playhead (global or per-ring if polymetric/multiplied) physically strikes each active node.
  * On impact, the two polygon edges adjacent to the struck vertex vibrate like taut strings: midpoint normal displacement $d(t) = A \cdot e^{-t / \tau} \sin(2\pi f t)$ with $f \approx 24\text{Hz}$, $\tau \approx 80\text{ms}$ (fully settled by `250ms`), amplitude $A$ scaled by velocity.
  * Active hits emit a concentric ink-ripple whose max radius (`10dp..24dp`) and stroke fade scale with note velocity.
* **Convergence Bridges:** Whenever 2 or more rings trigger within a `12ms` coincidence window, draw a sharp, momentary geometric line connecting those active nodes across the rings (fades over `180ms`).
* **Audio-Reactive Center Hub:** The inner dead-space renders a live radial waveform or Lissajous scope from the 64-sample audio telemetry buffer.
* **Zero-Clutter Parameter Indicators:**
  * **Probability:** Solid filled node = `100%`; partially filled arc or halftone-dotted node = `< 100%`.
  * **Accent Sub-Ring:** Accented hits render with a crisp double-ring halo.
  * **Muted Ring:** Fades to `30%` alpha with a dashed stroke (`PathEffect.dashPathEffect`).
  * **Locked Ring:** Displays a minimal geometric padlock glyph on the ring's 12 o'clock anchor.
  * **Filter Cutoff:** Lowering the low-pass filter subtly thickens/softens the ring's stroke weight (`1.5dp -> 3.5dp`).
  * **Ring Volume:** Stroke weight is reserved for filter cutoff, so volume maps to **node radius** (`3dp -> 7dp`) and **polygon edge alpha** (`0.5 -> 1.0`). The mix can be read at a glance without clashing with the filter cue.
  * **Stereo Position:** A short ink tick at the ring's 6 o'clock position, shifted toward screen-left/right by the ring's *effective* pan (including auto-pan spread), up to `±20°` along the ring. The 12 o'clock anchor stays reserved for the lock glyph.
* **Phase-Trail Comet:** Each playhead leaves a fading arc behind it along its ring (alpha `0.5 -> 0`). The trail covers a fixed *time* window (`~90ms` of travel), so rings with faster `clockMultiplier` or smaller $N$ get visibly longer trails and polymetric speed differences are readable. Drawn as one `Path` per ring with a pre-baked alpha ramp (max 24 segments) to stay inside the frame budget.
* **Symmetry Badge:** For the selected ring, show the pattern's rotational symmetry order as `Cₙ` (largest $n>1$ such that rotating by $N/n$ steps maps the pattern onto itself; for Euclidean rings this is $\gcd(K,N)$), upgraded to `Dₙ` if the pattern is also mirror-symmetric about some axis. Computed by brute force over divisors/axes of $N$ (≤ 32, trivial cost), re-evaluated only on parameter change. Shown in the contextual `E(K,N,R)` pill and the Ring Inspector; hidden when no symmetry exists or $K = 0$.
* **Haptic Rhythm Mirroring (accessibility / silent mode):** Optional, off by default. The *selected* ring's hits are mirrored as short vibrations (`VibrationEffect.createOneShot`, 8–12ms, amplitude scaled by velocity; `PRIMITIVE_TICK` where available). Driven from the telemetry ring buffer on the UI side, so it is **not** sample-accurate (vibrator latency is 10–50ms and varies by device): treat it as a feel aid, not a timing reference. Rate-limited to ≥ 40ms between pulses and suppressed during active drag gestures so it never masks gesture haptics.
* **Idle Dimming:** While playing, after `idleDimSeconds` (default `45s`, `0` = off) with no touch, the HUD fades to `40%` alpha and the canvas drops to `30fps` with simplified effects (no comet trails, ripples at half radius, scope at half resolution). Audio is unaffected. The **first touch after dimming only wakes the UI** and is not passed to the gesture state machine, so a pocket brush can't edit a ring. Whether the screen stays on follows the user's "keep screen on" setting; otherwise the system timeout applies and Pocket Mode takes over.
* **Deterministic Animation State:** Every animation (springs, plucks, ripples, bridges, trails) is a pure function of `(audioSampleTime, triggerEventHistory, parameterState)`, not of wall-clock frame callbacks. Live mode feeds it from `withFrameNanos` mapped to the latency-compensated audio clock; offline video export ([§6](spec-audio.md)) feeds it exact frame timestamps. The same drawing code (written against `DrawScope`) renders on-screen and offscreen via `CanvasDrawScope` into an `ImageBitmap`.

---

## 4. Screen Layout & One-Handed Gestures

### Vertical Screen Zones
1. **Top Bar (10%):** Minimalist HUD—BPM (tap-tempo enabled + swipe up/down for fine adjustment), Scale/Key/Chord badge, Theme/Zen toggle, and Export/Settings icon.
2. **Interactive Canvas (65%):** Full-bleed concentric Euclidean rings + center audio scope + floating contextual parameter pill (`E(K, N, R)` readout) when dragging.
3. **Thumb Zone / Bottom Bar (25%):**
   * Transport: Play/Pause, Tap Tempo / Reset Phase.
   * **4-Slot Scene Switcher (`A | B | C | D`)** whose slots show **live polygon thumbnails** (ring polygons only, ring colors, no animation; ≥ 48dp touch targets; cached `ImageBitmap` re-rendered on a 250ms debounce after the scene changes; the active slot gets an ink outline and the morph target a dashed one), with horizontal **Scene Morph Slider** directly below.
   * **Smart Mutate (Dice) button** with long-press mode selector (*Rhythm / Pitch / Full*) and **Undo** button (tap = undo one step; hold + slide horizontally = scrub through history, [§6](spec-audio.md)).
   * Expandable bottom sheet/drawer for Voice Picker, Scale/Chord Progression, Ring Mix/Filter/Probability/Swing, and **XY Performance FX Pad**.

### Direct-Manipulation Gesture State Machine (On Canvas)
To prevent accidental parameter changes during bumpy metro rides, gestures follow a strict **axis-locked state machine**:
1. **Hit-Testing:** On `ACTION_DOWN`, compute polar coordinates $(r, \theta)$ from canvas center. Select the ring whose radius $r_i$ minimizes $|r - r_i|$, provided $|r - r_i| \le \text{hitBand}$ (at least `20dp` or half the inter-ring spacing).
2. **Tap (< `touchSlop`, < `250ms`):** Selects the ring as the active focus (highlights ring, updates bottom contextual controls).
3. **Double-Tap:** Instant Mute / Unmute (with distinct low haptic thud).
4. **Long-Press (`400ms`, < `touchSlop`):** Opens a compact thumb-reachable radial/arc popover right near the touch point for **Step Count $N \in [1..32]$**, **Clock Multiplier**, **Solo**, **Lock**, and **Link** (ratio-lock with other rings, [§5](spec-rhythm.md)).
5. **Axis-Locked Drag (once movement > `touchSlop`):**
   * Project the displacement vector onto the radial unit vector $\hat{r}$ and tangential unit vector $\hat{\theta}$ at the touch point.
   * **If $|\Delta \cdot \hat{\theta}| > |\Delta \cdot \hat{r}|$ (Tangential Spin):** Locks to **Phase Rotation ($R$)** mode. Every $\frac{2\pi}{N}$ radians (clamped to a comfortable minimum arc of `14dp` per step) increments/decrements $R$ and fires a crisp haptic tick (`HapticFeedbackType.TextHandleMove` / `VibrationEffect.EFFECT_TICK`).
   * **If $|\Delta \cdot \hat{r}| \ge |\Delta \cdot \hat{\theta}|$ (Radial Drag):** Locks to **Pulse Count ($K$)** mode. Every `16dp` of outward/inward drag increments/decrements $K \in [0, N]$ with a medium haptic click.

### Haptic Vocabulary
Every gesture outcome has **one** distinct, learnable haptic so the app can be operated eyes-free on a moving train. API 30/31 composition primitives are used where available, with the listed fallback on `minSdk 26` (`createOneShot(durationMs, amplitude)`; devices without `hasAmplitudeControl()` use duration only).

| Event | Primary (API 31+) | Fallback |
| :--- | :--- | :--- |
| $R$ step (tangential spin) | `PRIMITIVE_TICK` (0.6) | `EFFECT_TICK` / `8ms` |
| $K$ step (radial drag) | `PRIMITIVE_CLICK` (0.8) | `EFFECT_CLICK` / `14ms` |
| Range boundary ($K = 0$, $K = N$, $R$ wraps to 0) | `PRIMITIVE_CLICK` (1.0) ×2 | `EFFECT_DOUBLE_CLICK` |
| Ring selected (tap) | `PRIMITIVE_LOW_TICK` (0.5) | `6ms` @ low amplitude |
| Mute | `PRIMITIVE_THUD` (1.0) | `30ms` @ 180 |
| Unmute | `PRIMITIVE_QUICK_RISE` (0.7) | `EFFECT_TICK` ×2 |
| Lock / Unlock | `PRIMITIVE_LOW_TICK` ×2 / ×1 | `10ms` ×2 / ×1 |
| Long-press popover opens | `HapticFeedbackConstants.LONG_PRESS` | same |
| Scene queued | `PRIMITIVE_CLICK` (0.5) | `EFFECT_CLICK` |
| Scene actually switches (bar boundary) | `PRIMITIVE_CLICK` (1.0) | `EFFECT_HEAVY_CLICK` |
| Mutate | `PRIMITIVE_SPIN` (0.8) | `EFFECT_HEAVY_CLICK` |
| Undo / scrub step | `PRIMITIVE_QUICK_FALL` (0.5) / `PRIMITIVE_TICK` (0.4) | `EFFECT_TICK` |

* A global `hapticIntensity` setting (`OFF` / `LOW` / `FULL`) scales all amplitudes. `OFF` also disables haptic mirroring.
* Gesture haptics always win: haptic mirroring (§3) and scene-switch haptics are suppressed while a finger is down.
