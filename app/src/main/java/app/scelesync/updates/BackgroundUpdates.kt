package app.scelesync.updates

import android.content.Context
import androidx.core.content.edit
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.scelesync.SceleApplication
import app.scelesync.data.CourseGradeReport
import app.scelesync.data.DashboardSnapshot
import app.scelesync.data.LocalStorageException
import app.scelesync.data.SceleException
import app.scelesync.data.SceleFailure
import app.scelesync.data.courseDeadlines
import app.scelesync.data.isFresh
import app.scelesync.data.stopsFurtherSync
import app.scelesync.data.syncDeadlines
import app.scelesync.data.withCourses
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

internal data class UpdateSettings(
    val generation: String?,
    val showGradeValues: Boolean,
    val systemAllowed: Boolean,
) {
    val enabled get() = generation != null
}

internal class BackgroundUpdates(private val app: SceleApplication) {
    private val preferences = app.getSharedPreferences("scele-update-settings", Context.MODE_PRIVATE)
    private val notifications = UpdateNotifications(app)
    private val baselineStore = UpdateBaselineStore(app.noBackupFilesDir)
    private val scheduler by lazy { WorkManager.getInstance(app) }
    private val mutableSettings = MutableStateFlow(
        UpdateSettings(
            generation = preferences.getString(GENERATION, null),
            showGradeValues = preferences.getBoolean(SHOW_GRADES, false),
            systemAllowed = notifications.allowed(),
        )
    )
    val settings = mutableSettings.asStateFlow()
    private var startupPromptConsumed = false

    // both refresh paths update the same encrypted snapshot
    val snapshotLock = Mutex()
    private val mutableRun = MutableStateFlow(Run())
    val run = mutableRun.asStateFlow()

    data class Run(
        val running: Boolean = false,
        val result: SavedUpdate? = null,
        val sessionExpired: Boolean = false,
    )
    class SavedUpdate(val token: String, val snapshot: DashboardSnapshot)

    val sessionExpired: Boolean
        get() = settings.value.generation?.let { it == preferences.getString(EXPIRED_GENERATION, null) } == true

    fun prepareSignInPrompt() {
        startupPromptConsumed = false
    }

    fun consumeStartupPrompt(): Boolean {
        if (startupPromptConsumed) return false
        startupPromptConsumed = true
        return !preferences.getBoolean(PROMPT_DISMISSED, false) &&
            (!settings.value.enabled || !settings.value.systemAllowed)
    }

    fun dismissStartupPrompt() {
        preferences.edit { putBoolean(PROMPT_DISMISSED, true) }
    }

    fun refreshPermission() {
        val previous = settings.value
        val allowed = notifications.allowed()
        if (allowed == previous.systemAllowed) return

        mutableSettings.value = previous.copy(systemAllowed = allowed)
        if (allowed) schedule()
    }

    fun setEnabled(enable: Boolean) {
        if (enable == settings.value.enabled) return
        if (enable) notifications.createChannel()
        val generation = if (enable) UUID.randomUUID().toString() else null
        preferences.edit {
            putString(GENERATION, generation)
            remove(EXPIRED_GENERATION)
        }
        mutableSettings.value = settings.value.copy(generation = generation, systemAllowed = notifications.allowed())
        if (enable) schedule() else {
            scheduler.cancelUniqueWork(UPDATE_WORK)
            notifications.clear()
        }
    }

    fun setShowGradeValues(show: Boolean) {
        if (show == settings.value.showGradeValues) return
        preferences.edit { putBoolean(SHOW_GRADES, show) }
        mutableSettings.value = settings.value.copy(showGradeValues = show)
        if (!show) notifications.clearGrades()
    }

    fun reconcileGradeNotifications(courseId: Long, report: CourseGradeReport?) {
        if (!settings.value.enabled) return
        if (report == null) notifications.reconcileGrades(null, emptyMap(), denied = setOf(courseId))
        else notifications.reconcileGrades(null, mapOf(courseId to report.publishedGradeValues()))
    }

    fun reconcileEnrolledNotifications(enrolled: Set<Long>) {
        if (settings.value.enabled) notifications.reconcileGrades(enrolled, emptyMap())
    }

