package app.scelesync.calendar

import app.scelesync.data.DashboardSnapshot
import app.scelesync.data.Deadline
import app.scelesync.data.SubmissionStatus
import app.scelesync.data.deadlinesWithExtensions
import app.scelesync.data.submissionTarget
import java.time.Instant

internal data class CalendarDeadlines(val upcoming: Map<String, Deadline>, val remove: Set<String>)

internal fun DashboardSnapshot.calendarDeadlines(now: Instant, hideSubmitted: Boolean = true): CalendarDeadlines {
    val deadlines = deadlinesWithExtensions()
    val upcoming = mutableMapOf<String, Deadline>()
    val remove = mutableSetOf<String>()
    for (deadline in deadlines) {
        if (deadline.dueAt <= now || hideSubmitted && submissions[deadline.submissionTarget]?.status == SubmissionStatus.SUBMITTED) {
            remove += deadline.key
        } else {
            upcoming[deadline.key] = deadline
        }
    }
    return CalendarDeadlines(upcoming, remove)
}

internal fun CalendarDeadlines.removeEvent(
    key: String,
    eventStartsAt: Long,
    now: Long,
    partial: Boolean,
): Boolean = eventStartsAt > now && (key in remove || !partial && key !in upcoming)
