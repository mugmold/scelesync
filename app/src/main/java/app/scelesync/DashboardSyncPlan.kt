package app.scelesync

internal enum class DashboardSyncScope { Dashboard, Deadlines }

internal data class DashboardSyncPlan(
    val refreshDeadlines: Boolean,
    val refreshAnnouncements: Boolean,
    val refreshOtherLists: Boolean,
    val canMarkDashboardSynced: Boolean,
) {
    val hasWork get() = refreshDeadlines || refreshAnnouncements
}

internal fun dashboardSyncPlan(
    scope: DashboardSyncScope,
    force: Boolean,
    deadlinesDue: Boolean,
    announcementsDue: Boolean,
): DashboardSyncPlan {
    val global = scope == DashboardSyncScope.Dashboard
    return DashboardSyncPlan(
        refreshDeadlines = force || deadlinesDue,
        refreshAnnouncements = global && (force || announcementsDue),
        refreshOtherLists = global && force,
        canMarkDashboardSynced = global,
    )
}
