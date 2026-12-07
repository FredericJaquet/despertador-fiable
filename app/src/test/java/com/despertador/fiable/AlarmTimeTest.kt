package com.despertador.fiable

import com.despertador.fiable.data.Alarm
import com.despertador.fiable.data.AlarmTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class AlarmTimeTest {
    private val zone = ZoneId.of("Europe/Madrid")
    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int) =
        ZonedDateTime.of(y, mo, d, h, mi, 0, 0, zone).toInstant().toEpochMilli()

    // 2026-12-07 es lunes.
    private val mondayMorning = at(2026, 12, 7, 6, 0)

    @Test fun oneShotLaterToday() {
        val a = Alarm(id = 1, hour = 7, minute = 30)
        assertEquals(at(2026, 12, 7, 7, 30), AlarmTime.nextTrigger(a, mondayMorning, zone))
    }

    @Test fun oneShotAlreadyPassedGoesTomorrow() {
        val a = Alarm(id = 1, hour = 5, minute = 0)
        assertEquals(at(2026, 12, 8, 5, 0), AlarmTime.nextTrigger(a, mondayMorning, zone))
    }

    @Test fun weekdaysFromFridayEveningGoesToMonday() {
        val a = Alarm(id = 1, hour = 7, minute = 0, days = 0b0011111)
        val fridayNight = at(2026, 12, 11, 22, 0)
        assertEquals(at(2026, 12, 14, 7, 0), AlarmTime.nextTrigger(a, fridayNight, zone))
    }

    @Test fun skipNextJumpsOneOccurrence() {
        val base = Alarm(id = 1, hour = 7, minute = 0, days = 0b0011111)
        val skipped = base.copy(skipAt = AlarmTime.nextOccurrence(base, mondayMorning, zone)!!)
        assertEquals(at(2026, 12, 8, 7, 0), AlarmTime.nextTrigger(skipped, mondayMorning, zone))
    }

    @Test fun snoozeWinsEvenIfDisabled() {
        val until = mondayMorning + 9 * 60_000
        val a = Alarm(id = 1, enabled = false, snoozeUntil = until)
        assertEquals(until, AlarmTime.nextTrigger(a, mondayMorning, zone))
    }

    @Test fun disabledReturnsNull() {
        assertNull(AlarmTime.nextTrigger(Alarm(id = 1, enabled = false), mondayMorning, zone))
    }

    @Test fun dstSpringForwardGapStillRings() {
        // 29/03/2026 a las 02:30 no existe en Madrid: debe sonar igualmente (a las 03:30).
        val a = Alarm(id = 1, hour = 2, minute = 30)
        val t = AlarmTime.nextTrigger(a, at(2026, 3, 29, 0, 0), zone)!!
        assertEquals(at(2026, 3, 29, 3, 30), t)
    }

    @Test fun napUsesAbsoluteTime() {
        val a = Alarm(id = 1, napAt = mondayMorning + 20 * 60_000)
        assertEquals(mondayMorning + 20 * 60_000, AlarmTime.nextTrigger(a, mondayMorning, zone))
        assertNull(AlarmTime.nextTrigger(a, mondayMorning + 21 * 60_000, zone))
    }
}
