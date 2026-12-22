package app.scelesync.widget

import app.scelesync.data.DashboardSnapshot
import app.scelesync.data.Deadline
import app.scelesync.data.SubmissionCheck
import app.scelesync.data.SubmissionTarget
import app.scelesync.data.SubmissionStatus
import app.scelesync.data.deadlinesWithExtensions
import app.scelesync.data.submissionTarget
import java.time.Instant

private const val MaxWidgetDeadlines = 3
private const val MaxSubmissionCandidates = 6

internal fun DashboardSnapshot.upcomingWidgetDeadlines(now: Instant) = deadlinesWithExtensions()
    .filter { it.dueAt > now && submissions[it.submissionTarget]?.status != SubmissionStatus.SUBMITTED }
    .sortedBy { it.dueAt }
    .distinctBy(Deadline::widgetIdentity)
    .take(MaxWidgetDeadlines)

private fun Deadline.widgetIdentity(): Any = submissionTarget ?: key

internal fun widgetRowCount(height: Int, fontScale: Float): Int {
    if (height <= 0) return MaxWidgetDeadlines
    val usableHeight = height / fontScale.coerceAtLeast(1f)
    return when {
        usableHeight >= 246 -> MaxWidgetDeadlines
        usableHeight >= 195 -> 2
        else -> 1
    }
}

internal fun widgetSubmissionCandidates(
    deadlines: List<Deadline>,
    checks: Map<SubmissionTarget, SubmissionCheck>,
    now: Instant,
): List<Deadline> {
    val recheckAt = now.minusSeconds(30 * 60)
    val upcoming = deadlines.asSequence()
        .filter { it.dueAt > now }
        .sortedBy(Deadline::dueAt)
        .distinctBy(Deadline::widgetIdentity)
    val candidates = mutableListOf<Deadline>()
    var availableRows = 0
    for (deadline in upcoming) {
        val target = deadline.submissionTarget
        val check = checks[target]
        if (target == null || check?.checkedAt?.isAfter(recheckAt) == true) {
            if (check?.status != SubmissionStatus.SUBMITTED) availableRows++
            if (availableRows == MaxWidgetDeadlines) break
        } else {
            candidates.add(deadline)
            if (candidates.size == MaxSubmissionCandidates) break
        }
    }
    return candidates
}
