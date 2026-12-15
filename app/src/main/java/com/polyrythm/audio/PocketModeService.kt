package com.polyrythm.audio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.media.app.NotificationCompat.MediaStyle
import com.polyrythm.MainActivity
import com.polyrythm.R
import com.polyrythm.engine.Bjorklund
import com.polyrythm.engine.NotationParser
import com.polyrythm.engine.PocketCueMode
import com.polyrythm.engine.SceneState
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pocket Mode Foreground Service (§6):
 * - Partial wake lock only while playing
 * - MediaSessionCompat for earbud NEXT/PREVIOUS scene cycling and 512x512 lock-screen polygon art
 * - Optional offline TextToSpeech cue ("Scene B") when pocketCueMode == SPEECH
 */
class PocketModeService : Service() {

    companion object {
        const val CHANNEL_ID = "polyrythm_pocket_mode"
        const val NOTIFICATION_ID = 1001
        const val ACTION_PLAY_PAUSE = "com.polyrythm.POCKET_PLAY_PAUSE"
        const val ACTION_NEXT_SCENE = "com.polyrythm.POCKET_NEXT_SCENE"
        const val ACTION_PREV_SCENE = "com.polyrythm.POCKET_PREV_SCENE"

        @Volatile
        var onMediaCommand: ((String) -> Unit)? = null

        private val json = Json { ignoreUnknownKeys = true }

        fun updateNotification(
            context: Context,
            isPlaying: Boolean,
            scene: SceneState,
            ringCount: Int,
            bpm: Float,
            cueMode: PocketCueMode = PocketCueMode.EARCON,
            announceSceneChange: Boolean = false
        ) {
            val intent = Intent(context, PocketModeService::class.java).apply {
                putExtra("isPlaying", isPlaying)
                putExtra("sceneJson", json.encodeToString(scene))
                putExtra("bpm", bpm.toInt())
                putExtra("ringCount", ringCount)
                putExtra("cueMode", cueMode.name)
                putExtra("announce", announceSceneChange)
            }
            if (isPlaying) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } else {
                context.stopService(intent)
            }
        }
    }

    private lateinit var mediaSession: MediaSessionCompat
    private var wakeLock: PowerManager.WakeLock? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var hasOfflineVoice = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        mediaSession = MediaSessionCompat(this, "PolyrythmPocket").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() { onMediaCommand?.invoke(ACTION_PLAY_PAUSE) }
                override fun onPause() { onMediaCommand?.invoke(ACTION_PLAY_PAUSE) }
                override fun onSkipToNext() { onMediaCommand?.invoke(ACTION_NEXT_SCENE) }
                override fun onSkipToPrevious() { onMediaCommand?.invoke(ACTION_PREV_SCENE) }
            })
            isActive = true
        }
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val res = tts?.setLanguage(Locale.getDefault())
                ttsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
                hasOfflineVoice = ttsReady && (tts?.voice?.isNetworkConnectionRequired == false)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == ACTION_PLAY_PAUSE || action == ACTION_NEXT_SCENE || action == ACTION_PREV_SCENE) {
            onMediaCommand?.invoke(action)
            return START_NOT_STICKY
        }

        val isPlaying = intent?.getBooleanExtra("isPlaying", true) ?: true
        val sceneJson = intent?.getStringExtra("sceneJson")
        val scene = sceneJson?.let {
            try { json.decodeFromString<SceneState>(it) } catch (_: Exception) { null }
        }
        val ringCount = intent?.getIntExtra("ringCount", 4) ?: 4
        val bpm = intent?.getIntExtra("bpm", 112) ?: 112
        val cueModeName = intent?.getStringExtra("cueMode") ?: PocketCueMode.EARCON.name
        val announce = intent?.getBooleanExtra("announce", false) ?: false

        if (isPlaying) acquireWakeLock() else releaseWakeLock()

        val stateCode = if (isPlaying) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED
        mediaSession.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(
                    PlaybackStateCompat.ACTION_PLAY_PAUSE or
                        PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                        PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
                )
                .setState(stateCode, 0L, 1f)
                .build()
        )

        val sceneName = scene?.name ?: "Scene"
        val summary = if (scene != null) NotationParser.formatCompactSummary(scene, ringCount) else ""
        val art = if (scene != null) renderScenePolygonArt(scene, ringCount) else Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)

        mediaSession.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, sceneName)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, "$bpm BPM · $summary")
                .putBitmap(MediaMetadataCompat.METADATA_KEY_ART, art)
                .build()
        )

        if (announce && cueModeName == PocketCueMode.SPEECH.name && hasOfflineVoice) {
            tts?.speak("Scene $sceneName", TextToSpeech.QUEUE_FLUSH, null, "scene_cue")
        }

        startForeground(NOTIFICATION_ID, buildNotification(sceneName, "$bpm BPM · $summary", isPlaying))
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        releaseWakeLock()
        tts?.stop()
        tts?.shutdown()
        mediaSession.isActive = false
        mediaSession.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(title: String, subtitle: String, isPlaying: Boolean): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val prevIntent = PendingIntent.getService(
            this, 1, Intent(this, PocketModeService::class.java).setAction(ACTION_PREV_SCENE), PendingIntent.FLAG_IMMUTABLE
        )
        val toggleIntent = PendingIntent.getService(
            this, 2, Intent(this, PocketModeService::class.java).setAction(ACTION_PLAY_PAUSE), PendingIntent.FLAG_IMMUTABLE
        )
        val nextIntent = PendingIntent.getService(
            this, 3, Intent(this, PocketModeService::class.java).setAction(ACTION_NEXT_SCENE), PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setContentIntent(openApp)
            .setOngoing(isPlaying)
            .addAction(android.R.drawable.ic_media_previous, "Prev", prevIntent)
            .addAction(
                if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (isPlaying) "Pause" else "Play",
                toggleIntent
            )
            .addAction(android.R.drawable.ic_media_next, "Next", nextIntent)
            .setStyle(MediaStyle().setMediaSession(mediaSession.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .build()
    }

    private fun renderScenePolygonArt(scene: SceneState, ringCount: Int): Bitmap {
        val size = 512
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(0xFFF4F1EA.toInt())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 6f
            strokeJoin = Paint.Join.ROUND
        }
        val colors = intArrayOf(
            0xFFD9534F.toInt(), 0xFF2B59C3.toInt(), 0xFFD4A017.toInt(),
            0xFF2E6F40.toInt(), 0xFF7D4E7D.toInt(), 0xFF4A6B82.toInt()
        )
        val count = ringCount.coerceIn(1, scene.rings.size)
        val cx = size / 2f
        val cy = size / 2f
        val rInner = size * 0.19f
        val rOuter = size * 0.42f

        for (i in 0 until count) {
            val ring = scene.rings[i]
            val radius = if (count == 1) rOuter else rInner + (rOuter - rInner) * (i.toFloat() / (count - 1))
            paint.color = colors[i % colors.size]
            paint.alpha = if (ring.isMuted) 70 else 235
            val pat = Bjorklund.patternForRing(ring)
            val pts = ArrayList<Pair<Float, Float>>()
            for (j in pat.indices) {
                if (pat[j]) {
                    val a = (-PI / 2.0 + (2.0 * PI * j) / pat.size).toFloat()
                    pts.add((cx + cos(a) * radius) to (cy + sin(a) * radius))
                }
            }
            if (pts.size >= 2) {
                val path = Path().apply {
                    moveTo(pts[0].first, pts[0].second)
                    for (p in 1 until pts.size) lineTo(pts[p].first, pts[p].second)
                    if (pts.size > 2) close()
                }
                c.drawPath(path, paint)
            } else if (pts.size == 1) {
                c.drawLine(cx, cy, pts[0].first, pts[0].second, paint)
            }
        }
        return bmp
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Polyrythm::PocketMode").apply {
            acquire(60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val chan = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.pocket_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(chan)
        }
    }
}
