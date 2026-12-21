package app.scelesync.updates

import java.time.Instant
import org.junit.Assert.assertEquals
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
}
