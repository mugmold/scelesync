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
): List<Assignment> {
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
        val due = assignment.dueAt
        when (filters.range) {
            DateRange.ALL_DATES -> !deadlinesOnly || due != null
            DateRange.RECENT -> due != null && due >= recentStart && due <= upcomingEnd
            DateRange.UPCOMING -> due != null && due >= now && due <= upcomingEnd
            DateRange.PAST -> due != null && due < now
            else -> due != null && start != null && end != null && due >= start && due < end
        }
    }

    val order = when (filters.sort) {
        AssignmentSort.EARLIEST_DEADLINE -> compareBy<Assignment, Instant?>(
            nullsLast(naturalOrder()),
        ) { it.dueAt }
        AssignmentSort.LATEST_DEADLINE -> compareBy<Assignment, Instant?>(
            nullsLast(reverseOrder()),
        ) { it.dueAt }
        AssignmentSort.LAST_UPDATED -> compareByDescending<Assignment> { it.updatedAt }
        AssignmentSort.TITLE -> compareBy<Assignment, String>(String.CASE_INSENSITIVE_ORDER) { it.title }
    }
    return filtered.sortedWith(order.thenBy { it.moduleId })
}

internal fun List<Assignment>.recentDeadlinePreview(now: Instant): List<Assignment> {
    val (passed, upcoming) = partition { it.dueAt?.isBefore(now) == true }
    return passed.takeLast(2) + upcoming.take(3)
}
