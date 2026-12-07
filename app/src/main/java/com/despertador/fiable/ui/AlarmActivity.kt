package com.despertador.fiable.ui

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.despertador.fiable.R
import com.despertador.fiable.alarm.AlarmScheduler
import com.despertador.fiable.alarm.AlarmService
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

/** Pantalla que aparece sobre la pantalla de bloqueo mientras suena la alarma. */
class AlarmActivity : ComponentActivity() {

    companion object {
        fun intent(context: Context, id: Int) = Intent(context, AlarmActivity::class.java)
            .putExtra(AlarmScheduler.EXTRA_ID, id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        @Suppress("DEPRECATION")
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
        )
        // "Atrás" no debe apagar la alarma por accidente.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {}
        })

        setContent {
            AppTheme {
                val alarm by AlarmService.ringing.collectAsState()
                var now by remember { mutableStateOf(Date()) }
                LaunchedEffect(Unit) { while (true) { now = Date(); delay(1000) } }
                // Cuando el servicio deja de sonar (apagada, pospuesta, timeout), cerramos.
                var seenRinging by remember { mutableStateOf(false) }
                LaunchedEffect(alarm) {
                    if (alarm != null) seenRinging = true
                    else if (seenRinging) finish()
                    else { delay(3000); if (AlarmService.ringing.value == null) finish() }
                }
                val a = alarm
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(
                        Modifier.fillMaxSize().padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.SpaceEvenly
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                DateFormat.getTimeInstance(DateFormat.SHORT).format(now),
                                fontSize = 84.sp, fontWeight = FontWeight.Light
                            )
                            Text(
                                a?.label?.ifBlank { null } ?: stringResource(R.string.wake_up),
                                style = MaterialTheme.typography.headlineSmall
                            )
                        }
                        if (a != null) {
                            Column(
                                Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(16.dp)
                            ) {
                                Button(
                                    onClick = { startService(AlarmService.intent(this@AlarmActivity, AlarmService.ACTION_SNOOZE, a.id)) },
                                    modifier = Modifier.fillMaxWidth().height(96.dp)
                                ) {
                                    Text(stringResource(R.string.snooze_minutes, a.snoozeMinutes), fontSize = 24.sp)
                                }
                                OutlinedButton(
                                    onClick = { startService(AlarmService.intent(this@AlarmActivity, AlarmService.ACTION_DISMISS, a.id)) },
                                    modifier = Modifier.fillMaxWidth().height(72.dp)
                                ) {
                                    Text(stringResource(R.string.dismiss), fontSize = 20.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
