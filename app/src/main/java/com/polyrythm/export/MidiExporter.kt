package com.polyrythm.export

import com.polyrythm.audio.SequencerKernel
import com.polyrythm.engine.AppSettings
import com.polyrythm.engine.AudioTriggerEvent
import com.polyrythm.engine.ScaleQuantizer
import com.polyrythm.engine.SequencerState
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import kotlin.math.roundToInt

/**
 * Standard MIDI File (SMF Type 1, 480 PPQN) exporter (§6).
 * - Track 0: tempo meta-events (one per beat if ramping)
 * - Tracks 1..N: one track per ring, with per-channel pitch-bend for microtuning.
 */
object MidiExporter {

    const val PPQN = 480
    private const val SAMPLE_RATE = 48000

    fun exportMidiBytes(
        state: SequencerState,
        settings: AppSettings = AppSettings(),
        bars: Int = 4
    ): ByteArray {
        val activeScene = state.scenes[state.activeSceneIndex.coerceIn(0, state.scenes.lastIndex)]
        val bpm = (activeScene.bpm ?: state.bpm).coerceIn(40f, 240f)
        val samplesPerBeat = (SAMPLE_RATE * 60.0) / bpm
        val totalFrames = (samplesPerBeat * 4.0 * bars.coerceIn(1, 16)).roundToInt()

        val ringCount = state.ringCount.coerceIn(1, activeScene.rings.size)
        val eventsByRing = Array(ringCount) { ArrayList<AudioTriggerEvent>() }

        val kernel = SequencerKernel(SAMPLE_RATE.toFloat())
        kernel.reset(activeScene.seed, bpm)

        val blockL = FloatArray(512)
        val blockR = FloatArray(512)
        var pos = 0
        while (pos < totalFrames) {
            val chunk = minOf(512, totalFrames - pos)
            kernel.renderBlock(
                state = state,
                settings = settings,
                outLeft = blockL,
                outRight = blockR,
                numFrames = chunk,
                includeLoudnessNorm = false,
                includeEarbudSafe = false,
                includeEarcons = false,
                onTrigger = { evt ->
                    if (!evt.isSuppressed && evt.ringId in 0 until ringCount) {
                        eventsByRing[evt.ringId].add(evt)
                    }
                }
            )
            pos += chunk
        }

        val trackCount = 1 + ringCount
        val out = ByteArrayOutputStream()
        val dos = DataOutputStream(out)

        // MThd header
        dos.writeBytes("MThd")
        dos.writeInt(6)
        dos.writeShort(1) // Type 1
        dos.writeShort(trackCount)
        dos.writeShort(PPQN)

        // Track 0: Tempo track
        writeTrack(dos, buildTempoTrack(bpm))

        // Tracks 1..ringCount
        val samplesPerTick = samplesPerBeat / PPQN.toDouble()
        for (r in 0 until ringCount) {
            val ring = activeScene.rings[r]
            val channel = if (ring.voiceType.isPercussive) 9 else (r % 15).let { if (it >= 9) it + 1 else it }
            writeTrack(dos, buildRingTrack(eventsByRing[r], channel, samplesPerTick, ring.voiceType.isPercussive, r))
        }

        dos.flush()
        return out.toByteArray()
    }

    private fun buildTempoTrack(bpm: Float): ByteArray {
        val baos = ByteArrayOutputStream()
        val usPerQuarter = (60_000_000.0 / bpm).roundToInt().coerceIn(200_000, 2_000_000)
        writeVarLen(baos, 0)
        baos.write(0xFF)
        baos.write(0x51)
        baos.write(0x03)
        baos.write((usPerQuarter ushr 16) and 0xFF)
        baos.write((usPerQuarter ushr 8) and 0xFF)
        baos.write(usPerQuarter and 0xFF)

        // End of track
        writeVarLen(baos, 0)
        baos.write(0xFF); baos.write(0x2F); baos.write(0x00)
        return baos.toByteArray()
    }

    private fun buildRingTrack(
        events: List<AudioTriggerEvent>,
        channel: Int,
        samplesPerTick: Double,
        isPercussive: Boolean,
        ringIdx: Int
    ): ByteArray {
        data class MidiMsg(val tick: Long, val bytes: ByteArray)

        val msgs = ArrayList<MidiMsg>(events.size * 3)
        val noteLenTicks = (PPQN / 4).toLong() // 16th note duration

        for (evt in events) {
            val tick = (evt.timestampSample / samplesPerTick).roundToInt().toLong().coerceAtLeast(0L)
            val vel = (evt.velocity * 127f).roundToInt().coerceIn(1, 127)
            val note = if (isPercussive) (36 + ringIdx * 2).coerceIn(35, 81) else evt.midiNote.coerceIn(0, 127)

            if (!isPercussive) {
                val freq = (440.0 * Math.pow(2.0, (note - 69.0) / 12.0)).toFloat()
                val (_, bend) = ScaleQuantizer.midiNoteAndPitchBend(freq)
                val lsb = bend and 0x7F
                val msb = (bend ushr 7) and 0x7F
                msgs.add(MidiMsg(tick, byteArrayOf((0xE0 or channel).toByte(), lsb.toByte(), msb.toByte())))
            }

            msgs.add(MidiMsg(tick, byteArrayOf((0x90 or channel).toByte(), note.toByte(), vel.toByte())))
            msgs.add(MidiMsg(tick + noteLenTicks, byteArrayOf((0x80 or channel).toByte(), note.toByte(), 0)))
        }

        msgs.sortBy { it.tick }

        val baos = ByteArrayOutputStream()
        var lastTick = 0L
        for (m in msgs) {
            val delta = (m.tick - lastTick).coerceAtLeast(0L)
            lastTick = m.tick
            writeVarLen(baos, delta.toInt())
            baos.write(m.bytes)
        }
        writeVarLen(baos, 0)
        baos.write(0xFF); baos.write(0x2F); baos.write(0x00)
        return baos.toByteArray()
    }

    private fun writeTrack(dos: DataOutputStream, data: ByteArray) {
        dos.writeBytes("MTrk")
        dos.writeInt(data.size)
        dos.write(data)
    }

    private fun writeVarLen(out: ByteArrayOutputStream, value: Int) {
        var v = value.coerceAtLeast(0)
        val buf = IntArray(4)
        var count = 0
        do {
            buf[count++] = v and 0x7F
            v = v ushr 7
        } while (v > 0 && count < 4)

        for (i in count - 1 downTo 0) {
            val b = if (i > 0) buf[i] or 0x80 else buf[i]
            out.write(b)
        }
    }
}
