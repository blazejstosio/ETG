package org.etg.migration.codec

import org.etg.migration.model.CalendarEventRecord
import org.etg.migration.model.CalendarReminderRecord
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

object ICalendarCodec {
    private val utcFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
        .withZone(ZoneOffset.UTC)
    private val localDateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")
    private const val STATUS_CANCELED = 2
    private val dateFormatter = DateTimeFormatter.ofPattern("yyyyMMdd")

    fun encodeCalendar(calendarName: String, events: List<CalendarEventRecord>): String {
        val lines = mutableListOf<String>()
        lines += "BEGIN:VCALENDAR"
        lines += "VERSION:2.0"
        lines += "PRODID:-//ETG//Export To Graphene//EN"
        lines += "CALSCALE:GREGORIAN"
        lines += "X-WR-CALNAME:${escapeText(calendarName)}"

        val uidById = events.filter { it.eventId > 0L && it.originalInstanceMs == null }.associate { it.eventId to it.uid }
        for (event in events) {
            val instanceMs = event.originalInstanceMs
            val masterUid = instanceMs?.let { uidById[event.originalEventId] }
            val canceled = event.status == STATUS_CANCELED
            if (canceled && instanceMs != null && masterUid == null) continue
            lines += "BEGIN:VEVENT"
            lines += "UID:${escapeText(masterUid ?: event.uid)}"
            if (instanceMs != null && masterUid != null) {
                val instance = Instant.ofEpochMilli(instanceMs)
                lines += if (event.originalAllDay) {
                    "RECURRENCE-ID;VALUE=DATE:${dateFormatter.format(instance.atZone(ZoneOffset.UTC))}"
                } else "RECURRENCE-ID:${utcFormatter.format(instance)}"
            }
            when (event.status) {
                0 -> lines += "STATUS:TENTATIVE"
                1 -> lines += "STATUS:CONFIRMED"
                STATUS_CANCELED -> lines += "STATUS:CANCELLED"
            }
            lines += "DTSTAMP:${utcFormatter.format(Instant.now())}"
            if (event.allDay) {
                val startDate = Instant.ofEpochMilli(event.dtStartMs)
                    .atZone(ZoneOffset.UTC)
                    .toLocalDate()
                val endDate = if (event.dtEndMs > event.dtStartMs) {
                    Instant.ofEpochMilli(event.dtEndMs).atZone(ZoneOffset.UTC).toLocalDate()
                } else {
                    startDate.plusDays(1)
                }
                lines += "DTSTART;VALUE=DATE:${dateFormatter.format(startDate)}"
                lines += "DTEND;VALUE=DATE:${dateFormatter.format(endDate)}"
            } else {
                lines += "DTSTART:${utcFormatter.format(Instant.ofEpochMilli(event.dtStartMs))}"
                if (event.dtEndMs > 0L) {
                    lines += "DTEND:${utcFormatter.format(Instant.ofEpochMilli(event.dtEndMs))}"
                } else if (!event.duration.isNullOrBlank()) {
                    lines += "DURATION:${event.duration}"
                }
            }
            lines += "SUMMARY:${escapeText(event.title)}"
            if (event.description.isNotBlank()) {
                lines += "DESCRIPTION:${escapeText(event.description)}"
            }
            if (event.location.isNotBlank()) {
                lines += "LOCATION:${escapeText(event.location)}"
            }
            if (!event.rrule.isNullOrBlank()) {
                lines += "RRULE:${event.rrule}"
            }
            lines += dateLines("RDATE", event.rdate)
            lines += dateLines("EXDATE", event.exdate)
            for (reminder in event.reminders) {
                lines += "BEGIN:VALARM"
                lines += "ACTION:DISPLAY"
                lines += "DESCRIPTION:Reminder"
                lines += "TRIGGER:-PT${maxOf(0, reminder.minutes)}M"
                lines += "END:VALARM"
            }
            lines += "END:VEVENT"
        }
        lines += "END:VCALENDAR"

        val out = StringBuilder()
        for (line in lines) {
            out.append(VCardCodec.foldLine(line)).append("\r\n")
        }
        return out.toString()
    }

