package com.despertador.fiable

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.OpenableColumns
import android.provider.Settings as AndroidSettings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.despertador.fiable.alarm.AlarmScheduler
import com.despertador.fiable.alarm.AlarmService
import com.despertador.fiable.data.Alarm
import com.despertador.fiable.data.AlarmRepository
import com.despertador.fiable.data.AlarmTime
import com.despertador.fiable.data.Settings
import com.despertador.fiable.extras.SleepTimerService
import com.despertador.fiable.ui.AppTheme
import java.text.DateFormat
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AlarmService.createChannels(this)
        // Autorreparación: cada vez que se abre la app se reprograma todo.
        AlarmScheduler.rescheduleAll(this)
        setContent { AppTheme { MainScreen() } }
    }
}

// ---------------------------------------------------------------- Pantalla principal

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScreen() {
    val context = LocalContext.current
    val repo = remember { AlarmRepository(context) }
    val settings = remember { Settings(context) }
    var alarms by remember { mutableStateOf(repo.all()) }
    var tick by remember { mutableIntStateOf(0) } // fuerza recomposición en onResume
    var editing by remember { mutableStateOf<Alarm?>(null) }
    var showSettings by remember { mutableStateOf(false) }
    var showNap by remember { mutableStateOf(false) }
    var showSleep by remember { mutableStateOf(false) }

    fun refresh() {
        AlarmScheduler.rescheduleAll(context)
        alarms = repo.all()
        tick++
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) refresh() }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = {
                    IconButton(onClick = { showSettings = true }) {
                        Icon(Icons.Default.Settings, stringResource(R.string.settings))
                    }
                }
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { editing = Alarm(id = -1) }) {
                Icon(Icons.Default.Add, stringResource(R.string.add_alarm))
            }
        }
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item { key(tick) { PermissionWarnings() } }
            item { key(tick) { NextAlarmHeader(context) } }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { showNap = true }, Modifier.weight(1f)) {
                        Text(stringResource(R.string.nap))
                    }
                    FilledTonalButton(onClick = { showSleep = true }, Modifier.weight(1f)) {
                        Text(stringResource(R.string.sleep_timer))
                    }
                }
            }
            if (alarms.isEmpty()) {
                item {
                    Text(stringResource(R.string.no_alarms_hint),
                        Modifier.padding(24.dp), style = MaterialTheme.typography.bodyLarge)
                }
            }
            items(alarms, key = { it.id }) { alarm ->
                AlarmCard(
                    alarm = alarm,
                    onToggle = { on ->
                        repo.save(alarm.copy(enabled = on, skipAt = 0L, snoozeUntil = if (on) alarm.snoozeUntil else 0L))
                        refresh()
                    },
                    onEdit = { if (!alarm.isNap) editing = alarm },
                    onSkip = { skip ->
                        val next = if (skip) AlarmTime.nextOccurrence(alarm, System.currentTimeMillis()) ?: 0L else 0L
                        repo.save(alarm.copy(skipAt = next)); refresh()
                    },
                    onCancelSnooze = { AlarmScheduler.cancelSnooze(context, alarm.id); refresh() },
                    onDelete = {
                        AlarmScheduler.cancel(context, alarm.id); AlarmScheduler.hideSnoozeNotification(context, alarm.id); repo.delete(alarm.id); refresh()
                    }
                )
            }
        }
    }

    editing?.let { a ->
        AlarmEditor(a, onDismiss = { editing = null }, onSave = { edited ->
            val toSave = if (edited.id < 0) edited.copy(id = repo.newId()) else edited
            repo.save(toSave.copy(enabled = true, skipAt = 0L, snoozeUntil = 0L))
            editing = null
            refresh()
        })
    }
    if (showSettings) SettingsDialog(settings) { showSettings = false; refresh() }
    if (showNap) NapDialog(settings, onDismiss = { showNap = false }) { minutes ->
        val at = System.currentTimeMillis() + minutes * 60_000L
        repo.save(Alarm(id = repo.newId(), label = context.getString(R.string.nap), napAt = at,
            fadeInSeconds = 15, snoozeMinutes = 5))
        showNap = false
        refresh()
    }
    if (showSleep) SleepTimerDialog(settings) { showSleep = false }
}

@Composable
private fun NextAlarmHeader(context: Context) {
    val next = AlarmScheduler.nextAlarm(context)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.next_alarm), style = MaterialTheme.typography.labelLarge)
            if (next == null) {
                Text(stringResource(R.string.no_alarms), style = MaterialTheme.typography.titleLarge)
            } else {
                val (_, at) = next
                val mins = ((at - System.currentTimeMillis()) / 60_000L).coerceAtLeast(0)
                Text(DateFormat.getDateTimeInstance(DateFormat.FULL, DateFormat.SHORT).format(Date(at)),
                    style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.in_time, mins / 60 / 24, mins / 60 % 24, mins % 60))
            }
        }
    }
}

