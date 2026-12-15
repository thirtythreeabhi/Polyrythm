package com.polyrythm.ui.controls

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.polyrythm.audio.SequencerKernel
import com.polyrythm.data.HistoryEntry
import com.polyrythm.engine.*
import com.polyrythm.ui.canvas.*
import com.polyrythm.ui.theme.PolyColors
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun MainScreen(vm: SequencerViewModel, incomingImportText: String? = null) {
    val state by vm.state.collectAsState()
    val settings by vm.settings.collectAsState()
    val queuedScene by vm.queuedSceneIndex.collectAsState()
    val arrangementPausedOverride by vm.arrangementPausedOverride.collectAsState()
    val projects by vm.projects.collectAsState()
    val history by vm.history.collectAsState()
    val statusMsg by vm.statusMessage.collectAsState()
    val clipboard = LocalClipboardManager.current

    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    var lastTouchMs by remember { mutableStateOf(System.currentTimeMillis()) }
    var ringPhases by remember { mutableStateOf(FloatArray(SequencerKernel.MAX_RINGS)) }
    var waveform64 by remember { mutableStateOf(FloatArray(SequencerKernel.TELEMETRY_WAVE_SIZE)) }

    var showInspectorSheet by remember { mutableStateOf(false) }
    var showExportImportDialog by remember { mutableStateOf(incomingImportText != null) }
    var showDocsDialog by remember { mutableStateOf(false) }
    var showMutateMenu by remember { mutableStateOf(false) }
    var longPressRing by remember { mutableStateOf<Int?>(null) }
    var isScrubbingUndo by remember { mutableStateOf(false) }
    var scrubIndex by remember { mutableStateOf(0) }
    var zenBarVisible by remember { mutableStateOf(false) }
    var tutorialStep by remember(settings.hasSeenTutorial) {
        mutableStateOf(if (settings.hasSeenTutorial) -1 else 0)
    }
    var dragOverlayRing by remember { mutableStateOf(-1) }
    var dragOverlayAxis by remember { mutableStateOf(GestureGeometry.DragAxis.NONE) }

    val isDimmed = state.isPlaying &&
        settings.idleDimSeconds > 0 &&
        (nowMs - lastTouchMs) > settings.idleDimSeconds * 1000L

    // Telemetry + animation frame loop
    LaunchedEffect(state.isPlaying, isDimmed) {
        val drained = ArrayList<AudioTriggerEvent>(16)
        while (true) {
            nowMs = System.currentTimeMillis()
            if (state.isPlaying) {
                ringPhases = vm.audioEngine.latestRingPhases
                waveform64 = vm.audioEngine.latestWaveform64
                drained.clear()
                vm.audioEngine.drainTriggers(drained)
                if (drained.isNotEmpty()) {
                    for (evt in drained) {
                        vm.ripples.add(
                            ActiveRipple(
                                ringId = evt.ringId,
                                stepIndex = evt.stepIndex,
                                createdMs = nowMs,
                                velocity = evt.velocity,
                                isSuppressed = evt.isSuppressed
                            )
                        )
                        if (settings.hapticMirroring && evt.ringId == state.selectedRingId && !evt.isSuppressed) {
                            vm.haptics.mirrorHit(evt.velocity, settings.hapticIntensity, nowMs)
                        }
                    }
                    val nonSuppressed = drained.filter { !it.isSuppressed }
                    if (nonSuppressed.size >= 2) {
                        vm.bridges.add(
                            ActiveBridge(
                                points = nonSuppressed.map { it.ringId to it.stepIndex }.distinctBy { it.first },
                                createdMs = nowMs
                            )
                        )
                    }
                    while (vm.ripples.size > 48) vm.ripples.removeAt(0)
                    while (vm.bridges.size > 16) vm.bridges.removeAt(0)
                }
            }
            delay(if (isDimmed) 33L else 16L)
        }
    }

    val canvasState = remember(state, isScrubbingUndo, scrubIndex) {
        if (isScrubbingUndo) vm.undoStack.peekAt(scrubIndex) ?: state else state
    }
    val activeScene = canvasState.scenes.getOrNull(canvasState.activeSceneIndex) ?: return
    val selectedRing = activeScene.rings.getOrNull(canvasState.selectedRingId) ?: activeScene.rings.first()
    val selectedPattern = remember(selectedRing) { Bjorklund.patternForRing(selectedRing) }
    val symmetryBadge = remember(selectedPattern) { Bjorklund.symmetryLabel(selectedPattern) }

    // Cached 128x128 polygon thumbnails per scene (debounced 250ms)
    val palette = PolyColors.palette
    val thumbnails = remember { mutableStateMapOf<Int, ImageBitmap>() }
    LaunchedEffect(state.scenes, state.ringCount, palette) {
        delay(250)
        state.scenes.forEachIndexed { idx, sc ->
            thumbnails[idx] = renderSceneThumbnailBitmap(sc, state.ringCount, 128, palette)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.paperBg)
            .systemBarsPadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // 1. TOP BAR (10%)
            if (!settings.isZenMode || zenBarVisible) {
                TopHudBar(
                    bpm = activeScene.bpm ?: state.bpm,
                    scale = state.scale,
                    tuning = state.tuning,
                    theme = settings.theme,
                    colorMode = settings.colorMode,
                    isZen = settings.isZenMode,
                    isDimmed = isDimmed,
                    onBpmDelta = { delta ->
                        lastTouchMs = System.currentTimeMillis()
                        vm.setBpm((activeScene.bpm ?: state.bpm) + delta)
                    },
                    onCycleColorMode = {
                        val next = when (settings.colorMode) {
                            ColorMode.SYSTEM -> ColorMode.DARK
                            ColorMode.DARK -> ColorMode.LIGHT
                            ColorMode.LIGHT -> ColorMode.SYSTEM
                        }
                        vm.updateSettings { it.copy(colorMode = next) }
                    },
                    onToggleTheme = {
                        val next = if (settings.theme == VisualTheme.DRAFTING_TABLE) {
                            VisualTheme.RISOGRAPH
                        } else VisualTheme.DRAFTING_TABLE
                        vm.updateSettings { it.copy(theme = next) }
                    },
                    onToggleZen = {
                        vm.updateSettings { it.copy(isZenMode = !it.isZenMode) }
                    },
                    onShowHelp = { showDocsDialog = true },
                    onOpenMenu = { showExportImportDialog = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(0.10f)
                )
            }

            // 2. INTERACTIVE CANVAS (65% or full-screen in Zen Mode)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(if (settings.isZenMode) 1.0f else 0.65f)
            ) {
                PolyrhythmCanvas(
                    state = canvasState,
                    settings = settings,
                    ringPhases = ringPhases,
                    waveform64 = waveform64,
                    ripples = vm.ripples,
                    bridges = vm.bridges,
                    nowMs = nowMs,
                    isDimmed = isDimmed,
                    onWakeFromDim = { lastTouchMs = System.currentTimeMillis() },
                    onSelectRing = { id ->
                        lastTouchMs = System.currentTimeMillis()
                        vm.selectRing(id)
                    },
                    onToggleMute = { id ->
                        lastTouchMs = System.currentTimeMillis()
                        vm.toggleMute(id)
                    },
                    onToggleManualNode = { id, step ->
                        lastTouchMs = System.currentTimeMillis()
                        vm.toggleManualNode(id, step)
                    },
                    onDeltaRotation = { id, d ->
                        lastTouchMs = System.currentTimeMillis()
                        vm.deltaRotation(id, d)
                        if (tutorialStep == 1) tutorialStep = 2
                    },
                    onDeltaPulses = { id, d ->
                        lastTouchMs = System.currentTimeMillis()
                        vm.deltaPulses(id, d)
                        if (tutorialStep == 0) tutorialStep = 1
                    },
                    onLongPressRing = { id, _ ->
                        lastTouchMs = System.currentTimeMillis()
                        vm.haptics.trigger(HapticEvent.LONG_PRESS_OPEN, settings.hapticIntensity)
                        longPressRing = id
                        if (tutorialStep == 2) {
                            tutorialStep = -1
                            vm.updateSettings { it.copy(hasSeenTutorial = true) }
                        }
                    },
                    onTwoFingerTap = {
                        lastTouchMs = System.currentTimeMillis()
                        vm.updateSettings { it.copy(isZenMode = !it.isZenMode) }
                    },
                    onFingerStateChanged = { down ->
                        vm.haptics.isFingerDown = down
                        if (down) lastTouchMs = System.currentTimeMillis()
                    },
                    onDragAxisChanged = { rId, axis ->
                        dragOverlayRing = rId
                        dragOverlayAxis = axis
                    }
                )

                // Contextual E(K,N,R) + Symmetry + Ring Count pill
                if (!settings.isZenMode) {
                    val accentColor = palette.ringAccents[selectedRing.id % palette.ringAccents.size]
                    Surface(
                        color = palette.paperSurface.copy(alpha = 0.92f),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 8.dp)
                            .border(1.dp, accentColor, RoundedCornerShape(16.dp))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "R${selectedRing.id + 1} · ${selectedRing.voiceType.displayName} · ${selectedRing.pulses}/${selectedRing.steps} hits · rot ${selectedRing.rotation}",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.ink
                            )
                            if (symmetryBadge != null) {
                                Text(
                                    text = symmetryBadge,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = accentColor
                                )
                            }
                            Text(
                                text = "−",
                                style = MaterialTheme.typography.titleMedium,
                                color = palette.ink,
                                modifier = Modifier
                                    .clickable { vm.setRingCount(state.ringCount - 1) }
                                    .padding(horizontal = 4.dp)
                            )
                            Text(
                                text = "${state.ringCount}R",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.ink
                            )
                            Text(
                                text = "+",
                                style = MaterialTheme.typography.titleMedium,
                                color = palette.ink,
                                modifier = Modifier
                                    .clickable { vm.setRingCount(state.ringCount + 1) }
                                    .padding(horizontal = 4.dp)
                            )
                            if (arrangementPausedOverride && state.arrangementEnabled) {
                                AssistChip(
                                    onClick = { vm.resumeArrangement() },
                                    label = { Text("Resume Arr", style = MaterialTheme.typography.labelSmall) }
                                )
                            }
                        }
                    }
                } else if (!zenBarVisible) {
                    // Invisible top 10% tap target to reveal Top Bar in Zen Mode (§3)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(56.dp)
                            .align(Alignment.TopCenter)
                            .clickable { zenBarVisible = true }
                    )
                }

                // Live Drag Axis & Value Overlay
                if (!settings.isZenMode && dragOverlayRing >= 0 && dragOverlayAxis != GestureGeometry.DragAxis.NONE) {
                    val dr = activeScene.rings.getOrNull(dragOverlayRing)
                    if (dr != null) {
                        Surface(
                            color = palette.ink.copy(alpha = 0.88f),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 12.dp)
                        ) {
                            val label = if (dragOverlayAxis == GestureGeometry.DragAxis.RADIAL_K) {
                                "PULSES: ${dr.pulses} / ${dr.steps}"
                            } else {
                                "ROTATE: ${dr.rotation}"
                            }
                            Text(
                                text = label,
                                style = MaterialTheme.typography.titleMedium,
                                color = palette.paperBg,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                            )
                        }
                    }
                }

                // Interactive 3-Step Gesture Coachmark (§9)
                if (!settings.isZenMode && tutorialStep in 0..2) {
                    val prompt = when (tutorialStep) {
                        0 -> "1/3 · Drag outward or inward on a ring to add/remove hits"
                        1 -> "2/3 · Spin around a ring to rotate the rhythm"
                        else -> "3/3 · Long-press a ring for steps, speed, solo & lock"
                    }
                    Surface(
                        color = palette.paperSurface.copy(alpha = 0.96f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                            .border(1.5.dp, palette.ink, RoundedCornerShape(12.dp))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = prompt,
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.ink,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = {
                                tutorialStep = -1
                                vm.updateSettings { it.copy(hasSeenTutorial = true) }
                            }) {
                                Text("Skip")
                            }
                        }
                    }
                }

                // Long-press quick popover for N, Multiplier, Solo, Lock, Link
                longPressRing?.let { rId ->
                    val r = activeScene.rings.getOrNull(rId)
                    if (r != null) {
                        RingQuickPopover(
                            ring = r,
                            onDismiss = { longPressRing = null },
                            onStepsChange = { newN -> vm.setStepsWithLink(rId, newN) },
                            onMultiplierChange = { mult -> vm.updateActiveRing(rId, true) { it.copy(clockMultiplier = mult) } },
                            onToggleSolo = { vm.updateActiveRing(rId, true) { it.copy(isSoloed = !it.isSoloed) } },
                            onToggleLock = { vm.toggleLock(rId) },
                            onToggleLink = {
                                vm.updateActiveRing(rId, true) {
                                    it.copy(linkGroup = if (it.linkGroup == null) 1 else null)
                                }
                            }
                        )
                    }
                }
            }

            // 3. THUMB ZONE / BOTTOM BAR (25%)
            if (!settings.isZenMode) {
                ThumbZoneControls(
                    state = state,
                    queuedSceneIndex = queuedScene,
                    thumbnails = thumbnails,
                    isDimmed = isDimmed,
                    canUndo = vm.undoStack.canUndo,
                    isScrubbingUndo = isScrubbingUndo,
                    scrubIndex = scrubIndex,
                    undoCount = vm.undoStack.count,
                    onTogglePlay = {
                        lastTouchMs = System.currentTimeMillis()
                        vm.togglePlayPause()
                    },
                    onTapTempo = {
                        lastTouchMs = System.currentTimeMillis()
                        vm.tapTempo()
                    },
                    onSelectScene = { idx ->
                        lastTouchMs = System.currentTimeMillis()
                        vm.queueSceneSwitch(idx)
                    },
                    onMorphChange = { targetIdx, amount ->
                        lastTouchMs = System.currentTimeMillis()
                        vm.setMorph(targetIdx, amount)
                    },
                    onMutateTap = {
                        lastTouchMs = System.currentTimeMillis()
                        vm.mutate(MutateMode.FULL)
                    },
                    onMutateLongPress = { showMutateMenu = true },
                    onUndoTap = {
                        lastTouchMs = System.currentTimeMillis()
                        vm.undo()
                    },
                    onUndoScrubStart = {
                        isScrubbingUndo = true
                        scrubIndex = vm.undoStack.currentCursor
                    },
                    onUndoScrubDelta = { delta ->
                        if (vm.undoStack.count > 0) {
                            val next = (scrubIndex + delta).coerceIn(0, vm.undoStack.count - 1)
                            if (next != scrubIndex) {
                                scrubIndex = next
                                vm.haptics.trigger(HapticEvent.SCRUB_TICK, settings.hapticIntensity)
                            }
                        }
                    },
                    onUndoScrubEnd = {
                        if (isScrubbingUndo) {
                            vm.commitUndoScrub(scrubIndex)
                            isScrubbingUndo = false
                        }
                    },
                    onOpenSheet = { showInspectorSheet = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(0.25f)
                )
            }
        }

        // Mutate mode dropdown
        if (showMutateMenu) {
            AlertDialog(
                onDismissRequest = { showMutateMenu = false },
                title = { Text("Smart Mutate Mode") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        MutateMode.entries.forEach { mode ->
                            OutlinedButton(
                                onClick = {
                                    vm.mutate(mode)
                                    showMutateMenu = false
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(mode.name)
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showMutateMenu = false }) { Text("Close") }
                }
            )
        }

        // Status snackbar toast
        statusMsg?.let { msg ->
            LaunchedEffect(msg) {
                delay(2500)
                vm.clearStatus()
            }
            Surface(
                color = palette.ink,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 16.dp)
            ) {
                Text(
                    text = msg,
                    color = palette.paperBg,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
        }
    }

    if (zenBarVisible) {
        LaunchedEffect(Unit) {
            delay(3000)
            zenBarVisible = false
        }
    }

    // Expandable Bottom Sheet: Voice / Scale / Mix / XY Pad / Arrangement
    if (showInspectorSheet) {
        ModalBottomSheet(
            onDismissRequest = { showInspectorSheet = false },
            containerColor = palette.paperBg
        ) {
            InspectorBottomSheetContent(
                state = state,
                ring = selectedRing,
                onUpdateRing = { transform -> vm.updateActiveRing(selectedRing.id, true, transform) },
                onEnterManual = { vm.enterManualSource(selectedRing.id) },
                onScaleChange = { s, r, t, c -> vm.setScale(s, r, t, c) },
                onFxXY = { x, y -> vm.setFxXY(x, y) },
                onRingCountChange = { vm.setRingCount(it) },
                onDriftChange = { vm.setDrift(it) },
                onFillChange = { vm.setActiveSceneFill(it) },
                onToggleArrangement = { vm.toggleArrangement(it) },
                onAddArrangementSlot = { sIdx -> vm.addArrangementSlot(sIdx) },
                onRemoveArrangementSlot = { idx -> vm.removeArrangementSlot(idx) }
            )
        }
    }

    // Export / Notation Import / Projects / History / Settings Dialog
    if (showExportImportDialog) {
        ExportProjectsDialog(
            state = state,
            settings = settings,
            projects = projects,
            history = history,
            initialImportText = incomingImportText ?: NotationParser.formatFullText(activeScene, state.ringCount),
            onDismiss = { showExportImportDialog = false },
            onExportWav = { vm.exportWav(4) },
            onExportStems = { vm.exportWavStems(4) },
            onExportMidi = { vm.exportMidi(4) },
            onExportVideo = { vm.exportVideo(2) },
            onCopyNotation = {
                clipboard.setText(AnnotatedString(NotationParser.formatFullText(activeScene, state.ringCount)))
            },
            onImportNotation = { text -> vm.importNotation(text) },
            onSaveProject = { name, setlist -> vm.saveProject(name, setlist) },
            onLoadProject = { vm.loadProject(it) },
            onLoadFactoryPreset = { vm.loadFactoryScene(it) },
            onRestoreHistory = { vm.restoreHistoryEntry(it) },
            onUpdateSettings = { vm.updateSettings(it) }
        )
    }

    // In-App Docs / Guide Dialog
    if (showDocsDialog) {
        InAppDocsDialog(
            onDismiss = { showDocsDialog = false },
            onReplayTutorial = { tutorialStep = 0 }
        )
    }
}

