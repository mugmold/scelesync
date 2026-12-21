package app.scelesync.data

import java.time.Instant
import org.json.JSONObject

internal enum class SubmissionStatus { NOT_SUBMITTED, IN_PROGRESS, SUBMITTED, UNKNOWN }

internal data class SubmissionTarget(val courseId: Long, val module: String, val instanceId: Long)

internal data class SubmissionCheck(
    val status: SubmissionStatus,
    val checkedAt: Instant,
    val canRemind: Boolean = false,
    val extensionDue: Instant? = null,
    val verified: Boolean = status != SubmissionStatus.UNKNOWN,
)

internal fun SubmissionCheck?.forActivityDetail(freshAfter: Instant, checkFailed: Boolean): SubmissionCheck? =
    this?.takeIf { it.checkedAt >= freshAfter || checkFailed }

internal fun SubmissionCheck.retainVerifiedSubmission(previous: SubmissionCheck?): SubmissionCheck {
    if (status != SubmissionStatus.UNKNOWN || previous == null) return this
    return copy(
        status = SubmissionStatus.SUBMITTED.takeIf { previous.status == it } ?: status,
        extensionDue = previous.extensionDue,
    )
}

internal val Assignment.submissionTarget get() = SubmissionTarget(course.id, kind.module, id)

internal fun CourseActivity.submissionTarget(courseId: Long): SubmissionTarget? =
    if (instanceId > 0 && type in SubmissionModules) {
        SubmissionTarget(courseId, type, instanceId)
    } else null

internal val Deadline.submissionTarget: SubmissionTarget?
    get() = assignment?.submissionTarget ?: event?.submissionTarget

internal val CalendarSchedule.submissionTarget: SubmissionTarget?
    get() = if (module in SubmissionModules && instanceId > 0) SubmissionTarget(courseId, module, instanceId) else null

private val SubmissionModules = setOf("assign", "quiz", "feedback", "questionnaire")

internal fun Deadline.withSubmissionExtension(check: SubmissionCheck?): Deadline =
    check?.extensionDue?.takeIf { it > dueAt }?.let { copy(dueAt = it) } ?: this

internal fun List<Deadline>.withoutSubmitted(checks: Map<SubmissionTarget, SubmissionCheck>): List<Deadline> =
    filterNot { checks[it.submissionTarget]?.status == SubmissionStatus.SUBMITTED }

internal fun JSONObject.assignmentSubmission(accountId: Long, now: Instant): SubmissionCheck {
    val attempt = optJSONObject("lastattempt") ?: return SubmissionCheck(SubmissionStatus.UNKNOWN, now)
    if (!attempt.flag("submissionsenabled")) return SubmissionCheck(SubmissionStatus.UNKNOWN, now)

    val team = attempt.optJSONObject("teamsubmission")
    val personal = attempt.optJSONObject("submission")
    val submission = team ?: personal
    val awaiting = attempt.optJSONArray("submissiongroupmemberswhoneedtosubmit")
    val personallyPending = team != null && awaiting != null && (0 until awaiting.length()).any {
        awaiting.optLong(it) == accountId
    }
    val rawStatus = submission?.optString("status")
    val status = when {
        personallyPending && rawStatus.isSubmittedAssignment() -> SubmissionStatus.IN_PROGRESS
        rawStatus.isSubmittedAssignment() || team != null && personal?.optString("status").isSubmittedAssignment() ->
            SubmissionStatus.SUBMITTED
        rawStatus == "draft" -> SubmissionStatus.IN_PROGRESS
        rawStatus == null || rawStatus == "new" || rawStatus == "reopened" -> SubmissionStatus.NOT_SUBMITTED
        else -> SubmissionStatus.UNKNOWN
    }
    val canAct = !attempt.flag("locked") && (attempt.flag("caneditowner") || attempt.flag("cansubmit"))
    val extension = attempt.optLong("extensionduedate").takeIf { it > 0 }?.let(Instant::ofEpochSecond)
    return SubmissionCheck(status, now, canRemind = canAct && status.needsSubmission, extensionDue = extension)
}

internal fun JSONObject.quizSubmission(now: Instant): SubmissionCheck {
    val attempts = optJSONArray("attempts") ?: return SubmissionCheck(SubmissionStatus.UNKNOWN, now)
    val states = buildList {
        for (index in 0 until attempts.length()) {
            val attempt = attempts.optJSONObject(index) ?: return SubmissionCheck(SubmissionStatus.UNKNOWN, now)
            if (!attempt.flag("preview")) add(attempt.optString("state"))
        }
    }
    val status = when {
        states.any { it == "finished" || it == "submitted" } -> SubmissionStatus.SUBMITTED
        states.any { it == "inprogress" || it == "overdue" } -> SubmissionStatus.IN_PROGRESS
        states.all { it == "notstarted" } -> SubmissionStatus.NOT_SUBMITTED
        else -> SubmissionStatus.UNKNOWN
    }
    return SubmissionCheck(status, now, canRemind = status.needsSubmission)
}

internal fun JSONObject.feedbackSubmission(now: Instant): SubmissionCheck {
    val status = when {
        flag("isalreadysubmitted") -> SubmissionStatus.SUBMITTED
        has("isalreadysubmitted") && !isNull("isalreadysubmitted") && flag("cancomplete") && !flag("isempty") ->
            SubmissionStatus.NOT_SUBMITTED
        else -> SubmissionStatus.UNKNOWN
    }
    return SubmissionCheck(status, now, canRemind = status.needsSubmission && flag("cansubmit") && flag("isopen"))
}

internal fun JSONObject.questionnaireSubmissions(courseId: Long, now: Instant): Map<SubmissionTarget, SubmissionCheck> {
    if ((optJSONArray("warnings")?.length() ?: 0) > 0) return emptyMap()
    val rows = optJSONArray("statuses") ?: return emptyMap()
    return buildMap {
        for (index in 0 until rows.length()) {
            val row = rows.optJSONObject(index) ?: continue
            if (row.optString("modname") != "questionnaire" || row.optInt("tracking") != 2 ||
                row.optLong("overrideby") > 0 || !row.flag("istrackeduser")
            ) continue
            val instance = row.optLong("instance").takeIf { it > 0 } ?: continue
            val details = row.optJSONArray("details") ?: continue
            val submission = (0 until details.length()).firstNotNullOfOrNull { rule ->
                details.optJSONObject(rule)?.takeIf { it.optString("rulename") == "completionsubmit" }
                    ?.optJSONObject("rulevalue")?.optInt("status", -1)
            }
            val status = when (submission) {
                0 -> SubmissionStatus.NOT_SUBMITTED
                1 -> SubmissionStatus.SUBMITTED
                else -> continue
            }
            put(SubmissionTarget(courseId, "questionnaire", instance), SubmissionCheck(status, now, status.needsSubmission))
        }
    }
}

private val SubmissionStatus.needsSubmission get() = this == SubmissionStatus.NOT_SUBMITTED || this == SubmissionStatus.IN_PROGRESS

private fun String?.isSubmittedAssignment() = this == "submitted" || this == "submitted_for_grading"

private fun JSONObject.flag(key: String): Boolean = optBoolean(key) || optInt(key) == 1
