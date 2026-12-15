package com.polyrythm.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.polyrythm.engine.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

private val Context.sequencerStore: DataStore<Preferences> by preferencesDataStore(name = "polyrythm_state")
private val Context.settingsStore: DataStore<Preferences> by preferencesDataStore(name = "polyrythm_settings")

@Serializable
data class HistoryEntry(
    val id: String,
    val timestampMs: Long,
    val sceneIndex: Int,
    val scene: SceneState
)

/**
 * Local persistence for auto-saved [SequencerState], device-local [AppSettings],
 * named [Project] JSON files, and the Pattern History Timeline (§6, §9).
 */
class DataStoreRepository(private val context: Context) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    private val stateKey = stringPreferencesKey("sequencer_state_json")
    private val settingsKey = stringPreferencesKey("app_settings_json")

    private val projectsDir: File by lazy {
        File(context.filesDir, "projects").apply { mkdirs() }
    }

    private val historyFile: File by lazy {
        File(context.filesDir, "pattern_history.json")
    }

    suspend fun loadSequencerState(): SequencerState {
        return try {
            val prefs = context.sequencerStore.data.first()
            val raw = prefs[stateKey] ?: return FactoryPresets.defaultSequencerState()
            val decoded = json.decodeFromString<SequencerState>(raw)
            migrateSequencerState(decoded).copy(isPlaying = false) // Always restore paused (§9)
        } catch (_: Exception) {
            FactoryPresets.defaultSequencerState()
        }
    }

    suspend fun saveSequencerState(state: SequencerState) {
        try {
            val encoded = json.encodeToString(state.copy(isPlaying = false))
            context.sequencerStore.edit { prefs ->
                prefs[stateKey] = encoded
            }
        } catch (_: Exception) {
        }
    }

    suspend fun loadAppSettings(): AppSettings {
        return try {
            val prefs = context.settingsStore.data.first()
            val raw = prefs[settingsKey] ?: return AppSettings()
            json.decodeFromString<AppSettings>(raw)
        } catch (_: Exception) {
            AppSettings()
        }
    }

    suspend fun saveAppSettings(settings: AppSettings) {
        try {
            val encoded = json.encodeToString(settings)
            context.settingsStore.edit { prefs ->
                prefs[settingsKey] = encoded
            }
        } catch (_: Exception) {
        }
    }

    fun listProjects(): List<Project> {
        return projectsDir.listFiles { f -> f.extension == "json" }
            ?.mapNotNull { file ->
                try {
                    val p = json.decodeFromString<Project>(file.readText())
                    p.copy(state = migrateSequencerState(p.state))
                } catch (_: Exception) {
                    null
                }
            }
            ?.sortedByDescending { it.updatedAtEpochMs }
            ?: emptyList()
    }

    fun saveProject(name: String, setlist: String?, state: SequencerState, existingId: String? = null): Project {
        val now = System.currentTimeMillis()
        val id = existingId ?: UUID.randomUUID().toString()
        val project = Project(
            id = id,
            name = name.ifBlank { "Untitled" },
            setlist = setlist?.takeIf { it.isNotBlank() },
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
            state = state.copy(isPlaying = false)
        )
        File(projectsDir, "$id.json").writeText(json.encodeToString(project))
        return project
    }

    fun deleteProject(id: String) {
        File(projectsDir, "$id.json").delete()
    }

    fun loadHistory(): List<HistoryEntry> {
        return try {
            if (!historyFile.exists()) return emptyList()
            json.decodeFromString<List<HistoryEntry>>(historyFile.readText())
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun recordHistoryIfSubstantial(sceneIndex: Int, scene: SceneState, ringCount: Int): List<HistoryEntry> {
        val list = loadHistory().toMutableList()
        val now = System.currentTimeMillis()
        val last = list.firstOrNull { it.sceneIndex == sceneIndex }
        if (last != null) {
            if (now - last.timestampMs < 30_000L) return list
            if (!isSubstantialChange(last.scene, scene, ringCount)) return list
        }
        list.add(0, HistoryEntry(UUID.randomUUID().toString(), now, sceneIndex, scene))
        val capped = if (list.size > 200) list.take(200) else list
        try {
            historyFile.writeText(json.encodeToString(capped))
        } catch (_: Exception) {
        }
        return capped
    }

    private fun isSubstantialChange(a: SceneState, b: SceneState, ringCount: Int): Boolean {
        var totalBits = 0
        var diffBits = 0
        for (i in 0 until minOf(ringCount, a.rings.size, b.rings.size)) {
            val ra = a.rings[i]
            val rb = b.rings[i]
            if (ra.voiceType != rb.voiceType) return true
            val pa = Bjorklund.patternForRing(ra)
            val pb = Bjorklund.patternForRing(rb)
            val len = maxOf(pa.size, pb.size)
            totalBits += len
            for (s in 0 until len) {
                val ha = pa.getOrElse(s) { false }
                val hb = pb.getOrElse(s) { false }
                if (ha != hb) diffBits++
            }
        }
        if (totalBits == 0) return false
        return (diffBits.toFloat() / totalBits.toFloat()) >= 0.25f
    }

    private fun migrateSequencerState(state: SequencerState): SequencerState {
        // Explicit schemaVersion migration hook (§8 Phase 4.2)
        return if (state.schemaVersion < 1) {
            state.copy(schemaVersion = 1)
        } else state
    }
}
