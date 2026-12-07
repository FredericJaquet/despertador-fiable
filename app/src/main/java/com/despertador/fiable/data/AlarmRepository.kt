package com.despertador.fiable.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray

/**
 * Persistencia en SharedPreferences dentro del almacenamiento "device protected":
 * así las alarmas se pueden leer y reprogramar tras un reinicio ANTES de desbloquear
 * el móvil (Direct Boot). Es una de las causas típicas de alarmas que no suenan.
 */
class AlarmRepository(context: Context) {

    private val prefs: SharedPreferences = storageContext(context)
        .getSharedPreferences("alarms", Context.MODE_PRIVATE)

    @Synchronized
    fun all(): List<Alarm> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { Alarm.fromJson(arr.getJSONObject(it)) }
                .sortedWith(compareBy({ it.isNap.not() }, { it.hour }, { it.minute }))
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun get(id: Int): Alarm? = all().firstOrNull { it.id == id }

    @Synchronized
    fun save(alarm: Alarm) {
        val list = all().filterNot { it.id == alarm.id } + alarm
        write(list)
    }

    @Synchronized
    fun delete(id: Int) = write(all().filterNot { it.id == id })

    @Synchronized
    fun newId(): Int {
        val id = prefs.getInt(KEY_NEXT_ID, 1)
        // commit() síncrono: preferimos durabilidad a velocidad en un despertador.
        prefs.edit().putInt(KEY_NEXT_ID, id + 1).commit()
        return id
    }

    private fun write(list: List<Alarm>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs.edit().putString(KEY, arr.toString()).commit()
    }

    companion object {
        private const val KEY = "alarms_json"
        private const val KEY_NEXT_ID = "next_id"

        fun storageContext(context: Context): Context =
            context.createDeviceProtectedStorageContext()
    }
}

/** Ajustes globales. */
class Settings(context: Context) {
    private val prefs = AlarmRepository.storageContext(context)
        .getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Minutos que suena la alarma antes de pararse sola si nadie la toca. */
    var ringTimeoutMinutes: Int
        get() = prefs.getInt("timeout", 10)
        set(v) { prefs.edit().putInt("timeout", v).apply() }

    /** Volumen mínimo garantizado del canal de alarma (0-100 %). 0 = respetar el del sistema. */
    var minVolumePercent: Int
        get() = prefs.getInt("minVolume", 60)
        set(v) { prefs.edit().putInt("minVolume", v).apply() }

    var napMinutes: Int
        get() = prefs.getInt("napMinutes", 20)
        set(v) { prefs.edit().putInt("napMinutes", v).apply() }

    var sleepTimerMinutes: Int
        get() = prefs.getInt("sleepMinutes", 30)
        set(v) { prefs.edit().putInt("sleepMinutes", v).apply() }

    var sleepSoundUri: String?
        get() = prefs.getString("sleepUri", null)
        set(v) { prefs.edit().putString("sleepUri", v).apply() }

    var sleepSoundName: String?
        get() = prefs.getString("sleepName", null)
        set(v) { prefs.edit().putString("sleepName", v).apply() }
}
