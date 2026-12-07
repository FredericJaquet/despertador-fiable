# Despertador Fiable

Despertador para Android (Kotlin + Jetpack Compose) con las funciones básicas de AlarmDroid
y algunos extras, diseñado ante todo para **no fallar**.

## Funciones
- Varias alarmas, repetición por días de la semana, etiqueta.
- Tono del sistema o cualquier archivo de música propio.
- Vibración, volumen progresivo (0–120 s), posponer configurable.
- Saltar solo la próxima ocurrencia de una alarma repetitiva.
- Siesta rápida (alarma dentro de N minutos, se borra sola al apagarla).
- Temporizador para dormir: reproduce un audio que baja poco a poco y, al acabar, pausa también la música de otras apps.
- Widget de escritorio con la próxima alarma.
- Ajustes: tiempo máximo sonando y volumen mínimo garantizado.

## Por qué no falla (y por qué fallan otros)
| Causa típica de fallo | Qué hace esta app |
|---|---|
| Doze / ahorro de energía retrasa la alarma | Usa `AlarmManager.setAlarmClock()`, la única API exenta de Doze |
| Reinicio del móvil borra las alarmas | Reprograma en `BOOT_COMPLETED` **y** `LOCKED_BOOT_COMPLETED` (antes de desbloquear, gracias al almacenamiento *device protected* / Direct Boot) |
| Actualización de la app, cambio de hora o zona horaria | Reprograma en `MY_PACKAGE_REPLACED`, `TIME_SET`, `TIMEZONE_CHANGED` y al abrir la app |
| La canción elegida ya no existe o el móvil sigue bloqueado | Cadena de respaldo: tu sonido → alarma del sistema → otro tono → pitido generado |
| El volumen de alarma estaba a 0 | Volumen mínimo garantizado (configurable), se restaura al terminar |
| Android 14 no muestra la alarma a pantalla completa | Avisa en la pantalla principal y lleva al ajuste del permiso |
| Sin permiso de alarmas exactas (Android 12+) | `USE_EXACT_ALARM` + aviso; si aun así falta, plan B inexacto |
| El proceso muere mientras suena | La siguiente ocurrencia se programa **antes** de empezar a sonar |
| Cambio de hora de verano (la hora no existe) | Suena igualmente (se adelanta a la primera hora válida); cubierto por tests |

**Importante:** algunos fabricantes (Xiaomi, Huawei, Samsung, OnePlus…) matan apps por su cuenta.
La app pide quitar la optimización de batería, pero además conviene activar "Inicio automático" /
"Sin restricciones" en los ajustes de batería del fabricante. Ver https://dontkillmyapp.com

## Compilar
Abre la carpeta en Android Studio (Ladybug o posterior) y pulsa *Run*, o desde terminal:
```
./gradlew assembleDebug        # APK en app/build/outputs/apk/debug/
./gradlew testDebugUnitTest    # tests de la lógica de programación
```
Requiere JDK 17+ y Android SDK 35.

## Estructura
- `data/Alarm.kt` – modelo y cálculo puro de la próxima hora (testeado).
- `data/AlarmRepository.kt` – persistencia JSON en almacenamiento *device protected*.
- `alarm/AlarmScheduler.kt` – programación con `setAlarmClock`.
- `alarm/Receivers.kt` – disparo y reprogramación tras reinicio/cambios de hora.
- `alarm/AlarmService.kt` – servicio en primer plano que hace sonar la alarma.
- `ui/AlarmActivity.kt` – pantalla sobre el bloqueo (Posponer / Apagar).
- `MainActivity.kt` – lista, editor, avisos de permisos, siesta, temporizador, ajustes.
- `extras/` – widget y temporizador para dormir.
