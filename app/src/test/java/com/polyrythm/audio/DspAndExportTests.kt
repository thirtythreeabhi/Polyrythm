package com.polyrythm.audio

import com.polyrythm.engine.AppSettings
import com.polyrythm.engine.FactoryPresets
import com.polyrythm.engine.SequencerState
import com.polyrythm.export.MidiExporter
import com.polyrythm.export.WavExporter
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class DspAndExportTests {

    private fun refSequencerState(): SequencerState {
        return FactoryPresets.defaultSequencerState().copy(
            scenes = listOf(FactoryPresets.refScene1())
        )
    }

    @Test
    fun offlineDspRenderHasNoNansAndRespectsCeiling() {
        val state = refSequencerState()
        val settings = AppSettings(loudnessNormalization = true, earbudSafe = false)
        val kernel = SequencerKernel(48000f)
        kernel.reset(state.scenes[0].seed, state.bpm)

        val blockL = FloatArray(512)
        val blockR = FloatArray(512)
        var peak = 0f
        // Render 2 seconds
        val blocks = (48000 * 2) / 512
        for (b in 0 until blocks) {
            kernel.renderBlock(state, settings, blockL, blockR, 512, includeEarcons = false)
            for (i in 0 until 512) {
                assertFalse("NaN detected", blockL[i].isNaN() || blockR[i].isNaN())
                assertFalse("Inf detected", blockL[i].isInfinite() || blockR[i].isInfinite())
                peak = maxOf(peak, abs(blockL[i]), abs(blockR[i]))
            }
        }
        assertTrue("Signal should be non-silent", peak > 0.01f)
        assertTrue("Peak must stay <= -1.0 dBFS (~0.8913)", peak <= 0.892f)
    }

    @Test
    fun earbudSafeCeilingRespected() {
        val state = refSequencerState()
        val settings = AppSettings(loudnessNormalization = true, earbudSafe = true)
        val kernel = SequencerKernel(48000f)
        kernel.reset(state.scenes[0].seed, state.bpm)

        val blockL = FloatArray(512)
        val blockR = FloatArray(512)
        var peak = 0f
        for (b in 0 until 150) {
            kernel.renderBlock(state, settings, blockL, blockR, 512, includeEarcons = false)
            for (i in 0 until 512) {
                peak = maxOf(peak, abs(blockL[i]), abs(blockR[i]))
            }
        }
        assertTrue("Earbud-safe peak must stay <= -6.0 dBFS (~0.5012)", peak <= 0.502f)
    }

    @Test
    fun wavAndMidiExportsAreDeterministicAndValid() {
        val state = refSequencerState()
        val wav1 = WavExporter.renderWavBytes(state, bars = 2)
        val wav2 = WavExporter.renderWavBytes(state, bars = 2)
        assertArrayEquals("Seeded WAV renders must be deterministic", wav1, wav2)
        assertEquals("RIFF", String(wav1.sliceArray(0..3), Charsets.US_ASCII))
        assertEquals("WAVE", String(wav1.sliceArray(8..11), Charsets.US_ASCII))

        val midi = MidiExporter.exportMidiBytes(state, bars = 2)
        assertEquals("MThd", String(midi.sliceArray(0..3), Charsets.US_ASCII))
        assertTrue("MIDI should contain track headers", String(midi, Charsets.US_ASCII).contains("MTrk"))
        assertTrue("MIDI output should be substantial", midi.size > 100)
    }

    @Test
    fun all17VoicesRenderCleanNonSilentAudio() {
        val pool = DspVoicePool(48000f)
        val outL = FloatArray(2048)
        val outR = FloatArray(2048)
        val gains = FloatArray(6) { 1f }
        val cutoffs = FloatArray(6) { 0.85f }
        val timbres = FloatArray(6) { 0.5f }

        for (voice in com.polyrythm.engine.VoiceType.entries) {
            pool.reset()
            pool.trigger(
                ringId = 0,
                voiceType = voice,
                freqHz = 220f,
                velocity = 0.9f,
                isAccent = true,
                timbre = 0.5f,
                pan = 0f,
                filterCutoff = 0.85f,
                volume = 0.9f
            )
            // Render 6144 samples (~128ms) to cover slow-attack voices like AMBIENT_PAD / GLASS_HARP
            var peak = 0f
            repeat(3) {
                pool.render(outL, outR, 2048, gains, cutoffs, timbres)
                for (i in 0 until 2048) {
                    assertFalse("NaN in $voice", outL[i].isNaN() || outR[i].isNaN())
                    assertFalse("Inf in $voice", outL[i].isInfinite() || outR[i].isInfinite())
                    peak = maxOf(peak, abs(outL[i]), abs(outR[i]))
                }
            }
            assertTrue("Voice $voice produced silent output", peak > 0.005f)
        }
    }
}
