package org.etg.migration.data.exporter

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.CalendarContract
import kotlinx.serialization.encodeToString
import org.etg.migration.codec.ICalendarCodec
import org.etg.migration.data.PermissionHelper
import org.etg.migration.data.archive.ArchiveSink
import org.etg.migration.data.archive.EtgJson
import org.etg.migration.model.CalendarEventRecord
import org.etg.migration.model.CalendarRecord
import org.etg.migration.model.CalendarReminderRecord
import org.etg.migration.model.CategoryImportStat
import org.etg.migration.model.CategoryScanInfo
import org.etg.migration.model.CategoryStatus
import org.etg.migration.model.ExportCategory
import java.nio.charset.StandardCharsets
import java.util.UUID

object CalendarExporter {
    fun listEvents(context: Context): List<SelectableItem> {
        if (!PermissionHelper.hasCalendarRead(context)) return emptyList()
        val calNames = hashMapOf<Long, String>()
        runCatching {
            context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_DISPLAY_NAME),
                null, null, null
            )?.use { c -> while (c.moveToNext()) calNames[c.getLong(0)] = c.getString(1).orEmpty() }
        }
        val fmt = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT)
        val out = mutableListOf<SelectableItem>()
        runCatching {
            context.contentResolver.query(
                CalendarContract.Events.CONTENT_URI,
                arrayOf(
                    CalendarContract.Events._ID,
                    CalendarContract.Events.TITLE,
                    CalendarContract.Events.DTSTART,
                    CalendarContract.Events.CALENDAR_ID,
                    CalendarContract.Events.RRULE
                ),
                VISIBLE_EVENTS,
                null,
                "${CalendarContract.Events.DTSTART} DESC"
            )?.use { c ->
                while (c.moveToNext()) {
                    val repeat = if (!c.getString(4).isNullOrBlank()) " ↻" else ""
                    out += SelectableItem(
                        key = c.getLong(0).toString(),
                        title = c.getString(1)?.takeIf { it.isNotBlank() } ?: "—",
                        subtitle = fmt.format(java.util.Date(c.getLong(2))) + repeat + " · " + calNames[c.getLong(3)].orEmpty()
                    )
                }
            }
        }
        return out
    }

    private const val LOCAL_ACCOUNT_NAME = "ETG Local Calendar"
    private const val VISIBLE_EVENTS = "${CalendarContract.Events.DELETED} = 0 AND (" +
        "${CalendarContract.Events.STATUS} IS NULL OR " +
        "${CalendarContract.Events.STATUS} != ${CalendarContract.Events.STATUS_CANCELED} OR " +
        "${CalendarContract.Events.ORIGINAL_INSTANCE_TIME} IS NULL)"

    fun scan(context: Context): CategoryScanInfo {
        if (!PermissionHelper.hasCalendarRead(context)) {
            return CategoryScanInfo(
                category = ExportCategory.CALENDAR,
                status = CategoryStatus.NEEDS_PERMISSION,
                missingPermissions = listOf(Manifest.permission.READ_CALENDAR)
            )
        }
        var count = 0
        runCatching {
            context.contentResolver.query(
                CalendarContract.Events.CONTENT_URI,
                arrayOf(CalendarContract.Events._ID),
                VISIBLE_EVENTS,
                null,
                null
            )?.use { count = it.count }
        }
        return CategoryScanInfo(
            category = ExportCategory.CALENDAR,
            itemCount = count,
            estimatedBytes = count * 1_500L,
            status = if (count > 0) CategoryStatus.READY else CategoryStatus.EMPTY,
            detailSummary = "$count"
        )
    }

    fun export(
        context: Context,
        sink: ArchiveSink,
        excludedEventIds: Set<String> = emptySet(),
        onItemProgress: (processed: Int, total: Int, label: String) -> Unit
    ): Int {
        if (!PermissionHelper.hasCalendarRead(context)) return 0
        val cr = context.contentResolver

        val calendarsById = linkedMapOf<Long, MutableList<CalendarEventRecord>>()
        val calendarMeta = linkedMapOf<Long, CalendarRecord>()

        cr.query(
            CalendarContract.Calendars.CONTENT_URI,
            arrayOf(
                CalendarContract.Calendars._ID,
                CalendarContract.Calendars.NAME,
                CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
                CalendarContract.Calendars.ACCOUNT_NAME,
                CalendarContract.Calendars.ACCOUNT_TYPE,
                CalendarContract.Calendars.CALENDAR_COLOR,
                CalendarContract.Calendars.CALENDAR_TIME_ZONE
            ),
            null,
            null,
            null
        )?.use { c ->
            val idIdx = c.getColumnIndex(CalendarContract.Calendars._ID)
            val nameIdx = c.getColumnIndex(CalendarContract.Calendars.NAME)
            val dispIdx = c.getColumnIndex(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME)
            val accNameIdx = c.getColumnIndex(CalendarContract.Calendars.ACCOUNT_NAME)
            val accTypeIdx = c.getColumnIndex(CalendarContract.Calendars.ACCOUNT_TYPE)
            val colorIdx = c.getColumnIndex(CalendarContract.Calendars.CALENDAR_COLOR)
            val tzIdx = c.getColumnIndex(CalendarContract.Calendars.CALENDAR_TIME_ZONE)
            while (c.moveToNext()) {
                val id = c.getLong(idIdx)
                val name = c.getString(nameIdx).orEmpty()
                val displayName = c.getString(dispIdx).orEmpty().ifBlank { name.ifBlank { "Calendar $id" } }
                calendarMeta[id] = CalendarRecord(
                    id = id,
                    name = name,
                    displayName = displayName,
                    accountName = c.getString(accNameIdx).orEmpty(),
                    accountType = c.getString(accTypeIdx).orEmpty(),
                    color = c.getInt(colorIdx),
                    timeZone = c.getString(tzIdx).orEmpty().ifBlank { "UTC" }
                )
                calendarsById[id] = mutableListOf()
            }
        }

        val remindersByEvent = mutableMapOf<Long, MutableList<CalendarReminderRecord>>()
        runCatching {
            cr.query(
                CalendarContract.Reminders.CONTENT_URI,
                arrayOf(
                    CalendarContract.Reminders.EVENT_ID,
                    CalendarContract.Reminders.MINUTES,
                    CalendarContract.Reminders.METHOD
                ),
                null,
                null,
                null
            )?.use { c ->
                val evIdx = c.getColumnIndex(CalendarContract.Reminders.EVENT_ID)
                val minIdx = c.getColumnIndex(CalendarContract.Reminders.MINUTES)
                val methIdx = c.getColumnIndex(CalendarContract.Reminders.METHOD)
                while (c.moveToNext()) {
                    val evId = c.getLong(evIdx)
                    remindersByEvent.getOrPut(evId) { mutableListOf() } += CalendarReminderRecord(
                        minutes = c.getInt(minIdx),
                        method = c.getInt(methIdx)
                    )
                }
            }
        }

        val eventIdBySyncId = hashMapOf<Pair<Long, String>, Long>()
        runCatching {
            cr.query(
                CalendarContract.Events.CONTENT_URI,
                arrayOf(CalendarContract.Events._ID, CalendarContract.Events.CALENDAR_ID, CalendarContract.Events._SYNC_ID),
                "${CalendarContract.Events.DELETED} = 0 AND ${CalendarContract.Events._SYNC_ID} IS NOT NULL",
                null,
                null
            )?.use { c ->
                while (c.moveToNext()) eventIdBySyncId[c.getLong(1) to c.getString(2)] = c.getLong(0)
            }
        }

        var exportedEvents = 0
        cr.query(
            CalendarContract.Events.CONTENT_URI,
            arrayOf(
                CalendarContract.Events._ID,
                CalendarContract.Events.CALENDAR_ID,
                CalendarContract.Events.TITLE,
                CalendarContract.Events.DESCRIPTION,
                CalendarContract.Events.EVENT_LOCATION,
                CalendarContract.Events.DTSTART,
                CalendarContract.Events.DTEND,
                CalendarContract.Events.DURATION,
                CalendarContract.Events.ALL_DAY,
                CalendarContract.Events.EVENT_TIMEZONE,
                CalendarContract.Events.RRULE,
                CalendarContract.Events.RDATE,
                CalendarContract.Events.EXDATE,
                CalendarContract.Events._SYNC_ID,
                CalendarContract.Events.ORIGINAL_ID,
                CalendarContract.Events.ORIGINAL_SYNC_ID,
                CalendarContract.Events.ORIGINAL_INSTANCE_TIME,
                CalendarContract.Events.ORIGINAL_ALL_DAY,
                CalendarContract.Events.STATUS
            ),
            "${CalendarContract.Events.DELETED} = 0",
            null,
            "${CalendarContract.Events.DTSTART} ASC"
        )?.use { c ->
            val total = c.count
            val idIdx = c.getColumnIndex(CalendarContract.Events._ID)
            val calIdx = c.getColumnIndex(CalendarContract.Events.CALENDAR_ID)
            val titleIdx = c.getColumnIndex(CalendarContract.Events.TITLE)
            val descIdx = c.getColumnIndex(CalendarContract.Events.DESCRIPTION)
            val locIdx = c.getColumnIndex(CalendarContract.Events.EVENT_LOCATION)
            val startIdx = c.getColumnIndex(CalendarContract.Events.DTSTART)
            val endIdx = c.getColumnIndex(CalendarContract.Events.DTEND)
            val durIdx = c.getColumnIndex(CalendarContract.Events.DURATION)
            val allDayIdx = c.getColumnIndex(CalendarContract.Events.ALL_DAY)
            val tzIdx = c.getColumnIndex(CalendarContract.Events.EVENT_TIMEZONE)
            val rruleIdx = c.getColumnIndex(CalendarContract.Events.RRULE)
            val rdateIdx = c.getColumnIndex(CalendarContract.Events.RDATE)
            val exdateIdx = c.getColumnIndex(CalendarContract.Events.EXDATE)
            val syncIdx = c.getColumnIndex(CalendarContract.Events._SYNC_ID)
            val origIdIdx = c.getColumnIndex(CalendarContract.Events.ORIGINAL_ID)
            val origSyncIdx = c.getColumnIndex(CalendarContract.Events.ORIGINAL_SYNC_ID)
            val origTimeIdx = c.getColumnIndex(CalendarContract.Events.ORIGINAL_INSTANCE_TIME)
            val origAllDayIdx = c.getColumnIndex(CalendarContract.Events.ORIGINAL_ALL_DAY)
            val statusIdx = c.getColumnIndex(CalendarContract.Events.STATUS)

            while (c.moveToNext()) {
                val evId = c.getLong(idIdx)
                val calId = c.getLong(calIdx)
                val originalSyncId = c.getString(origSyncIdx)?.takeIf { it.isNotBlank() }
                val originalEventId = c.getLong(origIdIdx).takeIf { it > 0L }
                    ?: originalSyncId?.let { eventIdBySyncId[calId to it] }
                val originalInstanceMs = if (c.isNull(origTimeIdx) || (originalEventId == null && originalSyncId == null)) {
                    null
                } else c.getLong(origTimeIdx)
                val leftOut = evId.toString() in excludedEventIds
                val canceled = !c.isNull(statusIdx) && c.getInt(statusIdx) == CalendarRestorePlan.STATUS_CANCELED
                val hasSeries = originalInstanceMs != null && originalEventId != null && originalEventId.toString() !in excludedEventIds
                if (!hasSeries && (leftOut || (canceled && originalInstanceMs != null))) continue
                val title = if (leftOut) "" else c.getString(titleIdx).orEmpty()
                val startMs = c.getLong(startIdx)
                val endMs = c.getLong(endIdx)
                val uid = c.getString(syncIdx)?.takeIf { it.isNotBlank() } ?: "etg-$calId-$evId-$startMs"
                val calName = calendarMeta[calId]?.displayName ?: "Calendar $calId"

                val status = when {
                    leftOut -> CalendarRestorePlan.STATUS_CANCELED
                    c.isNull(statusIdx) -> null
                    else -> c.getInt(statusIdx)
                }

                val record = CalendarEventRecord(
                    uid = uid,
                    calendarName = calName,
                    title = title,
                    description = if (leftOut) "" else c.getString(descIdx).orEmpty(),
                    location = if (leftOut) "" else c.getString(locIdx).orEmpty(),
                    dtStartMs = startMs,
                    dtEndMs = endMs,
                    allDay = c.getInt(allDayIdx) == 1,
                    timezone = c.getString(tzIdx).orEmpty().ifBlank { "UTC" },
                    rrule = c.getString(rruleIdx),
                    rdate = c.getString(rdateIdx),
                    exdate = c.getString(exdateIdx),
                    duration = c.getString(durIdx),
                    reminders = remindersByEvent[evId].orEmpty(),
                    eventId = evId,
                    originalEventId = originalEventId.takeIf { originalInstanceMs != null },
                    originalInstanceMs = originalInstanceMs,
                    originalAllDay = c.getInt(origAllDayIdx) == 1,
                    status = status
                )
                if (!CalendarRestorePlan.isCanceledDate(record)) {
                    exportedEvents++
                    onItemProgress(exportedEvents, total, title.ifBlank { "Event #$evId" })
                }
                calendarsById.getOrPut(calId) { mutableListOf() } += record
            }
        }

        val fullCalendars = calendarMeta.values.map { meta ->
            meta.copy(events = calendarsById[meta.id].orEmpty())
        }.filter { it.events.isNotEmpty() }

        val jsonBytes = EtgJson.encodeToString(fullCalendars).toByteArray(StandardCharsets.UTF_8)
        sink.writeBytes("calendar/calendar.json", ExportCategory.CALENDAR, jsonBytes, compress = true)

        val usedNames = hashSetOf<String>()
        for (cal in fullCalendars) {
            var safe = cal.displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_").trim('_').ifBlank { "calendar_${cal.id}" }
            while (!usedNames.add(safe)) {
                safe = "${safe}_${cal.id}"
            }
            val ics = ICalendarCodec.encodeCalendar(cal.displayName, cal.events)
            sink.writeBytes(
                "calendar/$safe.ics",
                ExportCategory.CALENDAR,
                ics.toByteArray(StandardCharsets.UTF_8),
                compress = true
            )
        }
        return exportedEvents
    }

    fun import(
        context: Context,
        jsonBytes: ByteArray?,
        onItemProgress: (processed: Int, total: Int, label: String) -> Unit
    ): CategoryImportStat {
        if (!PermissionHelper.hasCalendarWrite(context) || !PermissionHelper.hasCalendarRead(context)) {
            return CategoryImportStat(
                category = ExportCategory.CALENDAR,
                notes = "Missing READ_CALENDAR / WRITE_CALENDAR permission"
            )
        }
        if (jsonBytes == null) {
            return CategoryImportStat(ExportCategory.CALENDAR, notes = "Missing calendar.json")
        }
        val calendars = runCatching {
            EtgJson.decodeFromString<List<CalendarRecord>>(String(jsonBytes, StandardCharsets.UTF_8))
        }.getOrElse { emptyList() }

        val series = CalendarRestorePlan.withoutCalendarCopies(calendars.flatMap { CalendarRestorePlan.build(it.events) })
        if (series.isEmpty()) {
            return CategoryImportStat(ExportCategory.CALENDAR, notes = "No events in archive")
        }
        val total = calendars.sumOf { cal -> cal.events.count { !CalendarRestorePlan.isCanceledDate(it) } }

        val target = findOrCreateLocalCalendar(context)
            ?: return CategoryImportStat(
                category = ExportCategory.CALENDAR,
                failedCount = total,
                notes = "Failed to find or create local writable calendar"
            )

        val existing = readExistingEvents(context, target.id)
        val writer = EventWriter(context, target)
        var imported = 0
        var skipped = total - series.sumOf { s -> 1 + s.exceptions.count { !CalendarRestorePlan.isCanceledDate(it) } }
        var failed = 0
        var processed = 0

        fun step(ev: CalendarEventRecord) {
            processed++
            onItemProgress(processed, total, ev.title.ifBlank { "Event #$processed" })
        }

        fun restoreSingle(ev: CalendarEventRecord, syncId: String? = null): StoredEvent? {
            step(ev)
            existing.take(ev)?.let {
                skipped++
                return it
            }
            val id = writer.insert(ev, syncId = syncId)
            if (id != null) imported++ else failed++
            return id?.let { StoredEvent(it, syncId) }
        }

        for (s in series) {
            if (s.exceptions.isEmpty()) {
                restoreSingle(s.event)
                continue
            }
            if (!target.isLocal) {
                CalendarRestorePlan.unlinked(s).forEach { restoreSingle(it) }
                continue
            }
            val master = restoreSingle(s.event, syncId = "etg-${UUID.randomUUID()}")
            val masterSyncId = master?.let { it.syncId ?: writer.assignSyncId(it.id) }
            for (ex in s.exceptions) {
                val canceled = CalendarRestorePlan.isCanceledDate(ex)
                if (!canceled) step(ex)
                when {
                    master == null || masterSyncId == null -> failed++
                    existing.hasException(master.id, ex.originalInstanceMs) -> if (!canceled) skipped++
                    writer.insert(ex, originalId = master.id, originalSyncId = masterSyncId) == null -> failed++
                    !canceled -> imported++
                }
            }
        }

        return CategoryImportStat(
            category = ExportCategory.CALENDAR,
            importedCount = imported,
            skippedDuplicates = skipped,
            failedCount = failed
        )
    }

    private class TargetCalendar(val id: Long, val accountName: String, val accountType: String) {
        val isLocal get() = accountType == CalendarContract.ACCOUNT_TYPE_LOCAL
    }

    private class StoredEvent(val id: Long, val syncId: String?)

    private class ExistingEvents(
        private val byKey: Map<String, ArrayDeque<StoredEvent>>,
        private val exceptions: Set<Pair<Long, Long>>
    ) {
        fun take(ev: CalendarEventRecord): StoredEvent? =
            byKey[CalendarRestorePlan.key(ev.title, ev.dtStartMs, ev.location, ev.rrule)]?.removeFirstOrNull()

        fun hasException(masterId: Long, instanceMs: Long?): Boolean = instanceMs != null && (masterId to instanceMs) in exceptions
    }

    private fun readExistingEvents(context: Context, calendarId: Long): ExistingEvents {
        val byKey = hashMapOf<String, ArrayDeque<StoredEvent>>()
        val exceptions = hashSetOf<Pair<Long, Long>>()
        runCatching {
            context.contentResolver.query(
                CalendarContract.Events.CONTENT_URI,
                arrayOf(
                    CalendarContract.Events._ID,
                    CalendarContract.Events._SYNC_ID,
                    CalendarContract.Events.TITLE,
                    CalendarContract.Events.DTSTART,
                    CalendarContract.Events.EVENT_LOCATION,
                    CalendarContract.Events.RRULE,
                    CalendarContract.Events.ORIGINAL_ID,
                    CalendarContract.Events.ORIGINAL_INSTANCE_TIME
                ),
                "${CalendarContract.Events.CALENDAR_ID} = ? AND ${CalendarContract.Events.DELETED} = 0",
                arrayOf(calendarId.toString()),
                null
            )?.use { c ->
                while (c.moveToNext()) {
                    if (!c.isNull(6) && !c.isNull(7)) {
                        exceptions += c.getLong(6) to c.getLong(7)
                    } else {
                        val key = CalendarRestorePlan.key(c.getString(2), c.getLong(3), c.getString(4), c.getString(5))
                        byKey.getOrPut(key) { ArrayDeque() } += StoredEvent(c.getLong(0), c.getString(1)?.takeIf { it.isNotBlank() })
                    }
                }
            }
        }
        return ExistingEvents(byKey, exceptions)
    }

    private class EventWriter(context: Context, private val target: TargetCalendar) {
        private val cr = context.contentResolver

        private fun uri(base: Uri): Uri = if (target.isLocal) asSyncAdapter(base, target.accountName, target.accountType) else base

        fun insert(
            ev: CalendarEventRecord,
            syncId: String? = null,
            originalId: Long? = null,
            originalSyncId: String? = null
        ): Long? = runCatching {
            val values = ContentValues().apply {
                put(CalendarContract.Events.CALENDAR_ID, target.id)
                put(CalendarContract.Events.TITLE, ev.title)
                put(CalendarContract.Events.DESCRIPTION, ev.description)
                put(CalendarContract.Events.EVENT_LOCATION, ev.location)
                put(CalendarContract.Events.DTSTART, ev.dtStartMs)
                if (originalId == null && CalendarRestorePlan.isRepeating(ev)) {
                    if (!ev.rrule.isNullOrBlank()) put(CalendarContract.Events.RRULE, ev.rrule)
                    if (!ev.rdate.isNullOrBlank()) put(CalendarContract.Events.RDATE, ev.rdate)
                    if (!ev.exdate.isNullOrBlank()) put(CalendarContract.Events.EXDATE, ev.exdate)
                    put(CalendarContract.Events.DURATION, CalendarRestorePlan.durationOf(ev))
                } else {
                    put(CalendarContract.Events.DTEND, if (ev.dtEndMs >= ev.dtStartMs) ev.dtEndMs else ev.dtStartMs + 3_600_000L)
                }
                put(CalendarContract.Events.ALL_DAY, if (ev.allDay) 1 else 0)
                put(CalendarContract.Events.EVENT_TIMEZONE, ev.timezone.ifBlank { "UTC" })
                ev.status?.let { put(CalendarContract.Events.STATUS, it) }
                if (syncId != null && target.isLocal) put(CalendarContract.Events._SYNC_ID, syncId)
                if (originalId != null) {
                    put(CalendarContract.Events.ORIGINAL_ID, originalId)
                    put(CalendarContract.Events.ORIGINAL_SYNC_ID, originalSyncId)
                    put(CalendarContract.Events.ORIGINAL_INSTANCE_TIME, ev.originalInstanceMs)
                    put(CalendarContract.Events.ORIGINAL_ALL_DAY, if (ev.originalAllDay) 1 else 0)
                }
            }
            cr.insert(uri(CalendarContract.Events.CONTENT_URI), values)?.let { ContentUris.parseId(it) }?.takeIf { it > 0L }
        }.getOrNull()?.also { eventId ->
            if (!CalendarRestorePlan.isCanceledDate(ev)) ev.reminders.forEach { insertReminder(eventId, it) }
        }

        fun assignSyncId(eventId: Long): String? = runCatching {
            val syncId = "etg-${UUID.randomUUID()}"
            val values = ContentValues().apply { put(CalendarContract.Events._SYNC_ID, syncId) }
            val row = ContentUris.withAppendedId(uri(CalendarContract.Events.CONTENT_URI), eventId)
            syncId.takeIf { cr.update(row, values, null, null) > 0 }
        }.getOrNull()

        private fun insertReminder(eventId: Long, reminder: CalendarReminderRecord) {
            val values = ContentValues().apply {
                put(CalendarContract.Reminders.EVENT_ID, eventId)
                put(CalendarContract.Reminders.MINUTES, maxOf(0, reminder.minutes))
                put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
            }
            runCatching { cr.insert(uri(CalendarContract.Reminders.CONTENT_URI), values) }
        }
    }

    private fun findOrCreateLocalCalendar(context: Context): TargetCalendar? {
        val cr = context.contentResolver
        cr.query(
            CalendarContract.Calendars.CONTENT_URI,
            arrayOf(
                CalendarContract.Calendars._ID,
                CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
                CalendarContract.Calendars.ACCOUNT_TYPE,
                CalendarContract.Calendars.ACCOUNT_NAME
            ),
            null,
            null,
            null
        )?.use { c ->
            var fallbackWritable: TargetCalendar? = null
            while (c.moveToNext()) {
                if (c.getInt(1) >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR) {
                    val calendar = TargetCalendar(c.getLong(0), c.getString(3).orEmpty(), c.getString(2).orEmpty())
                    if (calendar.isLocal) return calendar
                    if (fallbackWritable == null) fallbackWritable = calendar
                }
            }
            if (fallbackWritable != null) return fallbackWritable
        }

        val syncUri = asSyncAdapter(
            CalendarContract.Calendars.CONTENT_URI,
            LOCAL_ACCOUNT_NAME,
            CalendarContract.ACCOUNT_TYPE_LOCAL
        )
        val cv = ContentValues().apply {
            put(CalendarContract.Calendars.ACCOUNT_NAME, LOCAL_ACCOUNT_NAME)
            put(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
            put(CalendarContract.Calendars.NAME, LOCAL_ACCOUNT_NAME)
            put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, LOCAL_ACCOUNT_NAME)
            put(CalendarContract.Calendars.CALENDAR_COLOR, 0xFF5EA8FF.toInt())
            put(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.CAL_ACCESS_OWNER)
            put(CalendarContract.Calendars.OWNER_ACCOUNT, LOCAL_ACCOUNT_NAME)
            put(CalendarContract.Calendars.VISIBLE, 1)
            put(CalendarContract.Calendars.SYNC_EVENTS, 1)
            put(CalendarContract.Calendars.CALENDAR_TIME_ZONE, java.util.TimeZone.getDefault().id)
        }
        return runCatching {
            cr.insert(syncUri, cv)?.let {
                TargetCalendar(ContentUris.parseId(it), LOCAL_ACCOUNT_NAME, CalendarContract.ACCOUNT_TYPE_LOCAL)
            }
        }.getOrNull()
    }

    private fun asSyncAdapter(uri: Uri, account: String, accountType: String): Uri =
        uri.buildUpon()
            .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
            .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, account)
            .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE, accountType)
            .build()
}
