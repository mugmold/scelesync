package app.scelesync.widget

import app.scelesync.data.DashboardSnapshot
import app.scelesync.data.SubmissionStatus
import app.scelesync.data.deadlinesWithExtensions
import app.scelesync.data.submissionTarget
import java.time.Instant

internal fun DashboardSnapshot.upcomingWidgetDeadlines(now: Instant) = deadlinesWithExtensions()
    .filter { deadline ->
        val status = submissions[deadline.submissionTarget]
        deadline.dueAt > now && status?.verified == true &&
            (status.status == SubmissionStatus.NOT_SUBMITTED || status.status == SubmissionStatus.IN_PROGRESS)
    }
    .sortedBy { it.dueAt }
    .take(3)

internal fun widgetRowCount(height: Int, fontScale: Float): Int {
    if (height <= 0) return 3
    val usableHeight = height / fontScale.coerceAtLeast(1f)
    return when {
        usableHeight >= 230 -> 3
        usableHeight >= 180 -> 2
        else -> 1
    }
}