@Composable
private fun TopHudBar(
    bpm: Float,
    scale: ScaleType,
    tuning: TuningSystem,
    theme: VisualTheme,
    colorMode: ColorMode,
    isZen: Boolean,
    isDimmed: Boolean,
    onBpmDelta: (Float) -> Unit,
    onCycleColorMode: () -> Unit,
    onToggleTheme: () -> Unit,
    onToggleZen: () -> Unit,
    onShowHelp: () -> Unit,
    onOpenMenu: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = PolyColors.palette
    Row(
        modifier = modifier
            .alpha(if (isDimmed) 0.4f else 1f)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        // BPM with swipe up/down
        Surface(
            color = palette.paperSurface,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.pointerInput(Unit) {
                detectDragGestures { _, dragAmount ->
                    if (kotlin.math.abs(dragAmount.y) > 2f) {
                        onBpmDelta(if (dragAmount.y < 0) 0.5f else -0.5f)
                    }
                }
            }
        ) {
            Text(
                text = "${bpm.roundToInt()} BPM",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
            )
        }

        Text(
            text = "${scale.displayName} · ${tuning.displayName}",
            style = MaterialTheme.typography.bodyMedium,
            color = palette.inkMuted
        )

        Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
            IconButton(onClick = onCycleColorMode) {
                Icon(
                    imageVector = when (colorMode) {
                        ColorMode.DARK -> Icons.Default.DarkMode
                        ColorMode.LIGHT -> Icons.Default.LightMode
                        ColorMode.SYSTEM -> Icons.Default.BrightnessAuto
                    },
                    contentDescription = "Color Mode"
                )
            }
            IconButton(onClick = onToggleTheme) {
                Icon(
                    imageVector = if (theme == VisualTheme.RISOGRAPH) Icons.Default.Grain else Icons.Default.GridOn,
                    contentDescription = "Theme"
                )
            }
            IconButton(onClick = onToggleZen) {
                Icon(
                    imageVector = if (isZen) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                    contentDescription = "Zen Mode"
                )
            }
            IconButton(onClick = onShowHelp) {
                Icon(imageVector = Icons.Default.HelpOutline, contentDescription = "In-App Guide")
            }
            IconButton(onClick = onOpenMenu) {
                Icon(imageVector = Icons.Default.Tune, contentDescription = "Export & Settings")
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ThumbZoneControls(
    state: SequencerState,
    queuedSceneIndex: Int?,
    thumbnails: Map<Int, ImageBitmap>,
    isDimmed: Boolean,
    canUndo: Boolean,
    isScrubbingUndo: Boolean,
    scrubIndex: Int,
    undoCount: Int,
    onTogglePlay: () -> Unit,
    onTapTempo: () -> Unit,
    onSelectScene: (Int) -> Unit,
    onMorphChange: (Int?, Float) -> Unit,
    onMutateTap: () -> Unit,
    onMutateLongPress: () -> Unit,
    onUndoTap: () -> Unit,
    onUndoScrubStart: () -> Unit,
    onUndoScrubDelta: (Int) -> Unit,
    onUndoScrubEnd: () -> Unit,
    onOpenSheet: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = PolyColors.palette
    Surface(
        color = palette.paperSurface,
        modifier = modifier.alpha(if (isDimmed) 0.4f else 1f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Transport and actions
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilledIconButton(
                        onClick = onTogglePlay,
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = palette.ink)
                    ) {
                        Icon(
                            imageVector = if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = "Play/Pause",
                            tint = palette.paperBg
                        )
                    }
                    OutlinedButton(
                        onClick = onTapTempo,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.height(40.dp)
                    ) {
                        Text("TAP", style = MaterialTheme.typography.labelSmall)
                    }
                }

                // Mutate, Undo, Sheet
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .combinedClickable(
                                onClick = onMutateTap,
                                onLongClick = onMutateLongPress
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Casino, contentDescription = "Mutate")
                    }

                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .pointerInput(undoCount) {
                                detectDragGestures(
                                    onDragStart = { onUndoScrubStart() },
                                    onDragEnd = { onUndoScrubEnd() },
                                    onDragCancel = { onUndoScrubEnd() },
                                    onDrag = { _, dragAmount ->
                                        if (kotlin.math.abs(dragAmount.x) > 14f) {
                                            onUndoScrubDelta(if (dragAmount.x > 0) 1 else -1)
                                        }
                                    }
                                )
                            }
                            .clickable(enabled = canUndo, onClick = onUndoTap),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.Undo,
                            contentDescription = "Undo",
                            tint = if (canUndo) palette.ink else palette.inkMuted.copy(alpha = 0.4f)
                        )
                    }

                    IconButton(onClick = onOpenSheet) {
                        Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Controls")
                    }
                }
            }

            // Scene switcher has its own row so all controls fit on narrow screens
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    state.scenes.forEachIndexed { idx, scene ->
                        val isActive = idx == state.activeSceneIndex
                        val isQueued = idx == queuedSceneIndex
                        val isTarget = idx == state.morphTargetSceneIndex
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .border(
                                    width = if (isActive) 2.dp else 1.dp,
                                    color = when {
                                        isActive -> palette.ink
                                        isQueued -> palette.ringAccents[0]
                                        isTarget -> palette.ringAccents[1]
                                        else -> palette.ink.copy(alpha = 0.25f)
                                    },
                                    shape = RoundedCornerShape(6.dp)
                                )
                                .clickable { onSelectScene(idx) },
                            contentAlignment = Alignment.Center
                        ) {
                            val bmp = thumbnails[idx]
                            if (bmp != null) {
                                Image(bitmap = bmp, contentDescription = scene.name, modifier = Modifier.fillMaxSize())
                            }
                            Text(
                                text = scene.id.toString(),
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.ink,
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(2.dp)
                            )
                        }
                    }
                }
            }

            // Row 2: Scene Morph Slider (or Undo Scrub indicator)
            if (isScrubbingUndo) {
                Text(
                    text = "UNDO SCRUB: ${scrubIndex + 1} / $undoCount",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                )
            } else {
                val targetIdx = state.morphTargetSceneIndex ?: ((state.activeSceneIndex + 1) % state.scenes.size)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "${state.scenes[state.activeSceneIndex].id}→${state.scenes[targetIdx].id}",
                        style = MaterialTheme.typography.labelSmall
                    )
                    Slider(
                        value = state.morphAmount,
                        onValueChange = { v -> onMorphChange(if (v <= 0.01f) null else targetIdx, v) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun RingQuickPopover(
    ring: RingState,
    onDismiss: () -> Unit,
    onStepsChange: (Int) -> Unit,
    onMultiplierChange: (ClockMultiplier) -> Unit,
    onToggleSolo: () -> Unit,
    onToggleLock: () -> Unit,
    onToggleLink: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Ring ${ring.id + 1} · N=${ring.steps}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Steps N: ${ring.steps}", style = MaterialTheme.typography.bodyMedium)
                Slider(
                    value = ring.steps.toFloat(),
                    onValueChange = { onStepsChange(it.roundToInt()) },
                    valueRange = 1f..32f
                )
                Text("Clock Multiplier", style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ClockMultiplier.entries.forEach { mult ->
                        FilterChip(
                            selected = ring.clockMultiplier == mult,
                            onClick = { onMultiplierChange(mult) },
                            label = { Text(mult.label, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = ring.isSoloed, onClick = onToggleSolo, label = { Text("SOLO") })
                    FilterChip(selected = ring.isLocked, onClick = onToggleLock, label = { Text("LOCK") })
                    FilterChip(selected = ring.linkGroup != null, onClick = onToggleLink, label = { Text("LINK") })
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}

@Composable
private fun InspectorBottomSheetContent(
    state: SequencerState,
    ring: RingState,
    onUpdateRing: ((RingState) -> RingState) -> Unit,
    onEnterManual: () -> Unit,
    onScaleChange: (ScaleType, Int, TuningSystem, Boolean) -> Unit,
    onFxXY: (Float, Float) -> Unit,
    onRingCountChange: (Int) -> Unit,
    onDriftChange: (Float) -> Unit,
    onFillChange: (FillStyle) -> Unit,
    onToggleArrangement: (Boolean) -> Unit,
    onAddArrangementSlot: (Int) -> Unit,
    onRemoveArrangementSlot: (Int) -> Unit
) {
    val activeScene = state.scenes[state.activeSceneIndex]
    var selectedTab by remember { mutableStateOf(0) }
    val tabs = listOf("Sound", "Groove", "Pro")

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Ring ${ring.id + 1} · ${ring.voiceType.displayName}", style = MaterialTheme.typography.titleMedium)

        TabRow(selectedTabIndex = selectedTab, containerColor = Color.Transparent) {
            tabs.forEachIndexed { idx, title ->
                Tab(
                    selected = selectedTab == idx,
                    onClick = { selectedTab = idx },
                    text = { Text(title, style = MaterialTheme.typography.labelSmall) }
                )
            }
        }

        if (selectedTab == 0) {
            // TAB 0: SOUND (Voices, Volume, Pan, Cutoff, Timbre, Octave, Pattern Source)
            Text("Percussion Voices", style = MaterialTheme.typography.labelSmall)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                VoiceType.entries.filter { it.isPercussive }.forEach { v ->
                    FilterChip(
                        selected = ring.voiceType == v,
                        onClick = { onUpdateRing { it.copy(voiceType = v) } },
                        label = { Text(v.displayName, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }
            Text("Melodic Voices", style = MaterialTheme.typography.labelSmall)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                VoiceType.entries.filter { !it.isPercussive }.forEach { v ->
                    FilterChip(
                        selected = ring.voiceType == v,
                        onClick = { onUpdateRing { it.copy(voiceType = v) } },
                        label = { Text(v.displayName, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }
            LabeledSlider("Volume", ring.volume) { v -> onUpdateRing { it.copy(volume = v) } }
            LabeledSlider("Pan", (ring.pan + 1f) * 0.5f) { v -> onUpdateRing { it.copy(pan = v * 2f - 1f) } }
            LabeledSlider("Filter Cutoff", ring.filterCutoff) { v -> onUpdateRing { it.copy(filterCutoff = v) } }
            LabeledSlider("Timbre Macro", ring.timbre) { v -> onUpdateRing { it.copy(timbre = v) } }
            if (!ring.voiceType.isPercussive) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Octave: ${ring.baseOctave}", style = MaterialTheme.typography.labelSmall)
                    OutlinedButton(onClick = { onUpdateRing { it.copy(baseOctave = (it.baseOctave - 1).coerceIn(2, 5)) } }) { Text("-") }
                    OutlinedButton(onClick = { onUpdateRing { it.copy(baseOctave = (it.baseOctave + 1).coerceIn(2, 5)) } }) { Text("+") }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    MelodicMode.entries.forEach { mm ->
                        FilterChip(
                            selected = ring.melodicMode == mm,
                            onClick = { onUpdateRing { it.copy(melodicMode = mm) } },
                            label = { Text(mm.displayName, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
            }
        } else if (selectedTab == 1) {
            // TAB 1: GROOVE (Ring Count, XY Pad, Scale, Tuning, Swing, Feel, Probability, Ratchet)
            Text("Number of Rings (1–6)", style = MaterialTheme.typography.labelSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                (1..6).forEach { count ->
                    FilterChip(
                        selected = state.ringCount == count,
                        onClick = { onRingCountChange(count) },
                        label = { Text("$count", style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }
            Text("XY Performance FX Pad (Filter / Space)", style = MaterialTheme.typography.labelSmall)
            val xyPalette = PolyColors.palette
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(140.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(xyPalette.paperSurface)
                    .border(1.dp, xyPalette.ink, RoundedCornerShape(8.dp))
                    .pointerInput(Unit) {
                        detectDragGestures { change, _ ->
                            val x = (change.position.x / size.width).coerceIn(0f, 1f)
                            val y = (1f - change.position.y / size.height).coerceIn(0f, 1f)
                            onFxXY(x, y)
                        }
                    }
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val px = activeScene.fxX * size.width
                    val py = (1f - activeScene.fxY) * size.height
                    drawLine(xyPalette.gridTick, Offset(size.width * 0.5f, 0f), Offset(size.width * 0.5f, size.height), 2f)
                    drawCircle(xyPalette.ink, radius = 10.dp.toPx(), center = Offset(px, py), style = Stroke(2.dp.toPx()))
                }
            }
            LabeledSlider("Probability", ring.probability) { v -> onUpdateRing { it.copy(probability = v) } }
            LabeledSlider("Swing", ring.swing, range = 0f..0.75f) { v -> onUpdateRing { it.copy(swing = v) } }
            LabeledSlider("Ratchet Chance", ring.ratchetChance) { v -> onUpdateRing { it.copy(ratchetChance = v) } }
            Text("Swing Template & Feel", style = MaterialTheme.typography.labelSmall)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                SwingTemplate.entries.forEach { st ->
                    FilterChip(
                        selected = ring.swingTemplate == st,
                        onClick = { onUpdateRing { it.copy(swingTemplate = st) } },
                        label = { Text(st.displayName, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                GrooveFeel.entries.forEach { gf ->
                    FilterChip(
                        selected = ring.feel == gf,
                        onClick = { onUpdateRing { it.copy(feel = gf) } },
                        label = { Text(gf.displayName, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }
            Text("Scale & Tuning", style = MaterialTheme.typography.labelSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TuningSystem.entries.forEach { t ->
                    FilterChip(
                        selected = state.tuning == t,
                        onClick = { onScaleChange(state.scale, state.rootNoteMidi, t, state.chordProgressionEnabled) },
                        label = { Text(t.displayName, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ScaleType.entries.forEach { s ->
                    FilterChip(
                        selected = state.scale == s,
                        onClick = { onScaleChange(s, state.rootNoteMidi, state.tuning, state.chordProgressionEnabled) },
                        label = { Text(s.displayName, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }
            FilterChip(
                selected = state.chordProgressionEnabled,
                onClick = { onScaleChange(state.scale, state.rootNoteMidi, state.tuning, !state.chordProgressionEnabled) },
                label = { Text("4-Chord Auto Progression", style = MaterialTheme.typography.labelSmall) }
            )
        } else {
            // TAB 2: PRO (Pattern Source, Accents, Micro-Drift, Ducking, Conditions, Ring Mod, Drift, Fills, Arrangement)
            Text("Pattern Source", style = MaterialTheme.typography.labelSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PatternSource.entries.forEach { src ->
                    FilterChip(
                        selected = ring.patternSource == src,
                        onClick = {
                            if (src == PatternSource.MANUAL) onEnterManual()
                            else onUpdateRing { it.copy(patternSource = src) }
                        },
                        label = { Text(src.name, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }
            if (ring.pulses > 0) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Accent Pulses: ${ring.accentPulses}/${ring.pulses}", style = MaterialTheme.typography.labelSmall)
                    OutlinedButton(onClick = { onUpdateRing { it.copy(accentPulses = (it.accentPulses - 1).coerceAtLeast(0)) } }) { Text("-") }
                    OutlinedButton(onClick = { onUpdateRing { it.copy(accentPulses = (it.accentPulses + 1).coerceAtMost(it.pulses)) } }) { Text("+") }
                }
            }
            LabeledSlider("Micro-Drift", ring.microDriftMs / 8f) { v -> onUpdateRing { it.copy(microDriftMs = v * 8f) } }
            LabeledSlider("Sidechain Duck", ring.duckAmount) { v ->
                onUpdateRing { it.copy(duckSourceRingId = if (v > 0.01f && it.id > 0) 0 else null, duckAmount = v) }
            }
            LabeledSlider("Ring-to-Ring Mod", (ring.modDepth + 1f) * 0.5f) { v ->
                val depth = v * 2f - 1f
                onUpdateRing {
                    it.copy(
                        modSourceRingId = if (kotlin.math.abs(depth) > 0.02f) (if (it.id > 0) 0 else 1) else null,
                        modDepth = depth
                    )
                }
            }
            Text("Trigger Condition", style = MaterialTheme.typography.labelSmall)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                TrigConditionType.entries.forEach { tc ->
                    FilterChip(
                        selected = ring.condition.type == tc,
                        onClick = {
                            onUpdateRing {
                                it.copy(condition = TrigCondition(tc, a = 1, b = if (tc == TrigConditionType.CYCLE) 4 else 1))
                            }
                        },
                        label = { Text(tc.name, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }
            if (ring.condition.type == TrigConditionType.CYCLE) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Cycle ${ring.condition.a}/${ring.condition.b}", style = MaterialTheme.typography.labelSmall)
                    OutlinedButton(onClick = {
                        onUpdateRing {
                            val b = it.condition.b.coerceIn(2, 8)
                            it.copy(condition = it.condition.copy(a = ((it.condition.a % b) + 1)))
                        }
                    }) { Text("a+") }
                    OutlinedButton(onClick = {
                        onUpdateRing {
                            val nextB = if (it.condition.b >= 8) 2 else it.condition.b + 1
                            it.copy(condition = it.condition.copy(a = it.condition.a.coerceAtMost(nextB), b = nextB))
                        }
                    }) { Text("b+") }
                }
            }
            LabeledSlider("Pattern Drift", state.drift, onValueChange = onDriftChange)
            Text("Scene Fill Style", style = MaterialTheme.typography.labelSmall)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                FillStyle.entries.forEach { fs ->
                    FilterChip(
                        selected = activeScene.fillStyle == fs,
                        onClick = { onFillChange(fs) },
                        label = { Text(fs.displayName, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text("Arrangement Lane (${state.arrangement.size}/16)", style = MaterialTheme.typography.labelSmall)
                Switch(checked = state.arrangementEnabled, onCheckedChange = onToggleArrangement)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                state.scenes.forEachIndexed { idx, sc ->
                    OutlinedButton(onClick = { onAddArrangementSlot(idx) }) { Text("+${sc.id}") }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                state.arrangement.forEachIndexed { idx, slot ->
                    AssistChip(
                        onClick = { onRemoveArrangementSlot(idx) },
                        label = { Text("${state.scenes.getOrNull(slot.sceneIndex)?.id ?: 'A'}:${slot.bars}b ×", style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }
        }
    }
}

@Composable
private fun LabeledSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float> = 0f..1f,
    onValueChange: (Float) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "$label: ${(value * 100).roundToInt()}%",
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.width(120.dp)
        )
        Slider(value = value, onValueChange = onValueChange, valueRange = range, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun ExportProjectsDialog(
    state: SequencerState,
    settings: AppSettings,
    projects: List<Project>,
    history: List<HistoryEntry>,
    initialImportText: String,
    onDismiss: () -> Unit,
    onExportWav: () -> Unit,
    onExportStems: () -> Unit,
    onExportMidi: () -> Unit,
    onExportVideo: () -> Unit,
    onCopyNotation: () -> Unit,
    onImportNotation: (String) -> NotationParser.ParseResult,
    onSaveProject: (String, String?) -> Unit,
    onLoadProject: (Project) -> Unit,
    onLoadFactoryPreset: (SceneState) -> Unit,
    onRestoreHistory: (HistoryEntry) -> Unit,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit
) {
    var notationText by remember { mutableStateOf(initialImportText) }
    var notationError by remember { mutableStateOf<String?>(null) }
    var projectName by remember { mutableStateOf("") }
    var setlistName by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Export, Notation & Settings") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = onExportWav, modifier = Modifier.weight(1f)) { Text("WAV") }
                    Button(onClick = onExportStems, modifier = Modifier.weight(1f)) { Text("Stems") }
                    Button(onClick = onExportMidi, modifier = Modifier.weight(1f)) { Text("MIDI") }
                    Button(onClick = onExportVideo, modifier = Modifier.weight(1f)) { Text("MP4") }
                }

                HorizontalDivider()
                Text("Euclidean Notation", style = MaterialTheme.typography.labelSmall)
                OutlinedTextField(
                    value = notationText,
                    onValueChange = { notationText = it; notationError = null },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 4
                )
                notationError?.let { Text(it, color = Color.Red, style = MaterialTheme.typography.labelSmall) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onCopyNotation, modifier = Modifier.weight(1f)) { Text("Copy") }
                    Button(
                        onClick = {
                            when (val res = onImportNotation(notationText)) {
                                is NotationParser.ParseResult.Success -> onDismiss()
                                is NotationParser.ParseResult.Failure -> {
                                    notationError = res.errors.joinToString("\n") { it.message }
                                }
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Apply") }
                }

                HorizontalDivider()
                Text("Factory Presets", style = MaterialTheme.typography.labelSmall)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        FactoryPresets.afroCuban128(),
                        FactoryPresets.reichPhasing(),
                        FactoryPresets.sevenOverFour(),
                        FactoryPresets.ambientPocket(),
                        FactoryPresets.refScene1()
                    ).forEach { preset ->
                        OutlinedButton(onClick = { onLoadFactoryPreset(preset); onDismiss() }) {
                            Text(preset.name, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }

                HorizontalDivider()
                Text("Projects & Setlists", style = MaterialTheme.typography.labelSmall)
                OutlinedTextField(
                    value = projectName,
                    onValueChange = { projectName = it },
                    placeholder = { Text("Project name") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = setlistName,
                        onValueChange = { setlistName = it },
                        placeholder = { Text("Setlist (optional)") },
                        modifier = Modifier.weight(1f),
                        singleLine = true
                    )
                    Button(onClick = { onSaveProject(projectName, setlistName); projectName = ""; setlistName = "" }) { Text("Save") }
                }
                projects.take(4).forEach { p ->
                    OutlinedButton(onClick = { onLoadProject(p); onDismiss() }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (p.setlist != null) "${p.name} [${p.setlist}]" else p.name)
                    }
                }

                if (history.isNotEmpty()) {
                    HorizontalDivider()
                    Text("Pattern History Timeline", style = MaterialTheme.typography.labelSmall)
                    history.take(4).forEach { h ->
                        OutlinedButton(onClick = { onRestoreHistory(h); onDismiss() }, modifier = Modifier.fillMaxWidth()) {
                            Text("Scene ${h.scene.id}: ${NotationParser.formatCompactSummary(h.scene, state.ringCount)}")
                        }
                    }
                }

                HorizontalDivider()
                Text("Appearance, Safety & Haptics", style = MaterialTheme.typography.labelSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ColorMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.colorMode == mode,
                            onClick = { onUpdateSettings { it.copy(colorMode = mode) } },
                            label = { Text(mode.name, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text("Earbud-Safe Ceiling", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = settings.earbudSafe, onCheckedChange = { v -> onUpdateSettings { it.copy(earbudSafe = v) } })
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text("Loudness Norm (-16 LUFS)", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = settings.loudnessNormalization, onCheckedChange = { v -> onUpdateSettings { it.copy(loudnessNormalization = v) } })
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text("Haptic Mirroring", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = settings.hapticMirroring, onCheckedChange = { v -> onUpdateSettings { it.copy(hapticMirroring = v) } })
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}
