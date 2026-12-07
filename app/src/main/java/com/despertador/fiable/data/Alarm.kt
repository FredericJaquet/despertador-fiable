package com.despertador.fiable.data

import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Una alarma. [days] es una máscara de bits: bit 0 = lunes ... bit 6 = domingo.
 * days == 0 significa alarma de una sola vez.
 */
data class Alarm(
    val id: Int,
    val hour: Int = 7,
    val minute: Int = 0,
    val label: String = "",
    val days: Int = 0,
    val enabled: Boolean = true,
    /** null = sonido de alarma por defecto del sistema. */
    val soundUri: String? = null,
    val soundName: String? = null,
    val vibrate: Boolean = true,
    /** Segundos hasta alcanzar el volumen máximo (0 = volumen máximo desde el principio). */
    val fadeInSeconds: Int = 30,
    val snoozeMinutes: Int = 9,
    /** Instante (epoch ms) de la próxima ocurrencia que el usuario ha decidido saltar. */
    val skipAt: Long = 0L,
    /** Instante (epoch ms) de una repetición pospuesta pendiente. */
    val snoozeUntil: Long = 0L,
    /** Alarma de siesta: suena a una hora absoluta y se borra al apagarla. */
    val napAt: Long = 0L,
) {
    val isRepeating get() = days != 0
    val isNap get() = napAt != 0L

    fun repeatsOn(day: DayOfWeek) = days and (1 shl (day.value - 1)) != 0

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("hour", hour); put("minute", minute); put("label", label)
        put("days", days); put("enabled", enabled)
        put("soundUri", soundUri ?: JSONObject.NULL); put("soundName", soundName ?: JSONObject.NULL)
        put("vibrate", vibrate); put("fadeIn", fadeInSeconds); put("snooze", snoozeMinutes)
        put("skipAt", skipAt); put("snoozeUntil", snoozeUntil); put("napAt", napAt)
    }

    companion object {
        fun fromJson(o: JSONObject) = Alarm(
            id = o.getInt("id"),
            hour = o.optInt("hour", 7),
            minute = o.optInt("minute", 0),
            label = o.optString("label", ""),
            days = o.optInt("days", 0),
            enabled = o.optBoolean("enabled", true),
            soundUri = if (o.isNull("soundUri")) null else o.optString("soundUri"),
            soundName = if (o.isNull("soundName")) null else o.optString("soundName"),
            vibrate = o.optBoolean("vibrate", true),
            fadeInSeconds = o.optInt("fadeIn", 30),
            snoozeMinutes = o.optInt("snooze", 9),
            skipAt = o.optLong("skipAt", 0L),
            snoozeUntil = o.optLong("snoozeUntil", 0L),
            napAt = o.optLong("napAt", 0L),
        )
    }
}

/** Cálculo puro (sin Android) de la siguiente hora de disparo; testeable en JVM. */
object AlarmTime {

    /** Siguiente ocurrencia "natural" estrictamente posterior a [after], ignorando snooze/skip. */
    fun nextOccurrence(alarm: Alarm, after: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
        if (alarm.isNap) return alarm.napAt.takeIf { it > after }
        val start = Instant.ofEpochMilli(after).atZone(zone)
        val time = LocalTime.of(alarm.hour, alarm.minute)
        var date: LocalDate = start.toLocalDate()
        // 8 días cubren una semana completa más el día de hoy.
        repeat(8) {
            if (!alarm.isRepeating || alarm.repeatsOn(date.dayOfWeek)) {
                // ZonedDateTime.of resuelve los huecos del cambio de hora adelantando la hora.
                val candidate = ZonedDateTime.of(date, time, zone).toInstant().toEpochMilli()
                if (candidate > after) return candidate
            }
            date = date.plusDays(1)
        }
        return null
    }

    /**
     * Instante en que debe sonar la alarma, teniendo en cuenta repeticiones pospuestas
     * y la ocurrencia saltada. null = no hay que programar nada.
     */
    fun nextTrigger(alarm: Alarm, now: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
        if (alarm.snoozeUntil > now) return alarm.snoozeUntil
        if (!alarm.enabled) return null
        var next = nextOccurrence(alarm, now, zone) ?: return null
        if (alarm.isRepeating && alarm.skipAt == next) {
            next = nextOccurrence(alarm, next, zone) ?: return null
        }
        return next
    }
}
