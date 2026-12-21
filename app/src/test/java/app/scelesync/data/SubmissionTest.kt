package app.scelesync.data

import java.time.Instant
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubmissionTest {
    private val now = Instant.parse("2026-12-20T08:00:00Z")

    @Test
    fun assignmentDraftAndRemovedSubmissionArePendingButSubmittedIsNot() {
        fun check(value: String) = JSONObject(
            """{"lastattempt":{"submissionsenabled":true,"caneditowner":true$value}}""",
        ).assignmentSubmission(5, now)

        val draft = check(""","submission":{"status":"draft"}""")
        assertEquals(SubmissionStatus.IN_PROGRESS, draft.status)
        assertTrue(draft.canRemind)

        val submitted = check(""","submission":{"status":"submitted"}""")
        assertEquals(SubmissionStatus.SUBMITTED, submitted.status)
        assertFalse(submitted.canRemind)

        val removed = check("")
        assertEquals(SubmissionStatus.NOT_SUBMITTED, removed.status)
        assertTrue(removed.canRemind)
    }

    @Test
    fun groupSubmissionAndPersonalConfirmationUseMoodlesCurrentAttempt() {
        val result = JSONObject(
            """{"lastattempt":{"submissionsenabled":true,"cansubmit":true,
               "teamsubmission":{"status":"submitted"},
               "submissiongroupmemberswhoneedtosubmit":[5],
               "extensionduedate":1797800000}}""",
        )
        assertTrue(result.assignmentSubmission(5, now).canRemind)
        val submitted = result.assignmentSubmission(6, now)
        assertEquals(SubmissionStatus.SUBMITTED, submitted.status)
        assertEquals(Instant.ofEpochSecond(1797800000), submitted.extensionDue)
        assertFalse(submitted.canRemind)

        result.getJSONObject("lastattempt")
            .put("teamsubmission", JSONObject("""{"status":"draft"}"""))
            .put("submission", JSONObject("""{"status":"submitted_for_grading"}"""))
        assertEquals(SubmissionStatus.SUBMITTED, result.assignmentSubmission(6, now).status)
    }

    @Test
    fun aCompletedQuizAttemptWinsOverAnOptionalLaterAttempt() {
        val result = JSONObject("""{"attempts":[{"state":"finished"},{"state":"inprogress"}]}""")
        assertEquals(SubmissionStatus.SUBMITTED, result.quizSubmission(now).status)
        assertFalse(result.quizSubmission(now).canRemind)
        assertTrue(JSONObject("""{"attempts":[{"state":"inprogress"}]}""").quizSubmission(now).canRemind)
        assertFalse(JSONObject("{}").quizSubmission(now).canRemind)
    }

    @Test
    fun feedbackRequiresExplicitStatusAndSubmissionAccess() {
        val result = JSONObject(
            """{"isalreadysubmitted":false,"cancomplete":true,"cansubmit":true,"isopen":true,"isempty":false}""",
        )
        assertTrue(result.feedbackSubmission(now).canRemind)
        result.put("isalreadysubmitted", true)
        assertEquals(SubmissionStatus.SUBMITTED, result.feedbackSubmission(now).status)
        assertFalse(result.feedbackSubmission(now).canRemind)
        result.remove("isalreadysubmitted")
        assertFalse(result.feedbackSubmission(now).canRemind)
    }

    @Test
    fun questionnaireCompletionUsesOnlyTheAutomaticSubmissionRule() {
        fun report(rule: String, status: Int, tracking: Int = 2, override: Long = 0) = JSONObject(
            """{"statuses":[{"modname":"questionnaire","instance":3,"tracking":$tracking,"istrackeduser":true,
                "overrideby":$override,"state":1,"details":[{"rulename":"$rule","rulevalue":{"status":$status}}]}]}""",
        ).questionnaireSubmissions(2, now)
        val target = SubmissionTarget(2, "questionnaire", 3)

        assertEquals(SubmissionStatus.SUBMITTED, report("completionsubmit", 1)[target]?.status)
        assertTrue(report("completionsubmit", 0).getValue(target).canRemind)
        assertTrue(report("completionview", 1).isEmpty())
        assertTrue(report("completionsubmit", 1, tracking = 1).isEmpty())
        assertTrue(report("completionsubmit", 1, override = 42).isEmpty())
    }

    @Test
    fun unavailableStatusDoesNotForgetASubmissionOrDeleteItsExtension() {
        val extension = now.plusSeconds(7_200)
        val submitted = SubmissionCheck(SubmissionStatus.SUBMITTED, now, extensionDue = extension)
        val unavailable = SubmissionCheck(SubmissionStatus.UNKNOWN, now.plusSeconds(60))
        val retained = unavailable.retainVerifiedSubmission(submitted)

        assertEquals(SubmissionStatus.SUBMITTED, retained.status)
        assertEquals(extension, retained.extensionDue)
        assertFalse(retained.canRemind)

        val withdrawn = SubmissionCheck(SubmissionStatus.NOT_SUBMITTED, now.plusSeconds(120), canRemind = true)
        assertEquals(withdrawn, withdrawn.retainVerifiedSubmission(retained))
    }

    @Test
    fun detailCanShowTheCachedStatusAfterARefreshFails() {
        val cached = SubmissionCheck(SubmissionStatus.NOT_SUBMITTED, now.minusSeconds(60), canRemind = true)
        val submitted = SubmissionCheck(SubmissionStatus.SUBMITTED, now.plusSeconds(1))
        val unavailable = SubmissionCheck(SubmissionStatus.UNKNOWN, now.plusSeconds(1)).retainVerifiedSubmission(submitted)

        assertEquals(null, cached.forActivityDetail(now, checkFailed = false))
        assertEquals(cached, cached.forActivityDetail(now, checkFailed = true))
        assertEquals(submitted, submitted.forActivityDetail(now, checkFailed = false))
        assertEquals(unavailable, unavailable.forActivityDetail(now, checkFailed = false))
    }

    @Test
    fun refreshClearsChecksOnlyForActivitiesVerifiedMissing() {
        val assignment = SubmissionTarget(2, "assign", 1)
        val quiz = SubmissionTarget(2, "quiz", 2)
        val feedback = SubmissionTarget(2, "feedback", 3)
        val unscheduledQuestionnaire = SubmissionTarget(2, "questionnaire", 4)
        val checks = listOf(assignment, quiz, feedback, unscheduledQuestionnaire)
            .associateWith { SubmissionCheck(SubmissionStatus.SUBMITTED, now) }
        val previous = CalendarSchedule(10, 2, 3, "feedback", "Feedback", now, null, "")
        val work = DeadlineSyncResult(
            emptyList(), emptyList(), partial = true, assignmentCourses = setOf(2), quizCourses = emptySet(),
            calendarVerified = true, error = null,
        )

        assertEquals(setOf(quiz, unscheduledQuestionnaire), work.retainSubmissionChecks(checks, listOf(previous)).keys)
        assertEquals(
            setOf(quiz, feedback, unscheduledQuestionnaire),
            work.copy(calendarVerified = false).retainSubmissionChecks(checks, listOf(previous)).keys,
        )
    }
}
