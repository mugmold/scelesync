package app.scelesync.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import app.scelesync.MainActivity
import app.scelesync.R
import app.scelesync.SceleApplication
import app.scelesync.data.DashboardSnapshot
import app.scelesync.data.Deadline
import app.scelesync.data.LocalStorageException
import app.scelesync.data.SubmissionStatus
import app.scelesync.data.displayCalendarDate
import app.scelesync.data.displayClock
import app.scelesync.data.submissionTarget
import app.scelesync.ui.sceleText
import app.scelesync.updates.UpdateDestination
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

class UpcomingDeadlinesWidget : AppWidgetProvider() {
    override fun onDisabled(context: Context) {
        cancelWidgetExpiryRefreshes(context)
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        update(context, manager, appWidgetIds)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) {
        update(context, manager, intArrayOf(appWidgetId))
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_TIME_CHANGED || intent.action == Intent.ACTION_TIMEZONE_CHANGED) {
            val manager = AppWidgetManager.getInstance(context)
            update(context, manager, manager.getAppWidgetIds(ComponentName(context, UpcomingDeadlinesWidget::class.java)))
        } else {
            super.onReceive(context, intent)
        }
    }

    private fun update(context: Context, manager: AppWidgetManager, ids: IntArray) {
        if (ids.isEmpty()) return
        val pending = goAsync()
        val app = context.applicationContext as SceleApplication

        CoroutineScope(Dispatchers.IO).launch {
            try {
                withTimeoutOrNull(8_000) {
                    renderLock.withLock {
                        val session = try {
                            app.sessions.read().takeUnless { app.updates.sessionExpired }
                        } catch (_: LocalStorageException) {
                            null
                        }
                        val snapshot = session?.let {
                            try {
                                app.dashboardCache.read(it)
                            } catch (_: LocalStorageException) {
                                null
                            }
                        }
                        val now = Instant.now()
                        val deadlines = snapshot?.upcomingWidgetDeadlines(now).orEmpty()
                        for (id in ids) {
                            val options = manager.getAppWidgetOptions(id)
                            val fontScale = app.resources.configuration.fontScale
                            val rows = widgetRowCount(options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT), fontScale)
                            val width = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
                            val compact = width in 1 until (240 * fontScale.coerceAtLeast(1f)).toInt()
                            val views = render(app, snapshot, session != null, deadlines.take(rows), now, compact)
                            manager.updateAppWidget(id, views)
                        }
                        scheduleWidgetExpiryRefresh(app, deadlines.firstOrNull()?.dueAt, now)
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        val renderLock = Mutex()
    }
}

internal fun hasDeadlineWidget(context: Context): Boolean =
    AppWidgetManager.getInstance(context)
        .getAppWidgetIds(ComponentName(context, UpcomingDeadlinesWidget::class.java))
        .isNotEmpty()

internal fun refreshDeadlineWidgets(context: Context) {
    val provider = ComponentName(context, UpcomingDeadlinesWidget::class.java)
    val ids = AppWidgetManager.getInstance(context).getAppWidgetIds(provider)
    if (ids.isNotEmpty()) {
        context.sendBroadcast(Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).setComponent(provider)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids))
    }
}

