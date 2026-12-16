package app.scelesync.data

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters.previousOrSame

internal enum class DateRange {
    RECENT, UPCOMING, TODAY, THIS_WEEK, NEXT_WEEK, THIS_MONTH, PAST, ALL_DATES, CUSTOM,
}

internal enum class AssignmentSort { EARLIEST_DEADLINE, LATEST_DEADLINE, LAST_UPDATED, TITLE }

internal data class DateWindow(val start: LocalDate, val endInclusive: LocalDate) {
    init {
        require(endInclusive >= start)
    }
}

internal data class AssignmentFilters(
    val range: DateRange = DateRange.RECENT,
    val sort: AssignmentSort = AssignmentSort.EARLIEST_DEADLINE,
    val customWindow: DateWindow? = null,
)

internal fun List<Assignment>.filterAndSort(
    filters: AssignmentFilters,
    deadlinesOnly: Boolean,
    now: Instant,
    zone: ZoneId,
): List<Assignment> = sortedBy(Assignment::moduleId).filterAndSortByDate(
    filters, deadlinesOnly, now, zone, Assignment::dueAt, Assignment::updatedAt, Assignment::title,
)

internal fun List<Deadline>.filterAndSort(
    filters: AssignmentFilters,
    now: Instant,
    zone: ZoneId,
): List<Deadline> = filterAndSortByDate(filters, true, now, zone, Deadline::dueAt, Deadline::updatedAt, Deadline::title)

private fun <T> List<T>.filterAndSortByDate(
    filters: AssignmentFilters,
    deadlinesOnly: Boolean,
    now: Instant,
    zone: ZoneId,
    date: (T) -> Instant?,
    updated: (T) -> Instant?,
    title: (T) -> String,
): List<T> {
    val localNow = now.atZone(zone)
    val today = localNow.toLocalDate()
    val weekStart = today.with(previousOrSame(DayOfWeek.MONDAY))
    val monthStart = today.withDayOfMonth(1)
    val window = when (filters.range) {
        DateRange.TODAY -> DateWindow(today, today)
        DateRange.THIS_WEEK -> DateWindow(weekStart, weekStart.plusDays(6))
        DateRange.NEXT_WEEK -> DateWindow(weekStart.plusWeeks(1), weekStart.plusDays(13))
        DateRange.THIS_MONTH -> DateWindow(monthStart, monthStart.plusMonths(1).minusDays(1))
        DateRange.CUSTOM -> filters.customWindow
        else -> null
    }
    val start = window?.start?.atStartOfDay(zone)?.toInstant()
    val end = window?.endInclusive?.plusDays(1)?.atStartOfDay(zone)?.toInstant()
    val upcomingEnd = localNow.plusDays(14).toInstant()
    val recentStart = today.minusDays(5).atStartOfDay(zone).toInstant()

    val filtered = filter { assignment ->
        val due = date(assignment)
        when (filters.range) {
            DateRange.ALL_DATES -> !deadlinesOnly || due != null
            DateRange.RECENT -> due != null && due >= recentStart && due <= upcomingEnd
            DateRange.UPCOMING -> due != null && due >= now && due <= upcomingEnd
            DateRange.PAST -> due != null && due < now
            else -> due != null && start != null && end != null && due >= start && due < end
        }
    }

    val order = when (filters.sort) {
        AssignmentSort.EARLIEST_DEADLINE -> compareBy<T, Instant?>(
            nullsLast(naturalOrder()), date,
        )
        AssignmentSort.LATEST_DEADLINE -> compareBy<T, Instant?>(
            nullsLast(reverseOrder()), date,
        )
        AssignmentSort.LAST_UPDATED -> compareByDescending(updated)
        AssignmentSort.TITLE -> compareBy(String.CASE_INSENSITIVE_ORDER, title)
    }
    return filtered.sortedWith(order)
}

internal fun List<Assignment>.recentDeadlinePreview(now: Instant): List<Assignment> {
    val (passed, upcoming) = partition { it.dueAt?.isBefore(now) == true }
    return passed.takeLast(2) + upcoming.take(3)
}

internal fun List<Deadline>.recentDeadlineRows(now: Instant): List<Deadline> {
    val (passed, upcoming) = partition { it.dueAt.isBefore(now) }
    return passed.takeLast(2) + upcoming.take(3)
}
