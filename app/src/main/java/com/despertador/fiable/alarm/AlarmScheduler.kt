package com.despertador.fiable.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.despertador.fiable.MainActivity
import com.despertador.fiable.R
import com.despertador.fiable.data.Alarm
import com.despertador.fiable.data.AlarmRepository
import com.despertador.fiable.data.AlarmTime
import com.despertador.fiable.extras.NextAlarmWidget

/**
 * Programa las alarmas con AlarmManager.setAlarmClock():
 *  - es la única API que Android garantiza que dispara a la hora exacta incluso en Doze,
 *  - el sistema la trata como "despertador" (icono en la barra de estado),
 *  - permite iniciar un servicio en primer plano desde segundo plano en Android 12+.
 * Cada alarma tiene su propio PendingIntent (requestCode = id), así que reprogramar
 * es idempotente: se puede llamar a rescheduleAll() tantas veces como se quiera.
 */
object AlarmScheduler {
    private const val TAG = "AlarmScheduler"
    const val ACTION_FIRE = "com.despertador.fiable.FIRE"
    const val EXTRA_ID = "alarm_id"
    const val ACTION_CANCEL_SNOOZE = "com.despertador.fiable.CANCEL_SNOOZE"
    private const val SNOOZE_NOTIF_BASE = 4000

    fun rescheduleAll(context: Context) {
        val repo = AlarmRepository(context)
        val now = System.currentTimeMillis()
        repo.all().forEach { alarm ->
            // Limpieza: siestas caducadas (p. ej. el móvil estaba apagado) y snoozes pasados.
            if (alarm.isNap && alarm.napAt <= now && alarm.snoozeUntil <= now) {
                cancel(context, alarm.id); hideSnoozeNotification(context, alarm.id); repo.delete(alarm.id); return@forEach
            }
            schedule(context, alarm, now)
            // Mantener la notificación "pospuesta" sincronizada (también tras reiniciar).
            if (alarm.snoozeUntil > now) showSnoozeNotification(context, alarm, alarm.snoozeUntil)
            else hideSnoozeNotification(context, alarm.id)
        }
        NextAlarmWidget.updateAll(context)
    }

    fun schedule(context: Context, alarm: Alarm, now: Long = System.currentTimeMillis()) {
        val trigger = AlarmTime.nextTrigger(alarm, now)
        if (trigger == null) {
            cancel(context, alarm.id)
            return
        }
        val am = context.getSystemService(AlarmManager::class.java)
        val operation = firePendingIntent(context, alarm.id)
        val show = PendingIntent.getActivity(
            context, alarm.id, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        try {
            if (canScheduleExact(context)) {
                am.setAlarmClock(AlarmManager.AlarmClockInfo(trigger, show), operation)
            } else {
                // Plan B si el usuario ha retirado el permiso: menos preciso, pero suena.
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, operation)
            }
            Log.i(TAG, "Alarma ${alarm.id} programada para $trigger")
        } catch (e: SecurityException) {
            Log.e(TAG, "Sin permiso de alarma exacta", e)
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, operation)
        }
    }

    fun cancel(context: Context, id: Int) {
        val am = context.getSystemService(AlarmManager::class.java)
        am.cancel(firePendingIntent(context, id))
    }

    /** Cancela una posposición en curso (desde la app o desde la notificación). */
    fun cancelSnooze(context: Context, id: Int) {
        val repo = AlarmRepository(context)
        repo.get(id)?.let { repo.save(it.copy(snoozeUntil = 0L)) }
        hideSnoozeNotification(context, id)
        rescheduleAll(context)
    }

    fun showSnoozeNotification(context: Context, alarm: Alarm, until: Long) {
        AlarmService.createChannels(context)
        val cancel = PendingIntent.getBroadcast(
            context, alarm.id,
            Intent(context, AlarmReceiver::class.java).setAction(ACTION_CANCEL_SNOOZE).putExtra(EXTRA_ID, alarm.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val open = PendingIntent.getActivity(
            context, alarm.id, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(until))
        val n = androidx.core.app.NotificationCompat.Builder(context, AlarmService.CHANNEL_SNOOZED)
            .setSmallIcon(R.drawable.ic_alarm)
            .setContentTitle(context.getString(R.string.snoozed_until, time))
            .setContentText(alarm.label.ifBlank { context.getString(R.string.app_name) })
            .setWhen(until).setUsesChronometer(true).setChronometerCountDown(true)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, context.getString(R.string.cancel_snooze), cancel)
            .build()
        try {
            context.getSystemService(android.app.NotificationManager::class.java).notify(SNOOZE_NOTIF_BASE + alarm.id, n)
        } catch (_: SecurityException) { }
    }

    fun hideSnoozeNotification(context: Context, id: Int) {
        context.getSystemService(android.app.NotificationManager::class.java).cancel(SNOOZE_NOTIF_BASE + id)
    }

    fun canScheduleExact(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    /** Próxima alarma (id, instante) de entre todas. */
    fun nextAlarm(context: Context): Pair<Alarm, Long>? {
        val now = System.currentTimeMillis()
        return AlarmRepository(context).all()
            .mapNotNull { a -> AlarmTime.nextTrigger(a, now)?.let { a to it } }
            .minByOrNull { it.second }
    }

    private fun firePendingIntent(context: Context, id: Int): PendingIntent {
        val intent = Intent(context, AlarmReceiver::class.java)
            .setAction(ACTION_FIRE)
            .putExtra(EXTRA_ID, id)
        return PendingIntent.getBroadcast(
            context, id, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
