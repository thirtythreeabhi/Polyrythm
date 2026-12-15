package com.polyrythm.export

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import com.polyrythm.audio.SequencerKernel
import com.polyrythm.engine.*
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Seamlessly looping square video exporter (1080x1080, 60fps, H.264 + AAC 48kHz) (§6).
 * Audio and video frames are driven from the same seeded [SequencerKernel] pass.
 */
object VideoLoopExporter {

    private const val WIDTH = 1080
    private const val HEIGHT = 1080
    private const val FPS = 60
    private const val SAMPLE_RATE = 48000

    fun exportMp4(
        outputFile: File,
        state: SequencerState,
        settings: AppSettings,
        bars: Int = 2,
        burnCaption: Boolean = true
    ) {
        val activeScene = state.scenes[state.activeSceneIndex.coerceIn(0, state.scenes.lastIndex)]
        val bpm = (activeScene.bpm ?: state.bpm).coerceIn(40f, 240f)
        val durationSec = (bars.coerceIn(1, 8) * 4.0 * 60.0) / bpm
        val totalVideoFrames = (durationSec * FPS).roundToInt().coerceAtLeast(1)
        val totalAudioFrames = (durationSec * SAMPLE_RATE).roundToInt().coerceAtLeast(1)

        // 1. Render deterministic seeded audio + collect trigger events
        val kernel = SequencerKernel(SAMPLE_RATE.toFloat())
        kernel.reset(activeScene.seed, bpm)
        val triggers = ArrayList<AudioTriggerEvent>(512)
        val audioL = FloatArray(totalAudioFrames)
        val audioR = FloatArray(totalAudioFrames)
        val blockL = FloatArray(512)
        val blockR = FloatArray(512)
        var pos = 0
        while (pos < totalAudioFrames) {
            val chunk = minOf(512, totalAudioFrames - pos)
            kernel.renderBlock(
                state = state,
                settings = settings,
                outLeft = blockL,
                outRight = blockR,
                numFrames = chunk,
                includeLoudnessNorm = settings.loudnessNormalization,
                includeEarbudSafe = false,
                includeEarcons = false,
                onTrigger = { if (!it.isSuppressed) triggers.add(it) }
            )
            System.arraycopy(blockL, 0, audioL, pos, chunk)
            System.arraycopy(blockR, 0, audioR, pos, chunk)
            pos += chunk
        }

        // 2. Configure H.264 video encoder + AAC audio encoder + MediaMuxer
        val videoFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, WIDTH, HEIGHT).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 6_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val videoCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        videoCodec.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val inputSurface = videoCodec.createInputSurface()
        videoCodec.start()

