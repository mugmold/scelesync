package app.scelesync.data

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

class AgendaTest {
    @Test
    fun openingOnlyEventsRespectCourseAccessAndSubmissionStatus() {
        val course = Course(12, "Course", "COU")
        val teaching = Course(13, "Teaching", "TEA", isTeaching = true)
        val opens = Instant.parse("2026-12-22T07:00:00Z")
        val assignment = Assignment(8, 18, "Practice", course, null, null, "", emptyList(), opensAt = opens)
        val accessible = CalendarSchedule(1, course.id, 3, "forum", "Discussion", null, null, "", opens)
        val restricted = CalendarSchedule(2, course.id, 4, "feedback", "Restricted", null, null, "", opens)
        val submitted = CalendarSchedule(3, course.id, 5, "questionnaire", "Submitted", null, null, "", opens)
        val outline = CourseOutline(
            emptyList(), opens,
            setOf(RestrictedCourseModule(18, "assign", 8), RestrictedCourseModule(17, "feedback", 4)),
        )

        val events = agendaEvents(
            listOf(course, teaching), emptyList(), listOf(assignment),
            listOf(accessible, restricted, submitted, accessible.copy(id = 4, courseId = teaching.id)),
            mapOf(course.id to outline),
            mapOf(requireNotNull(submitted.submissionTarget) to SubmissionCheck(SubmissionStatus.SUBMITTED, opens)),
        )

        assertEquals(listOf(AgendaEvent("Discussion", course.id, opens, "forum", opens = true)), events)
    }

    @Test
    fun showingSubmittedWorkKeepsItsStatusOnBothDueAndOpeningEvents() {
        val course = Course(12, "Course", "COU")
        val opens = Instant.parse("2026-12-22T07:00:00Z")
        val assignment = Assignment(8, 18, "Practice", course, opens.plusSeconds(3600), null, "", emptyList(), opensAt = opens)
        val deadlines = courseDeadlines(listOf(course), listOf(assignment), emptyList(), emptyMap())
        val checks = mapOf(assignment.submissionTarget to SubmissionCheck(SubmissionStatus.SUBMITTED, opens))

        assertEquals(emptyList<AgendaEvent>(), agendaEvents(listOf(course), deadlines, listOf(assignment), emptyList(), emptyMap(), checks))
        val shown = agendaEvents(listOf(course), deadlines, listOf(assignment), emptyList(), emptyMap(), checks, hideSubmitted = false)
        assertEquals(listOf(true, true), shown.map(AgendaEvent::submitted))
        assertEquals(listOf(true, false), shown.map(AgendaEvent::opens))
    }
}
