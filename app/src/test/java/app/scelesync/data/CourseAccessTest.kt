package app.scelesync.data

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CourseAccessTest {
    private val now = Instant.parse("2026-12-21T08:00:00Z")
    private val taking = Course(1, "Networks", "NET")
    private val teaching = Course(2, "Algorithms", "ALG")

    @Test
    fun aTeachingRoleWinsOverStudentInTheSameCourse() {
        for (role in listOf("editingasdos", "non-editingasdos", "editingteacher", "teacher")) {
            assertTrue(teaching.withRoleEvidence(false, setOf("student", role), now).isTeaching)
        }
        assertTrue(teaching.withRoleEvidence(true, null, now).isTeaching)
        assertFalse(taking.withRoleEvidence(false, setOf("student"), now).isTeaching)
    }

    @Test
    fun missingRoleDataKeepsTheLastKnownTeachingStatus() {
        val earlier = teaching.withRoleEvidence(false, setOf("teacher"), now)
        val unavailable = earlier.withRoleEvidence(null, null, now)
        assertTrue(unavailable.isTeaching)
        assertTrue(unavailable.roleRefreshAt!! < earlier.roleRefreshAt!!)
        assertFalse(earlier.withRoleEvidence(false, setOf("student"), now).isTeaching)
    }

    @Test
    fun personalUpdatesRequireVerifiedStudentAccess() {
        val unavailable = taking.withRoleEvidence(null, null, now)
        val checked = taking.withRoleEvidence(false, setOf("student"), now)
        val failedRecheck = checked.withRoleEvidence(null, null, now.plusSeconds(60))
        val taught = checked.withRoleEvidence(false, setOf("student", "non-editingasdos"), now)

        assertFalse(taking.canTrackPersonalWork)
        assertFalse(unavailable.canTrackPersonalWork)
        assertTrue(checked.canTrackPersonalWork)
        assertTrue(failedRecheck.canTrackPersonalWork)
        assertFalse(taught.canTrackPersonalWork)
    }

    @Test
    fun teachingCoursesRemainInTheRosterWhileStudentDataIsPruned() {
        val taught = teaching.withRoleEvidence(true, null, now)
        val assignments = listOf(taking, teaching).map { course ->
            Assignment(course.id, course.id, "Lab", course, now.plusSeconds(3_600), null, "", emptyList())
        }
        val report = CourseGradeReport(emptyList(), now)
        val snapshot = DashboardSnapshot(
            Account(12, "Student"), listOf(taking, teaching), assignments, now, false,
            gradeOverview = GradeOverview(mapOf(1L to "80", 2L to "90"), now),
            gradeReports = mapOf(1L to report, 2L to report),
        )
        val updated = snapshot.withCourses(listOf(taking, taught))
        assertEquals(listOf(taking, taught), updated.courses)
        assertEquals(listOf(taking.id), updated.assignments.map { it.course.id })
        assertEquals(setOf(taking.id), updated.gradeReports.keys)
        assertEquals(mapOf(taking.id to "80"), updated.gradeOverview?.totals)

        val offline = DashboardSnapshotCodec.decode("test-token", DashboardSnapshotCodec.encode("test-token", updated))
        assertEquals(listOf(taking, taught), offline?.courses)
    }

    @Test
    fun submittedDeadlinesAreHiddenAndBecomeVisibleWhenReopened() {
        val assignment = Assignment(14, 18, "Lab", taking, now.plusSeconds(3600), null, "", emptyList())
        val deadlines = courseDeadlines(listOf(taking), listOf(assignment), emptyList(), emptyMap())
        val target = assignment.submissionTarget
        assertTrue(deadlines.withoutSubmitted(mapOf(target to SubmissionCheck(SubmissionStatus.SUBMITTED, now))).isEmpty())
        assertEquals(deadlines, deadlines.withoutSubmitted(mapOf(target to SubmissionCheck(SubmissionStatus.NOT_SUBMITTED, now))))
        assertEquals(deadlines, deadlines.withoutSubmitted(emptyMap()))
    }
}
