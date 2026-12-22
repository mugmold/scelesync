package app.scelesync.updates

import android.content.Context
import androidx.core.content.edit
import app.scelesync.SceleApplication
import app.scelesync.data.Course
import app.scelesync.data.CourseGradeReport
import app.scelesync.data.DashboardSnapshot
import app.scelesync.data.deadlinesWithExtensions
import app.scelesync.data.Deadline
import app.scelesync.data.DeadlineSyncResult
import app.scelesync.data.LocalStorageException
import app.scelesync.data.SceleException
import app.scelesync.data.SceleFailure
import app.scelesync.data.SubmissionCheck
import app.scelesync.data.SubmissionStatus
import app.scelesync.data.canTrackPersonalWork
import app.scelesync.data.courseDeadlines
import app.scelesync.data.isFresh
import app.scelesync.data.refreshCourseAccess
import app.scelesync.data.stopsFurtherSync
import app.scelesync.data.submissionTarget
import app.scelesync.data.syncDeadlines
import app.scelesync.data.takingCourses
import app.scelesync.data.withCourses
import app.scelesync.data.withDeadlines
import app.scelesync.data.withSubmissionExtension
import app.scelesync.widget.refreshDeadlineWidgets
import java.time.Duration
import java.time.Instant
import java.util.UUID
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
    val reminders: Boolean,
    val reminderWindows: Set<ReminderWindow>,
    val discussionWindows: Set<ReminderWindow>,
    val mutedCourseIds: Set<Long>,
) {
    val enabled get() = generation != null
    val notificationsActive get() = enabled && systemAllowed
    fun windowsFor(module: String) = reminderWindowsFor(module, reminderWindows, discussionWindows)
}

internal class BackgroundUpdates(private val app: SceleApplication) {
    private val preferences = app.getSharedPreferences("scele-update-settings", Context.MODE_PRIVATE)
    private val notifications = UpdateNotifications(app)
    private val baselineStore = UpdateBaselineStore(app.noBackupFilesDir)
    private val inbox = NotificationInbox(app.noBackupFilesDir)
    private val reminderScanner = DeadlineReminderScanner(app.client, notifications::clearReminder)
    val history = inbox.history
    private val scheduler = UpdateWorkScheduler(app)
    private val mutableSettings = MutableStateFlow(
        UpdateSettings(
            generation = preferences.getString(GENERATION, null),
            showGradeValues = preferences.getBoolean(SHOW_GRADES, false),
            systemAllowed = notifications.allowed(),
            reminders = preferences.getBoolean(DEADLINE_REMINDERS, true),
            reminderWindows = preferences.getStringSet(REMINDER_WINDOWS, null)?.let { saved ->
                ReminderWindow.entries.filterTo(linkedSetOf()) { it.name in saved }
            } ?: DefaultReminderWindows,
            discussionWindows = preferences.getStringSet(DISCUSSION_WINDOWS, null)?.let { saved ->
                DiscussionReminderWindows.filterTo(linkedSetOf()) { it.name in saved }
            } ?: DiscussionReminderWindows,
            mutedCourseIds = preferences.getStringSet(MUTED_COURSES, null).orEmpty().mapNotNullTo(HashSet(), String::toLongOrNull),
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
            scheduler.cancelAll()
            notifications.clear()
        }
    }

    fun setShowGradeValues(show: Boolean) {
        if (show == settings.value.showGradeValues) return
        preferences.edit { putBoolean(SHOW_GRADES, show) }
        mutableSettings.value = settings.value.copy(showGradeValues = show)
        if (!show) notifications.clearGrades()
    }

    fun setReminders(enabled: Boolean) {
        if (enabled == settings.value.reminders) return
        preferences.edit { putBoolean(DEADLINE_REMINDERS, enabled) }
        mutableSettings.value = settings.value.copy(reminders = enabled)
        if (enabled) enqueueReminderCheck(Instant.now()) else {
            scheduler.cancelReminders()
            notifications.clearReminders()
        }
    }

    fun setReminderWindow(window: ReminderWindow, enabled: Boolean, discussion: Boolean = false) {
        if (discussion && window !in DiscussionReminderWindows) return
        val state = settings.value
        val current = if (discussion) state.discussionWindows else state.reminderWindows
        val selected = if (enabled) current + window else current - window
        if (selected == current) return
        preferences.edit {
            putStringSet(if (discussion) DISCUSSION_WINDOWS else REMINDER_WINDOWS, selected.mapTo(HashSet()) { it.name })
        }
        mutableSettings.value = if (discussion) state.copy(discussionWindows = selected) else state.copy(reminderWindows = selected)
        scheduler.cancelReminders()
        enqueueReminderCheck(Instant.now())
    }

