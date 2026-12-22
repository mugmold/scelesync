package app.scelesync.updates

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

internal data class QuietHours(
    val enabled: Boolean = false,
    val start: LocalTime = LocalTime.of(22, 0),
    val end: LocalTime = LocalTime.of(7, 0),
    val allowUrgentReminders: Boolean = false,
) {
    fun allowsAlert(now: ZonedDateTime, reminderDue: Instant?): Boolean {
        if (endsAfter(now) == null) return true

        val instant = now.toInstant()
        return allowUrgentReminders && reminderDue != null && reminderDue > instant &&
            reminderDue <= instant.plus(Duration.ofHours(1))
    }

    fun endsAfter(now: ZonedDateTime): Instant? {
        if (!enabled || start == end) return null

        val today = now.toLocalDate()
        val instant = now.toInstant()
        val zone = now.zone
        return endOfWindow(today, instant, zone) ?: endOfWindow(today.minusDays(1), instant, zone)
    }

    private fun endOfWindow(date: LocalDate, now: Instant, zone: ZoneId): Instant? {
        val startAt = start.boundary(date, zone, later = false)
        val endDate = if (start > end) date.plusDays(1) else date
        val endAt = end.boundary(endDate, zone, later = true)
        return endAt.takeIf { now >= startAt && now < endAt }
    }
}

private fun LocalTime.boundary(date: LocalDate, zone: ZoneId, later: Boolean): Instant {
    val local = date.atTime(this)
    val gap = zone.rules.getTransition(local)?.takeIf { it.isGap }
    if (gap != null) return gap.instant

    val time = local.atZone(zone)
    return (if (later) time.withLaterOffsetAtOverlap() else time.withEarlierOffsetAtOverlap()).toInstant()
}
