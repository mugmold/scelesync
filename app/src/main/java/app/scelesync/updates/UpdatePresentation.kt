package app.scelesync.updates

import android.content.Context
import android.text.format.DateFormat
import app.scelesync.R
import app.scelesync.data.displayCalendarDate
import app.scelesync.data.displayClock
import java.time.Instant
import java.time.ZoneId

internal data class UpdatePresentation(val tag: String, val inbox: InboxMessage, val body: String)

internal fun SceleUpdate.presentation(context: Context, showGradeValues: Boolean): UpdatePresentation {
    val activity = title.ifBlank { context.getString(R.string.untitled_notification_activity) }
    val zone = ZoneId.systemDefault()
    val today = Instant.now().atZone(zone).toLocalDate()
    val use24Hour = DateFormat.is24HourFormat(context)
    fun date(instant: Instant): String {
        val local = instant.atZone(zone)
        return context.getString(
            R.string.due_at, local.toLocalDate().displayCalendarDate(today), local.toLocalTime().displayClock(use24Hour),
        )
    }
    fun course(name: String) = name.ifBlank { context.getString(R.string.unnamed_course) }
    fun archive(lines: List<String>, deadline: SceleUpdate.DeadlineChanged) = lines + listOfNotNull(
        deadline.previousDueAt?.let {
            context.getString(R.string.activity_date, context.getString(R.string.previous_due), date(it))
        },
    )

    return when (this) {
        is SceleUpdate.DeadlineChanged -> {
            val heading = context.getString(if (isNew) R.string.new_deadline else R.string.deadline_updated)
            val summary = if (isNew) R.string.notification_deadline_added else R.string.notification_deadline_changed
            val lines = listOf(context.getString(summary, activity, course(courseTitle))) + deadlineTimes(context, ::date)
            val destination = UpdateDestination(key, null)
            UpdatePresentation(
                "$DEADLINE_TAG$key",
                InboxMessage(heading, archive(lines, this).joinToString("\n"), destination),
                lines.joinToString("\n"),
            )
        }
        is SceleUpdate.DeadlineReminder -> {
            val heading = context.getString(R.string.deadline_reminder)
            val template = when {
                submitted -> R.string.notification_submitted_deadline_notice
                confirmedPending -> R.string.notification_deadline_reminder
                else -> R.string.notification_deadline_notice
            }
            val message = context.getString(template, activity, course(courseTitle), date(delivery.dueAt))
            UpdatePresentation(
                "$REMINDER_TAG${delivery.deadlineKey}",
                InboxMessage(heading, message, UpdateDestination(delivery.deadlineKey, null)),
                message,
            )
        }
        is SceleUpdate.GradeChanged -> {
            val heading = context.getString(
                if (deadline != null) R.string.grade_and_deadline_updated else kind.titleResource,
            )
            val grade = inboxGrade()
            val summary = if (kind == GradeChange.HIDDEN) R.string.notification_grade_hidden else R.string.notification_grade
            val sentence = context.getString(summary, activity, course(courseTitle))
            val times = deadline?.deadlineTimes(context, ::date).orEmpty()
            val scoreLine = grade.visibleScore(showGradeValues)?.let { score ->
                val previous = grade.previousScore
                if (previous == null) context.getString(R.string.inbox_grade_score, score)
                else context.getString(R.string.inbox_grade_comparison, previous, score)
            }
            val recordedTimes = deadline?.let { archive(times, it) }.orEmpty()
            val destination = UpdateDestination(deadline?.key, courseId, gradeItemId = itemId)
            UpdatePresentation(
                GradeNotificationId(courseId, itemId).tag,
                InboxMessage(heading, (listOf(sentence) + recordedTimes).joinToString("\n"), destination, grade),
                (listOfNotNull(sentence, scoreLine) + times).joinToString("\n"),
            )
        }
    }
}

internal val GradeChange.titleResource: Int
    get() = when (this) {
        GradeChange.NEW -> R.string.new_grade
        GradeChange.CHANGED -> R.string.grade_updated
        GradeChange.HIDDEN -> R.string.grade_hidden
    }

private fun SceleUpdate.DeadlineChanged.deadlineTimes(context: Context, date: (Instant) -> String): List<String> =
    buildList {
        val opening = announcedOpening
        if (isNew && opening != null) add(context.getString(R.string.notification_activity_opens, date(opening)))
        when (openingChange) {
            OpeningChange.NOW_OPEN -> add(context.getString(R.string.notification_activity_now_open))
            OpeningChange.NO_LONGER_OPEN -> opening?.let {
                add(context.getString(R.string.notification_opening_moved, date(it)))
            }
            null -> Unit
        }
        val dueLabel = when {
            previousDueAt == null -> R.string.notification_due_at
            dueAt.isAfter(previousDueAt) -> R.string.notification_deadline_moved_later
            else -> R.string.notification_deadline_moved_earlier
        }
        add(context.getString(dueLabel, date(dueAt)))
        if (titleChanged) add(context.getString(R.string.notification_activity_renamed))
    }
