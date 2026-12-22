package app.scelesync.data

import java.time.Instant

internal data class DeadlineSyncResult(
    val assignments: List<Assignment>,
    val calendar: List<CalendarSchedule>,
    val partial: Boolean,
    val assignmentCourses: Set<Long>,
    val quizCourses: Set<Long>,
    val calendarVerified: Boolean,
    val error: SceleException?,
)

internal fun DeadlineSyncResult.syncStatus(): SyncSectionStatus = when {
    !partial -> SyncSectionStatus.Updated
    assignmentCourses.isNotEmpty() || quizCourses.isNotEmpty() || calendarVerified -> SyncSectionStatus.Partial
    else -> SyncSectionStatus.Failed
}

internal fun DeadlineSyncResult.retainSubmissionChecks(
    checks: Map<SubmissionTarget, SubmissionCheck>,
    previousCalendar: List<CalendarSchedule>,
): Map<SubmissionTarget, SubmissionCheck> {
    if (checks.isEmpty()) return checks
    val listed = assignments.mapTo(HashSet(), Assignment::submissionTarget)
    calendar.mapNotNullTo(listed, CalendarSchedule::submissionTarget)
    val previouslyScheduled = previousCalendar.mapNotNullTo(HashSet(), CalendarSchedule::submissionTarget)
    return checks.filterKeys { target ->
        val verified = when (target.module) {
            "assign" -> target.courseId in assignmentCourses
            "quiz" -> target.courseId in quizCourses
            else -> calendarVerified && target in previouslyScheduled
        }
        !verified || target in listed
    }
}

internal fun DashboardSnapshot.withDeadlines(work: DeadlineSyncResult, now: Instant = Instant.now()): DashboardSnapshot =
    copy(
        assignments = work.assignments,
        calendarSchedules = work.calendar,
        syncedAt = if (work.partial) syncedAt else now,
        partial = work.partial,
        submissions = work.retainSubmissionChecks(submissions, calendarSchedules),
    )

internal fun DashboardSnapshot.withCourseDeadlines(courseId: Long, work: DeadlineSyncResult): DashboardSnapshot {
    val localChecks = submissions.filterKeys { it.courseId == courseId }
    return copy(
        assignments = assignments.filterNot { it.course.id == courseId } + work.assignments,
        calendarSchedules = calendarSchedules.filterNot { it.courseId == courseId } + work.calendar,
        submissions = (submissions - localChecks.keys) + work.retainSubmissionChecks(
            localChecks, calendarSchedules.filter { it.courseId == courseId },
        ),
    )
}

internal suspend fun SceleClient.syncDeadlines(
    token: String,
    courses: List<Course>,
    previous: List<Assignment>,
    previousCalendar: List<CalendarSchedule>,
    checkActive: () -> Unit = {},
): DeadlineSyncResult {
    var error: SceleException? = null

    suspend fun <T> fetch(loading: suspend () -> T): T? {
        if (error?.failure.stopsFurtherSync()) return null
        checkActive()
        return try {
            loading()
        } catch (failure: SceleException) {
            if (failure.failure == SceleFailure.SESSION_EXPIRED) throw failure
            if (error == null || failure.failure.stopsFurtherSync()) error = failure
            null
        }
    }

    val (oldQuizzes, oldAssignments) = previous.partition { it.kind == TrackedActivityKind.Quiz }
    val assignments = fetch { assignments(token, courses) }
    val quizzes = fetch { quizzes(token, courses) }
    val calendar = fetch { calendarSchedules(token, courses) }

    return DeadlineSyncResult(
        assignments = (assignments?.reconcileWith(oldAssignments) ?: oldAssignments) +
            (quizzes?.reconcileWith(oldQuizzes) ?: oldQuizzes),
        calendar = calendar ?: previousCalendar,
        partial = error != null || assignments?.isPartial == true || quizzes?.isPartial == true,
        assignmentCourses = assignments?.verifiedCourseIds.orEmpty(),
        quizCourses = quizzes?.verifiedCourseIds.orEmpty(),
        calendarVerified = calendar != null,
        error = error,
    )
}

internal fun SceleFailure?.stopsFurtherSync(): Boolean = when (this) {
    SceleFailure.RATE_LIMITED, SceleFailure.SERVICE_BUSY, SceleFailure.ACCOUNT_SERVICE_UNAVAILABLE,
    SceleFailure.TIMEOUT, SceleFailure.CONNECTION, SceleFailure.DNS, SceleFailure.TLS -> true
    else -> false
}

internal fun DashboardSnapshot.withCourses(courses: List<Course>): DashboardSnapshot {
    val enrolled = courses.mapTo(HashSet(), Course::id)
    val taking = courses.takingCourses
    val students = taking.mapTo(HashSet(), Course::id)
    return copy(
        courses = courses,
        assignments = assignments.retainEnrolledCourses(taking),
        calendarSchedules = calendarSchedules.filter { it.courseId in students },
        gradeReports = gradeReports.filterKeys { it in students },
        gradeOverview = gradeOverview?.let { it.copy(totals = it.totals.filterKeys(students::contains)) },
        submissions = submissions.filterKeys { it.courseId in students },
        courseOutlines = courseOutlines.filterKeys { it in enrolled },
    )
}


internal fun List<Course>.hasDifferentStudentRoster(previous: List<Course>): Boolean =
    takingCourses.mapTo(HashSet(), Course::id) != previous.takingCourses.mapTo(HashSet(), Course::id)
