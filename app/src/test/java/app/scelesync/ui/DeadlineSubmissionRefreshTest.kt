package app.scelesync.ui

import app.scelesync.data.Assignment
import app.scelesync.data.Course
import app.scelesync.data.Deadline
import app.scelesync.data.SubmissionCheck
import app.scelesync.data.SubmissionStatus
import app.scelesync.data.courseDeadlines
import app.scelesync.data.submissionTarget
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

class DeadlineSubmissionRefreshTest {
    private val now = Instant.parse("2026-12-22T07:00:00Z")
    private val course = Course(12, "Course", "COU")

    @Test
    fun visibleDeadlinesUseFiveMinutesAndHiddenSubmissionsGetCheckedAgain() {
        val (visible, fresh, hidden, recentlyHidden) = (1L..4L).map(::deadline)
        val statuses = mapOf(
            requireNotNull(visible.submissionTarget) to SubmissionCheck(SubmissionStatus.NOT_SUBMITTED, now.minusSeconds(300)),
            requireNotNull(fresh.submissionTarget) to SubmissionCheck(SubmissionStatus.NOT_SUBMITTED, now.minusSeconds(299)),
            requireNotNull(hidden.submissionTarget) to SubmissionCheck(SubmissionStatus.SUBMITTED, now.minusSeconds(1800)),
            requireNotNull(recentlyHidden.submissionTarget) to SubmissionCheck(SubmissionStatus.SUBMITTED, now.minusSeconds(1799)),
        )
        val result = deadlineSubmissionChecks(
            listOf(visible, fresh), listOf(visible, fresh, hidden, recentlyHidden), statuses, now,
        )

        assertEquals(listOf(visible, hidden), result)
    }

    private fun deadline(id: Long): Deadline {
        val assignment = Assignment(id, id + 20, "Task $id", course, now.plusSeconds(3600), null, "", emptyList())
        return courseDeadlines(listOf(course), listOf(assignment), emptyList(), emptyMap()).single()
    }
}
