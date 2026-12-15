package com.polyrythm.ui.canvas

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.polyrythm.engine.HapticIntensity

enum class HapticEvent {
    ROTATE_STEP,
    PULSE_STEP,
    RANGE_BOUNDARY,
    RING_SELECT,
    MUTE,
    UNMUTE,
    LOCK,
    UNLOCK,
    LONG_PRESS_OPEN,
    SCENE_QUEUED,
    SCENE_SWITCHED,
    MUTATE,
    UNDO_STEP,
    SCRUB_TICK
}

/**
 * Distinct haptic vocabulary with API 31+ composition primitives and minSdk 26 fallbacks (§4).
 */
class HapticController(context: Context) {

    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
        vm?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    private val hasAmplitude: Boolean = vibrator?.hasAmplitudeControl() == true
    private var lastMirrorMs: Long = 0L

    @Volatile
    var isFingerDown: Boolean = false

    fun trigger(event: HapticEvent, intensity: HapticIntensity) {
        val vib = vibrator ?: return
        if (intensity == HapticIntensity.OFF || !vib.hasVibrator()) return
        val scale = if (intensity == HapticIntensity.LOW) 0.55f else 1.0f

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val comp = VibrationEffect.startComposition()
            when (event) {
                HapticEvent.ROTATE_STEP -> comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.6f * scale)
                HapticEvent.PULSE_STEP -> comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.8f * scale)
                HapticEvent.RANGE_BOUNDARY -> {
                    comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 1.0f * scale)
                    comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 1.0f * scale, 45)
                }
                HapticEvent.RING_SELECT -> comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.5f * scale)
                HapticEvent.MUTE -> comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, 1.0f * scale)
                HapticEvent.UNMUTE -> comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_QUICK_RISE, 0.7f * scale)
                HapticEvent.LOCK -> {
                    comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.7f * scale)
                    comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.7f * scale, 40)
                }
                HapticEvent.UNLOCK -> comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.7f * scale)
                HapticEvent.LONG_PRESS_OPEN -> comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.9f * scale)
                HapticEvent.SCENE_QUEUED -> comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.5f * scale)
                HapticEvent.SCENE_SWITCHED -> comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 1.0f * scale)
                HapticEvent.MUTATE -> comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_SPIN, 0.8f * scale)
                HapticEvent.UNDO_STEP -> comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_QUICK_FALL, 0.5f * scale)
                HapticEvent.SCRUB_TICK -> comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.4f * scale)
            }
            vib.vibrate(comp.compose())
            return
        }

        // minSdk 26 fallback
        val (ms, amp) = when (event) {
            HapticEvent.ROTATE_STEP, HapticEvent.SCRUB_TICK -> 8L to 120
            HapticEvent.PULSE_STEP, HapticEvent.SCENE_QUEUED -> 14L to 170
            HapticEvent.RANGE_BOUNDARY -> 22L to 230
            HapticEvent.RING_SELECT -> 6L to 90
            HapticEvent.MUTE -> 30L to 180
            HapticEvent.UNMUTE, HapticEvent.LOCK, HapticEvent.UNLOCK -> 12L to 140
            HapticEvent.LONG_PRESS_OPEN, HapticEvent.SCENE_SWITCHED, HapticEvent.MUTATE -> 24L to 220
            HapticEvent.UNDO_STEP -> 10L to 130
        }
        val finalAmp = if (hasAmplitude) (amp * scale).toInt().coerceIn(1, 255) else VibrationEffect.DEFAULT_AMPLITUDE
        vib.vibrate(VibrationEffect.createOneShot(ms, finalAmp))
    }

    /**
     * Haptic rhythm mirroring (§3): rate-limited >= 40ms and suppressed while a finger is down.
     */
    fun mirrorHit(velocity: Float, intensity: HapticIntensity, nowMs: Long) {
        if (intensity == HapticIntensity.OFF || isFingerDown) return
        if (nowMs - lastMirrorMs < 40L) return
        val vib = vibrator ?: return
        if (!vib.hasVibrator()) return
        lastMirrorMs = nowMs

        val scale = if (intensity == HapticIntensity.LOW) 0.55f else 1.0f
        val dur = (8f + velocity * 4f).toLong().coerceIn(8L, 12L)
        val amp = if (hasAmplitude) {
            (velocity * 220f * scale).toInt().coerceIn(30, 255)
        } else {
            VibrationEffect.DEFAULT_AMPLITUDE
        }
        vib.vibrate(VibrationEffect.createOneShot(dur, amp))
    }
}
