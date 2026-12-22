package app.scelesync.calendar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarDestinationsTest {
    @Test
    fun keepsOwnedAndDeviceCalendarsButOmitsDelegatedAndUnsyncedRemoteCalendars() {
        assertTrue(canOfferCalendar("Owner@example.test", "owner@example.test", local = false, synced = true))
        assertTrue(canOfferCalendar("", "", local = true, synced = false))
        assertFalse(canOfferCalendar("owner@example.test", "other@example.test", local = false, synced = true))
        assertFalse(canOfferCalendar("owner@example.test", "owner@example.test", local = false, synced = false))
    }

    @Test
    fun limitsTheInitialListAndKeepsTheCurrentDestinationVisible() {
        val calendars = listOf(calendar(1), calendar(2, primary = true), calendar(3, local = true), calendar(4))
        assertEquals(listOf(4L, 3L, 2L), calendars.preferredCalendars(current = 4).map(WritableCalendar::id))
        assertEquals(listOf(3L, 2L, 1L), calendars.preferredCalendars(current = null).map(WritableCalendar::id))
    }

    @Test
    fun usesACalendarLabelWhenTheProviderSuppliesAnEmailAsTheName() {
        val remote = calendar(1).copy(name = "student@example.test")
        assertEquals("Google Calendar", remote.displayName("Google Calendar"))
        assertEquals("st…t@example.test", remote.accountHint())
        assertEquals("Study", remote.copy(name = "Study").displayName("Google Calendar"))
        assertNull(remote.copy(local = true).accountHint())
    }

    private fun calendar(id: Long, primary: Boolean = false, local: Boolean = false) =
        WritableCalendar(id, "Calendar $id", "student@example.test", "com.google", primary, local)
}
