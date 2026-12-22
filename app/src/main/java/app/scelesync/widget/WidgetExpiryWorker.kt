package app.scelesync.widget

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit

private const val WIDGET_EXPIRY = "upcoming-deadlines-widget-expiry"

internal fun scheduleWidgetExpiryRefresh(context: Context, dueAt: Instant?, now: Instant) {
    if (dueAt == null) {
        cancelWidgetExpiryRefreshes(context)
        return
    }
    val delay = Duration.between(now, dueAt.plusSeconds(1)).toMillis().coerceAtLeast(0)
    val work = OneTimeWorkRequestBuilder<WidgetExpiryWorker>()
        .setInitialDelay(delay, TimeUnit.MILLISECONDS)
        .addTag(WIDGET_EXPIRY)
        .build()
    WorkManager.getInstance(context).enqueueUniqueWork(WIDGET_EXPIRY, ExistingWorkPolicy.REPLACE, work)
}

internal fun cancelWidgetExpiryRefreshes(context: Context) {
    WorkManager.getInstance(context).cancelAllWorkByTag(WIDGET_EXPIRY)
}

class WidgetExpiryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        refreshDeadlineWidgets(applicationContext)
        return Result.success()
    }
}
