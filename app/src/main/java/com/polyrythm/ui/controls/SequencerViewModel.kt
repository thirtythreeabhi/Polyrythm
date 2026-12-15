package com.polyrythm.ui.controls

import android.app.Application
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.runtime.mutableStateListOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.polyrythm.audio.AudioEngine
import com.polyrythm.audio.PocketModeService
import com.polyrythm.audio.SequencerKernel
import com.polyrythm.data.DataStoreRepository
import com.polyrythm.data.HistoryEntry
import com.polyrythm.engine.*
import com.polyrythm.export.MidiExporter
import com.polyrythm.export.VideoLoopExporter
import com.polyrythm.export.WavExporter
import java.io.File
import com.polyrythm.ui.canvas.ActiveBridge
import com.polyrythm.ui.canvas.ActiveRipple
import com.polyrythm.ui.canvas.HapticController
import com.polyrythm.ui.canvas.HapticEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.random.Random

class SequencerViewModel(application: Application) : AndroidViewModel(application) {

    private val repo = DataStoreRepository(application)
    val haptics = HapticController(application)
    val undoStack = UndoHistoryStack(20)

    private val _state = MutableStateFlow(FactoryPresets.defaultSequencerState())
    val state: StateFlow<SequencerState> = _state.asStateFlow()

    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _queuedSceneIndex = MutableStateFlow<Int?>(null)
    val queuedSceneIndex: StateFlow<Int?> = _queuedSceneIndex.asStateFlow()

    private val _arrangementPausedOverride = MutableStateFlow(false)
    val arrangementPausedOverride: StateFlow<Boolean> = _arrangementPausedOverride.asStateFlow()

    private var deferredSwitchBars = 0

    private val _projects = MutableStateFlow<List<Project>>(emptyList())
    val projects: StateFlow<List<Project>> = _projects.asStateFlow()

    private val _history = MutableStateFlow<List<HistoryEntry>>(emptyList())
    val history: StateFlow<List<HistoryEntry>> = _history.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    val ripples = mutableStateListOf<ActiveRipple>()
    val bridges = mutableStateListOf<ActiveBridge>()

    private var arrangementSlotIndex = 0
    private var arrangementBarsRemaining = 0
    private var driftPrng = Xorshift32(0xD21F7)
    private var saveJob: Job? = null
    private val tapTempoTimes = ArrayDeque<Long>(6)

    val audioEngine = AudioEngine(
        context = application,
        onSafetyPause = {
            viewModelScope.launch {
                if (_state.value.isPlaying) {
                    togglePlayPause()
                }
            }
        },
        onBarBoundary = { barIdx ->
            viewModelScope.launch {
                handleBarBoundary(barIdx)
            }
        }
    )

    init {
        viewModelScope.launch {
            val loadedState = repo.loadSequencerState()
            val loadedSettings = repo.loadAppSettings()
            _state.value = loadedState
            _settings.value = loadedSettings
            undoStack.reset(loadedState)
            _projects.value = repo.listProjects()
            _history.value = repo.loadHistory()
            audioEngine.updateState(loadedState, loadedSettings)
            audioEngine.start()
        }

        PocketModeService.onMediaCommand = { action ->
            viewModelScope.launch {
                when (action) {
                    PocketModeService.ACTION_PLAY_PAUSE -> togglePlayPause()
                    PocketModeService.ACTION_NEXT_SCENE -> {
                        val next = (_state.value.activeSceneIndex + 1) % _state.value.scenes.size
                        queueSceneSwitch(next)
                    }
                    PocketModeService.ACTION_PREV_SCENE -> {
                        val size = _state.value.scenes.size
                        val prev = (_state.value.activeSceneIndex - 1 + size) % size
                        queueSceneSwitch(prev)
                    }
                }
            }
        }
    }

    override fun onCleared() {
        audioEngine.stop()
        PocketModeService.onMediaCommand = null
        super.onCleared()
    }

    private fun publishState(newState: SequencerState, recordUndo: Boolean = false) {
        _state.value = newState
        audioEngine.updateState(newState, _settings.value)
        if (recordUndo) {
            undoStack.push(newState)
            val scene = newState.scenes.getOrNull(newState.activeSceneIndex)
            if (scene != null) {
                viewModelScope.launch(Dispatchers.IO) {
                    _history.value = repo.recordHistoryIfSubstantial(newState.activeSceneIndex, scene, newState.ringCount)
                }
            }
        }
        saveJob?.cancel()
        saveJob = viewModelScope.launch(Dispatchers.IO) {
            delay(350)
            repo.saveSequencerState(newState)
        }
        val activeScene = newState.scenes.getOrNull(newState.activeSceneIndex)
        if (activeScene != null) {
            PocketModeService.updateNotification(
                getApplication(),
                newState.isPlaying,
                activeScene,
                newState.ringCount,
                activeScene.bpm ?: newState.bpm,
                cueMode = _settings.value.pocketCueMode,
                announceSceneChange = false
            )
        }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val updated = transform(_settings.value)
        _settings.value = updated
        audioEngine.updateState(_state.value, updated)
        viewModelScope.launch(Dispatchers.IO) {
            repo.saveAppSettings(updated)
        }
    }