    private fun dateLines(property: String, value: String?): List<String> =
        value.orEmpty().split('\n').map { it.trim() }.filter { it.isNotEmpty() }.map { line ->
            val zone = line.substringBefore(';', "")
            val dates = line.substringAfter(';')
            when {
                zone.isNotEmpty() -> "$property;TZID=$zone:$dates"
                dates.substringBefore(',').length == 8 -> "$property;VALUE=DATE:$dates"
                else -> "$property:$dates"
            }
        }

    fun decodeCalendar(icsContent: String, defaultCalendarName: String = "ETG Local Calendar"): List<CalendarEventRecord> {
        val lines = VCardCodec.unfoldLines(icsContent)
        var calName = defaultCalendarName
        val events = mutableListOf<CalendarEventRecord>()

        var inEvent = false
        var inAlarm = false
        var uid = ""
        var summary = ""
        var description = ""
        var location = ""
        var dtStartMs = 0L
        var dtEndMs = 0L
        var allDay = false
        var rrule: String? = null
        var rdate: String? = null
        var exdate: String? = null
        var duration: String? = null
        var instanceMs: Long? = null
        var instanceAllDay = false
        var status: Int? = null
        val reminders = mutableListOf<CalendarReminderRecord>()

        for (rawLine in lines) {
            val line = rawLine.trimEnd('\r', '\n')
            if (line.isBlank()) continue
            when {
                line.equals("BEGIN:VEVENT", ignoreCase = true) -> {
                    inEvent = true
                    inAlarm = false
                    uid = ""
                    summary = ""
                    description = ""
                    location = ""
                    dtStartMs = 0L
                    dtEndMs = 0L
                    allDay = false
                    rrule = null
                    rdate = null
                    exdate = null
                    duration = null
                    instanceMs = null
                    instanceAllDay = false
                    status = null
                    reminders.clear()
                    continue
                }
                line.equals("END:VEVENT", ignoreCase = true) -> {
                    if (inEvent && dtStartMs > 0L) {
                        val effectiveUid = uid.ifBlank { "${summary.hashCode()}-$dtStartMs" }
                        val effectiveEnd = if (dtEndMs > 0L) dtEndMs else {
                            if (allDay) dtStartMs + 86_400_000L else dtStartMs + 3_600_000L
                        }
                        events += CalendarEventRecord(
                            uid = effectiveUid,
                            calendarName = calName,
                            title = summary,
                            description = description,
                            location = location,
                            dtStartMs = dtStartMs,
                            dtEndMs = effectiveEnd,
                            allDay = allDay,
                            timezone = "UTC",
                            rrule = rrule,
                            rdate = rdate,
                            exdate = exdate,
                            duration = duration,
                            reminders = reminders.toList(),
                            originalInstanceMs = instanceMs,
                            originalAllDay = instanceAllDay,
                            status = status
                        )
                    }
                    inEvent = false
                    inAlarm = false
                    continue
                }
                line.equals("BEGIN:VALARM", ignoreCase = true) -> {
                    if (inEvent) inAlarm = true
                    continue
                }
                line.equals("END:VALARM", ignoreCase = true) -> {
                    inAlarm = false
                    continue
                }
            }

            val colonIdx = line.indexOf(':')
            if (colonIdx <= 0) continue
            val header = line.substring(0, colonIdx)
            val value = line.substring(colonIdx + 1)
            val propName = header.substringBefore(';').uppercase()
            val params = header.substringAfter(';', "").uppercase()

            if (!inEvent) {
                if (propName == "X-WR-CALNAME" && value.isNotBlank()) {
                    calName = unescapeText(value)
                }
                continue
            }

            if (inAlarm) {
                if (propName == "TRIGGER") {
                    parseTriggerMinutes(value)?.let { mins ->
                        reminders += CalendarReminderRecord(minutes = mins, method = 1)
                    }
                }
                continue
            }

            when (propName) {
                "UID" -> uid = unescapeText(value)
                "SUMMARY" -> summary = unescapeText(value)
                "DESCRIPTION" -> description = unescapeText(value)
                "LOCATION" -> location = unescapeText(value)
                "DTSTART" -> {
                    val parsed = parseDateOrDateTime(value, params.contains("VALUE=DATE"))
                    if (parsed != null) {
                        dtStartMs = parsed.first
                        allDay = parsed.second
                    }
                }
                "DTEND" -> {
                    val parsed = parseDateOrDateTime(value, params.contains("VALUE=DATE"))
                    if (parsed != null) {
                        dtEndMs = parsed.first
                    }
                }
                "RECURRENCE-ID" -> parseDateOrDateTime(value, params.contains("VALUE=DATE"))?.let {
                    instanceMs = it.first
                    instanceAllDay = it.second
                }
                "STATUS" -> status = when (value.trim().uppercase()) {
                    "TENTATIVE" -> 0
                    "CONFIRMED" -> 1
                    "CANCELLED" -> STATUS_CANCELED
                    else -> null
                }
                "RRULE" -> rrule = value.trim()
                "RDATE" -> rdate = addDates(rdate, header, value)
                "EXDATE" -> exdate = addDates(exdate, header, value)
                "DURATION" -> duration = value.trim()
            }
        }
        return events
    }