    fun setCourseMuted(courseId: Long, muted: Boolean) {
        val state = settings.value
        val courses = if (muted) state.mutedCourseIds + courseId else state.mutedCourseIds - courseId
        if (courses == state.mutedCourseIds) return
        preferences.edit { putStringSet(MUTED_COURSES, courses.mapTo(HashSet(), Long::toString)) }
        mutableSettings.value = state.copy(mutedCourseIds = courses)
        if (muted) notifications.clearCourse(courseId)
        else enqueueReminderCheck(Instant.now())
    }

    suspend fun loadInbox(
        accountId: Long,
        markAllRead: Boolean = false,
        isCurrentAccount: () -> Boolean = { true },
    ) = inbox.load(accountId, markAllRead, isCurrentAccount)

    suspend fun markInboxEntryRead(accountId: Long, id: String, isCurrentAccount: () -> Boolean) =
        inbox.markRead(accountId, id, isCurrentAccount)

    fun reconcileSubmission(key: String, check: SubmissionCheck, dates: ReminderDates? = null) {
        if (check.status == SubmissionStatus.SUBMITTED) {
            notifications.clearReminder(key)
        } else if (dates != null) {
            notifications.reconcileReminders { mapOf(key to dates) }
        }
    }

    fun reconcileForegroundReminders(before: DashboardSnapshot, after: DashboardSnapshot, work: DeadlineSyncResult) {
        if (!settings.value.enabled || !settings.value.reminders) return
        val enrolled = after.courses.takingCourses.mapTo(HashSet()) { it.id }
        reconcileReminderSchedules(before, after, enrolled, work.verifiedScopes(enrolled))
    }

    fun reconcileCourseReminderAccess(before: DashboardSnapshot, after: DashboardSnapshot, courseId: Long) {
        if (!settings.value.enabled || !settings.value.reminders) return
        val verified = DeadlineSource.entries.mapTo(HashSet()) { DeadlineScope(courseId, it) }
        reconcileReminderSchedules(before, after, after.courses.takingCourses.mapTo(HashSet()) { it.id }, verified)
    }

    private fun reconcileReminderSchedules(
        before: DashboardSnapshot,
        after: DashboardSnapshot,
        enrolled: Set<Long>,
        verified: Set<DeadlineScope>,
    ) {
        notifications.reconcileReminders {
            verifiedReminderDates(before.deadlinesWithExtensions(), after.deadlinesWithExtensions(), enrolled, verified)
        }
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

        scheduler.scheduleSync(generation)
    }

    suspend fun clearAccount() {
        setEnabled(false)
        setShowGradeValues(false)
        setReminders(true)
        preferences.edit { remove(REMINDER_WINDOWS).remove(DISCUSSION_WINDOWS).remove(MUTED_COURSES) }
        mutableSettings.value = settings.value.copy(
            reminderWindows = DefaultReminderWindows, discussionWindows = DiscussionReminderWindows, mutedCourseIds = emptySet(),
        )
        mutableRun.value = Run()
        inbox.reset()
        baselineStore.clear()
    }

