package app.scelesync.ui

import app.scelesync.data.CalendarSchedule
import app.scelesync.data.CourseActivity
import app.scelesync.data.CourseActivityDate
import app.scelesync.data.SubmissionCheck
import app.scelesync.data.SubmissionStatus
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

class ActivityScheduleTest {
    @Test
    fun prefersTheCalendarDateAndPersonalExtensionOverAnOlderCourseDate() {
        val opens = Instant.parse("2026-12-20T09:00:00Z")
        val due = opens.plusSeconds(3600)
        val extension = due.plusSeconds(3600)
        val activity = CourseActivity(
            id = 18, title = "Feedback", type = "feedback", description = "", webUrl = null, restricted = false,
            restriction = "", indent = 0, dates = listOf(CourseActivityDate("Closes", due.minusSeconds(600))),
            files = emptyList(), instanceId = 4,
        )
        val event = CalendarSchedule(9, 12, 4, "feedback", activity.title, due, null, "", opens)
        val submission = SubmissionCheck(SubmissionStatus.SUBMITTED, opens, extensionDue = extension)

        val result = activity.schedule(null, listOf(event), submission, "Opens", "Due")

        assertEquals(listOf(CourseActivityDate("Opens", opens), CourseActivityDate("Due", extension)), result.dates)
        assertEquals(extension, result.dueAt)
    }
}