    private fun addDates(current: String?, header: String, value: String): String {
        val zone = header.split(';').firstOrNull { it.startsWith("TZID=", ignoreCase = true) }?.substringAfter('=')
        val line = if (zone.isNullOrBlank()) value.trim() else "$zone;${value.trim()}"
        return if (current == null) line else "$current\n$line"
    }

    private fun parseDateOrDateTime(value: String, explicitDate: Boolean): Pair<Long, Boolean>? {
        val clean = value.trim()
        if (clean.length == 8 || explicitDate) {
            return runCatching {
                val ld = LocalDate.parse(clean.take(8), dateFormatter)
                ld.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli() to true
            }.getOrNull()
        }
        if (clean.endsWith("Z")) {
            return runCatching {
                val ldt = LocalDateTime.parse(clean.dropLast(1), localDateTimeFormatter)
                ldt.toInstant(ZoneOffset.UTC).toEpochMilli() to false
            }.getOrNull()
        }
        return runCatching {
            val ldt = LocalDateTime.parse(clean.take(15), localDateTimeFormatter)
            ldt.toInstant(ZoneOffset.UTC).toEpochMilli() to false
        }.getOrNull()
    }

    private fun parseTriggerMinutes(trigger: String): Int? {
        val t = trigger.trim().uppercase()
        val match = Regex("""-?P(?:(\d+)D)?(?:T(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?)?""").matchEntire(t)
            ?: return null
        val days = match.groupValues[1].toIntOrNull() ?: 0
        val hours = match.groupValues[2].toIntOrNull() ?: 0
        val mins = match.groupValues[3].toIntOrNull() ?: 0
        val secs = match.groupValues[4].toIntOrNull() ?: 0
        return days * 1440 + hours * 60 + mins + (secs / 60)
    }

    private fun escapeText(text: String): String =
        text
            .replace("\\", "\\\\")
            .replace("\r\n", "\\n")
            .replace("\n", "\\n")
            .replace(";", "\\;")
            .replace(",", "\\,")

    private fun unescapeText(text: String): String {
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length) {
                when (val next = text[i + 1]) {
                    'n', 'N' -> {
                        sb.append('\n')
                        i += 2
                        continue
                    }
                    '\\', ';', ',' -> {
                        sb.append(next)
                        i += 2
                        continue
                    }
                }
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }
}
