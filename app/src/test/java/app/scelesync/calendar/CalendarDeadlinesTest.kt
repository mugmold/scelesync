package app.scelesync.calendar

import app.scelesync.data.Account
import app.scelesync.data.Assignment
import app.scelesync.data.CalendarSchedule
import app.scelesync.data.Course
import app.scelesync.data.DashboardSnapshot
import app.scelesync.data.SubmissionCheck
import app.scelesync.data.SubmissionStatus
import app.scelesync.data.submissionTarget
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarDeadlinesTest {
    private val now = Instant.parse("2026-12-22T12:00:00Z")
    private val course = Course(1, "Networks", "NET")

    @Test
    fun usesPersonalExtensionsAndKeepsActivitiesWithoutSubmissionStatus() {
        val submitted = assignment(1, 60)
        val extended = assignment(2, -60)
        val unknown = assignment(3, 120)
        val forum = CalendarSchedule(4, course.id, 4, "forum", "Forum", now.plusSeconds(180), null, "", moduleId = 104)
        val snapshot = DashboardSnapshot(
            Account(9, "Student"), listOf(course), listOf(submitted, extended, unknown), now, partial = false,
            calendarSchedules = listOf(forum),
            submissions = mapOf(
                submitted.submissionTarget to SubmissionCheck(SubmissionStatus.SUBMITTED, now),
                extended.submissionTarget to SubmissionCheck(SubmissionStatus.NOT_SUBMITTED, now, extensionDue = now.plusSeconds(300)),
            ),
        )

        val plan = snapshot.calendarDeadlines(now)
        assertEquals(setOf("activity-102", "activity-103", "calendar-104-4"), plan.upcoming.keys)
        assertEquals(now.plusSeconds(300), plan.upcoming.getValue("activity-102").dueAt)
        assertEquals(setOf("activity-101"), plan.remove)
        val includingSubmitted = snapshot.calendarDeadlines(now, hideSubmitted = false)
        assertEquals(plan.upcoming.keys + "activity-101", includingSubmitted.upcoming.keys)
        assertTrue(includingSubmitted.remove.isEmpty())
        assertEquals(submitted.dueAt, includingSubmitted.upcoming.getValue("activity-101").dueAt)
    }

    @Test
    fun preservesPastEventsAndPreservesMissingEventsAfterPartialSync() {
        val plan = CalendarDeadlines(emptyMap(), setOf("submitted"))
        val nowMillis = now.toEpochMilli()

        assertTrue(plan.removeEvent("submitted", nowMillis + 1, nowMillis, partial = true))
        assertFalse(plan.removeEvent("submitted", nowMillis - 1, nowMillis, partial = false))
        assertFalse(plan.removeEvent("missing", nowMillis + 1, nowMillis, partial = true))
        assertTrue(plan.removeEvent("missing", nowMillis + 1, nowMillis, partial = false))
    }

    private fun assignment(id: Long, seconds: Long) =
        Assignment(id, id + 100, "Assignment", course, now.plusSeconds(seconds), null, "", emptyList())
}
