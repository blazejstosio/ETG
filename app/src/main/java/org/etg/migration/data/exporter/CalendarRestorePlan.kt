package org.etg.migration.data.exporter

import org.etg.migration.model.CalendarEventRecord
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

object CalendarRestorePlan {
    const val STATUS_CANCELED = 2

    class Series(val event: CalendarEventRecord, val exceptions: List<CalendarEventRecord>)

    private val utcTime = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
    private val utcDate = DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC)

    fun isException(e: CalendarEventRecord): Boolean = e.originalInstanceMs != null

    fun isCanceledDate(e: CalendarEventRecord): Boolean = isException(e) && e.status == STATUS_CANCELED

    fun isRepeating(e: CalendarEventRecord): Boolean = !e.rrule.isNullOrBlank() || !e.rdate.isNullOrBlank()

    fun standalone(e: CalendarEventRecord): CalendarEventRecord =
        e.copy(originalEventId = null, originalInstanceMs = null, originalAllDay = false)

    fun build(events: List<CalendarEventRecord>): List<Series> {
        val masterIds = events.filter { !isException(it) && isRepeating(it) && it.eventId > 0L }.map { it.eventId }.toSet()
        val exceptions = events.filter { isException(it) && it.originalEventId in masterIds }.groupBy { it.originalEventId }
        val out = mutableListOf<Series>()
        for (e in events) {
            when {
                !isException(e) -> out += Series(
                    e, if (e.eventId in masterIds) exceptions[e.eventId].orEmpty() else emptyList()
                )
                e.originalEventId !in masterIds && !isCanceledDate(e) -> out += Series(standalone(e), emptyList())
            }
        }
        return out
    }

    fun withoutCalendarCopies(series: List<Series>): List<Series> {
        val calendarBySignature = hashMapOf<List<Any?>, String>()
        return series.filter { s ->
            val signature = listOf(plain(s.event)) + s.exceptions.map { plain(it) }.sortedBy { it.originalInstanceMs }
            val first = calendarBySignature.getOrPut(signature) { s.event.calendarName }
            first == s.event.calendarName
        }
    }

    private fun plain(e: CalendarEventRecord) =
        e.copy(uid = "", calendarName = "", eventId = 0L, originalEventId = null)

    fun unlinked(series: Series): List<CalendarEventRecord> {
        if (series.exceptions.isEmpty()) return listOf(series.event)
        val dates = series.exceptions.mapNotNull { it.originalInstanceMs }.distinct().sorted().joinToString(",") {
            (if (series.event.allDay) utcDate else utcTime).format(Instant.ofEpochMilli(it))
        }
        val exdate = listOfNotNull(series.event.exdate?.takeIf { it.isNotBlank() }, dates).joinToString("\n")
        return listOf(series.event.copy(exdate = exdate)) +
            series.exceptions.filter { !isCanceledDate(it) }.map { standalone(it) }
    }

    fun durationOf(e: CalendarEventRecord): String = e.duration?.takeIf { it.isNotBlank() } ?: run {
        val seconds = maxOf(0L, (e.dtEndMs - e.dtStartMs) / 1000L)
        if (e.allDay) "P${maxOf(1L, seconds / 86_400L)}D" else "PT${maxOf(60L, seconds)}S"
    }

    fun key(title: String?, startMs: Long, location: String?, rrule: String?): String =
        listOf(title.orEmpty(), startMs, location.orEmpty(), rrule.orEmpty()).joinToString("\u0001")
}
