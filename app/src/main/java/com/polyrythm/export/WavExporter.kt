package com.polyrythm.export

import com.polyrythm.audio.SequencerKernel
import com.polyrythm.engine.AppSettings
import com.polyrythm.engine.SequencerState
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Offline non-real-time .wav renderer (48kHz / 24-bit PCM stereo) with tail-wrap pass
 * for seamless looping (§6).
 */
object WavExporter {

    const val SAMPLE_RATE = 48000
    const val BLOCK_FRAMES = 512

    /**
     * Renders [bars] master bars (4/4) of [state] into 24-bit stereo PCM WAV bytes.
     * Uses a 1-bar tail-wrap pass so reverb/delay tails wrap seamlessly back into the loop start.
     */
    fun renderWavBytes(
        state: SequencerState,
        settings: AppSettings = AppSettings(),
        bars: Int = 4,
        bypassLoudnessNorm: Boolean = false
    ): ByteArray {
        val baos = ByteArrayOutputStream()
        renderWavToStream(state, settings, bars, bypassLoudnessNorm, baos)
        return baos.toByteArray()
    }

    fun renderWavToStream(
        state: SequencerState,
        settings: AppSettings = AppSettings(),
        bars: Int = 4,
        bypassLoudnessNorm: Boolean = false,
        output: OutputStream
    ) {
        val activeScene = state.scenes[state.activeSceneIndex.coerceIn(0, state.scenes.lastIndex)]
        val bpm = (activeScene.bpm ?: state.bpm).coerceIn(40f, 240f)
        val samplesPerBar = (SAMPLE_RATE * 60.0 / bpm) * 4.0
        val totalFrames = (samplesPerBar * bars.coerceIn(1, 16)).roundToInt()
        val tailFrames = samplesPerBar.roundToInt().coerceAtMost(totalFrames)

        val kernel = SequencerKernel(SAMPLE_RATE.toFloat())
        kernel.reset(activeScene.seed, bpm)

        val masterL = FloatArray(totalFrames)
        val masterR = FloatArray(totalFrames)
        val blockL = FloatArray(BLOCK_FRAMES)
        val blockR = FloatArray(BLOCK_FRAMES)

        var pos = 0
        while (pos < totalFrames) {
            val chunk = minOf(BLOCK_FRAMES, totalFrames - pos)
            kernel.renderBlock(
                state = state,
                settings = settings,
                outLeft = blockL,
                outRight = blockR,
                numFrames = chunk,
                includeLoudnessNorm = !bypassLoudnessNorm && settings.loudnessNormalization,
                includeEarbudSafe = false, // Export is full-scale -1 dBFS unless user overrides
                includeEarcons = false
            )
            System.arraycopy(blockL, 0, masterL, pos, chunk)
            System.arraycopy(blockR, 0, masterR, pos, chunk)
            pos += chunk
        }

        // Tail-wrap pass: render 1 extra bar with muted triggers (or dry silence) to capture delay/reverb tail
        val tailState = state.copy(
            scenes = state.scenes.mapIndexed { idx, s ->
                if (idx == state.activeSceneIndex) {
                    s.copy(rings = s.rings.map { it.copy(isMuted = true) })
                } else s
            }
        )
        var tailPos = 0
        while (tailPos < tailFrames) {
            val chunk = minOf(BLOCK_FRAMES, tailFrames - tailPos)
            kernel.renderBlock(
                state = tailState,
                settings = settings,
                outLeft = blockL,
                outRight = blockR,
                numFrames = chunk,
                includeLoudnessNorm = false,
                includeEarbudSafe = false,
                includeEarcons = false
            )
            for (i in 0 until chunk) {
                val fade = 1f - ((tailPos + i).toFloat() / tailFrames.toFloat())
                masterL[tailPos + i] = (masterL[tailPos + i] + blockL[i] * fade).coerceIn(-0.99f, 0.99f)
                masterR[tailPos + i] = (masterR[tailPos + i] + blockR[i] * fade).coerceIn(-0.99f, 0.99f)
            }
            tailPos += chunk
        }

        writePcm24Wav(masterL, masterR, totalFrames, output)
    }

    private fun writePcm24Wav(
        left: FloatArray,
        right: FloatArray,
        numFrames: Int,
        output: OutputStream
    ) {
        val channels = 2
        val bitsPerSample = 24
        val byteRate = SAMPLE_RATE * channels * (bitsPerSample / 8)
        val blockAlign = channels * (bitsPerSample / 8)
        val dataSize = numFrames * blockAlign

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + dataSize)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16) // PCM fmt chunk size
        header.putShort(1) // PCM format
        header.putShort(channels.toShort())
        header.putInt(SAMPLE_RATE)
        header.putInt(byteRate)
        header.putShort(blockAlign.toShort())
        header.putShort(bitsPerSample.toShort())
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(dataSize)
        output.write(header.array())

        val sampleBuf = ByteArray(6)
        for (i in 0 until numFrames) {
            val lInt = (left[i].coerceIn(-1f, 1f) * 8388607f).roundToInt()
            val rInt = (right[i].coerceIn(-1f, 1f) * 8388607f).roundToInt()
            sampleBuf[0] = (lInt and 0xFF).toByte()
            sampleBuf[1] = ((lInt ushr 8) and 0xFF).toByte()
            sampleBuf[2] = ((lInt ushr 16) and 0xFF).toByte()
            sampleBuf[3] = (rInt and 0xFF).toByte()
            sampleBuf[4] = ((rInt ushr 8) and 0xFF).toByte()
            sampleBuf[5] = ((rInt ushr 16) and 0xFF).toByte()
            output.write(sampleBuf)
        }
    }
}
