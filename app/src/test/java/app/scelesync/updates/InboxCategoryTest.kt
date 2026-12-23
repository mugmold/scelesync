package app.scelesync.updates

import app.scelesync.data.Course
import app.scelesync.data.CourseGradeReport
import app.scelesync.data.Deadline
import app.scelesync.data.GradeItem
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InboxCategoryTest {
    @Test
    fun inboxActionsDistinguishAnUnloadedReportFromRestrictedOrRemovedContent() {
        val deadline = Deadline("activity-7", "Quiz", Course(3, "Course", "CO"), "quiz", Instant.EPOCH, null)
        val grade = GradeItem(42, "Quiz", "mod", "quiz", "90", "", "", "")
        val availability = InboxAvailability(
            deadlines = listOf(deadline),
            gradeCourseIds = setOf(3, 4, 5),
            gradeReports = mapOf(3L to CourseGradeReport(listOf(grade), Instant.EPOCH)),
            restrictedGradeCourses = setOf(4),
        )

        assertTrue(availability.canOpen(UpdateDestination(deadline.key, null)))
        assertFalse(availability.canOpen(UpdateDestination("removed", null)))
        assertTrue(availability.canOpen(UpdateDestination(null, 3, gradeItemId = 42)))
        assertFalse(availability.canOpen(UpdateDestination(null, 3, gradeItemId = 43)))
        assertFalse(availability.canOpen(UpdateDestination(null, 4, gradeItemId = 42)))
        assertTrue(availability.canOpen(UpdateDestination(null, 5, gradeItemId = 42)))
        assertFalse(availability.canOpen(UpdateDestination(null, 6, gradeItemId = 42)))
    }

    @Test
    fun combinedUpdateIsReachableThroughBothFiltersAndOpensTheSelectedSubject() {
        val destination = UpdateDestination("activity-7", 3, gradeItemId = 42)
        val grade = InboxGrade(GradeChange.CHANGED, "90", "82")
        val original = InboxEntry("combined", Instant.EPOCH, InboxMessage("Updated", "Quiz", destination, grade))
        val entry = original.toJson().inboxEntry()

        assertTrue(entry.matches(InboxCategory.Deadlines))
        assertTrue(entry.matches(InboxCategory.Grades))
        assertFalse(entry.matches(InboxCategory.Reminders))
        assertEquals(UpdateDestination("activity-7", null, "combined"), entry.destinationFor(InboxCategory.Deadlines))
        assertEquals(destination.copy(inboxEntryId = "combined"), entry.destinationFor(InboxCategory.Grades))
        assertEquals(destination.copy(inboxEntryId = "combined"), entry.destinationFor(null))
        assertEquals(
            listOf(UpdateDestination("activity-7", null, "combined"), destination.copy(inboxEntryId = "combined")),
            entry.openDestinations(InboxCategory.Deadlines) { true },
        )
        assertEquals(listOf(destination.copy(inboxEntryId = "combined")), entry.openDestinations(null) { it.courseId != null })
        assertTrue(entry.openDestinations(null) { false }.isEmpty())
    }

    @Test
    fun gradeMarkersUseTheLatestRetainedUpdateForTheSameCourseAndItem() {
        val now = Instant.parse("2026-12-22T12:00:00Z")
        val destination = UpdateDestination(null, 3, gradeItemId = 42)
        val grade = InboxGrade(GradeChange.CHANGED, "90", "82")
        val latest = InboxEntry("latest", now, InboxMessage("Updated", "Quiz", destination, grade))
        val otherCourse = latest.copy(message = latest.message.copy(destination = destination.copy(courseId = 4)))
        val older = latest.copy(id = "older", postedAt = now.minusSeconds(60))
        val expired = latest.copy(
            id = "expired", postedAt = Instant.EPOCH,
            message = latest.message.copy(destination = destination.copy(gradeItemId = 43)),
        )

        assertEquals(mapOf(42L to latest), listOf(otherCourse, latest, older, expired).recentGradeUpdates(3, now))
    }

    @Test
    fun retainsPublishedScoresWhileVisibilityFollowsTheCurrentSetting() {
        val update = SceleUpdate.GradeChanged(
            3, 42, "Quiz", "90", "Course", GradeChange.CHANGED, previousScore = "82",
        )

        val grade = update.inboxGrade()
        val entry = InboxEntry("1", Instant.EPOCH, InboxMessage("Updated", "Quiz", UpdateDestination(null, 3), grade))
        val restored = entry.toJson().inboxEntry().message.grade

        assertEquals(InboxGrade(GradeChange.CHANGED, "90", "82"), restored)
        assertNull(restored?.visibleScore(false))
        assertEquals("90", restored?.visibleScore(true))
        assertEquals("82", restored?.previousScore)
        assertNull(restored?.visibleScore(false))
        assertEquals(InboxGrade(GradeChange.HIDDEN, null, null), update.copy(kind = GradeChange.HIDDEN).inboxGrade())
    }

    @Test
    fun gradeHistoryPreservesTheExactDestinationAndAllowedComparison() {
        val destination = UpdateDestination(null, 3, gradeItemId = 42)
        val grade = InboxGrade(GradeChange.CHANGED, "90", "82")
        val entry = InboxEntry("1", Instant.EPOCH, InboxMessage("Grade updated", "Quiz", destination, grade))

        assertEquals(entry, entry.toJson().inboxEntry())
        assertEquals(InboxCategory.Grades, entry.category)

        val hidden = entry.toJson().put("gradeKind", GradeChange.HIDDEN.name).inboxEntry()
        assertEquals(InboxGrade(GradeChange.HIDDEN, null, null), hidden.message.grade)
        val legacy = entry.toJson().apply {
            remove("gradeItemId")
            remove("gradeKind")
        }.inboxEntry()
        assertEquals(UpdateDestination(null, 3), legacy.message.destination)
        assertNull(legacy.message.grade)
    }

    @Test
    fun classifiesSavedEntriesWithoutDependingOnTheNotificationTitle() {
        val posted = Instant.parse("2026-12-22T12:00:00Z")
        val deadline = InboxEntry("deadline", posted, InboxMessage("Heading", "Body", UpdateDestination("activity-7", null)))
        val reminder = deadline.copy(
            id = "reminder",
            reminder = ReminderDelivery("activity-7", posted.plusSeconds(600), ReminderWindow.MINUTES_10, posted),
        )
        val grade = deadline.copy(id = "grade", message = deadline.message.copy(destination = UpdateDestination(null, 3)))

        assertEquals(
            listOf(InboxCategory.Deadlines, InboxCategory.Reminders, InboxCategory.Grades),
            listOf(deadline, reminder, grade).map { it.toJson().inboxEntry().category },
        )
    }

    @Test
    fun quietSummaryCountsOnlyUnreadUnexpiredUnmutedEntries() {
        val now = Instant.parse("2026-12-22T12:00:00Z")
        val entry = InboxEntry("1", now.minusSeconds(900),
            InboxMessage("Heading", "Body", UpdateDestination("activity-7", null)),
            quietUpdate = QuietInboxUpdate("generation", 12),
        )
        val pending = entry.toJson().inboxEntry()
        val reminder = ReminderDelivery("activity-7", now, ReminderWindow.MINUTES_10, entry.postedAt)

        fun InboxEntry.eligible(muted: Set<Long> = emptySet()) =
            needsQuietSummary(now, muted, remindersEnabled = true, deadlines = null) { emptySet() }

        assertEquals(entry, pending)
        assertTrue(pending.eligible())
        assertFalse(pending.copy(unread = false).eligible())
        assertFalse(pending.eligible(setOf(12)))
        assertFalse(pending.copy(reminder = reminder).eligible())
        assertTrue(pending.copy(reminder = reminder.copy(dueAt = now.plusSeconds(60))).eligible())
    }

    @Test
    fun summaryOmitsRemindersThatAreNoLongerRelevant() {
        val now = Instant.parse("2026-12-22T12:00:00Z")
        val deadline = Deadline("activity-7", "Quiz", Course(12, "Course", "CO"), "quiz", now.plusSeconds(60), null)
        val window = ReminderWindow.MINUTES_10
        val entry = InboxEntry(
            "1", now.minusSeconds(60), InboxMessage("Reminder", "Body", UpdateDestination(deadline.key, null)),
            reminder = ReminderDelivery(deadline.key, deadline.dueAt, window, now.minusSeconds(60)),
            quietUpdate = QuietInboxUpdate("generation", deadline.course.id),
        )
        val cached = mapOf(deadline.key to deadline)

        assertTrue(entry.needsQuietSummary(now, emptySet(), true, cached) { setOf(window) })
        assertFalse(entry.needsQuietSummary(now, emptySet(), false, cached) { setOf(window) })
        assertFalse(entry.needsQuietSummary(now, emptySet(), true, emptyMap()) { setOf(window) })
        assertFalse(entry.needsQuietSummary(now, emptySet(), true, cached) { emptySet() })
        val rescheduled = mapOf(deadline.key to deadline.copy(dueAt = now.plusSeconds(600)))
        assertFalse(entry.needsQuietSummary(now, emptySet(), true, rescheduled) { setOf(window) })
    }
}
