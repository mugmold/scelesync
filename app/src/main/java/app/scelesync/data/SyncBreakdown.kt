package app.scelesync.data

internal enum class SyncSectionStatus {
    Updated, Partial, Failed, NotChecked;

    companion object {
        fun aggregate(results: List<SyncSectionStatus>): SyncSectionStatus {
            if (results.isEmpty()) return Updated
            if (Partial in results) return Partial
            return fromResults(results.count { it == Updated }, results.count { it == Failed }, results.count { it == NotChecked })
        }

        fun fromResults(successes: Int, failures: Int, skipped: Int = 0): SyncSectionStatus = when {
            successes > 0 && (failures > 0 || skipped > 0) -> Partial
            successes > 0 -> Updated
            failures > 0 -> Failed
            else -> NotChecked
        }
    }
}

internal data class SyncBreakdown(
    val deadlines: SyncSectionStatus = SyncSectionStatus.NotChecked,
    val courses: SyncSectionStatus = SyncSectionStatus.NotChecked,
    val announcements: SyncSectionStatus = SyncSectionStatus.NotChecked,
    val grades: SyncSectionStatus = SyncSectionStatus.NotChecked,
) {
    private val sections get() = listOf(deadlines, courses, announcements, grades)
    val complete get() = sections.all { it == SyncSectionStatus.Updated }
    val anyProgress get() = sections.any { it == SyncSectionStatus.Updated || it == SyncSectionStatus.Partial }
}


internal fun courseSyncStatus(roster: SyncSectionStatus, outlines: List<SyncSectionStatus>): SyncSectionStatus =
    SyncSectionStatus.aggregate(listOf(roster) + outlines)
