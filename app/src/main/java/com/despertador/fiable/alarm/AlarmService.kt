package com.despertador.fiable.alarm

import android.app.Notification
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
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.despertador.fiable.R
import com.despertador.fiable.data.Alarm
import com.despertador.fiable.data.AlarmRepository
import com.despertador.fiable.data.Settings
import com.despertador.fiable.ui.AlarmActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.text.DateFormat
import java.util.Date

/**
 * Servicio en primer plano que hace sonar la alarma.
 * Principio de diseño: "si algo falla, que suene igual". Cada paso tiene un plan B:
 *  sonido elegido -> sonido de alarma del sistema -> cualquier tono -> pitido generado.
 */
class AlarmService : Service() {

    companion object {
        private const val TAG = "AlarmService"
        const val ACTION_START = "start"
        const val ACTION_SNOOZE = "snooze"
        const val ACTION_DISMISS = "dismiss"
        const val CHANNEL_RINGING = "ringing"
        const val CHANNEL_MISSED = "missed"
        const val CHANNEL_SNOOZED = "snoozed"
        private const val NOTIF_ID = 1001

        private val _ringing = MutableStateFlow<Alarm?>(null)
        /** Alarma sonando ahora mismo (la pantalla de alarma lo observa). */
        val ringing: StateFlow<Alarm?> = _ringing

        fun intent(context: Context, action: String, id: Int) =
            Intent(context, AlarmService::class.java).setAction(action)
                .putExtra(AlarmScheduler.EXTRA_ID, id)

        fun createChannels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_RINGING, context.getString(R.string.channel_ringing),
                    NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(null, null) // el sonido lo reproducimos nosotros
                    enableVibration(false)
                    setBypassDnd(true)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
            )
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_SNOOZED, context.getString(R.string.channel_snoozed),
                    NotificationManager.IMPORTANCE_LOW)
            )
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_MISSED, context.getString(R.string.channel_missed),
                    NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var tone: ToneGenerator? = null
    private var vibrator: Vibrator? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var focusRequest: AudioFocusRequest? = null
    private var savedAlarmVolume = -1
    private var current: Alarm? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getIntExtra(AlarmScheduler.EXTRA_ID, -1) ?: -1
        when (intent?.action) {
            ACTION_START -> start(id)
            ACTION_SNOOZE -> { if (current?.id == id) snooze() else stopIfIdle() }
            ACTION_DISMISS -> { if (current?.id == id) dismiss() else stopIfIdle() }
            else -> stopIfIdle()
        }
        // Si el sistema mata el servicio no queremos que lo reinicie sin intent.
        return START_NOT_STICKY
    }

    private fun start(id: Int) {
        val repo = AlarmRepository(this)
        val alarm = repo.get(id)
        // startForeground SIEMPRE primero: si no, Android mata la app a los pocos segundos.
        goForeground(alarm ?: Alarm(id = id))
        WakeLocks.releaseHandoff()
        AlarmScheduler.hideSnoozeNotification(this, id)
        if (alarm == null) { stopEverything(); return }

        // Si ya sonaba otra, se silencia esa (queda como "apagada").
        current?.let { stopSound(); finishAlarm(it, dismissed = true) }

        // Programar YA la siguiente ocurrencia: aunque el proceso muera ahora mismo,
        // mañana volverá a sonar.
        val now = System.currentTimeMillis()
        var updated = alarm.copy(snoozeUntil = 0L, skipAt = if (alarm.skipAt <= now) 0L else alarm.skipAt)
        if (!alarm.isRepeating && !alarm.isNap) updated = updated.copy(enabled = false)
        repo.save(updated)
        AlarmScheduler.rescheduleAll(this)

        current = updated
        _ringing.value = updated
        acquireWakeLock()
        startSound(updated)
        if (updated.vibrate) startVibration()
        val timeoutMs = Settings(this).ringTimeoutMinutes * 60_000L
        handler.postDelayed(timeoutRunnable, timeoutMs)
        // En móviles sin restricción de pantalla completa también abrimos la actividad directamente.
        try {
            startActivity(AlarmActivity.intent(this, updated.id))
        } catch (_: Exception) { /* la notificación a pantalla completa se encarga */ }
    }

    private val timeoutRunnable = Runnable {
        val a = current ?: return@Runnable
        notifyMissed(a)
        dismiss()
    }

    private fun snooze() {
        val a = current ?: return stopEverything()
        val repo = AlarmRepository(this)
        val until = System.currentTimeMillis() + a.snoozeMinutes * 60_000L
        repo.save((repo.get(a.id) ?: a).copy(snoozeUntil = until))
        AlarmScheduler.rescheduleAll(this)
        AlarmScheduler.showSnoozeNotification(this, a, until)
        current = null
        stopEverything()
    }

    private fun dismiss() {
        val a = current ?: return stopEverything()
        finishAlarm(a, dismissed = true)
        current = null
        stopEverything()
    }

    private fun finishAlarm(a: Alarm, dismissed: Boolean) {
        if (dismissed && a.isNap) {
            AlarmScheduler.cancel(this, a.id)
            AlarmRepository(this).delete(a.id)
            AlarmScheduler.rescheduleAll(this)
        }
    }

    // ---------- Sonido ----------

    private fun startSound(alarm: Alarm) {
        val am = getSystemService(AudioManager::class.java)
        ensureMinimumVolume(am)
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attrs).build().also { am.requestAudioFocus(it) }

        val candidates = listOfNotNull(
            alarm.soundUri?.let(Uri::parse),
            RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
        )
        for (uri in candidates) {
            try {
                val mp = MediaPlayer()
                mp.setAudioAttributes(attrs)
                mp.setDataSource(this, uri)
                mp.isLooping = true
                mp.setOnErrorListener { _, what, extra ->
                    Log.e(TAG, "Error reproduciendo ($what/$extra), paso al pitido")
                    releasePlayer(); startToneFallback(); true
                }
                mp.prepare()
                player = mp
                startFadeIn(alarm.fadeInSeconds)
                mp.start()
                return
            } catch (e: Exception) {
                // Archivo borrado, tarjeta SD quitada, móvil aún bloqueado tras reinicio...
                Log.w(TAG, "No se pudo usar $uri: ${e.message}")
                releasePlayer()
            }
        }
        startToneFallback()
    }

    private fun startFadeIn(seconds: Int) {
        val mp = player ?: return
        if (seconds <= 0) { mp.setVolume(1f, 1f); return }
        val steps = seconds * 4
        var step = 0
        mp.setVolume(0.05f, 0.05f)
        handler.post(object : Runnable {
            override fun run() {
                val p = player ?: return
                step++
                val v = (0.05f + 0.95f * step / steps).coerceAtMost(1f)
                // Curva cuadrática: el oído percibe mejor una subida progresiva así.
                p.setVolume(v * v, v * v)
                if (step < steps) handler.postDelayed(this, 250)
            }
        })
    }

    private fun startToneFallback() {
        try {
            tone = ToneGenerator(AudioManager.STREAM_ALARM, 100)
            handler.post(object : Runnable {
                override fun run() {
                    val t = tone ?: return
                    t.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 800)
                    handler.postDelayed(this, 1500)
                }
            })
        } catch (e: Exception) {
            Log.e(TAG, "Ni siquiera el pitido funciona", e)
        }
    }

    private fun ensureMinimumVolume(am: AudioManager) {
        val pct = Settings(this).minVolumePercent
        if (pct <= 0) return
        val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        val cur = am.getStreamVolume(AudioManager.STREAM_ALARM)
        val min = (max * pct / 100f).toInt().coerceAtLeast(1)
        if (cur < min) {
            savedAlarmVolume = cur
            try { am.setStreamVolume(AudioManager.STREAM_ALARM, min, 0) } catch (_: Exception) {}
        }
    }

    private fun startVibration() {
        val v = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            getSystemService(VibratorManager::class.java).defaultVibrator
        else @Suppress("DEPRECATION") getSystemService(Vibrator::class.java)
        vibrator = v
        val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
        @Suppress("DEPRECATION")
        v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 600, 400), 0), attrs)
    }

    private fun releasePlayer() {
        try { player?.stop() } catch (_: Exception) {}
        player?.release()
        player = null
    }

    private fun stopSound() {
        handler.removeCallbacksAndMessages(null)
        releasePlayer()
        tone?.release(); tone = null
        vibrator?.cancel(); vibrator = null
        val am = getSystemService(AudioManager::class.java)
        focusRequest?.let { am.abandonAudioFocusRequest(it) }; focusRequest = null
        if (savedAlarmVolume >= 0) {
            try { am.setStreamVolume(AudioManager.STREAM_ALARM, savedAlarmVolume, 0) } catch (_: Exception) {}
            savedAlarmVolume = -1
        }
    }

    // ---------- Ciclo de vida ----------

    private fun goForeground(alarm: Alarm) {
        createChannels(this)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(alarm), type)
    }

    private fun buildNotification(alarm: Alarm): Notification {
        val fullScreen = PendingIntent.getActivity(
            this, alarm.id, AlarmActivity.intent(this, alarm.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        fun svc(action: String, code: Int) = PendingIntent.getService(
            this, code, intent(this, action, alarm.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = alarm.label.ifBlank { getString(R.string.app_name) }
        val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date())
        return NotificationCompat.Builder(this, CHANNEL_RINGING)
            .setSmallIcon(R.drawable.ic_alarm)
            .setContentTitle(title)
            .setContentText(time)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setFullScreenIntent(fullScreen, true)
            .setContentIntent(fullScreen)
            .addAction(0, getString(R.string.snooze), svc(ACTION_SNOOZE, alarm.id * 10 + 1))
            .addAction(0, getString(R.string.dismiss), svc(ACTION_DISMISS, alarm.id * 10 + 2))
            .build()
    }

    private fun notifyMissed(alarm: Alarm) {
        val nm = getSystemService(NotificationManager::class.java)
        val n = NotificationCompat.Builder(this, CHANNEL_MISSED)
            .setSmallIcon(R.drawable.ic_alarm)
            .setContentTitle(getString(R.string.missed_title))
            .setContentText(alarm.label.ifBlank { String.format("%02d:%02d", alarm.hour, alarm.minute) })
            .setAutoCancel(true)
            .build()
        try { nm.notify(2000 + alarm.id, n) } catch (_: SecurityException) {}
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "despertador:ringing").apply {
                setReferenceCounted(false)
                acquire(Settings(this@AlarmService).ringTimeoutMinutes * 60_000L + 60_000L)
            }
    }

    private fun stopIfIdle() { if (current == null) stopEverything() }

    private fun stopEverything() {
        stopSound()
        _ringing.value = null
        wakeLock?.takeIf { it.isHeld }?.release(); wakeLock = null
        WakeLocks.releaseHandoff()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopSound()
        _ringing.value = null
        wakeLock?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }
}
