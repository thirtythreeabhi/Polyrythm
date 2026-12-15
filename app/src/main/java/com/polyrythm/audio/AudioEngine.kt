package com.polyrythm.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Process
import com.polyrythm.engine.AppSettings
import com.polyrythm.engine.AudioTriggerEvent
import com.polyrythm.engine.FillStyle
import com.polyrythm.engine.SequencerState
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Real-time low-latency AudioTrack engine with lock-free double-buffered snapshot,
 * SPSC trigger telemetry ring buffer, and commute-safety audio focus / noisy-audio handling (§2).
 */
class AudioEngine(
    private val context: Context,
    private val onSafetyPause: () -> Unit,
    private val onBarBoundary: (Int) -> Unit
) {
    companion object {
        const val SAMPLE_RATE = 48000
        const val BLOCK_FRAMES = 192
        const val TRIGGER_QUEUE_SIZE = 128
    }

    private val kernel = SequencerKernel(SAMPLE_RATE.toFloat())
    private val stateRef = AtomicReference<SequencerState>()
    private val settingsRef = AtomicReference(AppSettings())

    // Lock-free SPSC ring buffer for Audio -> UI trigger telemetry
    private val triggerBuffer = Array<AudioTriggerEvent?>(TRIGGER_QUEUE_SIZE) { null }
    private val writeIdx = AtomicInteger(0)
    private val readIdx = AtomicInteger(0)

    // Snapshot of 64-sample waveform & ring phases for UI
    @Volatile
    var latestWaveform64: FloatArray = FloatArray(SequencerKernel.TELEMETRY_WAVE_SIZE)
        private set

    @Volatile
    var latestRingPhases: FloatArray = FloatArray(SequencerKernel.MAX_RINGS)
        private set

    @Volatile
    var currentSamplePosition: Long = 0L
        private set

    @Volatile
    var isHeadphonesOrBtConnected: Boolean = false
        private set

    @Volatile
    var currentOutputDeviceKey: String = "speaker"
        private set

    @Volatile
    var activeFillStyle: FillStyle = FillStyle.NONE

    fun beatsRemainingInBar(): Float = kernel.beatsRemainingInBar()

    @Volatile
    private var running = false
    private var audioThread: Thread? = null
    private var audioTrack: AudioTrack? = null
    private var pausedByFocusLoss = false

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var focusRequest: AudioFocusRequest? = null

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                refreshAudioRoute()
                onSafetyPause()
            }
        }
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                val st = stateRef.get()
                if (st?.isPlaying == true) {
                    pausedByFocusLoss = true
                    onSafetyPause()
                }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                pausedByFocusLoss = false
            }
        }
    }

    fun updateState(state: SequencerState, settings: AppSettings) {
        val prev = stateRef.get()
        stateRef.set(state)
        settingsRef.set(settings)

        if (prev == null || prev.activeSceneIndex != state.activeSceneIndex) {
            val scene = state.scenes.getOrNull(state.activeSceneIndex)
            if (scene != null && prev != null && prev.isPlaying) {
                kernel.reseedStreams(scene.seed)
                if (settings.pocketCueMode != com.polyrythm.engine.PocketCueMode.OFF) {
                    kernel.triggerSceneEarcon(state.activeSceneIndex, state.rootNoteMidi, state.scale, state.tuning)
                }
            }
        }
        if (state.isPlaying && prev?.isPlaying != true) {
            val scene = state.scenes.getOrNull(state.activeSceneIndex)
            if (scene != null) {
                kernel.reset(scene.seed, scene.bpm ?: state.bpm)
            }
            requestAudioFocus()
        }
    }

    fun start() {
        if (running) return
        running = true
        refreshAudioRoute()
        context.registerReceiver(noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))

        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_FLOAT
        ).coerceAtLeast(BLOCK_FRAMES * 2 * 4 * 2)

        val builder = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf)
            .setTransferMode(AudioTrack.MODE_STREAM)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        }

        val track = builder.build()
        audioTrack = track
        track.play()

        audioThread = thread(name = "PolyrythmAudio", priority = Thread.MAX_PRIORITY) {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val left = FloatArray(BLOCK_FRAMES)
            val right = FloatArray(BLOCK_FRAMES)
            val interleaved = FloatArray(BLOCK_FRAMES * 2)

            while (running) {
                val st = stateRef.get()
                val set = settingsRef.get()
                if (st == null || !st.isPlaying) {
                    interleaved.fill(0f)
                    track.write(interleaved, 0, interleaved.size, AudioTrack.WRITE_BLOCKING)
                    continue
                }

                val earbudSafeActive = set.earbudSafe && isHeadphonesOrBtConnected
                kernel.renderBlock(
                    state = st,
                    settings = set,
                    outLeft = left,
                    outRight = right,
                    numFrames = BLOCK_FRAMES,
                    includeLoudnessNorm = set.loudnessNormalization,
                    includeEarbudSafe = earbudSafeActive,
                    includeEarcons = true,
                    activeFillStyle = activeFillStyle,
                    onTrigger = { evt -> pushTrigger(evt) },
                    onBarBoundary = onBarBoundary
                )

                for (i in 0 until BLOCK_FRAMES) {
                    interleaved[i * 2] = left[i]
                    interleaved[i * 2 + 1] = right[i]
                }

                latestWaveform64 = kernel.waveform64.copyOf()
                latestRingPhases = kernel.normalizedRingPhases.copyOf()
                currentSamplePosition = kernel.totalSamplesRendered

                track.write(interleaved, 0, interleaved.size, AudioTrack.WRITE_BLOCKING)
            }
        }
    }

    fun stop() {
        running = false
        try {
            context.unregisterReceiver(noisyReceiver)
        } catch (_: IllegalArgumentException) {
        }
        audioThread?.join(500)
        audioThread = null
        audioTrack?.run {
            try {
                pause()
                flush()
                release()
            } catch (_: IllegalStateException) {
            }
        }
        audioTrack = null
        abandonAudioFocus()
    }

    fun drainTriggers(out: MutableList<AudioTriggerEvent>) {
        var r = readIdx.get()
        val w = writeIdx.get()
        while (r != w) {
            val item = triggerBuffer[r]
            if (item != null) {
                out.add(item)
                triggerBuffer[r] = null
            }
            r = (r + 1) % TRIGGER_QUEUE_SIZE
        }
        readIdx.set(r)
    }

    fun refreshAudioRoute() {
        val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val btOrWired = devices.firstOrNull { d ->
            d.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                d.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                d.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                d.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                d.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        }
        isHeadphonesOrBtConnected = btOrWired != null
        currentOutputDeviceKey = btOrWired?.let { "${it.type}:${it.productName}" } ?: "speaker"
    }

    fun estimatedLatencyMs(): Float {
        val set = settingsRef.get()
        val userOffset = set.visualLatencyOffsetMs[currentOutputDeviceKey]
        if (userOffset != null) return userOffset
        val isBt = currentOutputDeviceKey.startsWith("${AudioDeviceInfo.TYPE_BLUETOOTH_A2DP}:") ||
            currentOutputDeviceKey.startsWith("${AudioDeviceInfo.TYPE_BLE_HEADSET}:")
        return if (isBt) 110f else 14f
    }

    private fun pushTrigger(evt: AudioTriggerEvent) {
        val w = writeIdx.get()
        val nextW = (w + 1) % TRIGGER_QUEUE_SIZE
        if (nextW != readIdx.get()) {
            triggerBuffer[w] = evt
            writeIdx.set(nextW)
        }
    }

    private fun requestAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setOnAudioFocusChangeListener(focusListener)
                .build()
            focusRequest = req
            audioManager.requestAudioFocus(req)
        }
    }

    private fun abandonAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        }
    }
}