    suspend fun sync(generation: String, remindersOnly: Boolean = false): Boolean = withContext(Dispatchers.Main.immediate) {
        if (!canRun(generation)) return@withContext true
        if (remindersOnly && !settings.value.reminders) return@withContext true
        if (!snapshotLock.tryLock()) return@withContext false

        mutableRun.value = run.value.copy(running = true)
        try {
            syncSnapshot(generation, remindersOnly)
        } catch (error: SceleException) {
            if (error.failure == SceleFailure.SESSION_EXPIRED) {
                if (settings.value.generation == generation) {
                    preferences.edit { putString(EXPIRED_GENERATION, generation) }
                    notifications.clear()
                    mutableRun.value = run.value.copy(sessionExpired = true)
                    refreshDeadlineWidgets(app)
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

    private suspend fun syncSnapshot(generation: String, remindersOnly: Boolean): Boolean {
        val session = app.sessions.read() ?: return true
        val token = session.token
        val saved = try {
            app.dashboardCache.read(session)
        } catch (_: LocalStorageException) {
            null
        }
        if (remindersOnly) return saved?.let { syncCachedReminders(token, generation, it) } ?: true
        val client = app.client
        requireEnabled(generation)
        val account = saved?.account ?: client.account(token)
        inbox.load(account.id)
        val before = saved ?: DashboardSnapshot(account, emptyList(), emptyList(), null, partial = false)
        val now = Instant.now()
        val cachedWork = before.syncedAt.isFresh(now) && !before.partial
        requireEnabled(generation)
        val roster = if (cachedWork) before.courses else client.courses(token, account.id)
        val courses = client.refreshCourseAccess(token, account.id, roster, before.courses, now) {
            requireEnabled(generation)
        }
        var snapshot = before.withCourses(courses)
        val enrolled = courses.mapTo(HashSet()) { it.id }
        val students = courses.takingCourses
        val studentIds = students.mapTo(HashSet(), Course::id)
        val eligible = students.filter(Course::canTrackPersonalWork).mapTo(HashSet(), Course::id)
        val workFresh = cachedWork && studentIds == before.courses.takingCourses.mapTo(HashSet(), Course::id)
        val previousBaseline = baselineStore.read(generation)
        var baseline = previousBaseline.retainCourses(studentIds)
        val changes = mutableListOf<SceleUpdate>()
        var retry = false
        var blocked = false

        val verified = if (workFresh) {
            verifiedDeadlineScopes(studentIds, studentIds, studentIds)
        } else {
            val work = client.syncDeadlines(
                token, students, snapshot.assignments, snapshot.calendarSchedules,
                checkActive = { requireEnabled(generation) },
            )
            snapshot = snapshot.withDeadlines(work)
            retry = work.partial
            blocked = work.error?.failure.stopsFurtherSync()
            work.verifiedScopes(studentIds)
        }
        if (settings.value.reminders) reconcileReminderSchedules(before, snapshot, studentIds, verified)
        val verifiedForUpdates = verified.filterTo(HashSet()) { it.courseId in eligible }
        if (verifiedForUpdates.isNotEmpty()) {
            val deadlines = courseDeadlines(courses, snapshot.assignments, snapshot.calendarSchedules, snapshot.courseOutlines)
                .filter { it.scope in verifiedForUpdates }
            val (updated, found) = baseline.checkDeadlines(
                deadlines.map { it.withSubmissionExtension(snapshot.submissions[it.submissionTarget]) },
                verifiedForUpdates,
                verifiedAt = snapshot.syncedAt.takeIf { workFresh } ?: Instant.now(),
            )
            baseline = updated
            changes += found
            if (settings.value.reminders && !blocked) {
                val reminders = scanReminders(
                    token, generation, snapshot, deadlines,
                    changedKeys = found.mapTo(HashSet(), SceleUpdate.DeadlineChanged::key),
                )
                snapshot = snapshot.copy(submissions = reminders.statuses)
                retry = retry || reminders.retry
                blocked = reminders.retry
                scheduleNextReminder(deadlines, reminders)
            }
        }

        val grades = if (blocked) null else client.syncGrades(token, snapshot, baseline, now) {
            requireEnabled(generation)
        }
        if (grades != null) {
            snapshot = grades.snapshot
            baseline = grades.baseline
            changes += grades.updates
            retry = retry || grades.retry
        }
        requireEnabled(generation)
        notifications.reconcileGrades(studentIds, grades?.verified.orEmpty(), grades?.deniedCourses.orEmpty())
        if (snapshot != before) {
            withContext(NonCancellable) {
                app.dashboardCache.write(snapshot)
                mutableRun.value = run.value.copy(result = SavedUpdate(token, snapshot))
                if (before.courses.any { it.id !in enrolled }) app.readerCache.retainCourses(account.id, enrolled)
            }
        }

        withContext(NonCancellable) {
            requireEnabled(generation)
            notifications.reconcileDeadlines(
                baseline.removedDeadlineKeysFrom(previousBaseline), baseline.changedOpeningTimesFrom(previousBaseline),
            )
            deliver(account.id, generation, changes)
            if (baseline != previousBaseline) baselineStore.write(generation, baseline)
        }
        return !retry
    }

    private suspend fun syncCachedReminders(token: String, generation: String, snapshot: DashboardSnapshot): Boolean {
        val staleBefore = Instant.now().minus(Duration.ofMinutes(30))
        val allFresh = !snapshot.partial && snapshot.syncedAt?.let { it >= staleBefore } == true
        val baseline = if (allFresh) null else baselineStore.read(generation)
        val courses = snapshot.courses.filter(Course::canTrackPersonalWork)
        val deadlines = courseDeadlines(courses, snapshot.assignments, snapshot.calendarSchedules, snapshot.courseOutlines)
            .filter { deadline -> allFresh || baseline?.verifiedDeadlinesAt?.get(deadline.scope)?.let { it >= staleBefore } == true }
        if (deadlines.isEmpty()) return true
        inbox.load(snapshot.account.id)
        val result = scanReminders(token, generation, snapshot, deadlines)
        requireEnabled(generation)
        withContext(NonCancellable) {
            if (result.statuses != snapshot.submissions) {
                val saved = snapshot.copy(submissions = result.statuses)
                app.dashboardCache.write(saved)
                mutableRun.value = run.value.copy(result = SavedUpdate(token, saved))
            }
            scheduleNextReminder(deadlines, result)
        }
        return !result.retry
    }

    private suspend fun deliver(accountId: Long, generation: String, changes: List<SceleUpdate>) {
        for (update in changes) {
            requireEnabled(generation)
            if (update.courseId in settings.value.mutedCourseIds) continue
            if (update is SceleUpdate.DeadlineReminder) {
                val selected = settings.value.windowsFor(update.module)
                if (!settings.value.reminders || update.delivery.window !in selected || !update.delivery.isActive(Instant.now())) continue
            }
            val reminder = (update as? SceleUpdate.DeadlineReminder)?.delivery
            val inboxId = UUID.randomUUID().toString()
            val message = notifications.post(update, generation, settings.value.showGradeValues, inboxId) ?: throw UpdatesPaused()
            val postedAt = Instant.now()
            inbox.append(accountId, InboxEntry(inboxId, postedAt, message, reminder?.copy(postedAt = postedAt)))
        }
    }

    private fun scheduleNextReminder(deadlines: List<Deadline>, scan: ReminderScan) {
        val now = Instant.now()
        if (scan.moreDue) enqueueReminderCheck(now.plusSeconds(60))
        val current = settings.value
        val next = deadlines.filter { it.supportsReminder && it.course.id !in current.mutedCourseIds }.mapNotNull { deadline ->
            val windows = current.windowsFor(deadline.module)
            deadline.withSubmissionExtension(scan.statuses[deadline.submissionTarget]).nextReminderAt(now, windows)
        }.minOrNull() ?: return
        if (next <= now.plus(Duration.ofMinutes(30))) enqueueReminderCheck(next)
    }

    private fun enqueueReminderCheck(at: Instant) {
        val generation = settings.value.generation ?: return
        if (!settings.value.reminders || !canRun(generation)) return
        scheduler.scheduleReminder(generation, at)
    }

    private suspend fun scanReminders(
        token: String,
        generation: String,
        snapshot: DashboardSnapshot,
        deadlines: List<Deadline>,
        changedKeys: Set<String> = emptySet(),
    ): ReminderScan {
        val previous = history.value.asReversed().mapNotNull(InboxEntry::reminder).associateBy(ReminderDelivery::deadlineKey)
        val eligibleDeadlines = deadlines.filter { it.course.id !in settings.value.mutedCourseIds }
        val batch = ReminderBatch(eligibleDeadlines, snapshot.submissions, previous, changedKeys)
        return reminderScanner.scan(token, snapshot.account.id, batch, activeWindows = { module ->
            requireEnabled(generation)
            settings.value.takeIf(UpdateSettings::reminders)?.windowsFor(module)
        }) { update ->
            withContext(NonCancellable) { deliver(snapshot.account.id, generation, listOf(update)) }
        }
    }

    private class UpdatesPaused : Exception()

    companion object {
        private const val GENERATION = "update_generation"
        private const val EXPIRED_GENERATION = "expired_generation"
        private const val PROMPT_DISMISSED = "notification_prompt_dismissed"
        private const val SHOW_GRADES = "show_grade_values"
        private const val DEADLINE_REMINDERS = "deadline_reminders"
        private const val REMINDER_WINDOWS = "reminder_windows"
        private const val DISCUSSION_WINDOWS = "discussion_reminder_windows"
        private const val MUTED_COURSES = "muted_courses"
    }
}

private fun DeadlineSyncResult.verifiedScopes(enrolled: Set<Long>) =
    verifiedDeadlineScopes(assignmentCourses, quizCourses, if (calendarVerified) enrolled else emptySet())

private fun verifiedDeadlineScopes(assignments: Set<Long>, quizzes: Set<Long>, calendar: Set<Long>): Set<DeadlineScope> =
    buildSet {
        assignments.forEach { add(DeadlineScope(it, DeadlineSource.ASSIGNMENT)) }
        quizzes.forEach { add(DeadlineScope(it, DeadlineSource.QUIZ)) }
        calendar.forEach { add(DeadlineScope(it, DeadlineSource.CALENDAR)) }
    }
