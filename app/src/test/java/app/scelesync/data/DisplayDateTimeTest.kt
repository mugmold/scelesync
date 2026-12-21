package app.scelesync.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class DisplayDateTimeTest {
    @Test
    fun theSameDeadlineUsesTheDevicesLocalDateAndClockPreference() {
        val deadline = Instant.parse("2026-12-21T18:05:00Z")
        val jakarta = deadline.atZone(ZoneId.of("Asia/Jakarta"))
        val newYork = deadline.atZone(ZoneId.of("America/New_York"))

        assertEquals("Tue, Dec 22", jakarta.toLocalDate().displayCalendarDate(LocalDate.of(2026, 12, 21)))
        assertEquals("01:05", jakarta.toLocalTime().displayClock(use24Hour = true))
        assertEquals("Mon, Dec 21", newYork.toLocalDate().displayCalendarDate(LocalDate.of(2026, 12, 21)))
        assertEquals("1:05 PM", newYork.toLocalTime().displayClock(use24Hour = false))
    }
}
