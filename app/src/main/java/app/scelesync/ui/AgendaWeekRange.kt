package app.scelesync.ui

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters.previousOrSame

internal class AgendaWeekRange(today: LocalDate) {
    val firstDate: LocalDate = today.minusYears(1)
    val lastDate: LocalDate = today.plusYears(1)
    val firstWeek: LocalDate = firstDate.weekStart()
    val lastPage: Int = weeksFromStart(lastDate)

    fun pageFor(date: LocalDate): Int = weeksFromStart(date).coerceIn(0, lastPage)

    fun startOf(page: Int): LocalDate = firstWeek.plusWeeks(page.coerceIn(0, lastPage).toLong())

    fun firstDayOf(start: LocalDate): LocalDate = maxOf(start, firstDate)
    fun endOf(start: LocalDate): LocalDate = minOf(start.plusDays(6), lastDate)

    fun selectedDate(start: LocalDate, weekdayOffset: Int): LocalDate =
        start.plusDays(weekdayOffset.toLong()).coerceIn(firstDayOf(start), endOf(start))

    private fun weeksFromStart(date: LocalDate): Int =
        ChronoUnit.WEEKS.between(firstWeek, date.weekStart()).toInt()
}

internal fun LocalDate.weekStart(): LocalDate = with(previousOrSame(DayOfWeek.MONDAY))
