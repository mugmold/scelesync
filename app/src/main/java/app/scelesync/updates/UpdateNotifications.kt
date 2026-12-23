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

internal data class UpdateDestination(
    val deadlineKey: String?, val courseId: Long?, val inboxEntryId: String? = null, val inbox: Boolean = false,
    val gradeItemId: Long? = null,
) {
    companion object {
        fun from(intent: Intent, generation: String?): UpdateDestination? {
            if (generation == null || intent.getStringExtra(EXTRA_GENERATION) != generation) return null
            val uri = intent.data?.takeIf { it.isHierarchical && it.scheme == "scelesync" && it.host == "updates" }
                ?: return null
            val path = uri.pathSegments
            val inboxId = uri.getQueryParameter(INBOX_ENTRY)
            return when (path.firstOrNull()) {
                "inbox" -> UpdateDestination(null, null, inbox = true)
                "deadlines" -> path.getOrNull(1)?.let { UpdateDestination(it, null, inboxId) }
                "grades" -> path.getOrNull(1)?.toLongOrNull()?.let {
                    UpdateDestination(null, it, inboxId, gradeItemId = path.getOrNull(2)?.toLongOrNull())
                }
                else -> null
            }
        }
    }
}

private fun updateIntent(context: Context, destination: UpdateDestination, generation: String): Intent {
    val path = Uri.Builder().scheme("scelesync").authority("updates")
    when {
        destination.inbox -> path.appendPath("inbox")
        destination.courseId != null -> {
            path.appendPath("grades").appendPath(destination.courseId.toString())
            destination.gradeItemId?.let { path.appendPath(it.toString()) }
        }
        else -> path.appendPath("deadlines").appendPath(requireNotNull(destination.deadlineKey))
    }
    destination.inboxEntryId?.let { path.appendQueryParameter(INBOX_ENTRY, it) }

    return Intent(context, MainActivity::class.java)
        .setData(path.build())
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(EXTRA_GENERATION, generation)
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
    fun deliver(
        update: SceleUpdate, generation: String, showGradeValues: Boolean, inboxId: String, alert: Boolean,
    ): InboxMessage? {
        if (!allowed()) return null

        val presentation = update.presentation(context, showGradeValues)
        val entry = presentation.inbox
        if (!alert) return entry

        val heading = entry.title
        val message = presentation.body
        val intent = updateIntent(context, entry.destination.copy(inboxEntryId = inboxId), generation)
        val tap = PendingIntent.getActivity(
            context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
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
                putString(EXTRA_GRADE_SCORE, entry.grade?.visibleScore(showGradeValues))
                if (update is SceleUpdate.GradeChanged) {
                    putBoolean(EXTRA_GRADE_ITEM, true)
                    putBoolean(EXTRA_GRADE_HIDDEN, update.kind == GradeChange.HIDDEN)
                    update.deadline?.let { putString(EXTRA_GRADE_DEADLINE, it.key) }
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
            manager.notify(presentation.tag, NOTIFICATION_ID, builder.build())
            entry
        } catch (_: SecurityException) {
            null
        }
    }

    @SuppressLint("MissingPermission")
    fun postQuietSummary(generation: String, count: Int, batchId: String): Boolean {
        if (!allowed()) return false

        val intent = updateIntent(context, UpdateDestination(null, null, inbox = true), generation)
        val tap = PendingIntent.getActivity(
            context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val alreadyPosted = manager.activeNotifications.any {
            it.tag == QUIET_SUMMARY_TAG && it.notification.extras.getString(EXTRA_QUIET_BATCH) == batchId
        }
        val text = context.resources.getQuantityString(R.plurals.quiet_summary_body, count, count)
        return try {
            manager.notify(QUIET_SUMMARY_TAG, NOTIFICATION_ID, Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.getString(R.string.quiet_summary_title))
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .addExtras(Bundle().apply { putString(EXTRA_QUIET_BATCH, batchId) })
                .setContentIntent(tap)
                .setAutoCancel(true)
                .setOnlyAlertOnce(alreadyPosted)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .build())
            true
        } catch (_: SecurityException) {
            false
        }
    }

    fun clearQuietSummary() = manager.cancel(QUIET_SUMMARY_TAG, NOTIFICATION_ID)

    fun clear() = manager.cancelAll()

    fun clearCourse(courseId: Long) {
        for (entry in manager.activeNotifications) {
            val gradeCourse = GradeNotificationId.fromTag(entry.tag)?.course
            if (entry.notification.extras.getLong(EXTRA_NOTIFICATION_COURSE) == courseId || gradeCourse == courseId) {
                manager.cancel(entry.tag, entry.id)
            }
        }
    }

    fun clearDeadlineAlerts(key: String) {
        manager.cancel("$DEADLINE_TAG$key", NOTIFICATION_ID)
        clearReminder(key)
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

    fun reconcileDeadlines(removed: Set<String>, changedOpenings: Map<String, Long?>, updated: Set<String>) {
        for (key in removed) {
            manager.cancel("$DEADLINE_TAG$key", NOTIFICATION_ID)
            clearReminder(key)
        }
        if (removed.isEmpty() && changedOpenings.isEmpty() && updated.isEmpty()) return

        for (entry in manager.activeNotifications) {
            val extras = entry.notification.extras
            val linkedDeadline = extras.getString(EXTRA_GRADE_DEADLINE)
            if (linkedDeadline in removed || linkedDeadline in changedOpenings || linkedDeadline in updated) {
                manager.cancel(entry.tag, entry.id)
                continue
            }
            val tag = entry.tag?.takeIf { it.startsWith(DEADLINE_TAG) } ?: continue
            val key = tag.removePrefix(DEADLINE_TAG)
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

private const val EXTRA_QUIET_BATCH = "scelesync.quietBatch"
private const val QUIET_SUMMARY_TAG = "quiet-summary"
internal const val DEADLINE_TAG = "deadline/"
internal const val REMINDER_TAG = "reminder/"
private const val GRADE_TAG = "grade/"

private const val EXTRA_GENERATION = "app.scelesync.updateGeneration"
private const val EXTRA_NOTIFICATION_COURSE = "scelesync.courseId"
private const val INBOX_ENTRY = "entry"
private const val EXTRA_DEADLINE_OPENING = "app.scelesync.notificationDeadlineOpening"
private const val EXTRA_REMINDER_DUE = "app.scelesync.notificationReminderDue"
private const val EXTRA_GRADE_SCORE = "app.scelesync.notificationGradeScore"
private const val EXTRA_GRADE_DEADLINE = "scelesync.gradeDeadline"
private const val EXTRA_GRADE_ITEM = "app.scelesync.notificationGradeItem"
private const val EXTRA_GRADE_HIDDEN = "app.scelesync.notificationGradeHidden"