private fun render(
    context: Context,
    snapshot: DashboardSnapshot?,
    signedIn: Boolean,
    deadlines: List<Deadline>,
    now: Instant,
    compact: Boolean,
): RemoteViews = RemoteViews(context.packageName, R.layout.upcoming_deadlines_widget).apply {
    val accountId = snapshot?.account?.id
    val listAction = widgetAction(context, accountId)
    setOnClickPendingIntent(android.R.id.background, null)
    setOnClickPendingIntent(R.id.widget_open_deadlines, listAction)
    if (compact) {
        setTextViewText(R.id.widget_title, context.getString(R.string.deadlines))
        setViewVisibility(R.id.widget_icon, View.GONE)
    }
    removeAllViews(R.id.widget_deadline_rows)
    val message = when {
        !signedIn -> R.string.widget_sign_in
        snapshot == null || (deadlines.isEmpty() && snapshot.syncedAt == null) -> R.string.widget_no_saved_deadlines
        deadlines.isEmpty() -> R.string.widget_no_upcoming_deadlines
        else -> null
    }
    setViewVisibility(R.id.widget_deadline_message, if (message == null) View.GONE else View.VISIBLE)
    if (message != null) setTextViewText(R.id.widget_deadline_message, context.getString(message))
    val action = if (signedIn) R.string.widget_view_all else R.string.widget_action_sign_in
    setTextViewText(R.id.widget_open_deadlines, context.getString(action))

    val zone = ZoneId.systemDefault()
    val today = now.atZone(zone).toLocalDate()
    val use24Hour = DateFormat.is24HourFormat(context)
    for ((index, deadline) in deadlines.withIndex()) {
        val row = RemoteViews(context.packageName, R.layout.upcoming_deadline_row)
        val due = deadline.dueAt.atZone(zone)
        val time = due.toLocalTime().displayClock(use24Hour)
        row.setTextViewText(R.id.widget_deadline_month, WidgetMonth.format(due).uppercase(Locale.ENGLISH))
        row.setTextViewText(R.id.widget_deadline_day, due.dayOfMonth.toString())
        val title = deadline.title.sceleText()
        row.setTextViewText(R.id.widget_deadline_title, title)
        if (compact) {
            row.setViewLayoutWidth(R.id.widget_deadline_tile, 36f, TypedValue.COMPLEX_UNIT_DIP)
            row.setTextViewTextSize(R.id.widget_deadline_day, TypedValue.COMPLEX_UNIT_SP, 17f)
            row.setTextViewTextSize(R.id.widget_deadline_title, TypedValue.COMPLEX_UNIT_SP, 12f)
            row.setTextViewTextSize(R.id.widget_deadline_subtitle, TypedValue.COMPLEX_UNIT_SP, 11f)
        }
        if (index == 0) {
            row.setInt(R.id.widget_deadline_row, "setBackgroundResource", R.drawable.widget_row_featured)
            row.setInt(R.id.widget_deadline_tile, "setBackgroundResource", R.drawable.widget_deadline_featured_tile)
            val ink = context.getColor(R.color.widget_featured_ink)
            row.setTextColor(R.id.widget_deadline_month, ink)
            row.setTextColor(R.id.widget_deadline_day, ink)
        }
        val courseName = deadline.course.title.sceleText()
        val subtitle = if (deadline.module == "forum") context.getString(R.string.widget_forum_course, courseName) else courseName
        row.setTextViewText(R.id.widget_deadline_subtitle, context.getString(R.string.widget_deadline_subtitle, time, subtitle))
        val verified = snapshot?.submissions?.get(deadline.submissionTarget)?.takeIf { it.verified }
        val status = when (verified?.status) {
            SubmissionStatus.NOT_SUBMITTED -> R.string.submission_pending
            SubmissionStatus.IN_PROGRESS -> R.string.submission_in_progress
            else -> null
        }
        row.setViewVisibility(R.id.widget_submission_status, if (status == null) View.GONE else View.VISIBLE)
        if (status != null) row.setTextViewText(R.id.widget_submission_status, context.getString(status))
        val dueLabel = context.getString(R.string.due_at, due.toLocalDate().displayCalendarDate(today), time)
        row.setContentDescription(
            R.id.widget_deadline_row,
            listOfNotNull(title, subtitle, dueLabel, status?.let(context::getString)).joinToString(", "),
        )
        row.setOnClickPendingIntent(R.id.widget_deadline_row, widgetAction(context, accountId, deadline.key))
        addView(R.id.widget_deadline_rows, row)
    }
    val synced = snapshot?.dashboardSyncedAt
    setViewVisibility(R.id.widget_deadlines_synced, if (synced == null) View.GONE else View.VISIBLE)
    if (synced != null) {
        val local = synced.atZone(zone)
        val clock = local.toLocalTime().displayClock(use24Hour)
        val shortTime = when {
            local.toLocalDate() == today -> clock
            local.year == today.year -> context.getString(R.string.widget_time, WidgetDate.format(local), clock)
            else -> WidgetArchivedDate.format(local)
        }
        val fullTime = context.getString(R.string.widget_time, local.toLocalDate().displayCalendarDate(today), clock)
        val label = if (compact) R.string.widget_synced_compact else R.string.widget_last_synced
        setTextViewText(R.id.widget_deadlines_synced, context.getString(label, shortTime))
        setContentDescription(R.id.widget_deadlines_synced, context.getString(R.string.widget_last_synced, fullTime))
    }
}

private val WidgetDate = DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH)
private val WidgetMonth = DateTimeFormatter.ofPattern("MMM", Locale.ENGLISH)
private val WidgetArchivedDate = DateTimeFormatter.ofPattern("MMM d, uuuu", Locale.ENGLISH)

private const val OPEN_WIDGET = "app.scelesync.OPEN_WIDGET"
private const val WIDGET_ACCOUNT = "account"
private const val WIDGET_DEADLINE = "deadline"

private fun widgetAction(context: Context, accountId: Long?, deadlineKey: String? = null): PendingIntent {
    val uri = Uri.Builder().scheme("scelesync").authority("widget").apply {
        accountId?.let { appendQueryParameter(WIDGET_ACCOUNT, it.toString()) }
        deadlineKey?.let { appendQueryParameter(WIDGET_DEADLINE, it) }
    }.build()
    val intent = Intent(context, MainActivity::class.java).setAction(OPEN_WIDGET).setData(uri)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
}

internal fun Intent.isDeadlineWidgetAction(): Boolean = action == OPEN_WIDGET &&
    data?.scheme == "scelesync" && data?.authority == "widget"

internal fun Intent.widgetDestination(accountId: Long?): UpdateDestination? {
    if (!isDeadlineWidgetAction() || accountId == null) return null
    val widgetAccount = data?.getQueryParameter(WIDGET_ACCOUNT)?.toLongOrNull()
    val deadline = data?.getQueryParameter(WIDGET_DEADLINE).takeIf { widgetAccount == accountId }
    return UpdateDestination(deadline, null)
}
