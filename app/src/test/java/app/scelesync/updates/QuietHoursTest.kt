package app.scelesync.updates

import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuietHoursTest {
    private val night = ZonedDateTime.parse("2026-12-22T22:00+07:00[Asia/Jakarta]")
    private val quiet = QuietHours(enabled = true)

    @Test
    fun appliesAcrossMidnightAndEndsExactlyAtEndTime() {
        assertTrue(quiet.allowsAlert(night.minusMinutes(1), null))
        assertFalse(quiet.allowsAlert(night, null))
        assertFalse(quiet.allowsAlert(night.plusHours(9).minusMinutes(1), null))
        assertTrue(quiet.allowsAlert(night.plusHours(9), null))
    }

    @Test
    fun supportsSameDaySchedulesAndIgnoresEqualTimes() {
        val day = quiet.copy(start = LocalTime.of(12, 0), end = LocalTime.of(14, 0))

        assertFalse(day.allowsAlert(night.withHour(13), null))
        assertTrue(day.allowsAlert(night, null))
        assertTrue(quiet.copy(end = quiet.start).allowsAlert(night, null))
        assertTrue(quiet.copy(enabled = false).allowsAlert(night, null))
        assertTrue(quiet.allowsAlert(night.withZoneSameInstant(ZoneOffset.UTC), null))
    }

    @Test
    fun urgentOverrideAppliesOnlyToRemindersDueWithinTheHour() {
        val urgent = quiet.copy(allowUrgentReminders = true)

        assertFalse(urgent.allowsAlert(night, null))
        assertFalse(urgent.allowsAlert(night, night.toInstant()))
        assertFalse(urgent.allowsAlert(night, night.plusMinutes(61).toInstant()))
        assertTrue(urgent.allowsAlert(night, night.plusMinutes(60).toInstant()))
        assertFalse(quiet.allowsAlert(night, night.plusMinutes(60).toInstant()))
    }

    @Test
    fun computesTheSummaryWakeTimeAcrossMidnightAndDaylightSaving() {
        assertEquals(night.plusHours(9).toInstant(), quiet.endsAfter(night))
        assertNull(quiet.endsAfter(night.plusHours(9)))

        val spring = ZonedDateTime.parse("2026-03-29T01:00+01:00[Europe/Berlin]")
        val hours = quiet.copy(end = LocalTime.of(2, 30))
        assertEquals(spring.plusHours(1).toInstant(), hours.endsAfter(spring))
    }

    @Test
    fun repeatedHourDoesNotEndQuietHoursBeforeTheScheduledBoundary() {
        val firstOccurrenceAfterLocalEnd = ZonedDateTime.parse("2026-10-25T02:45+02:00[Europe/Berlin]")
        val secondOccurrenceAtEnd = ZonedDateTime.parse("2026-10-25T02:30+01:00[Europe/Berlin]")
        val hours = quiet.copy(end = LocalTime.of(2, 30))

        assertEquals(secondOccurrenceAtEnd.toInstant(), hours.endsAfter(firstOccurrenceAfterLocalEnd))
        assertFalse(hours.allowsAlert(firstOccurrenceAfterLocalEnd, null))
        assertTrue(hours.allowsAlert(secondOccurrenceAtEnd, null))
    }
}