    fun schedule() {
        val generation = settings.value.generation ?: return
        if (!canRun(generation)) return

        val work = PeriodicWorkRequestBuilder<SceleUpdatesWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .setInputData(workDataOf(GENERATION to generation))
            .build()
        scheduler.enqueueUniquePeriodicWork(UPDATE_WORK, ExistingPeriodicWorkPolicy.KEEP, work)
    }

    suspend fun clearAccount() {
        setEnabled(false)
        setShowGradeValues(false)
        mutableRun.value = Run()
        baselineStore.clear()
    }

    suspend fun sync(generation: String): Boolean = withContext(Dispatchers.Main.immediate) {
        if (!canRun(generation)) return@withContext true
        if (!snapshotLock.tryLock()) return@withContext false

        mutableRun.value = run.value.copy(running = true)
        try {
            syncSnapshot(generation)
        } catch (error: SceleException) {
            if (error.failure == SceleFailure.SESSION_EXPIRED) {
                if (settings.value.generation == generation) {
                    preferences.edit { putString(EXPIRED_GENERATION, generation) }
                    notifications.clear()
                    mutableRun.value = run.value.copy(sessionExpired = true)
                }
                true
            } else {
                false
            }
        } catch (_: LocalStorageException) {
            false
        } catch (_: UpdatesPaused) {
            true
        } finally {
            mutableRun.value = run.value.copy(running = false)
            snapshotLock.unlock()
        }
    }

    private fun canRun(generation: String): Boolean =
        settings.value.generation == generation && !sessionExpired && notifications.allowed()

    private fun requireEnabled(generation: String) {
        if (!canRun(generation)) throw UpdatesPaused()
    }

