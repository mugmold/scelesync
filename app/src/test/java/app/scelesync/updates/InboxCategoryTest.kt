package app.scelesync.updates

import app.scelesync.data.Course
import app.scelesync.data.Deadline
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InboxCategoryTest {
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
