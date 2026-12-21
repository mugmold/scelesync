package app.scelesync.updates

import app.scelesync.data.Deadline
import app.scelesync.data.DashboardSnapshot
import app.scelesync.data.SubmissionCheck
import app.scelesync.data.SubmissionStatus
import app.scelesync.data.courseDeadlines
import app.scelesync.data.submissionTarget
import app.scelesync.data.withSubmissionExtension
import java.time.Duration
import java.time.Instant

internal enum class ReminderWindow(val minutes: Long) {
    DAYS_7(10_080), DAYS_3(4_320),
    HOURS_24(1_440), HOURS_12(720), HOURS_8(480), HOURS_5(300), HOURS_3(180),
    HOURS_2(120), HOUR_1(60), MINUTES_30(30), MINUTES_20(20), MINUTES_10(10), MINUTES_5(5);

    val lead: Duration get() = Duration.ofMinutes(minutes)
}

internal val DefaultReminderWindows = setOf(
    ReminderWindow.DAYS_3, ReminderWindow.HOURS_24, ReminderWindow.HOURS_5,
    ReminderWindow.HOUR_1, ReminderWindow.MINUTES_10,
)

internal val DiscussionReminderWindows = setOf(
    ReminderWindow.DAYS_7, ReminderWindow.DAYS_3, ReminderWindow.HOURS_24,
    ReminderWindow.HOURS_12, ReminderWindow.HOURS_3,
)

internal fun reminderWindowsFor(
    module: String,
    submissionWindows: Set<ReminderWindow>,
    discussionWindows: Set<ReminderWindow> = DiscussionReminderWindows,
): Set<ReminderWindow> = if (module == "forum" || module == "questionnaire") discussionWindows else submissionWindows

internal data class ReminderDelivery(
    val deadlineKey: String,
    val dueAt: Instant,
    val window: ReminderWindow,
    val postedAt: Instant,
)

internal data class ReminderDates(val dueAt: Instant, val opensAt: Instant?)

internal fun DashboardSnapshot.reminderDeadlines(): List<Deadline> =
    courseDeadlines(courses, assignments, calendarSchedules, courseOutlines)
        .map { it.withSubmissionExtension(submissions[it.submissionTarget]) }

internal fun verifiedReminderDates(
    previous: List<Deadline>,
    latest: List<Deadline>,
    enrolled: Set<Long>,
    verified: Set<DeadlineScope>,
): Map<String, ReminderDates?> = buildMap {
    val current = latest.associateBy(Deadline::key)
    for (deadline in previous) {
        if (deadline.key !in current && (deadline.course.id !in enrolled || deadline.scope in verified)) {
            put(deadline.key, null)
        }
    }
    for (deadline in latest) {
        if (deadline.scope in verified) put(deadline.key, ReminderDates(deadline.dueAt, deadline.opensAt))
    }
}

internal fun Map<String, ReminderDates?>.dismissReminder(key: String, shownDue: Instant, now: Instant): Boolean {
    if (shownDue <= now) return true
    if (key !in this) return false
    val current = this[key] ?: return true
    return current.dueAt != shownDue || current.opensAt?.isAfter(now) == true
}

private fun ReminderWindow.isActive(now: Instant, dueAt: Instant): Boolean {
    val start = dueAt.minus(lead)
    val grace = minOf(lead, Duration.ofMinutes(90))
    return now >= start && now < start.plus(grace) && now < dueAt
}

internal fun ReminderDelivery.isActive(now: Instant) = window.isActive(now, dueAt)

internal fun SubmissionCheck.isFreshForReminder(now: Instant, delivery: ReminderDelivery?): Boolean {
    if (delivery != null && checkedAt < delivery.dueAt.minus(delivery.window.lead)) return false
    val cacheAge = when {
        status == SubmissionStatus.UNKNOWN -> Duration.ofHours(1)
        delivery == null -> Duration.ofMinutes(30)
        status == SubmissionStatus.SUBMITTED -> Duration.ofMinutes(5)
        else -> Duration.ZERO
    }
    return checkedAt.plus(cacheAge) > now
}

internal fun Deadline.reminderDelivery(
    now: Instant,
    windows: Set<ReminderWindow>,
    previous: ReminderDelivery?,
): ReminderDelivery? {
    if (now >= dueAt || opensAt?.isAfter(now) == true) return null
    val window = windows.filter { it.isActive(now, dueAt) }.minByOrNull(ReminderWindow::minutes) ?: return null

    if (previous != null) {
        if (previous.dueAt == dueAt && previous.window.minutes <= window.minutes) return null
        val gap = minOf(window.lead.dividedBy(2), Duration.ofHours(2))
        if (now < previous.postedAt.plus(gap)) return null
    }
    return ReminderDelivery(key, dueAt, window, now)
}

internal fun Deadline.nextReminderAt(now: Instant, windows: Set<ReminderWindow>): Instant? =
    windows.mapNotNull { window ->
        val start = dueAt.minus(window.lead)
        maxOf(start, opensAt ?: start).takeIf { it > now && window.isActive(it, dueAt) }
    }
        .minOrNull()