@Composable
private fun AlarmCard(
    alarm: Alarm,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onSkip: (Boolean) -> Unit,
    onCancelSnooze: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val now = System.currentTimeMillis()
    val active = alarm.enabled || alarm.snoozeUntil > now
    Card(Modifier.fillMaxWidth().clickable(onClick = onEdit)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                val timeText = if (alarm.isNap)
                    DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(alarm.napAt))
                else String.format(Locale.getDefault(), "%02d:%02d", alarm.hour, alarm.minute)
                Text(timeText, fontSize = 40.sp, fontWeight = FontWeight.Light,
                    color = if (active) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f))
                val sub = buildList {
                    if (alarm.label.isNotBlank()) add(alarm.label)
                    add(daysText(alarm))
                }.joinToString(" · ")
                Text(sub, style = MaterialTheme.typography.bodyMedium)
                if (alarm.skipAt > now) Text(
                    stringResource(R.string.skipping, DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(alarm.skipAt))),
                    color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall)
                if (alarm.snoozeUntil > now) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.snoozed_until, DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(alarm.snoozeUntil))),
                        color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.width(8.dp))
                    FilledTonalButton(onClick = onCancelSnooze) { Text(stringResource(R.string.cancel_snooze_short)) }
                }
            }
            if (!alarm.isNap) Switch(checked = alarm.enabled, onCheckedChange = onToggle)
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, null) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (alarm.isRepeating && alarm.enabled) {
                        if (alarm.skipAt > now)
                            DropdownMenuItem({ Text(stringResource(R.string.unskip)) }, { menu = false; onSkip(false) })
                        else
                            DropdownMenuItem({ Text(stringResource(R.string.skip_next)) }, { menu = false; onSkip(true) })
                    }
                    if (alarm.snoozeUntil > now)
                        DropdownMenuItem({ Text(stringResource(R.string.cancel_snooze)) }, { menu = false; onCancelSnooze() })
                    DropdownMenuItem({ Text(stringResource(R.string.delete)) }, { menu = false; onDelete() })
                }
            }
        }
    }
}

@Composable
private fun daysText(alarm: Alarm): String {
    if (alarm.isNap) return stringResource(R.string.nap)
    return when (alarm.days) {
        0 -> stringResource(R.string.once)
        0b1111111 -> stringResource(R.string.every_day)
        0b0011111 -> stringResource(R.string.weekdays)
        0b1100000 -> stringResource(R.string.weekend)
        else -> DayOfWeek.values().filter { alarm.repeatsOn(it) }
            .joinToString(" ") { it.getDisplayName(TextStyle.SHORT, Locale.getDefault()) }
    }
}

// ---------------------------------------------------------------- Permisos

/**
 * Muestra avisos para todo lo que puede impedir que una alarma suene.
 * Son exactamente los motivos por los que suelen "fallar" los despertadores.
 */
@SuppressLint("BatteryLife")
@Composable
private fun PermissionWarnings() {
    val context = LocalContext.current
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            Warning(stringResource(R.string.perm_notifications)) {
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (!AlarmScheduler.canScheduleExact(context) && Build.VERSION.SDK_INT >= 31) {
            Warning(stringResource(R.string.perm_exact)) {
                context.startActivity(Intent(AndroidSettings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                    Uri.parse("package:${context.packageName}")))
            }
        }
        if (Build.VERSION.SDK_INT >= 34 &&
            !context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()) {
            Warning(stringResource(R.string.perm_fullscreen)) {
                context.startActivity(Intent(AndroidSettings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                    Uri.parse("package:${context.packageName}")))
            }
        }
        if (!context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)) {
            Warning(stringResource(R.string.perm_battery)) {
                context.startActivity(Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:${context.packageName}")))
            }
        }
    }
}

@Composable
private fun Warning(text: String, onFix: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f), color = MaterialTheme.colorScheme.onErrorContainer)
            TextButton(onClick = onFix) { Text(stringResource(R.string.fix)) }
        }
    }
}

