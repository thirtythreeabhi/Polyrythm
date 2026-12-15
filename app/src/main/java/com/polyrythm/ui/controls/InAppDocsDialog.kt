package com.polyrythm.ui.controls

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.polyrythm.ui.theme.PolyColors

private enum class DocsSection(val label: String) {
    SHAPES("Circles & Shapes"),
    CHANGES("Why It Changes"),
    GESTURES("Gestures"),
    CONTROLS("Controls & Pro")
}

private data class DocEntry(val title: String, val body: String)

/**
 * In-app reference guide explaining the canvas visuals, gestures,
 * pattern evolution settings (e.g., Pattern Drift), and Pro controls.
 */
@Composable
fun InAppDocsDialog(
    onDismiss: () -> Unit,
    onReplayTutorial: () -> Unit
) {
    val palette = PolyColors.palette
    var selectedSection by remember { mutableStateOf(DocsSection.SHAPES) }

    val entries = remember(selectedSection) {
        when (selectedSection) {
            DocsSection.SHAPES -> listOf(
                DocEntry(
                    "Concentric Rings",
                    "Each circle is an independent rhythm track (ring). Inner-to-outer rings play simultaneously to form a polyrhythm."
                ),
                DocEntry(
                    "Dots & Inscribed Shapes",
                    "Small dots around a ring are its total steps (N). Larger markers are active hits (K), connected by a polygon shape. Changing hits or rotation reshapes or turns the polygon."
                ),
                DocEntry(
                    "Playhead Comet",
                    "The moving dot with a fading tail shows where playback currently is in that ring's loop. The polygon itself stays still unless rotated or mutated."
                ),
                DocEntry(
                    "Lock Glyph & Pan Tick",
                    "A small circle at 12 o'clock means the ring is locked against automatic changes. The tick mark near 6 o'clock shows its left/right stereo pan."
                ),
                DocEntry(
                    "Polyrhythm Phasing",
                    "Rings with different step counts or clock multipliers (like 3 against 4) finish their loops at different times, so their hits naturally shift relative to each other before realigning."
                )
            )
            DocsSection.CHANGES -> listOf(
                DocEntry(
                    "Pattern Drift (Pro Tab)",
                    "When Pattern Drift is above 0, one unlocked ring randomly shifts its rotation or hit count at bar boundaries. Set Pattern Drift to 0 if you want one steady polyrhythm that never changes."
                ),
                DocEntry(
                    "Locking Rings",
                    "Long-press a ring (or tap LOCK in the ring popover) to protect it from Pattern Drift, Mutate, and Scene Morph."
                ),
                DocEntry(
                    "Fills (Rotation Sweep / Density / Ratchet)",
                    "Triggering a Fill temporarily alters the beat for one bar. Rotation Sweep shifts hit positions on each beat; set Fill to None for an unchanging loop."
                ),
                DocEntry(
                    "Arrangement & Scene Morph",
                    "Arrangement automatically advances through Scenes A–D after a set number of bars. Scene Morph blends between two scenes. Turn off Arrangement and keep Morph at 0 to stay on one pattern."
                ),
                DocEntry(
                    "Probability & Conditions",
                    "In the Pro tab, per-ring Probability below 100% or Trig Conditions (like 1:2 cycles or neighbor triggers) can skip hits on certain loops."
                )
            )
            DocsSection.GESTURES -> listOf(
                DocEntry(
                    "Drag In / Out on a Ring",
                    "Changes the number of active hits (K), reshaping the polygon."
                ),
                DocEntry(
                    "Spin Around a Ring",
                    "Dragging along the circle rotates the pattern (turns the shape) without changing the number of hits."
                ),
                DocEntry(
                    "Tap / Double-Tap a Ring",
                    "Single tap selects the ring (or toggles individual steps when in Manual pattern mode). Double-tap mutes or unmutes the ring."
                ),
                DocEntry(
                    "Long-Press a Ring",
                    "Opens the quick popover to adjust total steps (N), clock speed multiplier, Solo, Lock, and Link Group."
                ),
                DocEntry(
                    "Two-Finger Tap & Top Bar",
                    "Two-finger tap anywhere on the canvas toggles Play/Pause. Drag up/down on the BPM badge in the top bar to adjust tempo."
                )
            )
            DocsSection.CONTROLS -> listOf(
                DocEntry(
                    "Scene Switcher (A–D) & Morph",
                    "Tap A–D to switch patterns on the next bar, or long-press a slot to copy/paste. Use the Morph slider to blend between scenes."
                ),
                DocEntry(
                    "Mutate & Undo",
                    "Tap the dice icon to generate a variation of unlocked rings. Tap Undo (or long-press Undo to scrub) to step back through edits."
                ),
                DocEntry(
                    "Bottom Sheet: Voice, Scale, Mix, XY",
                    "Tap the up-arrow in the bottom bar for sound synthesis (Voice), musical scale/root note (Scale), levels/pan/reverb (Mix), and live filter/timbre control (XY Pad)."
                ),
                DocEntry(
                    "Bottom Sheet: Pro & Arrangement",
                    "Pro lets you switch between Euclidean, Golden, and Manual patterns, add accents, Micro-Drift timing humanization, Ducking, Ring Mod, Pattern Drift, and Fills."
                ),
                DocEntry(
                    "Menu (Tune Icon)",
                    "Save/load projects, import or copy compact rhythm notation (like E(5,8)), export WAV/MIDI/Video, and configure audio/display settings."
                )
            )
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("In-App Guide") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    DocsSection.entries.forEach { section ->
                        FilterChip(
                            selected = selectedSection == section,
                            onClick = { selectedSection = section },
                            label = { Text(section.label) }
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    entries.forEach { entry ->
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = entry.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.ink
                            )
                            Text(
                                text = entry.body,
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkMuted
                            )
                        }
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = {
                onDismiss()
                onReplayTutorial()
            }) {
                Text("Replay Gesture Guide")
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}