    private suspend fun syncSnapshot(generation: String): Boolean {
        val token = app.sessions.read() ?: return true
        val saved = try {
            app.dashboardCache.read(token)
        } catch (_: LocalStorageException) {
            null
        }
        val client = app.client
        requireEnabled(generation)
        val account = saved?.account ?: client.account(token)
        val before = saved ?: DashboardSnapshot(account, emptyList(), emptyList(), null, partial = false)
        val now = Instant.now()
        val workFresh = before.syncedAt.isFresh(now) && !before.partial
        requireEnabled(generation)
        val courses = if (workFresh) before.courses else client.courses(token, account.id)
        var snapshot = before.withCourses(courses)
        val enrolled = courses.mapTo(HashSet()) { it.id }
        val previousBaseline = baselineStore.read(generation)
        var baseline = previousBaseline.retainCourses(enrolled)
        val changes = mutableListOf<SceleUpdate>()
        var retry = false
        var blocked = false
        var assignmentCourses = enrolled.takeIf { workFresh }.orEmpty()
        var quizCourses = assignmentCourses
        var calendarCourses = assignmentCourses

        if (!workFresh) {
            val work = client.syncDeadlines(
                token, courses, snapshot.assignments, snapshot.calendarSchedules,
                checkActive = { requireEnabled(generation) },
            )
            snapshot = snapshot.copy(
                assignments = work.assignments,
                calendarSchedules = work.calendar,
                syncedAt = if (work.partial) snapshot.syncedAt else Instant.now(),
                partial = work.partial,
            )
            assignmentCourses = work.assignmentCourses
            quizCourses = work.quizCourses
            if (work.calendarVerified) calendarCourses = enrolled
            retry = work.partial
            blocked = work.error?.failure.stopsFurtherSync()
        }
        val verified = buildSet {
            assignmentCourses.forEach { add(DeadlineScope(it, DeadlineSource.ASSIGNMENT)) }
            quizCourses.forEach { add(DeadlineScope(it, DeadlineSource.QUIZ)) }
            calendarCourses.forEach { add(DeadlineScope(it, DeadlineSource.CALENDAR)) }
        }
        if (verified.isNotEmpty()) {
            val deadlines = courseDeadlines(courses, snapshot.assignments, snapshot.calendarSchedules, snapshot.courseOutlines)
            val (updated, found) = baseline.checkDeadlines(deadlines, verified)
            baseline = updated
            changes += found
        }

        val reports = snapshot.gradeReports.toMutableMap()
        val verifiedGrades = mutableMapOf<Long, Map<Long, String>>()
        val deniedGradeCourses = mutableSetOf<Long>()
        if (!blocked) {
            for (course in courses) {
                requireEnabled(generation)
                val previous = reports[course.id]
                val report = try {
                    if (previous != null && previous.syncedAt.isFresh(now)) {
                        previous
                    } else {
                        client.gradeReport(token, account.id, course.id, includeCategories = false)
                    }
                } catch (error: SceleException) {
                    when (error.failure) {
                        SceleFailure.SESSION_EXPIRED -> throw error
                        SceleFailure.ACCESS_DENIED -> {
                            reports.remove(course.id)
                            deniedGradeCourses += course.id
                            baseline = baseline.copy(grades = baseline.grades - course.id)
                        }
                        else -> {
                            retry = true
                            if (error.failure.stopsFurtherSync()) {
                                blocked = true
                                break
                            }
                        }
                    }
                    continue
                }
                val withCategories = if (!report.hasCategoryMetadata && previous?.hasCategoryMetadata == true &&
                    previous.items.map { it.categoryId to it.categoryInstanceId } ==
                    report.items.map { it.categoryId to it.categoryInstanceId }
                ) {
                    report.copy(categories = previous.categories, hasCategoryMetadata = true)
                } else if (!report.hasCategoryMetadata) {
                    requireEnabled(generation)
                    client.loadGradeCategories(token, account.id, course.id, report)
                } else {
                    report
                }
                reports[course.id] = withCategories
                verifiedGrades[course.id] = withCategories.publishedGradeValues()
                val (updated, found) = baseline.checkGrades(course.id, course.title, withCategories)
                baseline = updated
                changes += found
            }
        }
        var overview = snapshot.gradeOverview
        if (!blocked && !overview?.syncedAt.isFresh(now)) {
            requireEnabled(generation)
            try {
                val fresh = client.gradeOverview(token, account.id)
                overview = fresh.copy(totals = fresh.totals.filterKeys(enrolled::contains))
            } catch (error: SceleException) {
                when (error.failure) {
                    SceleFailure.SESSION_EXPIRED -> throw error
                    SceleFailure.ACCESS_DENIED -> overview = null
                    else -> retry = true
                }
            }
        }
        snapshot = snapshot.copy(gradeReports = reports, gradeOverview = overview)
        requireEnabled(generation)
        notifications.reconcileGrades(enrolled, verifiedGrades, deniedGradeCourses)
        if (snapshot != before) {
            withContext(NonCancellable) {
                app.dashboardCache.write(token, snapshot)
                mutableRun.value = run.value.copy(result = SavedUpdate(token, snapshot))
                if (before.courses.any { it.id !in enrolled }) app.readerCache.retainCourses(enrolled)
            }
        }

        withContext(NonCancellable) {
            requireEnabled(generation)
            notifications.reconcileDeadlines(
                baseline.removedDeadlineKeysFrom(previousBaseline), baseline.changedOpeningTimesFrom(previousBaseline),
            )
            val showGradeValues = settings.value.showGradeValues
            for (update in changes) {
                if (!notifications.post(update, generation, showGradeValues)) throw UpdatesPaused()
            }
            if (baseline != previousBaseline) baselineStore.write(generation, baseline)
        }
        return !retry
    }

    private class UpdatesPaused : Exception()

    companion object {
        const val GENERATION = "update_generation"
        private const val EXPIRED_GENERATION = "expired_generation"
        private const val PROMPT_DISMISSED = "notification_prompt_dismissed"
        private const val SHOW_GRADES = "show_grade_values"
        private const val UPDATE_WORK = "scele-background-updates"
    }
}

class SceleUpdatesWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val generation = inputData.getString(BackgroundUpdates.GENERATION) ?: return Result.success()
        val app = applicationContext as SceleApplication
        if (app.updates.sync(generation)) return Result.success()
        val retry = shouldRetryBackgroundUpdate(runAttemptCount) { app.client.isCoolingDown() }
        return if (retry) Result.retry() else Result.success()
    }
}

internal suspend fun shouldRetryBackgroundUpdate(attempt: Int, isCoolingDown: suspend () -> Boolean): Boolean {
    // retries at one and three minutes can both fall inside a five-minute server cooldown
    val regularRetries = 2
    return attempt < regularRetries || attempt == regularRetries && isCoolingDown()
}
