package app.scelesync.ui

import androidx.compose.ui.unit.dp
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class AgendaWeekRangeTest {
    @Test
    fun agendaKeepsDateTargetsWideEnoughInCompactAndSplitWindows() {
        assertEquals(7, agendaDayColumns(348.dp))
        assertEquals(4, agendaDayColumns(347.dp))
        assertEquals(4, agendaDayColumns(288.dp))
        assertEquals(4, agendaDayColumns(198.dp))
        assertEquals(3, agendaDayColumns(197.dp))
        assertEquals(2, agendaDayColumns(120.dp))
        assertEquals(1, agendaDayColumns(48.dp))
    }

    @Test
    fun capsBothEndsAndClampsSelectionInPartialWeeks() {
        val today = LocalDate.of(2026, 12, 22)
        val range = AgendaWeekRange(today)
        val firstWeek = range.startOf(0)
        val lastWeek = range.startOf(range.lastPage)

        assertEquals(LocalDate.of(2025, 12, 22), range.firstDayOf(firstWeek))
        assertEquals(LocalDate.of(2027, 12, 22), range.endOf(lastWeek))
        assertEquals(range.lastDate, range.selectedDate(lastWeek, 6))
        assertEquals(0, range.pageFor(today.minusYears(2)))
        assertEquals(range.lastPage, range.pageFor(today.plusYears(2)))

        val partialFirst = AgendaWeekRange(today.plusDays(2))
        assertEquals(LocalDate.of(2025, 12, 24), partialFirst.selectedDate(partialFirst.startOf(0), 0))
    }

    @Test
    fun leapDayUsesTheLastValidDateInEachYear() {
        val range = AgendaWeekRange(LocalDate.of(2028, 2, 29))

        assertEquals(LocalDate.of(2027, 2, 28), range.firstDate)
        assertEquals(LocalDate.of(2029, 2, 28), range.lastDate)
    }

    @Test
    fun addsParenthesizedYearsOnlyWhereNeeded() {
        val december = LocalDate.of(2026, 12, 28)
        val january = LocalDate.of(2027, 1, 3)

        assertEquals("Dec 28 - Jan 3 (2027)", agendaWeekLabel(december, january, 2026))
        assertEquals("Dec 28 (2026) - Jan 3", agendaWeekLabel(december, january, 2027))
        assertEquals("Jan 3 - Jan 9 (2027)", agendaWeekLabel(january, january.plusDays(6), 2026))
        assertEquals("Jan 3 - Jan 9", agendaWeekLabel(january, january.plusDays(6), 2027))
        assertEquals("Jan 3 (2027)", agendaWeekLabel(january, january, 2026))
    }
}
