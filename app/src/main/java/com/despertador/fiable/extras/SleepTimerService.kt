package com.despertador.fiable.extras

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.despertador.fiable.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Temporizador para dormir: reproduce un audio (opcional) y lo va bajando hasta pararlo.
 * Al terminar pide el foco de audio, con lo que también pausa Spotify, YouTube, etc.
 */
class SleepTimerService : Service() {

    companion object {
        private const val ACTION_START = "start"
        private const val ACTION_STOP = "stop"
        private const val EXTRA_MINUTES = "minutes"
        private const val EXTRA_URI = "uri"
        private const val CHANNEL = "sleep"
        private const val NOTIF_ID = 3001
        private const val FADE_MS = 60_000L

        private val _endsAt = MutableStateFlow(0L)
        val endsAt: StateFlow<Long> = _endsAt

        fun start(context: Context, minutes: Int, uri: String?) {
            ContextCompat.startForegroundService(context,
                Intent(context, SleepTimerService::class.java).setAction(ACTION_START)
                    .putExtra(EXTRA_MINUTES, minutes).putExtra(EXTRA_URI, uri))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, SleepTimerService::class.java).setAction(ACTION_STOP))
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> begin(intent.getIntExtra(EXTRA_MINUTES, 30), intent.getStringExtra(EXTRA_URI))
            else -> finishTimer(pauseOthers = false)
        }
        return START_NOT_STICKY
    }

    private fun begin(minutes: Int, uri: String?) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.sleep_timer),
            NotificationManager.IMPORTANCE_LOW))
        val stopPi = PendingIntent.getService(this, 1,
            Intent(this, SleepTimerService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val total = minutes * 60_000L
        val end = System.currentTimeMillis() + total
        val notif = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_alarm)
            .setContentTitle(getString(R.string.sleep_timer))
            .setContentText(getString(R.string.sleep_running, minutes))
            .setWhen(end).setUsesChronometer(true)
            .apply { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) setChronometerCountDown(true) }
            .setOngoing(true)
            .addAction(0, getString(R.string.stop), stopPi)
            .build()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        ServiceCompat.startForeground(this, NOTIF_ID, notif, type)

        handler.removeCallbacksAndMessages(null)
        releasePlayer()
        if (uri != null) {
            try {
                player = MediaPlayer().apply {
                    setAudioAttributes(AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    setDataSource(this@SleepTimerService, Uri.parse(uri))
                    isLooping = true
                    prepare(); start()
                }
            } catch (_: Exception) { releasePlayer() }
        }
        _endsAt.value = end
        val fadeStart = (total - FADE_MS).coerceAtLeast(0)
        handler.postDelayed({ fadeOut(end) }, fadeStart)
    }

    private fun fadeOut(end: Long) {
        handler.post(object : Runnable {
            override fun run() {
                val left = end - System.currentTimeMillis()
                if (left <= 0) { finishTimer(pauseOthers = true); return }
                val v = (left.toFloat() / FADE_MS).coerceIn(0f, 1f)
                player?.setVolume(v, v)
                handler.postDelayed(this, 500)
            }
        })
    }

    private fun finishTimer(pauseOthers: Boolean) {
        handler.removeCallbacksAndMessages(null)
        releasePlayer()
        if (pauseOthers) {
            // Pedir el foco de audio de forma permanente hace que las demás apps pausen.
            val am = getSystemService(AudioManager::class.java)
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
                .build()
            am.requestAudioFocus(req)
            handler.postDelayed({ am.abandonAudioFocusRequest(req) }, 1000)
        }
        _endsAt.value = 0L
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        if (pauseOthers) handler.postDelayed({ stopSelf() }, 1500) else stopSelf()
    }

    private fun releasePlayer() {
        try { player?.stop() } catch (_: Exception) {}
        player?.release(); player = null
    }

    override fun onDestroy() {
        releasePlayer()
        _endsAt.value = 0L
        super.onDestroy()
    }
}
