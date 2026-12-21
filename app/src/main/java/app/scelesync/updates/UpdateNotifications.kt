package app.scelesync.updates

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import app.scelesync.MainActivity
import app.scelesync.R
import java.time.Instant
import java.time.Duration
import java.time.ZoneId
import android.text.format.DateFormat
import app.scelesync.data.displayCalendarDate
import app.scelesync.data.displayClock

internal data class UpdateDestination(val deadlineKey: String?, val courseId: Long?, val inboxEntryId: String? = null) {
    companion object {
        fun from(intent: Intent, generation: String?): UpdateDestination? {
            if (generation == null || intent.getStringExtra(EXTRA_GENERATION) != generation) return null
            val uri = intent.data?.takeIf { it.isHierarchical && it.scheme == "scelesync" && it.host == "updates" }
                ?: return null
            val path = uri.pathSegments
            val inboxId = uri.getQueryParameter(INBOX_ENTRY)
            return when (path.firstOrNull()) {
                "deadlines" -> path.getOrNull(1)?.let { UpdateDestination(it, null, inboxId) }
                "grades" -> path.getOrNull(1)?.toLongOrNull()?.let { UpdateDestination(null, it, inboxId) }
                else -> null
            }
        }
    }
}

internal class UpdateNotifications(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    fun allowed(): Boolean =
        (Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            manager.areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE

    fun createChannel() {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.update_notifications), NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    @SuppressLint("MissingPermission")
    fun post(update: SceleUpdate, generation: String, showGradeValues: Boolean, inboxId: String): InboxMessage? {
        if (!allowed()) return null

        val path = Uri.Builder().scheme("scelesync").authority("updates")
        val headline: Int
        val tag: String
        val score: String?
        val message: String
        val inboxMessage: String
        val destination: UpdateDestination
        val activityName = update.title.ifBlank { context.getString(R.string.untitled_notification_activity) }
        when (update) {
            is SceleUpdate.DeadlineChanged -> {
                path.appendPath("deadlines").appendPath(update.key)
                headline = if (update.isNew) R.string.new_deadline else R.string.deadline_updated
                tag = "$DEADLINE_TAG${update.key}"
                score = null
                val course = update.courseTitle.ifBlank { context.getString(R.string.unnamed_course) }
                message = deadlineMessage(update, activityName, course)
                inboxMessage = message
                destination = UpdateDestination(update.key, null)
            }
            is SceleUpdate.DeadlineReminder -> {
                val delivery = update.delivery
                path.appendPath("deadlines").appendPath(delivery.deadlineKey)
                headline = R.string.deadline_reminder
                tag = "$REMINDER_TAG${delivery.deadlineKey}"
                score = null
                val course = update.courseTitle.ifBlank { context.getString(R.string.unnamed_course) }
                val template = if (update.confirmedPending) R.string.notification_deadline_reminder
                else R.string.notification_deadline_notice
                message = context.getString(template, activityName, course, delivery.dueAt.notificationDate())
                inboxMessage = message
                destination = UpdateDestination(delivery.deadlineKey, null)
            }
            is SceleUpdate.GradeChanged -> {
                path.appendPath("grades").appendPath(update.courseId.toString()).appendPath(update.itemId.toString())
                headline = when (update.kind) {
                    GradeChange.NEW -> R.string.new_grade
                    GradeChange.CHANGED -> R.string.grade_updated
                    GradeChange.HIDDEN -> R.string.grade_hidden
                }
                tag = GradeNotificationId(update.courseId, update.itemId).tag
                score = update.score.takeIf { showGradeValues }
                val course = update.courseTitle.ifBlank { context.getString(R.string.unnamed_course) }
                val sentence = if (update.kind == GradeChange.HIDDEN) {
                    context.getString(R.string.notification_grade_hidden, activityName, course)
                } else {
                    context.getString(R.string.notification_grade, activityName, course)
                }
                inboxMessage = sentence
                destination = UpdateDestination(null, update.courseId)
                val previous = update.previousScore
                message = when {
                    score == null -> sentence
                    previous != null -> context.getString(R.string.grade_notification_comparison, sentence, previous, score)
                    else -> context.getString(R.string.grade_notification_details, sentence, score)
                }
            }
        }
        val intent = Intent(context, MainActivity::class.java)
            .setData(path.appendQueryParameter(INBOX_ENTRY, inboxId).build())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_GENERATION, generation)
        val tap = PendingIntent.getActivity(
            context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val heading = context.getString(headline)
        val publicVersion = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(heading)
            .build()
        val builder = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(heading)
            .setContentText(message)
            .setStyle(Notification.BigTextStyle().bigText(message))
            .addExtras(Bundle().apply {
                putLong(EXTRA_NOTIFICATION_COURSE, update.courseId)
                putString(EXTRA_GRADE_SCORE, score)
                if (update is SceleUpdate.GradeChanged) {
                    putBoolean(EXTRA_GRADE_ITEM, true)
                    putBoolean(EXTRA_GRADE_HIDDEN, update.kind == GradeChange.HIDDEN)
                }
                if (update is SceleUpdate.DeadlineChanged) {
                    update.announcedOpening?.let { putLong(EXTRA_DEADLINE_OPENING, it.epochSecond) }
                }
                if (update is SceleUpdate.DeadlineReminder) {
                    putLong(EXTRA_REMINDER_DUE, update.delivery.dueAt.epochSecond)
                }
            })
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
        if (update is SceleUpdate.DeadlineReminder) {
            builder.setTimeoutAfter(Duration.between(Instant.now(), update.delivery.dueAt).toMillis().coerceAtLeast(1))
        }
        return try {
            manager.notify(tag, NOTIFICATION_ID, builder.build())
            InboxMessage(heading, inboxMessage, destination)
        } catch (_: SecurityException) {
            null
        }
    }

    private fun deadlineMessage(update: SceleUpdate.DeadlineChanged, activityName: String, course: String): String {
        val summary = if (update.isNew) R.string.notification_deadline_added else R.string.notification_deadline_changed
        return buildList {
            add(context.getString(summary, activityName, course))
            val opening = update.announcedOpening
            if (update.isNew && opening != null) add(context.getString(R.string.notification_activity_opens, opening.notificationDate()))
            when (update.openingChange) {
                OpeningChange.NOW_OPEN -> add(context.getString(R.string.notification_activity_now_open))
                OpeningChange.NO_LONGER_OPEN -> opening?.let {
                    add(context.getString(R.string.notification_opening_moved, it.notificationDate()))
                }
                null -> Unit
            }
            val previousDueAt = update.previousDueAt
            if (previousDueAt == null) {
                add(context.getString(R.string.notification_due_at, update.dueAt.notificationDate()))
            } else {
                val moved = if (update.dueAt.isAfter(previousDueAt)) {
                    R.string.notification_deadline_moved_later
                } else {
                    R.string.notification_deadline_moved_earlier
                }
                add(context.getString(moved, update.dueAt.notificationDate()))
            }
            if (update.titleChanged) add(context.getString(R.string.notification_activity_renamed))
        }.joinToString("\n")
    }

    private fun Instant.notificationDate(): String {
        val zone = ZoneId.systemDefault()
        val date = atZone(zone)
        val day = date.toLocalDate().displayCalendarDate(Instant.now().atZone(zone).toLocalDate())
        return context.getString(R.string.due_at, day,
            date.toLocalTime().displayClock(DateFormat.is24HourFormat(context)))
    }

    fun clear() = manager.cancelAll()

    fun clearCourse(courseId: Long) {
        for (entry in manager.activeNotifications) {
            val gradeCourse = GradeNotificationId.fromTag(entry.tag)?.course
            if (entry.notification.extras.getLong(EXTRA_NOTIFICATION_COURSE) == courseId || gradeCourse == courseId) {
                manager.cancel(entry.tag, entry.id)
            }
        }
    }

    fun clearReminder(key: String) = manager.cancel("$REMINDER_TAG$key", NOTIFICATION_ID)

    fun clearReminders() {
        for (entry in manager.activeNotifications) {
            if (entry.tag?.startsWith(REMINDER_TAG) == true) manager.cancel(entry.tag, entry.id)
        }
    }

    fun reconcileReminders(now: Instant = Instant.now(), verified: () -> Map<String, ReminderDates?>) {
        val dates by lazy(LazyThreadSafetyMode.NONE, verified)
        for (entry in manager.activeNotifications) {
            val key = entry.tag?.takeIf { it.startsWith(REMINDER_TAG) }?.removePrefix(REMINDER_TAG) ?: continue
            val extras = entry.notification.extras
            if (!extras.containsKey(EXTRA_REMINDER_DUE)) continue
            val shown = Instant.ofEpochSecond(extras.getLong(EXTRA_REMINDER_DUE))
            if (dates.dismissReminder(key, shown, now)) manager.cancel(entry.tag, entry.id)
        }
    }

    fun reconcileDeadlines(removed: Set<String>, changedOpenings: Map<String, Long?>) {
        for (key in removed) {
            manager.cancel("$DEADLINE_TAG$key", NOTIFICATION_ID)
            clearReminder(key)
        }
        if (changedOpenings.isEmpty()) return

        for (entry in manager.activeNotifications) {
            val tag = entry.tag?.takeIf { it.startsWith(DEADLINE_TAG) } ?: continue
            val key = tag.removePrefix(DEADLINE_TAG)
            val extras = entry.notification.extras
            if (key in changedOpenings && extras.containsKey(EXTRA_DEADLINE_OPENING) &&
                extras.getLong(EXTRA_DEADLINE_OPENING) != changedOpenings[key]
            ) manager.cancel(tag, entry.id)
        }
    }

    fun reconcileGrades(enrolled: Set<Long>?, verified: Map<Long, Map<Long, String>>, denied: Set<Long> = emptySet()) {
        for (notification in manager.activeNotifications) {
            val grade = GradeNotificationId.fromTag(notification.tag) ?: continue
            val extras = notification.notification.extras
            val shownScore = if (extras.containsKey(EXTRA_GRADE_SCORE)) {
                extras.getString(EXTRA_GRADE_SCORE)
            } else {
                extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            }
            val hidden = extras.getBoolean(EXTRA_GRADE_ITEM) && extras.getBoolean(EXTRA_GRADE_HIDDEN)
            if (grade.course in denied || grade.shouldDismiss(enrolled, verified, shownScore, hidden)) {
                manager.cancel(notification.tag, notification.id)
            }
        }
    }

    fun clearGrades() {
        manager.activeNotifications.filter { it.tag?.startsWith(GRADE_TAG) == true }.forEach {
            manager.cancel(it.tag, it.id)
        }
    }

    companion object {
        const val CHANNEL = "scele_updates"
        private const val NOTIFICATION_ID = 1
    }
}

internal data class GradeNotificationId(val course: Long, val item: Long) {
    val tag get() = "$GRADE_TAG$course/$item"

    fun shouldDismiss(
        enrolled: Set<Long>?,
        verified: Map<Long, Map<Long, String>>,
        shownScore: String? = null,
        announcedHidden: Boolean = false,
    ): Boolean {
        if (enrolled?.contains(course) == false) return true
        val verifiedReport = verified[course] ?: return false
        val latestScore = verifiedReport[item]
        if (announcedHidden) return latestScore != null
        return latestScore == null || shownScore != null && shownScore != latestScore
    }

    companion object {
        fun fromTag(tag: String?): GradeNotificationId? {
            val value = tag?.takeIf { it.startsWith(GRADE_TAG) }?.removePrefix(GRADE_TAG) ?: return null
            val course = value.substringBefore('/').toLongOrNull() ?: return null
            val item = value.substringAfter('/', "").toLongOrNull() ?: return null
            return GradeNotificationId(course, item)
        }
    }
}

private const val DEADLINE_TAG = "deadline/"
private const val REMINDER_TAG = "reminder/"
private const val GRADE_TAG = "grade/"

private const val EXTRA_GENERATION = "app.scelesync.updateGeneration"
private const val EXTRA_NOTIFICATION_COURSE = "scelesync.courseId"
private const val INBOX_ENTRY = "entry"
private const val EXTRA_DEADLINE_OPENING = "app.scelesync.notificationDeadlineOpening"
private const val EXTRA_REMINDER_DUE = "app.scelesync.notificationReminderDue"
private const val EXTRA_GRADE_SCORE = "app.scelesync.notificationGradeScore"
private const val EXTRA_GRADE_ITEM = "app.scelesync.notificationGradeItem"
private const val EXTRA_GRADE_HIDDEN = "app.scelesync.notificationGradeHidden"
