package com.despertador.fiable.extras

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.despertador.fiable.MainActivity
import com.despertador.fiable.R
import com.despertador.fiable.alarm.AlarmScheduler
import java.text.DateFormat
import java.util.Date

/** Widget de escritorio con la próxima alarma. */
class NextAlarmWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        update(context, manager, ids)
    }

    companion object {
        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, NextAlarmWidget::class.java))
            if (ids.isNotEmpty()) update(context, manager, ids)
        }

        private fun update(context: Context, manager: AppWidgetManager, ids: IntArray) {
            val next = try { AlarmScheduler.nextAlarm(context) } catch (_: Exception) { null }
            val text = next?.let { (_, at) ->
                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(at))
            } ?: context.getString(R.string.no_alarms)
            val label = next?.first?.label?.ifBlank { null } ?: context.getString(R.string.next_alarm)
            val open = PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            ids.forEach { id ->
                val views = RemoteViews(context.packageName, R.layout.widget_next_alarm).apply {
                    setTextViewText(R.id.widget_time, text)
                    setTextViewText(R.id.widget_label, label)
                    setOnClickPendingIntent(R.id.widget_root, open)
                }
                manager.updateAppWidget(id, views)
            }
        }
    }
}
