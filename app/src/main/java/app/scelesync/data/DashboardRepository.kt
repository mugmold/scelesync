package app.scelesync.data

internal class DashboardRepository(
    private val client: SceleClient,
    private val cache: DashboardCache,
) {
    suspend fun restore(token: String) = cache.read(token)

    suspend fun save(token: String, snapshot: DashboardSnapshot) = cache.write(token, snapshot)

    suspend fun clear() = cache.clear()

    suspend fun refreshCourses(token: String, previous: DashboardSnapshot): DashboardSnapshot {
        val account = previous.account.id
        val roster = client.courses(token, account)
        val courses = client.refreshCourseAccess(token, account, roster, previous.courses)
        return previous.withCourses(courses)
    }

    suspend fun refreshDeadlines(token: String, current: DashboardSnapshot): DeadlineSyncResult = client.syncDeadlines(
        token, current.courses.takingCourses, current.assignments, current.calendarSchedules,
    )

    suspend fun refreshAnnouncements(token: String, current: AnnouncementArchive): AnnouncementArchive {
        val forum = client.siteNewsForum(token) ?: return AnnouncementArchive()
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