    fun togglePlayPause() {
        val next = !_state.value.isPlaying
        publishState(_state.value.copy(isPlaying = next))
    }

    fun tapTempo() {
        val now = System.currentTimeMillis()
        if (tapTempoTimes.isNotEmpty() && now - tapTempoTimes.last() > 2000L) {
            tapTempoTimes.clear()
        }
        tapTempoTimes.addLast(now)
        if (tapTempoTimes.size > 5) tapTempoTimes.removeFirst()
        if (tapTempoTimes.size >= 2) {
            val diffs = tapTempoTimes.zipWithNext { a, b -> b - a }
            val avgMs = diffs.average()
            val bpm = (60_000.0 / avgMs).toFloat().coerceIn(40f, 240f)
            publishState(_state.value.copy(bpm = bpm), recordUndo = true)
        }
    }

    fun setBpm(bpm: Float) {
        publishState(_state.value.copy(bpm = bpm.coerceIn(40f, 240f)))
    }

    fun selectRing(ringId: Int) {
        haptics.trigger(HapticEvent.RING_SELECT, _settings.value.hapticIntensity)
        publishState(_state.value.copy(selectedRingId = ringId))
    }

    fun updateActiveRing(ringId: Int, recordUndo: Boolean = false, transform: (RingState) -> RingState) {
        val st = _state.value
        val sIdx = st.activeSceneIndex
        val scene = st.scenes[sIdx]
        val updatedRings = scene.rings.map { r -> if (r.id == ringId) transform(r) else r }
        val updatedScenes = st.scenes.toMutableList().apply { this[sIdx] = scene.copy(rings = updatedRings) }
        publishState(st.copy(scenes = updatedScenes), recordUndo = recordUndo)
    }

    fun toggleMute(ringId: Int) {
        val ring = _state.value.scenes[_state.value.activeSceneIndex].rings.getOrNull(ringId) ?: return
        val nextMuted = !ring.isMuted
        haptics.trigger(if (nextMuted) HapticEvent.MUTE else HapticEvent.UNMUTE, _settings.value.hapticIntensity)
        updateActiveRing(ringId, recordUndo = true) { it.copy(isMuted = nextMuted) }
    }

    fun toggleLock(ringId: Int) {
        val ring = _state.value.scenes[_state.value.activeSceneIndex].rings.getOrNull(ringId) ?: return
        val nextLocked = !ring.isLocked
        haptics.trigger(if (nextLocked) HapticEvent.LOCK else HapticEvent.UNLOCK, _settings.value.hapticIntensity)
        updateActiveRing(ringId, recordUndo = true) { it.copy(isLocked = nextLocked) }
    }

    fun deltaPulses(ringId: Int, delta: Int) {
        val ring = _state.value.scenes[_state.value.activeSceneIndex].rings.getOrNull(ringId) ?: return
        if (ring.patternSource == PatternSource.MANUAL) return
        val nextK = (ring.pulses + delta).coerceIn(0, ring.steps)
        if (nextK != ring.pulses) {
            val ev = if (nextK == 0 || nextK == ring.steps) HapticEvent.RANGE_BOUNDARY else HapticEvent.PULSE_STEP
            haptics.trigger(ev, _settings.value.hapticIntensity)
            updateActiveRing(ringId, recordUndo = true) { it.copy(pulses = nextK) }
        }
    }

    fun deltaRotation(ringId: Int, delta: Int) {
        val ring = _state.value.scenes[_state.value.activeSceneIndex].rings.getOrNull(ringId) ?: return
        val n = ring.steps.coerceAtLeast(1)
        val nextR = ((ring.rotation + delta) % n + n) % n
        if (nextR != ring.rotation) {
            val ev = if (nextR == 0) HapticEvent.RANGE_BOUNDARY else HapticEvent.ROTATE_STEP
            haptics.trigger(ev, _settings.value.hapticIntensity)
            updateActiveRing(ringId, recordUndo = true) { it.copy(rotation = nextR) }
        }
    }

