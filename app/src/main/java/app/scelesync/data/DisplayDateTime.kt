package app.scelesync.data

import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private val Clock12 = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
private val Clock24 = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
private val DateThisYear = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.ENGLISH)
private val DateWithYear = DateTimeFormatter.ofPattern("EEE, MMM d, uuuu", Locale.ENGLISH)

internal fun LocalTime.displayClock(use24Hour: Boolean): String = format(if (use24Hour) Clock24 else Clock12)

internal fun LocalDate.displayCalendarDate(reference: LocalDate): String =
    format(if (year == reference.year) DateThisYear else DateWithYear)
