package app.scelesync.data

internal class DashboardRepository(
    private val client: SceleClient,
    private val cache: DashboardCache,
) {
    suspend fun restore(session: StoredSession) = cache.read(session)

    suspend fun save(snapshot: DashboardSnapshot) = cache.write(snapshot)

    suspend fun refreshCourses(token: String, previous: DashboardSnapshot): DashboardSnapshot {
        val account = previous.account.id
        val roster = client.courses(token, account)
        val courses = client.refreshCourseAccess(token, account, roster, previous.courses)
        return previous.withCourses(courses)
    }

    suspend fun refreshDeadlines(token: String, current: DashboardSnapshot): DeadlineSyncResult = client.syncDeadlines(
        token, current.courses.takingCourses, current.assignments, current.calendarSchedules,
    )

    suspend fun refreshCourseDeadlines(token: String, current: DashboardSnapshot, course: Course): DeadlineSyncResult =
        client.syncDeadlines(
            token, listOf(course), current.assignments.filter { it.course.id == course.id },
            current.calendarSchedules.filter { it.courseId == course.id },
        )

    suspend fun refreshAnnouncements(
        token: String, current: AnnouncementArchive, checkActive: () -> Unit = {},
    ): AnnouncementArchive {
        val forum = client.siteNewsForum(token) ?: return AnnouncementArchive()
        checkActive()
        return current.refresh(forum, client.announcementPage(token, forum, 0))
    }

    suspend fun loadMoreAnnouncements(token: String, current: AnnouncementArchive): AnnouncementArchive {
        val forum = current.forum ?: return current
        val page = current.nextPage ?: return current
        return current.append(client.announcementPage(token, forum, page))
    }

    suspend fun refreshGradeOverview(token: String, accountId: Long, courses: List<Course>): GradeOverview {
        val students = courses.takingCourses.mapTo(HashSet(), Course::id)
        return client.gradeOverview(token, accountId, students)
    }

    suspend fun refreshGradeReport(
        token: String,
        accountId: Long,
        courseId: Long,
        readLabelsFrom: CourseGradeReport?,
    ): CourseGradeReport = if (readLabelsFrom == null) {
        client.gradeReport(token, accountId, courseId)
    } else {
        client.loadGradeCategories(token, accountId, courseId, readLabelsFrom)
    }
}