    fun setStepsWithLink(ringId: Int, newSteps: Int) {
        val st = _state.value
        val sIdx = st.activeSceneIndex
        val scene = st.scenes[sIdx]
        val updated = SmartMutator.updateStepsWithLink(scene.rings, ringId, newSteps)
        val updatedScenes = st.scenes.toMutableList().apply { this[sIdx] = scene.copy(rings = updated) }
        publishState(st.copy(scenes = updatedScenes), recordUndo = true)
    }

    fun toggleManualNode(ringId: Int, stepIndex: Int) {
        updateActiveRing(ringId, recordUndo = true) { r ->
            val bit = 1 shl stepIndex
            val newMask = r.manualMask xor bit
            r.copy(manualMask = newMask, pulses = Integer.bitCount(newMask and ((1 shl r.steps) - 1)))
        }
    }

    fun enterManualSource(ringId: Int) {
        updateActiveRing(ringId, recordUndo = true) { r ->
            val currentPat = Bjorklund.patternForRing(r)
            val mask = Bjorklund.toBitmask(currentPat)
            r.copy(
                patternSource = PatternSource.MANUAL,
                manualMask = mask,
                rotation = 0,
                pulses = currentPat.count { it }
            )
        }
    }

    fun queueSceneSwitch(sceneIndex: Int, manualTap: Boolean = true) {
        val st = _state.value
        if (sceneIndex !in st.scenes.indices) return
        if (manualTap && st.arrangementEnabled) {
            // Live override (§5)
            _arrangementPausedOverride.value = true
        }
        if (!st.isPlaying) {
            publishState(
                st.copy(
                    activeSceneIndex = sceneIndex,
                    morphTargetSceneIndex = null,
                    morphAmount = 0f
                )
            )
            haptics.trigger(HapticEvent.SCENE_SWITCHED, _settings.value.hapticIntensity)
        } else {
            val targetScene = st.scenes[sceneIndex]
            val fill = targetScene.fillStyle
            val beatsLeft = audioEngine.beatsRemainingInBar()
            deferredSwitchBars = if (fill != FillStyle.NONE && beatsLeft < 1.0f) 1 else 0
            audioEngine.activeFillStyle = fill
            _queuedSceneIndex.value = sceneIndex
            haptics.trigger(HapticEvent.SCENE_QUEUED, _settings.value.hapticIntensity)
        }
    }

    fun resumeArrangement() {
        _arrangementPausedOverride.value = false
    }

    fun toggleArrangement(enabled: Boolean) {
        _arrangementPausedOverride.value = false
        arrangementSlotIndex = 0
        arrangementBarsRemaining = _state.value.arrangement.firstOrNull()?.bars ?: 4
        publishState(_state.value.copy(arrangementEnabled = enabled))
    }

    fun addArrangementSlot(sceneIndex: Int, bars: Int = 4) {
        val st = _state.value
        if (st.arrangement.size >= 16) return
        val updated = st.arrangement + ArrangementSlot(sceneIndex.coerceIn(0, st.scenes.lastIndex), bars.coerceIn(1, 64))
        publishState(st.copy(arrangement = updated), recordUndo = true)
    }

    fun removeArrangementSlot(index: Int) {
        val st = _state.value
        if (index !in st.arrangement.indices) return
        val updated = st.arrangement.toMutableList().apply { removeAt(index) }
        publishState(st.copy(arrangement = updated), recordUndo = true)
    }

    fun restoreHistoryEntry(entry: HistoryEntry) {
        val st = _state.value
        val idx = entry.sceneIndex.coerceIn(0, st.scenes.lastIndex)
        val updatedScenes = st.scenes.toMutableList().apply { this[idx] = entry.scene }
        publishState(st.copy(scenes = updatedScenes, activeSceneIndex = idx), recordUndo = true)
        _statusMessage.value = "Restored snapshot to Scene ${entry.scene.id}"
    }

    fun exportVideo(bars: Int = 2) {
        viewModelScope.launch(Dispatchers.IO) {
            val tmp = File(getApplication<Application>().cacheDir, "loop_${System.currentTimeMillis()}.mp4")
            try {
                VideoLoopExporter.exportMp4(tmp, _state.value, _settings.value, bars)
                val uri = saveToDownloads("polyrythm_${System.currentTimeMillis()}.mp4", "video/mp4", tmp.readBytes())
                _statusMessage.value = if (uri != null) "Exported MP4 ($bars bars)" else "Video export failed"
            } catch (e: Exception) {
                _statusMessage.value = "Video export error: ${e.message}"
            } finally {
                tmp.delete()
            }
        }
    }

