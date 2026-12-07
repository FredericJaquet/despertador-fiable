package com.despertador.fiable.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.despertador.fiable.MainActivity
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

    fun rescheduleAll(context: Context) {
        val repo = AlarmRepository(context)
        val now = System.currentTimeMillis()
        repo.all().forEach { alarm ->
            // Limpieza: siestas caducadas (p. ej. el móvil estaba apagado) y snoozes pasados.
            if (alarm.isNap && alarm.napAt <= now && alarm.snoozeUntil <= now) {
                cancel(context, alarm.id); repo.delete(alarm.id); return@forEach
            }
            schedule(context, alarm, now)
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
