package app.scelesync

import app.scelesync.data.Course
import app.scelesync.data.CourseOutline
import app.scelesync.data.GradeOverview
import app.scelesync.data.SyncBreakdown
import app.scelesync.data.SyncSectionStatus
import app.scelesync.data.courseSyncStatus
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DashboardSyncPlanTest {
    @Test
    fun deadlineRetryRefreshesOnlyDeadlinesAndLeavesDashboardTimestampAlone() {
        val plan = dashboardSyncPlan(DashboardSyncScope.Deadlines, force = true, deadlinesDue = false, announcementsDue = true)

        assertEquals(DashboardSyncPlan(true, false, false), plan)
    }

    @Test
    fun scopedAutomaticRefreshDoesNothingWhenOnlyAnnouncementsAreStale() {
        val plan = dashboardSyncPlan(DashboardSyncScope.Deadlines, force = false, deadlinesDue = false, announcementsDue = true)

        assertFalse(plan.hasWork)
    }

    @Test
    fun automaticDashboardWaitsForTheFullSyncIntervalButManualRefreshAlwaysIncludesOtherLists() {
        val automatic = dashboardSyncPlan(DashboardSyncScope.Dashboard, force = false, deadlinesDue = false, announcementsDue = true)
        val manual = dashboardSyncPlan(DashboardSyncScope.Dashboard, force = true, deadlinesDue = false, announcementsDue = false)

        assertFalse(automatic.hasWork)
        assertEquals(DashboardSyncPlan(true, true, true), manual)
    }

    @Test
    fun newerDeadlineSyncCanCoexistWithAnOlderSuccessfulFullSync() {
        val previousFull = Instant.parse("2026-12-22T04:00:00Z")
        val deadlineTime = previousFull.plusSeconds(5 * 3600)
        val state = SceleUiState.SignedIn(accountName = "Student", syncedAt = deadlineTime, dashboardSyncedAt = previousFull)
        val plan = dashboardSyncPlan(DashboardSyncScope.Deadlines, force = false, deadlinesDue = true, announcementsDue = false)

        assertEquals(state, plan.recordFullSync(state, SyncBreakdown(), now = deadlineTime))
    }

    @Test
    fun failedFullSyncStaysVisibleAfterDeadlineSyncAndClearsAfterFullSuccess() {
        val now = Instant.parse("2026-12-22T09:00:00Z")
        val previousFull = now.minusSeconds(3600)
        val state = SceleUiState.SignedIn(
            accountName = "Student", syncedAt = now, dashboardSyncedAt = previousFull, announcementsSyncedAt = now,
            gradeOverview = GradeOverview(emptyMap(), now), courses = listOf(Course(12, "Course", "CO")),
            courseOutlines = mapOf(12L to CourseOutline(emptyList(), now)), courseOutlineErrors = mapOf(12L to R.string.error_cache),
        )
        val full = dashboardSyncPlan(DashboardSyncScope.Dashboard, force = true, deadlinesDue = false, announcementsDue = false)
        val deadlines = dashboardSyncPlan(DashboardSyncScope.Deadlines, force = true, deadlinesDue = false, announcementsDue = false)

        val mixed = SyncBreakdown(
            deadlines = SyncSectionStatus.Updated, courses = SyncSectionStatus.Failed,
            announcements = SyncSectionStatus.Updated, grades = SyncSectionStatus.NotChecked,
        )
        val failed = full.recordFullSync(state, mixed, now)
        assertTrue(failed.lastFullSyncFailed)
        assertEquals(mixed, failed.syncBreakdown)
        assertEquals(previousFull, failed.dashboardSyncedAt)

        val later = now.plusSeconds(3600)
        val deadlineOnly = deadlines.recordFullSync(failed.copy(syncedAt = later, courseOutlineErrors = emptyMap()), SyncBreakdown(), later)
        assertTrue(deadlineOnly.lastFullSyncFailed)
        assertEquals(previousFull, deadlineOnly.dashboardSyncedAt)

        val recovered = full.recordFullSync(deadlineOnly, SyncBreakdown(
            deadlines = SyncSectionStatus.Updated, courses = SyncSectionStatus.Updated,
            announcements = SyncSectionStatus.Updated, grades = SyncSectionStatus.Updated,
        ), later)
        assertFalse(recovered.lastFullSyncFailed)
        assertEquals(null, recovered.syncBreakdown)
        assertEquals(later, recovered.dashboardSyncedAt)
    }

    @Test
    fun automaticOpenRunsAFullSyncWhenItIsDueAndReusesFreshLists() {
        val plan = dashboardSyncPlan(
            DashboardSyncScope.Dashboard, force = false, deadlinesDue = false, announcementsDue = false, fullSyncDue = true,
        )
        assertEquals(DashboardSyncPlan(false, false, true, reuseFreshLists = true), plan)
        assertTrue(plan.hasWork)
    }

    @Test
    fun courseStatusIncludesTheRosterEvenWhenThereAreNoOutlinesToRequest() {
        assertEquals(SyncSectionStatus.Failed, courseSyncStatus(SyncSectionStatus.Failed, emptyList()))
        assertEquals(SyncSectionStatus.Updated, courseSyncStatus(SyncSectionStatus.Updated, emptyList()))
        assertEquals(SyncSectionStatus.Partial, courseSyncStatus(SyncSectionStatus.Updated, listOf(SyncSectionStatus.NotChecked)))
        assertEquals(SyncSectionStatus.Failed, courseSyncStatus(SyncSectionStatus.Failed, listOf(SyncSectionStatus.NotChecked)))
    }
}
