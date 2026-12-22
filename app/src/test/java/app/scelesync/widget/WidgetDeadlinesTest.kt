package app.scelesync.widget

import app.scelesync.data.Account
import app.scelesync.data.Assignment
import app.scelesync.data.CalendarSchedule
import app.scelesync.data.Course
import app.scelesync.data.DashboardSnapshot
import app.scelesync.data.deadlinesWithExtensions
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
        val unverified = assignment(8, 950)
        val unchecked = assignment(9, 1_000)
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
    fun includesUpcomingForumsAndOtherDeadlinesWithoutSubmissionChecks() {
        val unverified = assignment(30, 180)
        val events = listOf(
            CalendarSchedule(11, course.id, 1, "forum", "Discussion", now.plusSeconds(60), null, ""),
            CalendarSchedule(12, course.id, 2, "event", "Course event", now.plusSeconds(120), null, ""),
            CalendarSchedule(13, course.id, 3, "forum", "Past discussion", now.minusSeconds(1), null, ""),
        )
        val snapshot = DashboardSnapshot(
            Account(9, "Student"), listOf(course), listOf(unverified), now, partial = false,
            calendarSchedules = events,
        )

        assertEquals(listOf("forum", "event", "assign"), snapshot.upcomingWidgetDeadlines(now).map { it.module })
        assertEquals(
            listOf(unverified.id),
            widgetSubmissionCandidates(snapshot.deadlinesWithExtensions(), emptyMap(), now).map { it.assignment?.id },
        )
    }

    @Test
    fun skipsCheckedEntriesWhenPickingTheClosestCandidates() {
        val work = (1L..9L).map { id -> assignment(id, id * 60) }.reversed()
        val fresh = work.last()
        val checks = mapOf(fresh.submissionTarget to SubmissionCheck(SubmissionStatus.NOT_SUBMITTED, now))
        val snapshot = DashboardSnapshot(Account(9, "Student"), listOf(course), work, now,
            partial = false, submissions = checks)

        assertEquals(
            listOf(2L, 3L, 4L, 5L, 6L, 7L),
            widgetSubmissionCandidates(snapshot.deadlinesWithExtensions(), checks, now).map { it.assignment?.id },
        )
    }

    @Test
    fun checksFurtherOutWhenTheSixClosestDeadlinesWereAlreadySubmitted() {
        val work = (1L..9L).map { id -> assignment(id, id * 60) }
        val submitted = work.take(6).associate { it.submissionTarget to SubmissionCheck(SubmissionStatus.SUBMITTED, now) }
        val snapshot = DashboardSnapshot(Account(9, "Student"), listOf(course), work, now,
            partial = false, submissions = submitted)

        assertEquals(
            listOf(7L, 8L, 9L),
            widgetSubmissionCandidates(snapshot.deadlinesWithExtensions(), submitted, now).map { it.assignment?.id },
        )
    }

    @Test
    fun leavesLaterTasksAloneWhenThreeCloserDeadlinesAreAlreadyConfirmed() {
        val work = (1L..6L).map { id -> assignment(id, id * 60) }
        val checks = work.slice(1..3).associate { it.submissionTarget to SubmissionCheck(SubmissionStatus.NOT_SUBMITTED, now) }
        val snapshot = DashboardSnapshot(Account(9, "Student"), listOf(course), work, now,
            partial = false, submissions = checks)

        assertEquals(
            listOf(1L),
            widgetSubmissionCandidates(snapshot.deadlinesWithExtensions(), checks, now).map { it.assignment?.id },
        )
    }

    @Test
    fun shorterWidgetsAndLargeTextShowFewerRows() {
        assertEquals(3, widgetRowCount(250, 1f))
        assertEquals(2, widgetRowCount(200, 1f))
        assertEquals(1, widgetRowCount(140, 1f))
        assertEquals(1, widgetRowCount(210, 1.5f))
    }

    private fun assignment(id: Long, dueIn: Long, enrolled: Course = course) =
        Assignment(id, id + 100, "Activity $id", enrolled, now.plusSeconds(dueIn), null, "", emptyList())
}
