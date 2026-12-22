package app.scelesync.updates

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.scelesync.SceleApplication
import app.scelesync.data.FULL_SYNC_INTERVAL_MINUTES
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit

internal class UpdateWorkScheduler(context: Context) {
    private val scheduler by lazy { WorkManager.getInstance(context) }

    fun scheduleSync(generation: String) {
        val work = PeriodicWorkRequestBuilder<SceleUpdatesWorker>(FULL_SYNC_INTERVAL_MINUTES, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .setInputData(workDataOf(GENERATION to generation))
            .build()
        scheduler.enqueueUniquePeriodicWork(UPDATE_WORK, ExistingPeriodicWorkPolicy.KEEP, work)
    }

    fun scheduleReminder(generation: String, at: Instant) {
        val delay = Duration.between(Instant.now(), at).toMillis().coerceAtLeast(0)
        val work = OneTimeWorkRequestBuilder<SceleUpdatesWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.LINEAR, 15, TimeUnit.SECONDS)
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(GENERATION to generation, REMINDERS_ONLY to true))
            .addTag(REMINDER_WORK)
            .build()
        scheduler.enqueueUniqueWork("$REMINDER_WORK-$generation-${at.epochSecond}", ExistingWorkPolicy.KEEP, work)
    }

    fun scheduleQuietSummary(generation: String, at: Instant) {
        val delay = Duration.between(Instant.now(), at).toMillis().coerceAtLeast(0)
        val work = OneTimeWorkRequestBuilder<SceleUpdatesWorker>()
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(GENERATION to generation, QUIET_SUMMARY to true))
            .addTag(QUIET_WORK)
            .build()
        scheduler.enqueueUniqueWork("$QUIET_WORK-$generation-${at.epochSecond}", ExistingWorkPolicy.KEEP, work)
    }

    fun cancelReminders() {
        scheduler.cancelAllWorkByTag(REMINDER_WORK)
    }

    fun cancelAll() {
        scheduler.cancelUniqueWork(UPDATE_WORK)
        scheduler.cancelAllWorkByTag(QUIET_WORK)
        cancelReminders()
    }
}

private const val GENERATION = "update_generation"
private const val QUIET_SUMMARY = "quiet_summary"
private const val QUIET_WORK = "scele-quiet-summary"
private const val REMINDERS_ONLY = "reminders_only"
private const val REMINDER_WORK = "scele-deadline-reminder"
private const val UPDATE_WORK = "scele-background-updates"

class SceleUpdatesWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val generation = inputData.getString(GENERATION) ?: return Result.success()
        val app = applicationContext as SceleApplication
        if (inputData.getBoolean(QUIET_SUMMARY, false)) {
            return if (app.updates.deliverQuietSummary(generation) || runAttemptCount >= 2) Result.success() else Result.retry()
        }
        val remindersOnly = inputData.getBoolean(REMINDERS_ONLY, false)
        if (app.updates.sync(generation, remindersOnly)) return Result.success()
        val retry = if (remindersOnly) runAttemptCount < 4
        else shouldRetryBackgroundUpdate(runAttemptCount) { app.client.isCoolingDown() }
        return if (retry) Result.retry() else Result.success()
    }
}

internal suspend fun shouldRetryBackgroundUpdate(attempt: Int, isCoolingDown: suspend () -> Boolean): Boolean {
    // retries at one and three minutes can both fall inside a five-minute server cooldown
    val regularRetries = 2
    return attempt < regularRetries || attempt == regularRetries && isCoolingDown()
}