    fun setMorph(targetSceneIndex: Int?, amount: Float) {
        publishState(
            _state.value.copy(
                morphTargetSceneIndex = targetSceneIndex,
                morphAmount = amount.coerceIn(0f, 1f)
            )
        )
    }

    fun setFxXY(fxX: Float, fxY: Float) {
        val st = _state.value
        val sIdx = st.activeSceneIndex
        val scene = st.scenes[sIdx].copy(fxX = fxX.coerceIn(0f, 1f), fxY = fxY.coerceIn(0f, 1f))
        val updatedScenes = st.scenes.toMutableList().apply { this[sIdx] = scene }
        publishState(st.copy(scenes = updatedScenes))
    }

    fun mutate(mode: MutateMode) {
        if (_state.value.morphTargetSceneIndex != null && _state.value.morphAmount > 0.01f) return
        haptics.trigger(HapticEvent.MUTATE, _settings.value.hapticIntensity)
        val st = _state.value
        val sIdx = st.activeSceneIndex
        val mutated = SmartMutator.mutate(st.scenes[sIdx], st.ringCount, mode)
        val updatedScenes = st.scenes.toMutableList().apply { this[sIdx] = mutated }
        publishState(st.copy(scenes = updatedScenes), recordUndo = true)
    }

    fun undo() {
        if (_state.value.morphTargetSceneIndex != null && _state.value.morphAmount > 0.01f) return
        val prev = undoStack.undo() ?: return
        haptics.trigger(HapticEvent.UNDO_STEP, _settings.value.hapticIntensity)
        publishState(prev.copy(isPlaying = _state.value.isPlaying))
    }

    fun commitUndoScrub(index: Int) {
        val target = undoStack.commitAt(index) ?: return
        publishState(target.copy(isPlaying = _state.value.isPlaying))
    }

    fun setRingCount(count: Int) {
        val clamped = count.coerceIn(1, 6)
        val cur = _state.value
        val nextSelected = cur.selectedRingId.coerceIn(0, (clamped - 1).coerceAtLeast(0))
        publishState(cur.copy(ringCount = clamped, selectedRingId = nextSelected), recordUndo = true)
    }

    fun setDrift(drift: Float) {
        val prev = _state.value.drift
        publishState(_state.value.copy(drift = drift.coerceIn(0f, 1f)), recordUndo = prev == 0f && drift > 0f)
    }

    fun setActiveSceneFill(fillStyle: FillStyle) {
        val st = _state.value
        val sIdx = st.activeSceneIndex
        val updated = st.scenes.toMutableList().apply { this[sIdx] = st.scenes[sIdx].copy(fillStyle = fillStyle) }
        publishState(st.copy(scenes = updated), recordUndo = true)
    }

    fun setScale(scale: ScaleType, rootMidi: Int, tuning: TuningSystem, chordProg: Boolean) {
        publishState(
            _state.value.copy(
                scale = scale,
                rootNoteMidi = rootMidi,
                tuning = tuning,
                chordProgressionEnabled = chordProg
            ),
            recordUndo = true
        )
    }

    fun importNotation(text: String): NotationParser.ParseResult {
        val st = _state.value
        val sIdx = st.activeSceneIndex
        val scene = st.scenes[sIdx]
        val res = NotationParser.parse(text, scene.rings)
        if (res is NotationParser.ParseResult.Success) {
            val merged = scene.rings.toMutableList()
            for (r in res.rings) {
                if (r.id < merged.size) merged[r.id] = r else merged.add(r)
            }
            val updatedScenes = st.scenes.toMutableList().apply { this[sIdx] = scene.copy(rings = merged) }
            publishState(
                st.copy(
                    ringCount = res.rings.size.coerceIn(1, 6),
                    scenes = updatedScenes
                ),
                recordUndo = true
            )
        }
        return res
    }

    fun saveProject(name: String, setlist: String?) {
        viewModelScope.launch(Dispatchers.IO) {
            repo.saveProject(name, setlist, _state.value)
            _projects.value = repo.listProjects()
            _statusMessage.value = "Saved project '$name'"
        }
    }

    fun loadProject(project: Project) {
        val restored = project.state.copy(isPlaying = false)
        undoStack.reset(restored)
        publishState(restored)
        _statusMessage.value = "Loaded '${project.name}'"
    }

    fun loadFactoryScene(preset: SceneState) {
        val st = _state.value
        val sIdx = st.activeSceneIndex
        val updated = st.scenes.toMutableList().apply {
            this[sIdx] = preset.copy(id = st.scenes[sIdx].id)
        }
        publishState(st.copy(scenes = updated), recordUndo = true)
        _statusMessage.value = "Loaded preset '${preset.name}'"
    }

