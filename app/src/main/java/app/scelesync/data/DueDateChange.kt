package app.scelesync.data

import java.time.Duration
import java.time.Instant

internal data class DueDateChange(val previous: Instant, val current: Instant, val seenAt: Instant) {
    fun appliesTo(dueAt: Instant, now: Instant): Boolean =
        current == dueAt && seenAt > now.minus(DueDateChangeRetention)
}

private val DueDateChangeRetention = Duration.ofDays(30)

internal fun DashboardSnapshot.withDueDateChangesFrom(
    before: DashboardSnapshot,
    now: Instant = Instant.now(),
): DashboardSnapshot {
    if (assignments == before.assignments && calendarSchedules == before.calendarSchedules &&
        !extensionsChanged(before) && courses == before.courses && courseOutlines == before.courseOutlines
    ) return this

    val oldDeadlines = before.deadlinesWithExtensions().associateBy(Deadline::scheduleIdentity)
    val changes = buildMap {
        for (deadline in deadlinesWithExtensions()) {
            val previous = oldDeadlines[deadline.scheduleIdentity]?.takeIf { it.course.id == deadline.course.id }
            if (previous != null && previous.dueAt != deadline.dueAt) {
                put(deadline.key, DueDateChange(previous.dueAt, deadline.dueAt, now))
            } else if (previous != null) {
                dueDateChanges[previous.key]?.takeIf { it.appliesTo(deadline.dueAt, now) }?.let { put(deadline.key, it) }
            }
        }
    }
    return copy(dueDateChanges = changes)
}

private data class CalendarDeadlineIdentity(val courseId: Long, val module: String, val instanceId: Long, val eventId: Long)

private val Deadline.scheduleIdentity: Any
    get() = event?.let { CalendarDeadlineIdentity(it.courseId, it.module, it.instanceId, it.id) } ?: key

private fun DashboardSnapshot.extensionsChanged(before: DashboardSnapshot): Boolean =
    submissions !== before.submissions && (
        submissions.any { (target, check) -> check.extensionDue != null && check.extensionDue != before.submissions[target]?.extensionDue } ||
            before.submissions.any { (target, check) -> check.extensionDue != null && submissions[target]?.extensionDue == null }
        )
