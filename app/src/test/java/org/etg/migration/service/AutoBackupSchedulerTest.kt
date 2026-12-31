package org.etg.migration.service

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class AutoBackupSchedulerTest {
    private val zone = ZoneId.of("Europe/Warsaw")

    private fun at(month: Int, day: Int, hour: Int, minute: Int = 0): Long =
        LocalDateTime.of(2026, month, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    private fun next(base: Long, days: Int, now: Long) = AutoBackupScheduler.nextAt(base, days, 20, 0, now, zone)

    @Test
    fun firstReminderComesAtTheNearestChosenHour() {
        assertEquals(at(12, 26, 20), next(0L, 7, at(12, 26, 15)))
        assertEquals(at(12, 27, 20), next(0L, 7, at(12, 26, 21)))
    }

    @Test
    fun countsDaysFromTheLastBackup() {
        assertEquals(at(12, 17, 20), next(at(12, 10, 22), 7, at(12, 10, 22)))
    }

    @Test
    fun overdueBackupComesAtTheNearestChosenHour() {
        assertEquals(at(12, 26, 20), next(at(11, 1, 20), 7, at(12, 26, 9)))
    }

    @Test
    fun hourStaysTheSameAcrossClockChange() {
        assertEquals(at(10, 26, 20), next(at(10, 24, 20), 2, at(10, 24, 20, 1)))
    }
}
