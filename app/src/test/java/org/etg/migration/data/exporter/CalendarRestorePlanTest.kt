package org.etg.migration.data.exporter

import org.etg.migration.codec.ICalendarCodec
import org.etg.migration.model.CalendarEventRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class CalendarRestorePlanTest {
    private val hour = 3_600_000L
    private fun at(iso: String) = Instant.parse(iso).toEpochMilli()

    private fun event(id: Long, title: String, start: Long, calendar: String = "Home") = CalendarEventRecord(
        uid = "uid-$id", calendarName = calendar, title = title, dtStartMs = start, dtEndMs = start + hour, eventId = id
    )

    private val weekly = event(1, "Lesson", at("2026-12-02T10:00:00Z")).copy(rrule = "FREQ=WEEKLY;COUNT=5", dtEndMs = 0L, duration = "P3600S")
    private val canceled = event(2, "Lesson", at("2026-12-09T10:00:00Z"))
        .copy(originalEventId = 1, originalInstanceMs = at("2026-12-09T10:00:00Z"), status = 2)
    private val moved = event(3, "Lesson", at("2026-12-17T15:00:00Z"))
        .copy(originalEventId = 1, originalInstanceMs = at("2026-12-16T10:00:00Z"), status = 1)

    @Test
    fun exceptionsStayWithTheirSeries() {
        val plan = CalendarRestorePlan.build(listOf(canceled, weekly, moved, event(4, "Dentist", at("2026-12-03T08:00:00Z"))))
        assertEquals(2, plan.size)
        assertEquals(listOf(2L, 3L), plan.first { it.event.eventId == 1L }.exceptions.map { it.eventId })
        assertTrue(plan.first { it.event.eventId == 4L }.exceptions.isEmpty())
    }

    @Test
    fun withoutTheSeriesOnlyTheMovedDateIsRestored() {
        val plan = CalendarRestorePlan.build(listOf(canceled, moved))
        assertEquals(listOf(3L), plan.map { it.event.eventId })
        assertNull(plan.single().event.originalInstanceMs)
    }

    @Test
    fun unlinkedSeriesSkipsBothDatesAndKeepsTheMovedEvent() {
        val out = CalendarRestorePlan.unlinked(CalendarRestorePlan.build(listOf(weekly, canceled, moved)).single())
        assertEquals("20261209T100000Z,20261216T100000Z", out[0].exdate)
        assertEquals(2, out.size)
        assertEquals(moved.dtStartMs, out[1].dtStartMs)
        assertFalse(CalendarRestorePlan.isException(out[1]))
    }

    @Test
    fun oldBackupsWithoutTheNewFieldsStillRestoreEverything() {
        val old = listOf(weekly, moved).map { CalendarRestorePlan.standalone(it).copy(eventId = 0L, status = null) }
        assertEquals(2, CalendarRestorePlan.build(old).size)
    }

    @Test
    fun copiesFromAnotherCalendarAreMergedOnlyWhenIdentical() {
        val home = event(10, "Holiday", at("2026-12-25T00:00:00Z"))
        val work = home.copy(eventId = 11, uid = "x", calendarName = "Work")
        val twinInHome = home.copy(eventId = 12, uid = "y")
        val other = work.copy(eventId = 13, location = "Office")
        val kept = CalendarRestorePlan.withoutCalendarCopies(CalendarRestorePlan.build(listOf(home, work, twinInHome, other)))
        assertEquals(listOf(10L, 12L, 13L), kept.map { it.event.eventId })
    }

    @Test
    fun durations() {
        assertEquals("P3600S", CalendarRestorePlan.durationOf(weekly))
        assertEquals("PT3600S", CalendarRestorePlan.durationOf(event(1, "a", 0L)))
        assertEquals("P1D", CalendarRestorePlan.durationOf(event(1, "a", 0L).copy(allDay = true)))
    }

    @Test
    fun icsKeepsCanceledAndMovedDates() {
        val ics = ICalendarCodec.encodeCalendar("Home", listOf(weekly.copy(exdate = "Europe/Warsaw;20261223T110000"), canceled, moved))
        assertEquals(3, Regex("UID:uid-1\r\n").findAll(ics).count())
        assertTrue(ics.contains("RECURRENCE-ID:20261209T100000Z"))
        assertTrue(ics.contains("STATUS:CANCELLED"))
        assertTrue(ics.contains("EXDATE;TZID=Europe/Warsaw:20261223T110000"))
        val decoded = ICalendarCodec.decodeCalendar(ics)
        assertEquals("Europe/Warsaw;20261223T110000", decoded[0].exdate)
        assertEquals(canceled.originalInstanceMs, decoded[1].originalInstanceMs)
        assertEquals(2, decoded[1].status)
        assertEquals(moved.dtStartMs, decoded[2].dtStartMs)
    }
}
