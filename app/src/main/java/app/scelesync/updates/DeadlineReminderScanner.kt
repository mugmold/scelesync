package app.scelesync.updates

import app.scelesync.data.Deadline
import app.scelesync.data.SceleClient
import app.scelesync.data.SceleException
import app.scelesync.data.SceleFailure
import app.scelesync.data.SubmissionCheck
import app.scelesync.data.SubmissionStatus
import app.scelesync.data.SubmissionTarget
import app.scelesync.data.isFresh
import app.scelesync.data.retainVerifiedSubmission
import app.scelesync.data.stopsFurtherSync
import app.scelesync.data.submissionTarget
import app.scelesync.data.withSubmissionExtension
import java.time.Duration
import java.time.Instant

internal data class ReminderBatch(
    val deadlines: List<Deadline>,
    val cached: Map<SubmissionTarget, SubmissionCheck>,
    val previous: Map<String, ReminderDelivery>,
    val changedKeys: Set<String>,
)

internal data class ReminderScan(
    val statuses: Map<SubmissionTarget, SubmissionCheck>,
    val retry: Boolean,
    val moreDue: Boolean,
)

internal class DeadlineReminderScanner(
    private val client: SceleClient,
    private val dismissReminder: (String) -> Unit,
    private val clock: () -> Instant = Instant::now,
) {
    suspend fun scan(
        token: String,
        accountId: Long,
        batch: ReminderBatch,
        activeWindows: (String) -> Set<ReminderWindow>?,
        hideSubmitted: () -> Boolean = { true },
        deliver: suspend (SceleUpdate.DeadlineReminder) -> Unit,
    ): ReminderScan {
        val statuses = batch.cached.toMutableMap()
        val desired = batch.deadlines.filter(Deadline::supportsReminder)
            .sortedBy { it.withSubmissionExtension(batch.cached[it.submissionTarget]).dueAt }
        val questionnaires = mutableMapOf<Long, Map<SubmissionTarget, SubmissionCheck>>()
        var requests = 0
        var moreDue = false
        for (original in desired) {
            val windows = activeWindows(original.module) ?: break
            val now = clock()
            val target = original.submissionTarget
            val old = statuses[target]
            val deadline = original.withSubmissionExtension(old)
            val lastDelivery = batch.previous[deadline.key]
            val delivery = deadline.reminderDelivery(now, windows, lastDelivery).takeIf { deadline.key !in batch.changedKeys }
            if (lastDelivery?.dueAt?.let { it != deadline.dueAt || it <= now } == true) dismissReminder(deadline.key)
            if (target == null) {
                if (delivery != null) deliver(deadline.reminderUpdate(delivery, confirmedPending = false))
                continue
            }
            val verifyChange = deadline.key in batch.changedKeys && hideSubmitted()
            val lookForSubmission = verifyChange || (lastDelivery?.dueAt == deadline.dueAt || old?.status == SubmissionStatus.SUBMITTED) &&
                deadline.dueAt > now &&
                deadline.dueAt <= now.plus(Duration.ofHours(24))
            if (delivery == null && !lookForSubmission) continue
            val fresh = if (verifyChange) old?.verified == true && old.checkedAt.isFresh(now)
                else old?.isFreshForReminder(now, delivery) == true
            if (fresh) {
                if (!hideSubmitted() && old?.status == SubmissionStatus.SUBMITTED && delivery != null) {
                    deliver(deadline.reminderUpdate(delivery, confirmedPending = false, submitted = true))
                }
                continue
            }
            val cachedCourse = questionnaires[target.courseId].takeIf { target.module == "questionnaire" }
            if (cachedCourse == null && requests >= SUBMISSION_CHECK_LIMIT) {
                moreDue = moreDue || delivery != null
                continue
            }
            val response = try {
                if (target.module == "questionnaire") {
                    val courseChecks = cachedCourse ?: run {
                        requests++
                        client.questionnaireSubmissions(token, accountId, target.courseId).also {
                            questionnaires[target.courseId] = it
                        }
                    }
                    courseChecks[target] ?: SubmissionCheck(SubmissionStatus.UNKNOWN, clock())
                } else {
                    requests++
                    client.submission(token, accountId, target)
                }
            } catch (error: SceleException) {
                if (error.failure == SceleFailure.SESSION_EXPIRED) throw error
                if (error.failure.stopsFurtherSync()) return ReminderScan(statuses, retry = true, moreDue = false)
                if (target.module == "questionnaire") questionnaires[target.courseId] = emptyMap()
                SubmissionCheck(SubmissionStatus.UNKNOWN, clock())
            }
            val status = response.retainVerifiedSubmission(old)
            statuses[target] = status
            val confirmed = original.withSubmissionExtension(status)
            val submitted = status.status == SubmissionStatus.SUBMITTED
            if ((submitted && hideSubmitted()) || confirmed.dueAt != deadline.dueAt) dismissReminder(deadline.key)
            val neutral = target.module == "questionnaire" && status.status == SubmissionStatus.UNKNOWN
            if ((!status.canRemind && !neutral && !(submitted && !hideSubmitted())) || deadline.key in batch.changedKeys) continue
            if (submitted && hideSubmitted()) continue
            val pending = confirmed.reminderDelivery(clock(), windows, lastDelivery) ?: continue
            deliver(confirmed.reminderUpdate(pending, confirmedPending = status.canRemind && !submitted, submitted = submitted))
        }
        return ReminderScan(statuses, retry = false, moreDue = moreDue)
    }

    private companion object {
        const val SUBMISSION_CHECK_LIMIT = 8
    }
}

internal val Deadline.supportsReminder
    get() = module == "forum" || module == "questionnaire" || submissionTarget != null

private fun Deadline.reminderUpdate(delivery: ReminderDelivery, confirmedPending: Boolean, submitted: Boolean = false) = SceleUpdate.DeadlineReminder(
    delivery, title.notificationText(), course.title.notificationText(), module, confirmedPending, course.id, submitted,
)
