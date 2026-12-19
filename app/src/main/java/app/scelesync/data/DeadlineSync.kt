package app.scelesync.data

internal data class DeadlineSyncResult(
    val assignments: List<Assignment>,
    val calendar: List<CalendarSchedule>,
    val partial: Boolean,
    val assignmentCourses: Set<Long>,
    val quizCourses: Set<Long>,
    val calendarVerified: Boolean,
    val error: SceleException?,
)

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
    return copy(
        courses = courses,
        assignments = assignments.retainEnrolledCourses(courses),
        calendarSchedules = calendarSchedules.filter { it.courseId in enrolled },
        gradeReports = gradeReports.filterKeys { it in enrolled },
        gradeOverview = gradeOverview?.let { it.copy(totals = it.totals.filterKeys { id -> id in enrolled }) },
        courseOutlines = courseOutlines.filterKeys { it in enrolled },
    )
}
