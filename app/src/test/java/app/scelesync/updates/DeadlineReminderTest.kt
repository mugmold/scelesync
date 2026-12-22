package app.scelesync.updates

import app.scelesync.data.Course
import app.scelesync.data.CalendarSchedule
import app.scelesync.data.Deadline
import app.scelesync.data.SubmissionCheck
import app.scelesync.data.SubmissionStatus
import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeadlineReminderTest {
    @Test
    fun appliesTheConfiguredDiscussionWindowsWithoutChangingAssignmentWindows() {
        val standard = setOf(ReminderWindow.MINUTES_10)
        val discussion = setOf(ReminderWindow.DAYS_3)

        assertEquals(discussion, reminderWindowsFor("forum", standard, discussion))
        assertEquals(discussion, reminderWindowsFor("questionnaire", standard, discussion))
        assertEquals(standard, reminderWindowsFor("assign", standard, discussion))
        assertTrue(reminderWindowsFor("forum", standard, emptySet()).isEmpty())
    }

    private val due = Instant.parse("2026-12-24T08:00:00Z")
    private val deadline = Deadline("activity-3", "Lab", Course(12, "Networks", "NET"), "assign", due, null)

    @Test
    fun aDelayedWorkerUsesOnlyTheMostRecentEligibleWindow() {
        val windows = setOf(ReminderWindow.HOUR_1, ReminderWindow.MINUTES_30, ReminderWindow.MINUTES_20)
        val now = due.minus(Duration.ofMinutes(19))
        val delivery = deadline.reminderDelivery(now, windows, null)

        assertEquals(ReminderWindow.MINUTES_20, delivery?.window)
        assertNull(deadline.reminderDelivery(now.plusSeconds(10), windows, delivery))
        assertNull(deadline.reminderDelivery(due, windows, null))
    }

    @Test
    fun defaultChecksScheduleTheNextSelectedReminder() {
        val now = due.minus(Duration.ofHours(2))
        assertEquals(due.minus(Duration.ofHours(1)), deadline.nextReminderAt(now, DefaultReminderWindows))
        assertEquals(due.minus(Duration.ofMinutes(10)), deadline.nextReminderAt(due.minusSeconds(3_599), DefaultReminderWindows))
    }

    @Test
    fun forumsAndQuestionnairesKeepTheirSeparateEarlierReminderWindows() {
        val windows = setOf(ReminderWindow.MINUTES_10)
        for (module in listOf("forum", "questionnaire")) {
            val activity = deadline.copy(module = module)
            val schedule = reminderWindowsFor(module, windows)
            assertEquals(
                ReminderWindow.HOURS_12,
                activity.reminderDelivery(due.minus(Duration.ofHours(12)), schedule, null)?.window,
            )
            assertNull(activity.reminderDelivery(due.minusSeconds(600), schedule, null))
        }
    }

    @Test
    fun reminderForChangedDueDateStillRespectsMinimumGap() {
        val windows = setOf(ReminderWindow.MINUTES_30)
        val first = requireNotNull(deadline.reminderDelivery(due.minusSeconds(1_800), windows, null))
        val moved = deadline.copy(dueAt = due.plusSeconds(60))
        assertNull(moved.reminderDelivery(due.minusSeconds(1_740), windows, first))
    }

    @Test
    fun aFailedCheckFromAnEarlierWindowDoesNotSuppressTheFinalCheck() {
        val window = setOf(ReminderWindow.MINUTES_5)
        val now = due.minus(Duration.ofMinutes(4))
        val delivery = requireNotNull(deadline.reminderDelivery(now, window, null))
        val previousWindow = SubmissionCheck(SubmissionStatus.UNKNOWN, due.minus(Duration.ofMinutes(6)))
        val currentWindow = previousWindow.copy(checkedAt = due.minus(Duration.ofMinutes(5)))

        assertFalse(previousWindow.isFreshForReminder(now, delivery))
        assertTrue(currentWindow.isFreshForReminder(now, delivery))
        assertTrue(previousWindow.isFreshForReminder(now, null))
    }

    @Test
    fun nextReminderSkipsWindowsThatExpireBeforeTheActivityOpens() {
        val opening = due.minus(Duration.ofMinutes(15))
        val item = deadline.copy(
            event = CalendarSchedule(3, deadline.course.id, 2, "assign", deadline.title, due, null, "", opening),
        )
        val windows = setOf(ReminderWindow.HOURS_24, ReminderWindow.MINUTES_10)

        assertEquals(due.minus(Duration.ofMinutes(10)), item.nextReminderAt(due.minus(Duration.ofHours(25)), windows))
    }

    @Test
    fun inboxDropsEntriesAtThirtyDays() {
        val message = InboxMessage("Deadline reminder", "Lab", UpdateDestination(deadline.key, null))
        val now = due
        val old = InboxEntry("old", now.minus(Duration.ofDays(30)), message)
        val retained = InboxEntry("new", old.postedAt.plusSeconds(1), message)

        assertEquals(listOf(retained), listOf(old, retained).withinInboxRetention(now))
    }

    @Test
    fun readStateIsPersistedAndLegacyEntriesStartAsRead() {
        val message = InboxMessage("Deadline reminder", "Lab", UpdateDestination(deadline.key, null))
        val new = InboxEntry("new", due, message)
        val other = InboxEntry("other", due, message)
        val updated = listOf(new, other).readEntries(setOf("new"))

        assertFalse(updated.first().toJson().inboxEntry().unread)
        assertTrue(updated.last().toJson().inboxEntry().unread)
        val legacy = new.toJson().apply { remove("unread") }
        assertFalse(legacy.inboxEntry().unread)
    }

    @Test
    fun openingTheInboxMarksEveryEntryReadAndPreservesHistory() {
        val message = InboxMessage("Deadline reminder", "Lab", UpdateDestination(deadline.key, null))
        val older = InboxEntry("old", due.minusSeconds(1), message, unread = false)
        val newer = InboxEntry("new", due, message)

        val updated = listOf(newer, older).readEntries(setOf("new"))

        assertEquals(listOf(newer.copy(unread = false), older), updated)
        assertTrue(updated.none(InboxEntry::unread))
    }

    @Test
    fun savingTheReadStateDoesNotConsumeAnUpdateThatArrivedAfterTheInboxClosed() {
        val message = InboxMessage("Deadline reminder", "Lab", UpdateDestination(deadline.key, null))
        val seen = InboxEntry("seen", due, message)
        val arrivedAfterClosing = InboxEntry("later", due.plusSeconds(1), message)
        val current = listOf(arrivedAfterClosing, seen)

        val saved = current.readEntries(setOf(seen.id))

        assertEquals(listOf(arrivedAfterClosing, seen.copy(unread = false)), saved)
        assertTrue(saved.first().toJson().inboxEntry().unread)
        assertFalse(saved.last().toJson().inboxEntry().unread)
    }

    @Test
    fun verifiedDeadlineMovesAndRemovalsDismissOnlyStaleReminders() {
        val now = due.minus(Duration.ofHours(3))
        val quiz = deadline.copy(key = "activity-4", module = "quiz")
        val removed = deadline.copy(key = "activity-5")
        val moved = deadline.copy(dueAt = due.plus(Duration.ofHours(1)))
        val verified = setOf(DeadlineScope(deadline.course.id, DeadlineSource.ASSIGNMENT))

        val dates = verifiedReminderDates(listOf(deadline, removed, quiz), listOf(moved), setOf(deadline.course.id), verified)

        assertTrue(dates.dismissReminder(deadline.key, due, now))
        assertFalse(dates.dismissReminder(deadline.key, moved.dueAt, now))
        assertTrue(dates.dismissReminder(removed.key, due, now))
        assertFalse(dates.dismissReminder(quiz.key, due, now))
        assertTrue(dates.dismissReminder(quiz.key, due, due))
    }
}
