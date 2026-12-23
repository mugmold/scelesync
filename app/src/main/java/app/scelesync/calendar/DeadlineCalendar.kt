package app.scelesync.calendar

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import app.scelesync.SceleApplication
import app.scelesync.data.Deadline
import app.scelesync.ui.sceleText
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class DeadlineCalendar(private val app: SceleApplication) {
    private val resolver = app.contentResolver
    private val preferences = app.getSharedPreferences("deadline-calendar", 0)
    private val lock = Mutex()

    fun hasPermission() = listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        .all { app.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    fun selectedCalendar(account: Long): Long? = preferences.getLong("calendar-$account", -1).takeIf { it >= 0 }

    fun needsCleanup(account: Long): Boolean = preferences.getBoolean("cleanup-$account", false)

    fun needsSync(account: Long): Boolean = selectedCalendar(account) != null || needsCleanup(account)

    suspend fun writableCalendars(): List<WritableCalendar> = withContext(Dispatchers.IO) {
        readWritableCalendars()
    }

    private fun readWritableCalendars(): List<WritableCalendar> =
        resolver.query(
            Calendars.CONTENT_URI,
            arrayOf(
                Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME, Calendars.OWNER_ACCOUNT,
                Calendars.ACCOUNT_TYPE, Calendars.IS_PRIMARY, Calendars.SYNC_EVENTS,
            ),
            "${Calendars.CALENDAR_ACCESS_LEVEL} >= ? AND ${Calendars.VISIBLE} = 1",
            arrayOf(Calendars.CAL_ACCESS_OWNER.toString()),
            Calendars.CALENDAR_DISPLAY_NAME,
        )?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val account = cursor.getString(2).orEmpty()
                    val owner = cursor.getString(3).orEmpty()
                    val provider = cursor.getString(4).orEmpty()
                    val local = provider == CalendarContract.ACCOUNT_TYPE_LOCAL
                    if (canOfferCalendar(account, owner, local, synced = cursor.getInt(6) == 1)) {
                        add(WritableCalendar(cursor.getLong(0), cursor.getString(1).orEmpty(), account, provider,
                            primary = cursor.getInt(5) == 1, local = local))
                    }
                }
            }
        }.orEmpty()

    suspend fun setCalendar(account: Long, calendar: Long?) = withContext(Dispatchers.IO) {
        lock.withLock {
            withContext(NonCancellable) {
                val edit = preferences.edit()
                if (calendar == null) {
                    check(edit.remove("calendar-$account").putBoolean("cleanup-$account", true).commit())
                } else {
                    check(hasPermission())
                    check(readWritableCalendars().any { it.id == calendar })
                    check(edit.putLong("calendar-$account", calendar).commit())
                }
                reconcile(account)
            }
        }
    }

    suspend fun sync(account: Long) = withContext(Dispatchers.IO) {
        lock.withLock { reconcile(account) }
    }

    private suspend fun reconcile(account: Long) {
        if (!hasPermission() || !needsSync(account)) return
        val checkedAt = Instant.now()
        val now = checkedAt.toEpochMilli()
        val calendar = selectedCalendar(account)
        if (calendar != null && app.updates.sessionExpired) return
        val existing = readEvents(account)
        if (calendar == null) {
            existing.filter { it.start > now }.forEach { delete(account, it) }
            check(preferences.edit().remove("cleanup-$account").commit())
            return
        }

        val session = app.sessions.read()?.takeIf { it.accountId == account } ?: return
        val snapshot = app.dashboardCache.read(session) ?: return
        if (snapshot.syncedAt == null) return
        val deadlines = snapshot.calendarDeadlines(checkedAt, app.updates.settings.value.hideSubmittedDeadlines)
        val existingByKey = existing.groupBy(OwnedEvent::key)
        for ((key, deadline) in deadlines.upcoming) {
            val matches = existingByKey[key].orEmpty()
            val event = matches.firstOrNull { it.calendar == calendar }
            val due = deadline.dueAt.toEpochMilli()
            if (event == null) {
                resolver.insert(Events.CONTENT_URI, values(calendar, account, deadline, due))
                    ?: error("Calendar did not save the event")
            } else if (event.start != due) {
                val times = ContentValues().apply {
                    put(Events.DTSTART, due)
                    put(Events.DTEND, due + (event.end - event.start).coerceAtLeast(0))
                }
                check(resolver.update(Events.CONTENT_URI, times, OwnerSelection, ownerArgs(account, event)) == 1)
            }
            matches.filter { it.id != event?.id && it.start > now }.forEach { delete(account, it) }
        }
        existing.filter { deadlines.removeEvent(it.key, it.start, now, snapshot.partial) }
            .forEach { delete(account, it) }
        if (needsCleanup(account)) {
            check(preferences.edit().remove("cleanup-$account").commit())
        }
    }

    private fun readEvents(account: Long): List<OwnedEvent> {
        val prefix = marker(account, "")
        return checkNotNull(resolver.query(
            Events.CONTENT_URI,
            arrayOf(Events._ID, Events.CALENDAR_ID, Events.CUSTOM_APP_URI, Events.DTSTART, Events.DTEND),
            "${Events.CUSTOM_APP_PACKAGE} = ? AND ${Events.CUSTOM_APP_URI} LIKE ? AND ${Events.DELETED} = 0",
            arrayOf(app.packageName, "$prefix%"),
            null,
        )).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val key = Uri.decode(cursor.getString(2).removePrefix(prefix))
                    val start = cursor.getLong(3)
                    add(OwnedEvent(cursor.getLong(0), cursor.getLong(1), key, start, if (cursor.isNull(4)) start else cursor.getLong(4)))
                }
            }
        }
    }

    private fun delete(account: Long, event: OwnedEvent) {
        resolver.delete(
            Events.CONTENT_URI,
            "$OwnerSelection AND ${Events.DTSTART} > ?",
            ownerArgs(account, event) + Instant.now().toEpochMilli().toString(),
        )
    }

    private fun ownerArgs(account: Long, event: OwnedEvent) =
        arrayOf(event.id.toString(), app.packageName, marker(account, event.key))

    private fun marker(account: Long, key: String) = "scelesync://calendar/$account/${Uri.encode(key)}"

    private fun values(calendar: Long, account: Long, deadline: Deadline, due: Long) = ContentValues().apply {
        put(Events.CALENDAR_ID, calendar)
        put(Events.TITLE, deadline.title.sceleText())
        put(Events.DESCRIPTION, listOfNotNull(
            deadline.course.title.sceleText(),
            deadline.assignment?.webUrl ?: deadline.activity?.webUrl ?: deadline.event?.webUrl,
        ).joinToString("\n"))
        put(Events.DTSTART, due)
        put(Events.DTEND, due)
        put(Events.EVENT_TIMEZONE, ZoneId.systemDefault().id)
        put(Events.AVAILABILITY, Events.AVAILABILITY_FREE)
        put(Events.ACCESS_LEVEL, Events.ACCESS_PRIVATE)
        put(Events.CUSTOM_APP_PACKAGE, app.packageName)
        put(Events.CUSTOM_APP_URI, marker(account, deadline.key))
    }

    private data class OwnedEvent(val id: Long, val calendar: Long, val key: String, val start: Long, val end: Long)

    private companion object {
        const val OwnerSelection = "${Events._ID} = ? AND ${Events.CUSTOM_APP_PACKAGE} = ? AND ${Events.CUSTOM_APP_URI} = ?"
    }
}
