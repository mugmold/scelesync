package app.scelesync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DashboardSyncPlanTest {
    @Test
    fun deadlineRetryRefreshesOnlyDeadlinesAndLeavesDashboardTimestampAlone() {
        val plan = dashboardSyncPlan(DashboardSyncScope.Deadlines, force = true, deadlinesDue = false, announcementsDue = true)

        assertEquals(DashboardSyncPlan(true, false, false, false), plan)
    }

    @Test
    fun scopedAutomaticRefreshDoesNothingWhenOnlyAnnouncementsAreStale() {
        val plan = dashboardSyncPlan(DashboardSyncScope.Deadlines, force = false, deadlinesDue = false, announcementsDue = true)

        assertFalse(plan.hasWork)
    }

    @Test
    fun automaticDashboardRefreshUsesCacheButManualRefreshIncludesOtherLists() {
        val automatic = dashboardSyncPlan(DashboardSyncScope.Dashboard, force = false, deadlinesDue = false, announcementsDue = true)
        val manual = dashboardSyncPlan(DashboardSyncScope.Dashboard, force = true, deadlinesDue = false, announcementsDue = false)

        assertEquals(DashboardSyncPlan(false, true, false, true), automatic)
        assertEquals(DashboardSyncPlan(true, true, true, true), manual)
    }
}