    fun exportWav(bars: Int = 4) {
        viewModelScope.launch(Dispatchers.IO) {
            val bytes = WavExporter.renderWavBytes(_state.value, _settings.value, bars)
            val uri = saveToDownloads("polyrythm_${System.currentTimeMillis()}.wav", "audio/wav", bytes)
            _statusMessage.value = if (uri != null) "Exported WAV ($bars bars)" else "WAV export failed"
        }
    }

    fun exportWavStems(bars: Int = 4) {
        viewModelScope.launch(Dispatchers.IO) {
            val st = _state.value
            val ts = System.currentTimeMillis()
            var okCount = 0
            for (rIdx in 0 until st.ringCount) {
                val stemState = st.copy(
                    scenes = st.scenes.mapIndexed { sIdx, sc ->
                        if (sIdx == st.activeSceneIndex) {
                            sc.copy(rings = sc.rings.mapIndexed { idx, r -> r.copy(isMuted = idx != rIdx) })
                        } else sc
                    }
                )
                val bytes = WavExporter.renderWavBytes(stemState, _settings.value, bars)
                val uri = saveToDownloads("polyrythm_${ts}_ring${rIdx + 1}.wav", "audio/wav", bytes)
                if (uri != null) okCount++
            }
            _statusMessage.value = "Exported $okCount/${st.ringCount} WAV stems"
        }
    }

    fun exportMidi(bars: Int = 4) {
        viewModelScope.launch(Dispatchers.IO) {
            val bytes = MidiExporter.exportMidiBytes(_state.value, _settings.value, bars)
            val uri = saveToDownloads("polyrythm_${System.currentTimeMillis()}.mid", "audio/midi", bytes)
            _statusMessage.value = if (uri != null) "Exported MIDI ($bars bars)" else "MIDI export failed"
        }
    }

    fun clearStatus() {
        _statusMessage.value = null
    }

    private fun saveToDownloads(fileName: String, mimeType: String, bytes: ByteArray): Uri? {
        return try {
            val resolver = getApplication<Application>().contentResolver
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Polyrythm")
                }
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            resolver.openOutputStream(uri)?.use { it.write(bytes) }
            uri
        } catch (_: Exception) {
            null
        }
    }

    private fun handleBarBoundary(barIdx: Int) {
        val st = _state.value
        val queued = _queuedSceneIndex.value
        if (queued != null) {
            if (deferredSwitchBars > 0) {
                deferredSwitchBars--
                return
            }
            _queuedSceneIndex.value = null
            audioEngine.activeFillStyle = FillStyle.NONE
            haptics.trigger(HapticEvent.SCENE_SWITCHED, _settings.value.hapticIntensity)
            val newScene = st.scenes[queued]
            publishState(
                st.copy(
                    activeSceneIndex = queued,
                    morphTargetSceneIndex = null,
                    morphAmount = 0f
                )
            )
            PocketModeService.updateNotification(
                getApplication(), st.isPlaying, newScene, st.ringCount,
                newScene.bpm ?: st.bpm, _settings.value.pocketCueMode, announceSceneChange = true
            )
            return
        }

        // Arrangement Lane advancement
        if (st.arrangementEnabled && !_arrangementPausedOverride.value && st.arrangement.isNotEmpty()) {
            if (arrangementBarsRemaining <= 1) {
                val nextSlotIdx = arrangementSlotIndex + 1
                if (nextSlotIdx < st.arrangement.size) {
                    arrangementSlotIndex = nextSlotIdx
                    val slot = st.arrangement[nextSlotIdx]
                    arrangementBarsRemaining = slot.bars
                    queueSceneSwitch(slot.sceneIndex.coerceIn(0, st.scenes.lastIndex), manualTap = false)
                } else if (st.arrangementLoop) {
                    arrangementSlotIndex = 0
                    val slot = st.arrangement[0]
                    arrangementBarsRemaining = slot.bars
                    queueSceneSwitch(slot.sceneIndex.coerceIn(0, st.scenes.lastIndex), manualTap = false)
                } else {
                    publishState(st.copy(isPlaying = false))
                }
            } else {
                arrangementBarsRemaining--
            }
        }

        // Pattern Drift (§5)
        if (st.drift > 0f) {
            val sIdx = st.activeSceneIndex
            val drifted = SmartMutator.applyBarDrift(st.scenes[sIdx], st.ringCount, st.drift, driftPrng)
            if (drifted != st.scenes[sIdx]) {
                val updatedScenes = st.scenes.toMutableList().apply { this[sIdx] = drifted }
                publishState(st.copy(scenes = updatedScenes))
            }
        }
    }
}
