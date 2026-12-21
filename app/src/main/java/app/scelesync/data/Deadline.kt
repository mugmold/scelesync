package app.scelesync.data

import java.time.Instant
import org.json.JSONObject

internal data class CalendarSchedule(
    val id: Long,
    val courseId: Long,
    val instanceId: Long,
    val module: String,
    val title: String,
    val dueAt: Instant?,
    val updatedAt: Instant?,
    val description: String,
    val opensAt: Instant? = null,
    val moduleId: Long? = null,
) {
    val webUrl: String get() = moduleId?.let { "$SCELE_URL/mod/$module/view.php?id=$it" }
        ?: "$SCELE_URL/calendar/view.php?view=day&time=${(dueAt ?: requireNotNull(opensAt)).epochSecond}"
}

internal data class Deadline(
    val key: String,
    val title: String,
    val course: Course,
    val module: String,
    val dueAt: Instant,
    val updatedAt: Instant?,
    val assignment: Assignment? = null,
    val activity: CourseActivity? = null,
    val event: CalendarSchedule? = null,
) {
    val opensAt: Instant? get() = assignment?.opensAt ?: event?.opensAt
}

internal class ScheduledCourseActivities(outline: CourseOutline) {
    private val activities = outline.sections.flatMap(CourseSection::activities)
    private val byModule = activities.associateBy(CourseActivity::id)
    private val byInstance = activities.filter { it.instanceId > 0 }.associateBy { it.type to it.instanceId }
    private val restricted = outline.restrictedModules + outline.sections.flatMap { section ->
        section.activities.filter { section.restricted || it.restricted }
            .map { RestrictedCourseModule(it.id, it.type, it.instanceId) }
    }
    private val restrictedIds = restricted.mapTo(HashSet(), RestrictedCourseModule::id)
    private val restrictedInstances = restricted.filter { it.instanceId > 0 }.mapTo(HashSet()) { it.type to it.instanceId }

    fun activity(module: String, instanceId: Long, moduleId: Long?) = byModule[moduleId] ?: byInstance[module to instanceId]

    fun isRestricted(module: String, instanceId: Long, moduleId: Long?) =
        moduleId in restrictedIds || (module to instanceId) in restrictedInstances
}

internal fun courseDeadlines(
    courses: List<Course>,
    assignments: List<Assignment>,
    events: List<CalendarSchedule>,
    outlines: Map<Long, CourseOutline>,
): List<Deadline> {
    val byCourse = courses.takingCourses.associateBy(Course::id)
    val activities = outlines.mapValues { (_, outline) -> ScheduledCourseActivities(outline) }
    val work = assignments.mapNotNull { assignment ->
        val course = byCourse[assignment.course.id] ?: return@mapNotNull null
        if (activities[course.id]?.isRestricted(assignment.kind.module, assignment.id, assignment.moduleId) == true) return@mapNotNull null
        val dueAt = assignment.dueAt ?: return@mapNotNull null
        Deadline(
            "activity-${assignment.moduleId}", assignment.title, course, assignment.kind.module,
            dueAt, assignment.updatedAt, assignment = assignment,
        )
    }
    val calendar = events.mapNotNull { event ->
        val course = byCourse[event.courseId] ?: return@mapNotNull null
        val dueAt = event.dueAt ?: return@mapNotNull null
        val courseActivities = activities[course.id]
        if (courseActivities?.isRestricted(event.module, event.instanceId, event.moduleId) == true) return@mapNotNull null
        val activity = courseActivities?.activity(event.module, event.instanceId, event.moduleId)
        Deadline(
            "calendar-${event.moduleId ?: 0}-${event.id}", activity?.title ?: event.title, course, event.module,
            dueAt, event.updatedAt, activity = activity, event = event,
        )
    }
    return work + calendar
}

internal fun DashboardSnapshot.deadlinesWithExtensions(): List<Deadline> =
    courseDeadlines(courses, assignments, calendarSchedules, courseOutlines)
        .map { it.withSubmissionExtension(submissions[it.submissionTarget]) }

internal fun CalendarSchedule.toJson(): JSONObject = JSONObject()
    .put("id", id).put("course", courseId).put("instance", instanceId).put("module", module)
    .put("title", title).put("due", dueAt?.epochSecond).put("updated", updatedAt?.epochSecond)
    .put("description", description).put("opens", opensAt?.epochSecond).put("moduleId", moduleId)

internal fun JSONObject.toCalendarSchedule(): CalendarSchedule = CalendarSchedule(
    getLong("id"), getLong("course"), getLong("instance"), getString("module"), getString("title"),
    optLong("due").takeIf { it > 0 }?.let(Instant::ofEpochSecond), optLong("updated").takeIf { it > 0 }?.let(Instant::ofEpochSecond),
    getString("description"), optLong("opens").takeIf { it > 0 }?.let(Instant::ofEpochSecond),
    optLong("moduleId").takeIf { it > 0 },
)

internal fun Instant?.futureOpening(now: Instant): Instant? = this?.takeIf { it > now }
