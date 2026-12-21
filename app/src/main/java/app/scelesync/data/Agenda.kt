package app.scelesync.data

import java.time.Instant

internal data class AgendaEvent(
    val title: String,
    val courseId: Long,
    val at: Instant,
    val module: String,
    val opens: Boolean,
    val deadlineKey: String? = null,
    val moduleId: Long? = null,
)

internal fun agendaEvents(
    roster: List<Course>,
    deadlines: List<Deadline>,
    assignments: List<Assignment>,
    calendarSchedules: List<CalendarSchedule>,
    outlines: Map<Long, CourseOutline>,
    submissions: Map<SubmissionTarget, SubmissionCheck>,
): List<AgendaEvent> {
    val courses = roster.takingCourses.mapTo(HashSet(), Course::id)
    val activities = outlines.mapValues { (_, outline) -> ScheduledCourseActivities(outline) }
    return buildList {
        for (deadline in deadlines.withoutSubmitted(submissions)) {
            if (deadline.course.id !in courses) continue
            add(AgendaEvent(deadline.title, deadline.course.id, deadline.dueAt, deadline.module, false, deadline.key))
            deadline.opensAt?.let {
                add(AgendaEvent(deadline.title, deadline.course.id, it, deadline.module, true, deadline.key))
            }
        }
        for (assignment in assignments) {
            val opens = assignment.opensAt ?: continue
            val courseId = assignment.course.id
            if (assignment.dueAt != null || courseId !in courses) continue
            if (submissions[assignment.submissionTarget]?.status == SubmissionStatus.SUBMITTED) continue
            val module = assignment.kind.module
            if (activities[courseId]?.isRestricted(module, assignment.id, assignment.moduleId) == true) continue
            add(AgendaEvent(assignment.title, courseId, opens, module, true, moduleId = assignment.moduleId))
        }
        for (schedule in calendarSchedules) {
            val opens = schedule.opensAt ?: continue
            val courseId = schedule.courseId
            if (schedule.dueAt != null || courseId !in courses) continue
            if (submissions[schedule.submissionTarget]?.status == SubmissionStatus.SUBMITTED) continue
            val courseActivities = activities[courseId]
            if (courseActivities?.isRestricted(schedule.module, schedule.instanceId, schedule.moduleId) == true) continue
            val activity = courseActivities?.activity(schedule.module, schedule.instanceId, schedule.moduleId)
            add(AgendaEvent(activity?.title ?: schedule.title, courseId, opens, schedule.module, true, moduleId = activity?.id ?: schedule.moduleId))
        }
    }.distinct().sortedBy(AgendaEvent::at)
}
