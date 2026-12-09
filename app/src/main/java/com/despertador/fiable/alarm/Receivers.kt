package com.despertador.fiable.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat

/** Recibe el disparo de AlarmManager y arranca el servicio que hace sonar la alarma. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(AlarmScheduler.EXTRA_ID, -1)
        if (id < 0) return
        if (intent.action == AlarmScheduler.ACTION_CANCEL_SNOOZE) {
            AlarmScheduler.cancelSnooze(context, id)
            return
        }
        if (intent.action != AlarmScheduler.ACTION_FIRE) return
        // Mantener la CPU despierta hasta que el servicio tome su propio wakelock.
        WakeLocks.acquireHandoff(context)
        val svc = Intent(context, AlarmService::class.java)
            .setAction(AlarmService.ACTION_START)
            .putExtra(AlarmScheduler.EXTRA_ID, id)
        try {
            ContextCompat.startForegroundService(context, svc)
        } catch (e: Exception) {
            Log.e("AlarmReceiver", "No se pudo iniciar el servicio", e)
            WakeLocks.releaseHandoff()
        }
    }
}

/**
 * Reprograma todo cuando algo puede haber borrado o desplazado las alarmas:
 * reinicio (incluido antes de desbloquear), actualización de la app, cambio de
 * hora/zona horaria y cambio del permiso de alarmas exactas.
 */
class RescheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Log.i("RescheduleReceiver", "Reprogramando por ${intent.action}")
        AlarmScheduler.rescheduleAll(context)
    }
}

object WakeLocks {
    private var handoff: PowerManager.WakeLock? = null

    @Synchronized
    fun acquireHandoff(context: Context) {
        val pm = context.getSystemService(PowerManager::class.java)
        handoff?.takeIf { it.isHeld }?.release()
        handoff = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "despertador:handoff").apply {
            setReferenceCounted(false)
            acquire(60_000)
        }
    }

    @Synchronized
    fun releaseHandoff() {
        handoff?.takeIf { it.isHeld }?.release()
        handoff = null
    }
}
