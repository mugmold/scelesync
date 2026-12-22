package app.scelesync.updates

import app.scelesync.data.DashboardRepository
import app.scelesync.data.DashboardSnapshot
import app.scelesync.data.SceleClient
import app.scelesync.data.SceleException
import app.scelesync.data.SceleFailure
import app.scelesync.data.SyncSectionStatus
import app.scelesync.data.isFresh
import app.scelesync.data.stopsFurtherSync
import java.time.Instant

internal data class BackgroundDashboardLists(
    val snapshot: DashboardSnapshot,
    val announcements: SyncSectionStatus,
    val courses: SyncSectionStatus,
    val gradeOverview: SyncSectionStatus,
    val retry: Boolean,
    val blocked: Boolean,
    val verifiedOutlines: Set<Long>,
)

internal suspend fun refreshBackgroundDashboardLists(
    dashboard: DashboardRepository,
    client: SceleClient,
    token: String,
    before: DashboardSnapshot,
    now: Instant,
    checkActive: () -> Unit,
    refreshGradeOverview: Boolean = false,
): BackgroundDashboardLists {
    var snapshot = before
    var announcements = SyncSectionStatus.Updated
    var grades = SyncSectionStatus.Updated
    var outlineSuccesses = 0
    var outlineFailures = 0
    var retry = false
    var blocked = false
    val verifiedOutlines = mutableSetOf<Long>()

    suspend fun <T> fetch(onDenied: () -> Unit = {}, request: suspend () -> T): T? {
        if (blocked) return null
        checkActive()
        return try {
            request()
        } catch (error: SceleException) {
            if (error.failure == SceleFailure.SESSION_EXPIRED) throw error
            blocked = error.failure.stopsFurtherSync()
            if (error.failure == SceleFailure.ACCESS_DENIED) onDenied() else retry = true
            null
        }
    }

    if (!snapshot.announcementsSyncedAt.isFresh(now) || snapshot.news.firstPagePartial) {
        val news = fetch { dashboard.refreshAnnouncements(token, snapshot.news.firstPageOnly(), checkActive) }
        announcements = when {
            news == null -> SyncSectionStatus.Failed
            news.firstPagePartial -> SyncSectionStatus.Partial
            else -> SyncSectionStatus.Updated
        }
        if (news != null) {
            if (news.firstPagePartial) retry = true
            snapshot = snapshot.copy(
                news = news.firstPageOnly(),
                announcementsSyncedAt = if (news.firstPagePartial) snapshot.announcementsSyncedAt else Instant.now(),
            )
        }
    }

    if (refreshGradeOverview || !snapshot.gradeOverview?.syncedAt.isFresh(now)) {
        val skipped = blocked
        val overview = fetch(onDenied = { snapshot = snapshot.copy(gradeOverview = null) }) {
            dashboard.refreshGradeOverview(token, snapshot.account.id, snapshot.courses)
        }
        grades = when {
            skipped -> SyncSectionStatus.NotChecked
            overview == null -> SyncSectionStatus.Failed
            else -> SyncSectionStatus.Updated
        }
        if (overview != null) snapshot = snapshot.copy(gradeOverview = overview)
    }

    for (course in snapshot.courses) {
        if (blocked) break
        if (snapshot.courseOutlines[course.id]?.syncedAt.isFresh(now)) {
            outlineSuccesses++
            continue
        }
        val outline = fetch(onDenied = {
            verifiedOutlines += course.id
            snapshot = snapshot.copy(courseOutlines = snapshot.courseOutlines - course.id)
        }) {
            client.courseOutline(token, course.id)
        }
        if (outline == null) {
            outlineFailures++
        } else {
            outlineSuccesses++
            verifiedOutlines += course.id
            snapshot = snapshot.copy(courseOutlines = snapshot.courseOutlines + (course.id to outline))
        }
    }
    val courses = if (snapshot.courses.isEmpty()) SyncSectionStatus.Updated else SyncSectionStatus.fromResults(
        outlineSuccesses, outlineFailures, snapshot.courses.size - outlineSuccesses - outlineFailures,
    )
    return BackgroundDashboardLists(snapshot, announcements, courses, grades, retry, blocked, verifiedOutlines)
}