        val audioFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 2).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        val audioCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        audioCodec.configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        audioCodec.start()

        val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var videoTrackIdx = -1
        var audioTrackIdx = -1
        var muxerStarted = false

        val vInfo = MediaCodec.BufferInfo()
        val aInfo = MediaCodec.BufferInfo()

        fun drainEncoder(codec: MediaCodec, info: MediaCodec.BufferInfo, isVideo: Boolean, eos: Boolean) {
            if (eos && isVideo) codec.signalEndOfInputStream()
            while (true) {
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!eos) break
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (isVideo) videoTrackIdx = muxer.addTrack(codec.outputFormat)
                    else audioTrackIdx = muxer.addTrack(codec.outputFormat)
                    if (videoTrackIdx >= 0 && audioTrackIdx >= 0 && !muxerStarted) {
                        muxer.start()
                        muxerStarted = true
                    }
                } else if (outIdx >= 0) {
                    val buf = codec.getOutputBuffer(outIdx)
                    if (buf != null && info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && muxerStarted) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        val track = if (isVideo) videoTrackIdx else audioTrackIdx
                        muxer.writeSampleData(track, buf, info)
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                }
            }
        }

        // Feed audio samples in chunks and render video frames
        var audioSampleCursor = 0
        var videoFrameIdx = 0
        val samplesPerVideoFrame = SAMPLE_RATE.toDouble() / FPS

        while (videoFrameIdx < totalVideoFrames || audioSampleCursor < totalAudioFrames) {
            if (videoFrameIdx < totalVideoFrames) {
                val canvas = inputSurface.lockCanvas(null)
                try {
                    val frameSample = (videoFrameIdx * samplesPerVideoFrame).toLong()
                    drawDeterministicFrame(canvas, activeScene, state.ringCount, bpm, frameSample, triggers, burnCaption)
                } finally {
                    inputSurface.unlockCanvasAndPost(canvas)
                }
                videoFrameIdx++
                drainEncoder(videoCodec, vInfo, isVideo = true, eos = videoFrameIdx == totalVideoFrames)
            }

            if (audioSampleCursor < totalAudioFrames) {
                val inIdx = audioCodec.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    val inBuf = audioCodec.getInputBuffer(inIdx)!!
                    inBuf.clear()
                    val maxFrames = inBuf.remaining() / 4
                    val framesToWrite = minOf(1024, maxFrames, totalAudioFrames - audioSampleCursor)
                    for (i in 0 until framesToWrite) {
                        val sIdx = audioSampleCursor + i
                        val l16 = (audioL[sIdx].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
                        val r16 = (audioR[sIdx].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
                        inBuf.putShort(l16)
                        inBuf.putShort(r16)
                    }
                    val ptsUs = (audioSampleCursor * 1_000_000L) / SAMPLE_RATE
                    audioSampleCursor += framesToWrite
                    val flags = if (audioSampleCursor >= totalAudioFrames) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                    audioCodec.queueInputBuffer(inIdx, 0, framesToWrite * 4, ptsUs, flags)
                }
                drainEncoder(audioCodec, aInfo, isVideo = false, eos = audioSampleCursor >= totalAudioFrames)
            }
        }

        videoCodec.stop(); videoCodec.release()
        audioCodec.stop(); audioCodec.release()
        inputSurface.release()
        if (muxerStarted) muxer.stop()
        muxer.release()
    }

    private fun drawDeterministicFrame(
        canvas: Canvas,
        scene: SceneState,
        ringCount: Int,
        bpm: Float,
        frameSample: Long,
        triggers: List<AudioTriggerEvent>,
        burnCaption: Boolean
    ) {
        canvas.drawColor(0xFFF4F1EA.toInt())
        val cx = WIDTH / 2f
        val cy = HEIGHT / 2f
        val rInner = WIDTH * 0.20f
        val rOuter = WIDTH * 0.43f
        val count = ringCount.coerceIn(1, scene.rings.size)
        val colors = intArrayOf(
            0xFFD9534F.toInt(), 0xFF2B59C3.toInt(), 0xFFD4A017.toInt(),
            0xFF2E6F40.toInt(), 0xFF7D4E7D.toInt(), 0xFF4A6B82.toInt()
        )
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 5f
            strokeJoin = Paint.Join.ROUND
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val samplesPerQuarter = (SAMPLE_RATE * 60.0) / bpm

        for (i in 0 until count) {
            val ring = scene.rings[i]
            val radius = if (count == 1) rOuter else rInner + (rOuter - rInner) * (i.toFloat() / (count - 1))
            val color = colors[i % colors.size]
            strokePaint.color = color
            fillPaint.color = color
            val alpha = if (ring.isMuted) 70 else 230
            strokePaint.alpha = alpha
            fillPaint.alpha = alpha

            val pat = Bjorklund.patternForRing(ring)
            val pts = ArrayList<Pair<Float, Float>>()
            for (j in pat.indices) {
                if (pat[j]) {
                    val a = (-PI / 2.0 + (2.0 * PI * j) / pat.size).toFloat()
                    val px = cx + cos(a) * radius
                    val py = cy + sin(a) * radius
                    pts.add(px to py)
                    canvas.drawCircle(px, py, 10f, fillPaint)
                }
            }
            if (pts.size >= 2) {
                val path = Path().apply {
                    moveTo(pts[0].first, pts[0].second)
                    for (p in 1 until pts.size) lineTo(pts[p].first, pts[p].second)
                    if (pts.size > 2) close()
                }
                canvas.drawPath(path, strokePaint)
            }

            // Deterministic playhead
            val loopSamples = (samplesPerQuarter / (4.0 * ring.clockMultiplier.factor)) * ring.steps
            val phase = ((frameSample % loopSamples) / loopSamples).toFloat()
            val headA = (-PI / 2.0 + 2.0 * PI * phase).toFloat()
            fillPaint.color = 0xFF1A1A1A.toInt()
            canvas.drawCircle(cx + cos(headA) * radius, cy + sin(headA) * radius, 9f, fillPaint)
        }

        // Ripples from triggers within last 220ms
        val windowSamples = (SAMPLE_RATE * 0.22f).toLong()
        for (t in triggers) {
            val age = frameSample - t.timestampSample
            if (age in 0..windowSamples && t.ringId < count) {
                val frac = age.toFloat() / windowSamples
                val r = if (count == 1) rOuter else rInner + (rOuter - rInner) * (t.ringId.toFloat() / (count - 1))
                val steps = scene.rings[t.ringId].steps.coerceAtLeast(1)
                val a = (-PI / 2.0 + (2.0 * PI * t.stepIndex) / steps).toFloat()
                strokePaint.color = colors[t.ringId % colors.size]
                strokePaint.alpha = ((1f - frac) * 200).toInt()
                canvas.drawCircle(cx + cos(a) * r, cy + sin(a) * r, 10f + frac * 38f, strokePaint)
            }
        }

        if (burnCaption) {
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF1A1A1A.toInt()
                textSize = 28f
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText(NotationParser.formatCompactSummary(scene, ringCount), cx, HEIGHT - 42f, textPaint)
        }
    }
}
