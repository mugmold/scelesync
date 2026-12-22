package app.scelesync.calendar

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.scelesync.SceleApplication
import app.scelesync.data.LocalStorageException

internal fun enqueueCalendarSync(app: SceleApplication, account: Long) {
    if (!app.deadlineCalendar.needsSync(account) || !app.deadlineCalendar.hasPermission()) return
    val work = OneTimeWorkRequestBuilder<DeadlineCalendarWorker>()
        .setInputData(workDataOf(CalendarAccount to account))
        .build()
    WorkManager.getInstance(app).enqueueUniqueWork("deadline-calendar-$account", ExistingWorkPolicy.REPLACE, work)
}

class DeadlineCalendarWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val account = inputData.getLong(CalendarAccount, -1)
        if (account < 0) return Result.success()
        val app = applicationContext as SceleApplication
        return try {
            app.deadlineCalendar.sync(account)
            Result.success()
        } catch (_: SecurityException) {
            Result.success()
        } catch (_: IllegalStateException) {
            if (runAttemptCount < 2) Result.retry() else Result.failure()
        } catch (_: LocalStorageException) {
            if (runAttemptCount < 2) Result.retry() else Result.failure()
        }
    }
}

private const val CalendarAccount = "account"
