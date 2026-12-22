package app.scelesync

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.scelesync.data.Course
import app.scelesync.data.CourseContentRepository
import app.scelesync.data.CourseReadRequest
import app.scelesync.data.CourseReading
import app.scelesync.data.DashboardRepository
import app.scelesync.data.DashboardSnapshot
import app.scelesync.data.deadlinesWithExtensions
import app.scelesync.data.FULL_SYNC_INTERVAL_MINUTES
import app.scelesync.data.LocalStorageException
import app.scelesync.data.PreviewImage
import app.scelesync.data.SceleClient
import app.scelesync.data.SceleException
import app.scelesync.data.SceleFailure
import app.scelesync.data.RefreshSchedule
import app.scelesync.data.SceleSession
import app.scelesync.data.SceleSessionRepository
import app.scelesync.data.SavedCourseReading
import app.scelesync.data.SubmissionCheck
import app.scelesync.data.SubmissionStatus
import app.scelesync.data.SubmissionTarget
import app.scelesync.data.SyncBreakdown
import app.scelesync.data.SyncSectionStatus
import app.scelesync.data.canTrackPersonalWork
import app.scelesync.data.courseSyncStatus
import app.scelesync.data.hasDifferentStudentRoster
import app.scelesync.data.isFresh
import app.scelesync.data.refreshRetryAt
import app.scelesync.data.retainVerifiedSubmission
import app.scelesync.data.stopsFurtherSync
import app.scelesync.data.syncStatus
import app.scelesync.data.takingCourses
import app.scelesync.data.withDueDateChangesFrom
import app.scelesync.data.withCourseDeadlines
import app.scelesync.data.withDeadlines
import app.scelesync.updates.BackgroundUpdates
import app.scelesync.updates.ReminderDates
import java.time.Instant
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class SceleViewModel(
    private val client: SceleClient,
    private val sessions: SceleSessionRepository,
    private val dashboard: DashboardRepository,
    private val content: CourseContentRepository,
    private val updates: BackgroundUpdates,
) : ViewModel() {
    private data class SyncAttempt(
        val state: SceleUiState.SignedIn,
        val error: SceleException? = null,
        val deadlines: SyncSectionStatus = SyncSectionStatus.NotChecked,
        val roster: SyncSectionStatus = SyncSectionStatus.NotChecked,
    ) {
        val failure get() = error?.failure
    }

    private val mutableState = MutableStateFlow<SceleUiState>(SceleUiState.Restoring())
    val state = mutableState.asStateFlow()
    @Volatile private var session: SceleSession? = null

    private var restoreRetryAt: Instant? = null
    private var workSchedule = RefreshSchedule()
    private var newsSchedule = RefreshSchedule()
    private var fullSyncSchedule = RefreshSchedule(FULL_SYNC_INTERVAL_MINUTES * 60)
    private val outlineSchedules = mutableMapOf<Long, RefreshSchedule>()
    private val courseDeadlineSchedules = mutableMapOf<Long, RefreshSchedule>()
    private val courseDeadlineTimes = mutableMapOf<Long, Instant>()
    private val gradeSchedules = mutableMapOf<Long?, RefreshSchedule>()
    private val submissionSchedules = mutableMapOf<SubmissionTarget, RefreshSchedule>()
    private var appliedUpdate: BackgroundUpdates.SavedUpdate? = null

    init {
        viewModelScope.launch {
            updates.run.collect { run ->
                if (run.sessionExpired && session != null && updates.sessionExpired) {
                    clearOutsideRefresh(R.string.error_expired)
                } else {
                    applyBackgroundRun()
                }
            }
        }
        restore()
    }

    fun retryRestore(force: Boolean) {
        val current = mutableState.value as? SceleUiState.Restoring ?: return
        if (current.error == null) return

        val due = restoreRetryAt?.let { !Instant.now().isBefore(it) } == true
        if (force || due) restore()
    }

    fun signIn(username: String, password: String) {
        val current = mutableState.value as? SceleUiState.SignedOut ?: return
        if (current.busy || username.isBlank() || password.isEmpty()) return

        mutableState.value = SceleUiState.SignedOut(busy = true)
        viewModelScope.launch {
            updates.snapshotLock.withLock {
                try {
                    val (active, snapshot) = sessions.signIn(username, password)
                    updates.prepareSignInPrompt()
                    restoreInbox(active.account.id)
                    startSession(active, snapshot)
                } catch (error: SceleException) {
                    mutableState.value = SceleUiState.SignedOut(error = error.failure.message)
                } catch (_: LocalStorageException) {
                    mutableState.value = SceleUiState.SignedOut(error = R.string.error_storage)
                }
            }
            refresh(force = false)
        }
    }

    fun refresh(force: Boolean) = refreshDashboard(DashboardSyncScope.Dashboard, force)

    fun refreshDeadlines(force: Boolean) = refreshDashboard(DashboardSyncScope.Deadlines, force)

    private fun refreshDashboard(scope: DashboardSyncScope, force: Boolean) {
        applyBackgroundRun()
        val current = mutableState.value as? SceleUiState.SignedIn ?: return
        val active = session ?: return
        if (current.isSyncing) return

        val now = Instant.now()
        val plan = dashboardSyncPlan(
            scope, force,
            deadlinesDue = workSchedule.isDue(current.syncedAt.takeUnless { current.partial || current.error != null }, now),
            announcementsDue = newsSchedule.isDue(
                current.announcementsSyncedAt.takeUnless { current.news.firstPagePartial || current.announcementsError != null }, now,
            ),
            fullSyncDue = fullSyncSchedule.isDue(
                current.dashboardSyncedAt.takeUnless {
                    current.lastFullSyncFailed || current.courses.any { course ->
                        course.id !in current.courseOutlines && course.id !in current.courseOutlineErrors
                    }
                }, now,
            ),
        )
        if (!plan.hasWork) return

        val cached = current.syncedAt != null || current.announcementsSyncedAt != null ||
            current.courses.isNotEmpty() || current.announcements.isNotEmpty()
        val visible = force || !cached
        val loading = current.copy(busy = visible, backgroundSync = !visible)
        launchRefresh(loading) { syncDashboard(active, loading, plan) }
    }

    fun markInboxEntryRead(id: String) {
        val active = session ?: return
        viewModelScope.launch {
            try {
                updates.markInboxEntryRead(active.account.id, id) { session === active }
            } catch (_: LocalStorageException) {
                // keep the entry unread if the local change could not be saved
            }
        }
    }

    fun readInbox() {
        val active = session ?: return
        viewModelScope.launch {
            try {
                updates.loadInbox(active.account.id, markAllRead = true) { session === active }
            } catch (_: LocalStorageException) {
                // retain the visible history if the local change could not be saved
            }
        }
    }

    fun refreshSubmission(target: SubmissionTarget, deadlineKey: String?) {
        val active = session ?: return
        if (!updates.snapshotLock.tryLock()) return
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                applyBackgroundRun()
                val current = state.value as? SceleUiState.SignedIn ?: return@launch
                if (session !== active || current.courses.none { it.id == target.courseId && !it.isTeaching }) return@launch
                val schedule = submissionSchedules.getOrPut(target) { RefreshSchedule() }
                val lastCheck = current.submissions[target]?.checkedAt
                if (!schedule.isDue(lastCheck, Instant.now())) return@launch
                mutableState.value = current.copy(checkingSubmission = true)
                val response = try {
                    client.submission(active.token, active.account.id, target)
                } catch (error: SceleException) {
                    schedule.record(false, error)
                    if (error.failure == SceleFailure.SESSION_EXPIRED) {
                        if (session === active) clearSession(R.string.error_expired)
                        return@launch
                    }
                    if (error.failure != SceleFailure.ACCESS_DENIED) {
                        val latest = state.value as? SceleUiState.SignedIn ?: return@launch
                        if (session === active) mutableState.value = latest.copy(submissionErrors = latest.submissionErrors + target)
                        return@launch
                    }
                    SubmissionCheck(SubmissionStatus.UNKNOWN, Instant.now())
                }
                schedule.record(true)
                val check = response.retainVerifiedSubmission(current.submissions[target])
                val latest = state.value as? SceleUiState.SignedIn ?: return@launch
                if (session !== active) return@launch
                val updated = latest.copy(
                    submissions = latest.submissions + (target to check),
                    submissionErrors = latest.submissionErrors - target,
                )
                if (deadlineKey != null) {
                    val previousExtension = latest.submissions[target]?.extensionDue
                    val deadline = if (previousExtension == check.extensionDue) null
                    else updated.toSnapshot(active.account).deadlinesWithExtensions().firstOrNull { it.key == deadlineKey }
                    updates.reconcileSubmission(deadlineKey, check, deadline?.let { ReminderDates(it.dueAt, it.opensAt) })
                }
                mutableState.value = saveUpdatedSnapshot(active, latest, updated)
            } finally {
                val latest = state.value as? SceleUiState.SignedIn
                if (session === active && latest?.checkingSubmission == true) {
                    mutableState.value = latest.copy(checkingSubmission = false)
                }
                updates.snapshotLock.unlock()
            }
        }
    }

    fun refreshCourseOutline(courseId: Long, force: Boolean) {
        applyBackgroundRun()
        val active = session ?: return
        val current = state.value as? SceleUiState.SignedIn ?: return
        if (current.isSyncing) return
        val course = current.courses.firstOrNull { it.id == courseId } ?: return

        val now = Instant.now()
        val lastOutline = current.courseOutlines[courseId]?.syncedAt
        val outlineSchedule = outlineSchedules.getOrPut(courseId) { RefreshSchedule() }
        val deadlineSchedule = courseDeadlineSchedules.getOrPut(courseId) { RefreshSchedule() }
        val lastDeadlines = listOfNotNull(courseDeadlineTimes[courseId], current.syncedAt.takeUnless { current.partial }).maxOrNull()
        val refreshOutline = force || outlineSchedule.isDue(lastOutline, now)
        val refreshDeadlines = !course.isTeaching && (force || deadlineSchedule.isDue(lastDeadlines, now))
        if (!refreshOutline && !refreshDeadlines) return

        val showProgress = force || lastOutline == null
        val loading = current.copy(
            busy = showProgress, backgroundSync = !showProgress, detailRefresh = DetailRefresh.CourseContents(courseId),
        )
        launchRefresh(loading) {
            val outline = if (refreshOutline) syncCourseOutline(active, loading, courseId) ?: return@launchRefresh
            else SyncAttempt(loading)
            if (session !== active) return@launchRefresh

            val deadlines = if (refreshDeadlines && !outline.failure.stopsFurtherSync() &&
                outline.failure != SceleFailure.ACCESS_DENIED
            ) syncCourseDeadlines(active, outline.state, course) ?: return@launchRefresh
            else SyncAttempt(outline.state, outline.error)
            if (session !== active) return@launchRefresh

            val completed = deadlines.state.copy(busy = false, backgroundSync = false, detailRefresh = null)
            val saved = saveUpdatedSnapshot(active, current, completed, courseDeadlineId = courseId.takeIf { refreshDeadlines })
            if (session !== active) return@launchRefresh

            if (refreshOutline) outlineSchedule.record(courseId !in saved.courseOutlineErrors, outline.error)
            if (refreshDeadlines) {
                val success = deadlines.deadlines == SyncSectionStatus.Updated && courseId !in saved.courseDeadlineErrors
                deadlineSchedule.record(success, deadlines.error)
                if (success) courseDeadlineTimes[courseId] = Instant.now()
            }
            mutableState.value = saved
        }
    }

    private suspend fun syncCourseDeadlines(
        active: SceleSession, current: SceleUiState.SignedIn, course: Course,
    ): SyncAttempt? {
        return try {
            val before = current.toSnapshot(active.account)
            val work = dashboard.refreshCourseDeadlines(active.token, before, course)
            if (session !== active) return null
            val updated = before.withCourseDeadlines(course.id, work)
            val errors = if (work.partial) {
                current.courseDeadlineErrors + (course.id to (work.error?.failure?.message ?: R.string.course_deadlines_incomplete))
            } else current.courseDeadlineErrors - course.id

            updates.reconcileForegroundReminders(before, updated, work, course.id)
            SyncAttempt(current.copy(
                assignments = updated.assignments,
                calendarSchedules = updated.calendarSchedules,
                submissions = updated.submissions,
                courseDeadlineErrors = errors,
                courseDeadlinesSynced = if (work.partial) current.courseDeadlinesSynced else current.courseDeadlinesSynced + course.id,
                retryHintAt = if (work.partial) TimeSource.Monotonic.markNow() else current.retryHintAt,
            ), work.error, work.syncStatus())
        } catch (error: SceleException) {
            if (session !== active) return null
            if (error.failure == SceleFailure.SESSION_EXPIRED) {
                clearSession(R.string.error_expired)
                null
            } else {
                SyncAttempt(current.copy(
                    courseDeadlineErrors = current.courseDeadlineErrors + (course.id to error.failure.message),
                    retryHintAt = TimeSource.Monotonic.markNow(),
                ), error)
            }
        }
    }

    fun refreshSearchIndex() {
        applyBackgroundRun()
        val active = session ?: return
        val current = state.value as? SceleUiState.SignedIn ?: return
        if (current.isSyncing) return

        val now = Instant.now()
        val due = current.courses.filter { course ->
            val lastSaved = current.courseOutlines[course.id]?.syncedAt
            outlineSchedules[course.id]?.isDue(lastSaved, now) ?: !lastSaved.isFresh(now)
        }
        if (due.isEmpty()) return
        launchRefresh(current.copy(backgroundSync = true)) {
            var refreshed = current.copy(backgroundSync = true)
            val attempts = mutableMapOf<Long, SceleException?>()
            for (course in due) {
                if (session !== active) return@launchRefresh
                val attempt = syncCourseOutline(active, refreshed, course.id) ?: return@launchRefresh
                refreshed = attempt.state
                attempts[course.id] = attempt.error
                if (attempt.failure.stopsFurtherSync()) break
            }
            if (session !== active) return@launchRefresh
            val saved = saveUpdatedSnapshot(active, current, refreshed.copy(backgroundSync = false))
            if (session !== active) return@launchRefresh
            attempts.forEach { (id, error) ->
                outlineSchedules.getOrPut(id) { RefreshSchedule() }.record(id !in saved.courseOutlineErrors, error)
            }
            mutableState.value = saved
        }
    }

    fun refreshGrades(courseId: Long?, force: Boolean) {
        applyBackgroundRun()
        val active = session ?: return
        val current = state.value as? SceleUiState.SignedIn ?: return
        if (current.isSyncing || courseId != null && current.courses.none { it.id == courseId && !it.isTeaching }) return

        val report = current.gradeReports[courseId]
        val lastSaved = if (courseId == null) current.gradeOverview?.syncedAt else report?.syncedAt
        val metadataMissing = report?.hasCategoryMetadata == false
        val schedule = gradeSchedules.getOrPut(courseId) { RefreshSchedule() }
        if (!force && !schedule.isDue(lastSaved.takeUnless { metadataMissing }, Instant.now())) return

        val showProgress = force || lastSaved == null
        val loading = current.copy(
            busy = showProgress, backgroundSync = !showProgress, detailRefresh = courseId?.let { DetailRefresh.GradeReport(it) },
        )
        launchRefresh(loading) {
            val labelsOnly = !force && metadataMissing && lastSaved.isFresh()
            val attempt = syncGrades(active, current, courseId, labelsOnly) ?: return@launchRefresh
            if (session !== active) return@launchRefresh
            val saved = saveUpdatedSnapshot(active, current, attempt.state.copy(busy = false, backgroundSync = false, detailRefresh = null))
            if (session !== active) return@launchRefresh
            val hasMetadata = saved.gradeReports[courseId]?.hasCategoryMetadata != false
            schedule.record(courseId !in saved.gradeErrors && hasMetadata, attempt.error)
            mutableState.value = saved
        }
    }

    private suspend fun syncGrades(
        active: SceleSession,
        current: SceleUiState.SignedIn,
        courseId: Long?,
        labelsOnly: Boolean = false,
    ): SyncAttempt? = try {
        val updated = if (courseId == null) {
            current.copy(gradeOverview = dashboard.refreshGradeOverview(active.token, active.account.id, current.courses))
        } else {
            val cached = current.gradeReports[courseId].takeIf { labelsOnly }
            val report = dashboard.refreshGradeReport(active.token, active.account.id, courseId, cached)
            if (session === active && !labelsOnly) updates.reconcileGradeNotifications(courseId, report)
            current.copy(gradeReports = current.gradeReports + (courseId to report))
        }
        SyncAttempt(updated.copy(gradeErrors = updated.gradeErrors - courseId))
    } catch (error: SceleException) {
        if (session !== active) {
            null
        } else if (error.failure == SceleFailure.SESSION_EXPIRED) {
            clearSession(R.string.error_expired)
            null
        } else {
            val denied = error.failure == SceleFailure.ACCESS_DENIED
            if (denied && courseId != null) updates.reconcileGradeNotifications(courseId, null)
            SyncAttempt(current.copy(
                gradeErrors = current.gradeErrors + (courseId to error.failure.message),
                retryHintAt = TimeSource.Monotonic.markNow(),
                gradeOverview = current.gradeOverview.takeUnless { denied && courseId == null },
                gradeReports = if (denied && courseId != null) current.gradeReports - courseId else current.gradeReports,
            ), error)
        }
    }

    private suspend fun syncCourseOutline(
        active: SceleSession,
        current: SceleUiState.SignedIn,
        courseId: Long,
    ): SyncAttempt? = try {
        val outline = client.courseOutline(active.token, courseId)
        if (session !== active) {
            null
        } else {
            val updated = current.copy(
                courseOutlines = current.courseOutlines + (courseId to outline),
                courseOutlineErrors = current.courseOutlineErrors - courseId,
            )
            updates.reconcileCourseReminderAccess(
                current.toSnapshot(active.account), updated.toSnapshot(active.account), courseId,
            )
            mutableState.value = updated
            content.retainActivities(active.account.id, courseId, outline.readableModuleIds)
            SyncAttempt(updated)
        }
    } catch (error: SceleException) {
        if (session !== active) {
            null
        } else if (error.failure == SceleFailure.SESSION_EXPIRED) {
            clearSession(R.string.error_expired)
            null
        } else {
            val denied = error.failure == SceleFailure.ACCESS_DENIED
            val updated = current.copy(
                courseOutlines = if (denied) current.courseOutlines - courseId else current.courseOutlines,
                courseOutlineErrors = current.courseOutlineErrors + (courseId to error.failure.message),
                retryHintAt = TimeSource.Monotonic.markNow(),
            )
            if (denied) {
                mutableState.value = updated
                content.retainActivities(active.account.id, courseId, emptySet())
            }
            SyncAttempt(updated, error)
        }
    }

    suspend fun savedCourseReading(request: CourseReadRequest): SavedCourseReading? {
        val active = session ?: return null
        return content.saved(active.account.id, request) { session === active && canRead(request) }
    }

    suspend fun fetchCourseReading(
        request: CourseReadRequest,
        force: Boolean,
        onSyncing: () -> Unit,
    ): CourseReading? {
        val active = session ?: throw SceleException(SceleFailure.SESSION_EXPIRED)
        return try {
            content.fetch(active.token, active.account.id, request, force, onSyncing) { session === active && canRead(request) }
        } catch (error: SceleException) {
            if (error.failure == SceleFailure.SESSION_EXPIRED && session === active) {
                clearOutsideRefresh(R.string.error_expired)
            }
            throw error
        }
    }

    private fun canRead(request: CourseReadRequest): Boolean {
        val signedIn = state.value as? SceleUiState.SignedIn ?: return false
        if (signedIn.courses.none { it.id == request.courseId }) return false
        return request.moduleId in signedIn.courseOutlines[request.courseId]?.readableModuleIds.orEmpty()
    }

    suspend fun loadPreviewImage(url: String): PreviewImage? {
        val active = session ?: return null
        return content.loadImage(active.token, active.account.id, url) { session === active }
    }

    fun loadMoreAnnouncements() {
        applyBackgroundRun()
        val current = mutableState.value as? SceleUiState.SignedIn ?: return
        val active = session ?: return
        if (current.isSyncing || current.news.forum == null || current.news.nextPage == null) return

        launchRefresh(current.copy(loadingMoreAnnouncements = true)) {
            try {
                val news = dashboard.loadMoreAnnouncements(active.token, current.news)
                if (session !== active) return@launchRefresh
                val updated = current.copy(news = news, loadMoreError = null)
                val saved = saveUpdatedSnapshot(active, current, updated)
                if (session === active) mutableState.value = saved
            } catch (error: SceleException) {
                if (session !== active) return@launchRefresh
                if (error.failure == SceleFailure.SESSION_EXPIRED) {
                    clearSession(R.string.error_expired)
                } else {
                    mutableState.value = current.copy(
                        loadMoreError = error.failure.message,
                        retryHintAt = TimeSource.Monotonic.markNow(),
                    )
                }
            }
        }
    }

    private fun launchRefresh(loading: SceleUiState.SignedIn, refresh: suspend () -> Unit) {
        if (!updates.snapshotLock.tryLock()) return
        mutableState.value = loading
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                refresh()
            } finally {
                updates.snapshotLock.unlock()
            }
        }
    }

    private fun applyBackgroundRun() {
        val current = mutableState.value as? SceleUiState.SignedIn ?: return
        val run = updates.run.value
        val result = run.result
        if (result == null || result === appliedUpdate || result.token != session?.token) {
            if (current.checkingUpdates != run.running) mutableState.value = current.copy(checkingUpdates = run.running)
            return
        }

        appliedUpdate = result
        val snapshot = result.snapshot
        val ids = snapshot.courses.mapTo(HashSet(), Course::id)
        val studentIds = snapshot.courses.takingCourses.mapTo(HashSet(), Course::id)
        if (!snapshot.partial && snapshot.syncedAt != current.syncedAt) workSchedule.record(true)
        val refreshedGrades = snapshot.gradeReports.keys.filter { snapshot.gradeReports[it] != current.gradeReports[it] }.toSet()
        val overviewRefreshed = snapshot.gradeOverview != current.gradeOverview
        val newsRefreshed = snapshot.announcementsSyncedAt != current.announcementsSyncedAt ||
            snapshot.news != current.news.firstPageOnly()
        val refreshedOutlines = snapshot.courseOutlines.filter { (id, outline) ->
            current.courseOutlines[id]?.syncedAt != outline.syncedAt
        }.keys
        if (newsRefreshed && !snapshot.news.firstPagePartial) newsSchedule.record(true)
        if (snapshot.dashboardSyncedAt != current.dashboardSyncedAt) fullSyncSchedule.record(true)
        else if (snapshot.lastFullSyncFailed && !current.lastFullSyncFailed) fullSyncSchedule.record(false)
        refreshedOutlines.forEach { outlineSchedules[it]?.record(true) }
        refreshedGrades.forEach { gradeSchedules[it]?.record(true) }
        if (overviewRefreshed) gradeSchedules[null]?.record(true)
        outlineSchedules.keys.retainAll(ids)
        courseDeadlineSchedules.keys.retainAll(studentIds)
        courseDeadlineTimes.keys.retainAll(studentIds)
        gradeSchedules.keys.removeAll { it != null && it !in studentIds }
        submissionSchedules.keys.removeAll { it.courseId !in studentIds }
        content.retainCourseSchedules(ids)

        mutableState.value = current.copy(
            courses = snapshot.courses,
            assignments = snapshot.assignments,
            calendarSchedules = snapshot.calendarSchedules,
            courseOutlines = snapshot.courseOutlines,
            courseOutlineErrors = current.courseOutlineErrors.filterKeys { it in ids && it !in refreshedOutlines },
            syncedAt = snapshot.syncedAt,
            courseDeadlineErrors = if (!snapshot.partial && snapshot.syncedAt != current.syncedAt) emptyMap()
            else current.courseDeadlineErrors.filterKeys { it in studentIds },
            dashboardSyncedAt = snapshot.dashboardSyncedAt,
            lastFullSyncFailed = snapshot.lastFullSyncFailed,
            syncBreakdown = snapshot.syncBreakdown,
            news = if (newsRefreshed) current.news.withSyncedFirstPage(snapshot.news) else current.news,
            announcementsSyncedAt = snapshot.announcementsSyncedAt,
            announcementsError = current.announcementsError.takeUnless { newsRefreshed && !snapshot.news.firstPagePartial },
            partial = snapshot.partial,
            error = current.error.takeIf { snapshot.partial || snapshot.syncedAt == current.syncedAt },
            gradeOverview = snapshot.gradeOverview,
            gradeReports = snapshot.gradeReports,
            submissions = snapshot.submissions,
            dueDateChanges = snapshot.dueDateChanges,
            submissionErrors = current.submissionErrors.filterTo(HashSet()) {
                it.courseId in studentIds && snapshot.submissions[it]?.checkedAt == current.submissions[it]?.checkedAt
            },
            gradeErrors = current.gradeErrors.filterKeys { id ->
                if (id == null) !overviewRefreshed else id in studentIds && id !in refreshedGrades
            },
            checkingUpdates = run.running,
        )
    }

    fun signOut() {
        when (val current = mutableState.value) {
            is SceleUiState.Restoring -> if (current.error == null) return
            is SceleUiState.SignedIn -> if (current.hasForegroundSync) return
            is SceleUiState.SignedOut -> return
        }
        viewModelScope.launch { clearOutsideRefresh() }
    }

    private suspend fun clearOutsideRefresh(message: Int? = null) = withContext(NonCancellable) {
        session = null
        mutableState.value = SceleUiState.Restoring()
        updates.setEnabled(false)
        updates.snapshotLock.withLock { clearSession(message) }
    }

    private fun restore() {
        restoreRetryAt = null
        mutableState.value = SceleUiState.Restoring()
        viewModelScope.launch {
            try {
                val credentials = sessions.savedCredentials()
                if (credentials == null) {
                    if (updates.settings.value.enabled || updates.settings.value.showGradeValues) {
                        updates.snapshotLock.withLock { updates.clearAccount() }
                    }
                    mutableState.value = SceleUiState.SignedOut()
                } else {
                    val earlierUpdate = updates.run.value.result
                    if (updates.sessionExpired) throw SceleException(SceleFailure.SESSION_EXPIRED)
                    val restored = sessions.restore(credentials)
                    val active = restored.session
                    val archive = if (credentials.accountId == null) {
                        updates.snapshotLock.withLock {
                            if (updates.sessionExpired) throw SceleException(SceleFailure.SESSION_EXPIRED)
                            sessions.migrateLegacy(restored)
                        }
                    } else restored.snapshot

                    restoreInbox(active.account.id)
                    if (updates.sessionExpired) throw SceleException(SceleFailure.SESSION_EXPIRED)
                    val latest = updates.run.value.result
                    val snapshot = latest?.takeIf { it !== earlierUpdate && it.token == active.token }?.snapshot ?: archive
                    startSession(active, snapshot)
                }
            } catch (error: SceleException) {
                if (error.failure == SceleFailure.SESSION_EXPIRED) {
                    clearOutsideRefresh(R.string.error_expired)
                } else {
                    restoreRetryAt = refreshRetryAt(error)
                    mutableState.value = SceleUiState.Restoring(error.failure.message)
                }
            } catch (_: LocalStorageException) {
                mutableState.value = SceleUiState.Restoring(R.string.error_storage)
            }
            refresh(force = false)
        }
    }

    private suspend fun restoreInbox(accountId: Long) {
        try {
            updates.loadInbox(accountId)
        } catch (_: LocalStorageException) {
            // inbox storage failure does not prevent access to courses
        }
    }

    private fun startSession(active: SceleSession, saved: DashboardSnapshot?) {
        val run = updates.run.value
        session = active
        appliedUpdate = run.result
        mutableState.value = (saved ?: DashboardSnapshot(active.account, emptyList(), emptyList(), null, partial = false))
            .toSignedIn(checkingUpdates = run.running)
        updates.schedule()
    }

    private suspend fun syncDashboard(
        active: SceleSession,
        current: SceleUiState.SignedIn,
        plan: DashboardSyncPlan,
    ) {
        val work = if (plan.refreshDeadlines) syncAssignments(active, current) ?: return else SyncAttempt(current)
        if (session !== active) return

        val rosterChanged = work.state.courses.hasDifferentStudentRoster(current.courses)
        val news = when {
            !plan.refreshAnnouncements -> SyncAttempt(work.state)
            work.failure.stopsFurtherSync() -> SyncAttempt(
                work.state.copy(announcementsError = work.state.error),
                work.error,
            )
            else -> syncAnnouncements(active, work.state) ?: return
        }

        var refreshed = news.state
        val outlineAttempts = mutableMapOf<Long, SceleException?>()
        var blocked = work.failure.stopsFurtherSync() || news.failure.stopsFurtherSync()
        val gradesDue = !plan.reuseFreshLists || rosterChanged || !refreshed.gradeOverview?.syncedAt.isFresh() ||
            null in refreshed.gradeErrors
        val grades = if (plan.refreshOtherLists && gradesDue && session === active && !blocked) {
            syncGrades(active, refreshed, null) ?: return
        } else null
        if (grades != null) {
            refreshed = grades.state
            blocked = grades.failure.stopsFurtherSync()
        }

        if (plan.refreshOtherLists && !blocked) {
            for (course in refreshed.courses) {
                if (session !== active) return
                val id = course.id
                if (plan.reuseFreshLists && refreshed.courseOutlines[id]?.syncedAt.isFresh() &&
                    id !in refreshed.courseOutlineErrors
                ) continue
                val attempt = syncCourseOutline(active, refreshed, id) ?: return
                refreshed = attempt.state
                outlineAttempts[id] = attempt.error
                if (attempt.failure.stopsFurtherSync()) {
                    blocked = true
                    break
                }
            }
        }

        val gradeAttempts = mutableMapOf<Long, SceleException?>()
        if (plan.refreshOtherLists && !blocked) {
            for (course in refreshed.courses.filter(Course::canTrackPersonalWork)) {
                if (session !== active) return
                val id = course.id
                val cached = refreshed.gradeReports[id]
                if (plan.reuseFreshLists && cached?.syncedAt.isFresh() && id !in refreshed.gradeErrors) continue
                val attempt = syncGrades(active, refreshed, id) ?: return
                refreshed = attempt.state
                gradeAttempts[id] = attempt.error
                if (attempt.failure.stopsFurtherSync()) {
                    blocked = true
                    break
                }
            }
        }

        val completed = if (plan.refreshOtherLists) {
            val reportCourses = refreshed.courses.filter(Course::canTrackPersonalWork)
            val outlines = refreshed.courses.map { course ->
                val id = course.id
                when {
                    id in outlineAttempts -> if (outlineAttempts[id] == null) SyncSectionStatus.Updated else SyncSectionStatus.Failed
                    plan.reuseFreshLists && id !in refreshed.courseOutlineErrors &&
                        refreshed.courseOutlines[id]?.syncedAt.isFresh() -> SyncSectionStatus.Updated
                    else -> SyncSectionStatus.NotChecked
                }
            }
            val reports = reportCourses.map { course ->
                val id = course.id
                when {
                    id in gradeAttempts -> when (gradeAttempts[id]?.failure) {
                        null, SceleFailure.ACCESS_DENIED -> SyncSectionStatus.Updated
                        else -> SyncSectionStatus.Failed
                    }
                    plan.reuseFreshLists && id !in refreshed.gradeErrors &&
                        refreshed.gradeReports[id]?.syncedAt.isFresh() -> SyncSectionStatus.Updated
                    else -> SyncSectionStatus.NotChecked
                }
            }
            val overviewStatus = when {
                grades != null -> if (grades.error == null) SyncSectionStatus.Updated else SyncSectionStatus.Failed
                plan.reuseFreshLists && !gradesDue -> SyncSectionStatus.Updated
                else -> SyncSectionStatus.NotChecked
            }
            val breakdown = SyncBreakdown(
                deadlines = when {
                    plan.refreshDeadlines -> work.deadlines
                    work.state.error == null && !work.state.partial && work.state.syncedAt != null -> SyncSectionStatus.Updated
                    else -> SyncSectionStatus.NotChecked
                },
                courses = courseSyncStatus(
                    if (!plan.refreshDeadlines && work.state.syncedAt != null) SyncSectionStatus.Updated else work.roster,
                    outlines,
                ),
                announcements = when {
                    plan.refreshAnnouncements && work.failure.stopsFurtherSync() -> SyncSectionStatus.NotChecked
                    news.error != null || news.state.announcementsError != null -> SyncSectionStatus.Failed
                    news.state.news.firstPagePartial -> SyncSectionStatus.Partial
                    news.state.announcementsSyncedAt != null -> SyncSectionStatus.Updated
                    else -> SyncSectionStatus.NotChecked
                },
                grades = SyncSectionStatus.aggregate(listOf(overviewStatus) + reports),
            )
            plan.recordFullSync(refreshed, breakdown, Instant.now())
        } else refreshed

        if (session !== active) return
        val saved = saveUpdatedSnapshot(active, current, completed.copy(busy = false, backgroundSync = false))
        if (session !== active) return
        if (plan.refreshDeadlines) workSchedule.record(saved.error == null && !saved.partial, work.error)
        if (plan.refreshAnnouncements) newsSchedule.record(saved.announcementsError == null && !saved.news.firstPagePartial, news.error)
        if (plan.refreshOtherLists) {
            val errors = listOf(work.error, news.error, grades?.error) + outlineAttempts.values + gradeAttempts.values
            fullSyncSchedule.record(!saved.lastFullSyncFailed, errors.firstOrNull { it?.failure.stopsFurtherSync() }
                ?: errors.firstOrNull { it != null })
        }
        for ((id, error) in gradeAttempts) {
            gradeSchedules.getOrPut(id) { RefreshSchedule() }.record(id !in saved.gradeErrors, error)
        }
        for ((id, error) in outlineAttempts) {
            outlineSchedules.getOrPut(id) { RefreshSchedule() }.record(id !in saved.courseOutlineErrors, error)
        }
        if (grades != null) {
            gradeSchedules.getOrPut(null) { RefreshSchedule() }.record(null !in saved.gradeErrors, grades.error)
        }
        mutableState.value = if ((plan.refreshOtherLists && saved.lastFullSyncFailed) || saved.error != null || saved.partial ||
            saved.announcementsError != null || saved.news.firstPagePartial
        ) {
            saved.copy(retryHintAt = TimeSource.Monotonic.markNow())
        } else {
            saved
        }
    }

    private suspend fun syncAnnouncements(
        active: SceleSession,
        current: SceleUiState.SignedIn,
    ): SyncAttempt? {
        return try {
            val news = dashboard.refreshAnnouncements(active.token, current.news)
            SyncAttempt(current.copy(
                news = news,
                announcementsSyncedAt = if (news.firstPagePartial) current.announcementsSyncedAt else Instant.now(),
                announcementsError = null,
                loadMoreError = null,
            ))
        } catch (error: SceleException) {
            if (session !== active) return null
            if (error.failure == SceleFailure.SESSION_EXPIRED) {
                clearSession(R.string.error_expired)
                return null
            }
            SyncAttempt(current.copy(announcementsError = error.failure.message), error)
        }
    }

    private suspend fun syncAssignments(
        active: SceleSession,
        current: SceleUiState.SignedIn,
    ): SyncAttempt? {
        var loading = current
        var enrollmentChecked = false
        return try {
            val before = current.toSnapshot(active.account)
            val enrolled = dashboard.refreshCourses(active.token, before)
            if (session !== active) return null
            enrollmentChecked = true
            val enrolledIds = enrolled.courses.mapTo(HashSet(), Course::id)
            val studentIds = enrolled.courses.takingCourses.mapTo(HashSet(), Course::id)
            loading = current.copy(
                courses = enrolled.courses,
                assignments = enrolled.assignments,
                calendarSchedules = enrolled.calendarSchedules,
                gradeOverview = enrolled.gradeOverview,
                gradeReports = enrolled.gradeReports,
                submissions = enrolled.submissions,
                submissionErrors = current.submissionErrors.filterTo(HashSet()) { it.courseId in studentIds },
                gradeErrors = current.gradeErrors.filterKeys { it == null || it in studentIds },
                courseOutlines = enrolled.courseOutlines,
                courseOutlineErrors = current.courseOutlineErrors.filterKeys { it in enrolledIds },
            )
            mutableState.value = loading
            outlineSchedules.keys.retainAll(enrolledIds)
            courseDeadlineSchedules.keys.retainAll(studentIds)
            courseDeadlineTimes.keys.retainAll(studentIds)
            gradeSchedules.keys.removeAll { it != null && it !in studentIds }
            submissionSchedules.keys.removeAll { it.courseId !in studentIds }
            if (current.courses.takingCourses.any { it.id !in studentIds }) updates.reconcileEnrolledNotifications(studentIds)
            content.retainCourses(active.account.id, enrolledIds)
            if (session !== active) return null

            val work = dashboard.refreshDeadlines(active.token, enrolled)
            if (session !== active) return null
            val updated = enrolled.withDeadlines(work)
            val refreshed = loading.copy(
                assignments = updated.assignments,
                calendarSchedules = updated.calendarSchedules,
                syncedAt = updated.syncedAt,
                courseDeadlineErrors = if (updated.partial) loading.courseDeadlineErrors.filterKeys { it in studentIds } else emptyMap(),
                partial = updated.partial,
                submissions = updated.submissions,
                error = work.error?.failure?.message,
            )
            updates.reconcileForegroundReminders(before, updated, work)
            SyncAttempt(refreshed, work.error, work.syncStatus(), roster = SyncSectionStatus.Updated)
        } catch (error: SceleException) {
            if (session !== active) return null
            if (error.failure == SceleFailure.SESSION_EXPIRED) {
                clearSession(R.string.error_expired)
                null
            } else {
                SyncAttempt(
                    loading.copy(partial = loading.partial || enrollmentChecked, error = error.failure.message),
                    error,
                    deadlines = if (enrollmentChecked) SyncSectionStatus.Failed else SyncSectionStatus.NotChecked,
                    roster = if (enrollmentChecked) SyncSectionStatus.Updated else SyncSectionStatus.Failed,
                )
            }
        }
    }

    private suspend fun saveUpdatedSnapshot(
        active: SceleSession,
        previous: SceleUiState.SignedIn,
        state: SceleUiState.SignedIn,
        courseDeadlineId: Long? = null,
    ): SceleUiState.SignedIn {
        val before = previous.toSnapshot(active.account)
        val snapshot = state.toSnapshot(active.account).withDueDateChangesFrom(before)
        if (snapshot == before) return state

        val updated = state.copy(dueDateChanges = snapshot.dueDateChanges)
        return try {
            dashboard.save(snapshot)
            updated
        } catch (_: LocalStorageException) {
            updated.withCacheWriteError(previous, courseDeadlineId)
        }
    }

    private suspend fun clearSession(message: Int? = null) = withContext(NonCancellable) {
        session = null
        mutableState.value = SceleUiState.Restoring()
        restoreRetryAt = null
        workSchedule = RefreshSchedule()
        newsSchedule = RefreshSchedule()
        fullSyncSchedule = RefreshSchedule(FULL_SYNC_INTERVAL_MINUTES * 60)
        gradeSchedules.clear()
        submissionSchedules.clear()
        appliedUpdate = null
        outlineSchedules.clear()
        courseDeadlineSchedules.clear()
        courseDeadlineTimes.clear()
        updates.setEnabled(false)
        try {
            sessions.signOut()
            updates.clearAccount()
            content.resetRefreshSchedules()
            mutableState.value = SceleUiState.SignedOut(error = message)
        } catch (_: LocalStorageException) {
            mutableState.value = SceleUiState.Restoring(R.string.error_storage)
        }
    }

    private val SceleFailure.message: Int
        get() = when (this) {
            SceleFailure.CREDENTIALS -> R.string.error_credentials
            SceleFailure.SESSION_EXPIRED -> R.string.error_expired
            SceleFailure.ACCESS_DENIED -> R.string.error_access
            else -> R.string.error_service
        }
}
