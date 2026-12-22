package app.scelesync

import app.scelesync.data.SyncBreakdown
import java.time.Instant

internal enum class DashboardSyncScope { Dashboard, Deadlines }

internal data class DashboardSyncPlan(
    val refreshDeadlines: Boolean,
    val refreshAnnouncements: Boolean,
    val refreshOtherLists: Boolean,
    val reuseFreshLists: Boolean = false,
) {
    val hasWork get() = refreshDeadlines || refreshAnnouncements || refreshOtherLists
}

internal fun dashboardSyncPlan(
    scope: DashboardSyncScope,
    force: Boolean,
    deadlinesDue: Boolean,
    announcementsDue: Boolean,
    fullSyncDue: Boolean = false,
): DashboardSyncPlan {
    if (scope == DashboardSyncScope.Deadlines) {
        return DashboardSyncPlan(force || deadlinesDue, refreshAnnouncements = false, refreshOtherLists = false)
    }
    if (!force && !fullSyncDue) {
        return DashboardSyncPlan(refreshDeadlines = false, refreshAnnouncements = false, refreshOtherLists = false)
    }
    return DashboardSyncPlan(
        refreshDeadlines = force || deadlinesDue,
        refreshAnnouncements = force || announcementsDue,
        refreshOtherLists = true,
        reuseFreshLists = !force,
    )
}

internal fun DashboardSyncPlan.recordFullSync(
    state: SceleUiState.SignedIn,
    breakdown: SyncBreakdown,
    now: Instant,
): SceleUiState.SignedIn {
    if (!refreshOtherLists) return state

    val complete = breakdown.complete
    return state.copy(
        dashboardSyncedAt = if (complete) now else state.dashboardSyncedAt,
        lastFullSyncFailed = !complete,
        syncBreakdown = breakdown.takeUnless { complete },
    )
}
