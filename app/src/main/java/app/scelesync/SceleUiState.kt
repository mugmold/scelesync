package app.scelesync

import app.scelesync.data.Account
import app.scelesync.data.AnnouncementArchive
import app.scelesync.data.Assignment
import app.scelesync.data.CalendarSchedule
import app.scelesync.data.Course
import app.scelesync.data.CourseGradeReport
import app.scelesync.data.CourseOutline
import app.scelesync.data.DashboardSnapshot
import app.scelesync.data.GradeOverview
import app.scelesync.data.SubmissionCheck
import app.scelesync.data.SubmissionTarget
import java.time.Instant
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal sealed interface DetailRefresh {
    data class CourseContents(val courseId: Long) : DetailRefresh
    data class GradeReport(val courseId: Long) : DetailRefresh
}

internal sealed interface SceleUiState {
    data class Restoring(val error: Int? = null) : SceleUiState
    data class SignedOut(val busy: Boolean = false, val error: Int? = null) : SceleUiState
    data class SignedIn(
        val accountName: String,
        val courses: List<Course> = emptyList(),
        val assignments: List<Assignment> = emptyList(),
        val syncedAt: Instant? = null,
        val dashboardSyncedAt: Instant? = null,
        val busy: Boolean = true,
        val backgroundSync: Boolean = false,
        val checkingUpdates: Boolean = false,
        val checkingSubmission: Boolean = false,
        val detailRefresh: DetailRefresh? = null,
        val partial: Boolean = false,
        val error: Int? = null,
        val news: AnnouncementArchive = AnnouncementArchive(),
        val announcementsSyncedAt: Instant? = null,
        val announcementsError: Int? = null,
        val loadingMoreAnnouncements: Boolean = false,
        val loadMoreError: Int? = null,
        val retryHintAt: TimeMark? = null,
        val courseOutlines: Map<Long, CourseOutline> = emptyMap(),
        val courseOutlineErrors: Map<Long, Int> = emptyMap(),
        val calendarSchedules: List<CalendarSchedule> = emptyList(),
        val gradeOverview: GradeOverview? = null,
        val gradeReports: Map<Long, CourseGradeReport> = emptyMap(),
        val gradeErrors: Map<Long?, Int> = emptyMap(),
        val submissions: Map<SubmissionTarget, SubmissionCheck> = emptyMap(),
        val submissionErrors: Set<SubmissionTarget> = emptySet(),
        val accountId: Long? = null,
    ) : SceleUiState {
        val isSyncing get() = hasForegroundSync || checkingUpdates
        val hasForegroundSync get() = busy || backgroundSync || checkingSubmission || loadingMoreAnnouncements
        val announcements get() = news.items
        val announcementsPartial get() = news.partial
    }
}

internal fun SceleUiState.SignedIn.toSnapshot(account: Account) = DashboardSnapshot(
    account = account,
    courses = courses,
    assignments = assignments,
    syncedAt = syncedAt,
    partial = partial,
    news = news.firstPageOnly(),
    announcementsSyncedAt = announcementsSyncedAt,
    dashboardSyncedAt = dashboardSyncedAt,
    courseOutlines = courseOutlines,
    calendarSchedules = calendarSchedules,
    gradeOverview = gradeOverview,
    gradeReports = gradeReports,
    submissions = submissions,
)

internal fun DashboardSnapshot.toSignedIn(checkingUpdates: Boolean) = SceleUiState.SignedIn(
    accountName = account.name,
    accountId = account.id,
    courses = courses,
    assignments = assignments,
    syncedAt = syncedAt,
    dashboardSyncedAt = dashboardSyncedAt,
    busy = false,
    checkingUpdates = checkingUpdates,
    partial = partial,
    news = news,
    announcementsSyncedAt = announcementsSyncedAt,
    courseOutlines = courseOutlines,
    calendarSchedules = calendarSchedules,
    gradeOverview = gradeOverview,
    gradeReports = gradeReports,
    submissions = submissions,
)

internal fun SceleUiState.SignedIn.withCacheWriteError(previous: SceleUiState.SignedIn): SceleUiState.SignedIn {
    val changedWork = syncedAt != previous.syncedAt || courses != previous.courses ||
        assignments != previous.assignments || calendarSchedules != previous.calendarSchedules ||
        submissions != previous.submissions || partial != previous.partial
    val changedNews = announcementsSyncedAt != previous.announcementsSyncedAt ||
        news.firstPageOnly() != previous.news.firstPageOnly()
    val changedOutlines = courseOutlines.changedKeysSince(previous.courseOutlines)
    val changedReports = gradeReports.changedKeysSince(previous.gradeReports)
    val cacheError = R.string.error_cache

    return copy(
        syncedAt = previous.syncedAt,
        dashboardSyncedAt = previous.dashboardSyncedAt,
        announcementsSyncedAt = previous.announcementsSyncedAt,
        error = error ?: cacheError.takeIf { changedWork },
        announcementsError = announcementsError ?: cacheError.takeIf { changedNews },
        courseOutlineErrors = changedOutlines.associateWith { cacheError } + courseOutlineErrors,
        gradeErrors = buildMap {
            changedReports.forEach { put(it, cacheError) }
            if (gradeOverview != previous.gradeOverview) put(null, cacheError)
            putAll(gradeErrors)
        },
        retryHintAt = TimeSource.Monotonic.markNow(),
    )
}

private fun <K, V> Map<K, V>.changedKeysSince(previous: Map<K, V>): List<K> =
    (keys + previous.keys).filter { this[it] != previous[it] }