// ---------------------------------------------------------------- Editor

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AlarmEditor(initial: Alarm, onDismiss: () -> Unit, onSave: (Alarm) -> Unit) {
    val context = LocalContext.current
    var alarm by remember { mutableStateOf(initial) }
    val timeState = rememberTimePickerState(initial.hour, initial.minute, is24Hour = true)

    val ringtoneLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            @Suppress("DEPRECATION")
            val uri = res.data?.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
            alarm = if (uri == null) alarm.copy(soundUri = null, soundName = null)
            else alarm.copy(soundUri = uri.toString(),
                soundName = RingtoneManager.getRingtone(context, uri)?.getTitle(context))
        }
    }
    val musicLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            // Permiso persistente: si no, el archivo deja de ser accesible tras reiniciar.
            try { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            alarm = alarm.copy(soundUri = uri.toString(), soundName = displayName(context, uri))
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = { onSave(alarm.copy(hour = timeState.hour, minute = timeState.minute)) }) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TimeInput(state = timeState)
                OutlinedTextField(alarm.label, { alarm = alarm.copy(label = it) },
                    label = { Text(stringResource(R.string.label)) }, singleLine = true)
                Text(stringResource(R.string.repeat), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    DayOfWeek.values().forEach { d ->
                        val bit = 1 shl (d.value - 1)
                        FilterChip(
                            selected = alarm.days and bit != 0,
                            onClick = { alarm = alarm.copy(days = alarm.days xor bit) },
                            label = { Text(d.getDisplayName(TextStyle.NARROW, Locale.getDefault())) }
                        )
                    }
                }
                Text(stringResource(R.string.sound) + ": " + (alarm.soundName ?: stringResource(R.string.default_sound)))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        ringtoneLauncher.launch(Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                            .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
                            .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                            .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                            .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, alarm.soundUri?.let(Uri::parse)))
                    }) { Text(stringResource(R.string.tone)) }
                    OutlinedButton(onClick = { musicLauncher.launch(arrayOf("audio/*")) }) {
                        Text(stringResource(R.string.music))
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.vibrate), Modifier.weight(1f))
                    Switch(alarm.vibrate, { alarm = alarm.copy(vibrate = it) })
                }
                Text(stringResource(R.string.fade_in, alarm.fadeInSeconds))
                Slider(alarm.fadeInSeconds.toFloat(), { alarm = alarm.copy(fadeInSeconds = it.toInt()) },
                    valueRange = 0f..120f, steps = 11)
                Text(stringResource(R.string.snooze_length, alarm.snoozeMinutes))
                Slider(alarm.snoozeMinutes.toFloat(), { alarm = alarm.copy(snoozeMinutes = it.toInt()) },
                    valueRange = 1f..30f, steps = 28)
            }
        }
    )
}

private fun displayName(context: Context, uri: Uri): String? = try {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }
} catch (_: Exception) { null }

// ---------------------------------------------------------------- Diálogos de extras

@Composable
private fun SettingsDialog(settings: Settings, onDismiss: () -> Unit) {
    var timeout by remember { mutableIntStateOf(settings.ringTimeoutMinutes) }
    var minVol by remember { mutableIntStateOf(settings.minVolumePercent) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings)) },
        confirmButton = {
            TextButton(onClick = {
                settings.ringTimeoutMinutes = timeout; settings.minVolumePercent = minVol; onDismiss()
            }) { Text(stringResource(R.string.save)) }
        },
        text = {
            Column {
                Text(stringResource(R.string.ring_timeout, timeout))
                Slider(timeout.toFloat(), { timeout = it.toInt() }, valueRange = 1f..30f, steps = 28)
                Text(stringResource(R.string.min_volume, minVol))
                Slider(minVol.toFloat(), { minVol = it.toInt() }, valueRange = 0f..100f, steps = 9)
                Text(stringResource(R.string.min_volume_help), style = MaterialTheme.typography.bodySmall)
            }
        }
    )
}

@Composable
private fun NapDialog(settings: Settings, onDismiss: () -> Unit, onStart: (Int) -> Unit) {
    var minutes by remember { mutableIntStateOf(settings.napMinutes) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.nap)) },
        confirmButton = {
            TextButton(onClick = { settings.napMinutes = minutes; onStart(minutes) }) {
                Text(stringResource(R.string.start))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        text = {
            Column {
                Text(stringResource(R.string.minutes_value, minutes), style = MaterialTheme.typography.headlineMedium)
                Slider(minutes.toFloat(), { minutes = it.toInt() }, valueRange = 5f..120f, steps = 22)
            }
        }
    )
}

@Composable
private fun SleepTimerDialog(settings: Settings, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val endsAt by SleepTimerService.endsAt.collectAsState()
    var minutes by remember { mutableIntStateOf(settings.sleepTimerMinutes) }
    var soundUri by remember { mutableStateOf(settings.sleepSoundUri) }
    var soundName by remember { mutableStateOf(settings.sleepSoundName) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            soundUri = uri.toString(); soundName = displayName(context, uri)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sleep_timer)) },
        confirmButton = {
            if (endsAt > 0) TextButton(onClick = { SleepTimerService.stop(context); onDismiss() }) {
                Text(stringResource(R.string.stop))
            } else TextButton(onClick = {
                settings.sleepTimerMinutes = minutes
                settings.sleepSoundUri = soundUri; settings.sleepSoundName = soundName
                SleepTimerService.start(context, minutes, soundUri)
                onDismiss()
            }) { Text(stringResource(R.string.start)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (endsAt > 0) {
                    Text(stringResource(R.string.sleep_ends_at,
                        DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(endsAt))))
                } else {
                    Text(stringResource(R.string.minutes_value, minutes), style = MaterialTheme.typography.headlineMedium)
                    Slider(minutes.toFloat(), { minutes = it.toInt() }, valueRange = 5f..120f, steps = 22)
                    Text(stringResource(R.string.sleep_sound, soundName ?: stringResource(R.string.sleep_no_sound)))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { picker.launch(arrayOf("audio/*")) }) { Text(stringResource(R.string.music)) }
                        if (soundUri != null) TextButton(onClick = { soundUri = null; soundName = null }) {
                            Text(stringResource(R.string.no_sound))
                        }
                    }
                    Text(stringResource(R.string.sleep_help), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    )
}
