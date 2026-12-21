package app.scelesync.widget

import app.scelesync.data.Account
import app.scelesync.data.Assignment
import app.scelesync.data.Course
import app.scelesync.data.DashboardSnapshot
import app.scelesync.data.SubmissionCheck
import app.scelesync.data.SubmissionStatus
import app.scelesync.data.submissionTarget
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

class WidgetDeadlinesTest {
    private val now = Instant.parse("2026-12-22T12:00:00Z")
    private val course = Course(1, "Networks", "NET")
    private val teaching = Course(2, "Programming", "PROG", isTeaching = true)

    @Test
    fun usesTheThreeClosestUnsubmittedPersonalDeadlinesIncludingExtensions() {
        val past = assignment(1, -600)
        val submitted = assignment(2, 60)
        val teachingWork = assignment(3, 120, teaching)
        val first = assignment(4, 300)
        val extended = assignment(5, -120)
        val third = assignment(6, 700)
        val later = assignment(7, 900)
        val unverified = assignment(8, 90)
        val unchecked = assignment(9, 120)
        val exactlyDue = assignment(10, 0)
        val snapshot = DashboardSnapshot(
            Account(9, "Student"), listOf(course, teaching),
            listOf(later, third, extended, first, teachingWork, submitted, past, unverified, unchecked, exactlyDue),
            now, partial = false,
            submissions = mapOf(
                past.submissionTarget to SubmissionCheck(SubmissionStatus.NOT_SUBMITTED, now),
                submitted.submissionTarget to SubmissionCheck(SubmissionStatus.SUBMITTED, now),
                teachingWork.submissionTarget to SubmissionCheck(SubmissionStatus.NOT_SUBMITTED, now),
                first.submissionTarget to SubmissionCheck(SubmissionStatus.NOT_SUBMITTED, now),
                third.submissionTarget to SubmissionCheck(SubmissionStatus.IN_PROGRESS, now),
                later.submissionTarget to SubmissionCheck(SubmissionStatus.NOT_SUBMITTED, now),
                unverified.submissionTarget to SubmissionCheck(SubmissionStatus.NOT_SUBMITTED, now, verified = false),
                exactlyDue.submissionTarget to SubmissionCheck(SubmissionStatus.NOT_SUBMITTED, now),
                extended.submissionTarget to SubmissionCheck(
                    SubmissionStatus.NOT_SUBMITTED, now, extensionDue = now.plusSeconds(500),
                ),
            ),
        )

        val rows = snapshot.upcomingWidgetDeadlines(now)
        assertEquals(listOf(first.id, extended.id, third.id), rows.map { it.assignment?.id })
        assertEquals(now.plusSeconds(500), rows[1].dueAt)
    }

    @Test
    fun shorterWidgetsAndLargeTextShowFewerRows() {
        assertEquals(3, widgetRowCount(240, 1f))
        assertEquals(2, widgetRowCount(190, 1f))
        assertEquals(1, widgetRowCount(140, 1f))
        assertEquals(1, widgetRowCount(210, 1.5f))
    }

    private fun assignment(id: Long, dueIn: Long, enrolled: Course = course) =
        Assignment(id, id + 100, "Activity $id", enrolled, now.plusSeconds(dueIn), null, "", emptyList())
}
