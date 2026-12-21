package app.scelesync.ui

import app.scelesync.data.Deadline
import app.scelesync.data.SubmissionCheck
import app.scelesync.data.SubmissionStatus
import app.scelesync.data.SubmissionTarget
import app.scelesync.data.isFresh
import app.scelesync.data.submissionTarget
import java.time.Duration
import java.time.Instant

internal fun deadlineSubmissionChecks(
    visible: List<Deadline>,
    eligible: List<Deadline>,
    statuses: Map<SubmissionTarget, SubmissionCheck>,
    now: Instant,
): List<Deadline> {
    val recheckHiddenAfter = now.minus(Duration.ofMinutes(30))
    val hidden = eligible.asSequence().filter { deadline ->
        val status = statuses[deadline.submissionTarget]
        status?.status == SubmissionStatus.SUBMITTED && status.checkedAt <= recheckHiddenAfter
    }.take(4)

    return (visible.asSequence() + hidden).filter { deadline ->
        val target = deadline.submissionTarget ?: return@filter false
        !statuses[target]?.checkedAt.isFresh(now)
    }.distinctBy(Deadline::submissionTarget).toList()
}
