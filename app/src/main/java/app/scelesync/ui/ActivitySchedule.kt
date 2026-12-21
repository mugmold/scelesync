package app.scelesync.ui

import app.scelesync.data.Assignment
import app.scelesync.data.CalendarSchedule
import app.scelesync.data.CourseActivity
import app.scelesync.data.CourseActivityDate
import app.scelesync.data.SubmissionCheck
import java.time.Instant
import java.util.Locale

private val OpeningLabels = setOf("opened", "opens", "start", "starts", "started", "start date")
private val DueLabels = setOf("due", "due date", "closes", "closed", "close", "close date", "end", "ends", "end date")

internal val CourseActivityDate.isOpening get() = label.lowercase(Locale.ROOT) in OpeningLabels
private val CourseActivityDate.isDue get() = label.lowercase(Locale.ROOT) in DueLabels

internal data class ActivitySchedule(val dates: List<CourseActivityDate>, val dueAt: Instant?)

internal fun CourseActivity.schedule(
    assignment: Assignment?,
    events: List<CalendarSchedule>,
    submission: SubmissionCheck?,
    opensLabel: String,
    dueLabel: String,
): ActivitySchedule {
    val matching = events.filter { event -> event.module == type &&
        (event.moduleId == id || instanceId > 0 && event.instanceId == instanceId) }
    val opens = assignment?.opensAt ?: matching.mapNotNull(CalendarSchedule::opensAt).minOrNull()
        ?: dates.firstOrNull(CourseActivityDate::isOpening)?.time
    val originalDue = assignment?.dueAt ?: matching.mapNotNull(CalendarSchedule::dueAt).minOrNull()
        ?: dates.firstOrNull(CourseActivityDate::isDue)?.time
    val due = listOfNotNull(originalDue, submission?.extensionDue).maxOrNull()
    val schedule = buildList {
        opens?.let { add(CourseActivityDate(opensLabel, it)) }
        due?.let { add(CourseActivityDate(dueLabel, it)) }
        addAll(dates.filterNot { it.isOpening || it.isDue })
    }
    return ActivitySchedule(schedule.distinct(), due)
}
