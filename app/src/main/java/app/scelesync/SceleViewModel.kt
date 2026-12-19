package app.scelesync

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.scelesync.data.Account
import app.scelesync.data.AnnouncementArchive
import app.scelesync.data.Assignment
import app.scelesync.data.CACHE_LIFETIME_SECONDS
import app.scelesync.data.CalendarSchedule
import app.scelesync.data.Course
import app.scelesync.data.CourseGradeReport
import app.scelesync.data.CourseOutline
import app.scelesync.data.CourseReadRequest
import app.scelesync.data.CourseReaderCache
import app.scelesync.data.CourseReading
import app.scelesync.data.DashboardCache
import app.scelesync.data.DashboardSnapshot
import app.scelesync.data.GradeOverview
import app.scelesync.data.LocalStorageException
import app.scelesync.data.PreviewImage
import app.scelesync.data.PreviewImageCache
import app.scelesync.data.PreviewImageResult
import app.scelesync.data.SceleClient
import app.scelesync.data.SceleException
import app.scelesync.data.SceleFailure
import app.scelesync.data.RefreshSchedule
import app.scelesync.data.SessionStore
import app.scelesync.data.SavedCourseReading
import app.scelesync.data.isFresh
import app.scelesync.data.refreshRetryAt
import app.scelesync.data.stopsFurtherSync
import app.scelesync.data.syncDeadlines
import app.scelesync.data.withCourses
import app.scelesync.updates.BackgroundUpdates
import java.time.Instant
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal sealed interface SceleUiState {
    data class Restoring(val error: Int? = null) : SceleUiState
    data class SignedOut(val busy: Boolean = false, val error: Int? = null) : SceleUiState
    data class SignedIn(
        val accountName: String,
        val courses: List<Course> = emptyList(),
        val assignments: List<Assignment> = emptyList(),
        val syncedAt: Instant? = null,
        val dashboardSyncedAt: Instant? = null,
        val busy: Boolean = true,
        val backgroundSync: Boolean = false,
        val checkingUpdates: Boolean = false,
        val partial: Boolean = false,
        val error: Int? = null,
        val news: AnnouncementArchive = AnnouncementArchive(),
        val announcementsSyncedAt: Instant? = null,
        val announcementsError: Int? = null,
        val loadingMoreAnnouncements: Boolean = false,
        val loadMoreError: Int? = null,
        val retryHintAt: TimeMark? = null,
        val courseOutlines: Map<Long, CourseOutline> = emptyMap(),
        val courseOutlineErrors: Map<Long, Int> = emptyMap(),
        val calendarSchedules: List<CalendarSchedule> = emptyList(),
        val gradeOverview: GradeOverview? = null,
        val gradeReports: Map<Long, CourseGradeReport> = emptyMap(),
        val gradeErrors: Map<Long?, Int> = emptyMap(),
    ) : SceleUiState {
        val isSyncing get() = hasForegroundSync || checkingUpdates
        val hasForegroundSync get() = busy || backgroundSync || loadingMoreAnnouncements
        val announcements get() = news.items
        val announcementsPartial get() = news.partial
    }
}

internal class SceleViewModel(
    private val client: SceleClient,
    private val store: SessionStore,
    private val cache: DashboardCache,
    private val readerCache: CourseReaderCache,
    private val imageCache: PreviewImageCache,
    private val updates: BackgroundUpdates,
) : ViewModel() {
    private class Session(val token: String, val account: Account)

    private data class SyncAttempt(
        val state: SceleUiState.SignedIn,
        val error: SceleException? = null,
    ) {
        val failure get() = error?.failure
    }

    private data class ReaderCheck(val nextCheck: Instant, val error: SceleException? = null)

    private val mutableState = MutableStateFlow<SceleUiState>(SceleUiState.Restoring())
    val state = mutableState.asStateFlow()
    @Volatile private var session: Session? = null

    private var restoreRetryAt: Instant? = null
    private var workSchedule = RefreshSchedule()
    private var newsSchedule = RefreshSchedule()
    private val outlineSchedules = mutableMapOf<Long, RefreshSchedule>()
    private val gradeSchedules = mutableMapOf<Long?, RefreshSchedule>()
    private val readerNextChecks = mutableMapOf<CourseReadRequest, ReaderCheck>()
    private val readerRefreshLock = Mutex()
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
                    val token = client.signIn(username.trim(), password)
                    val account = client.account(token)
                    store.write(token)
                    updates.prepareSignInPrompt()
                    startSession(token, account)
                } catch (error: SceleException) {
                    mutableState.value = SceleUiState.SignedOut(error = error.failure.message)
                } catch (_: LocalStorageException) {
                    mutableState.value = SceleUiState.SignedOut(error = R.string.error_storage)
                }
            }
            refresh(force = false)
        }
    }

    fun refresh(force: Boolean) {
        applyBackgroundRun()
        val current = mutableState.value as? SceleUiState.SignedIn ?: return
        val active = session ?: return
        if (current.isSyncing) return

        val now = Instant.now()
        val refreshWork = force || workSchedule.isDue(current.syncedAt, now)
        val refreshNews = force || newsSchedule.isDue(current.announcementsSyncedAt, now)
        if (!refreshWork && !refreshNews) return

        val cached = current.syncedAt != null || current.announcementsSyncedAt != null ||
            current.courses.isNotEmpty() || current.announcements.isNotEmpty()
        val visible = force || !cached
        val loading = current.copy(busy = visible, backgroundSync = !visible)
        launchRefresh(loading) { syncDashboard(active, loading, force, refreshWork, refreshNews) }
    }

    fun refreshCourseOutline(courseId: Long, force: Boolean) {
        applyBackgroundRun()
        val active = session ?: return
        val current = state.value as? SceleUiState.SignedIn ?: return
        if (current.isSyncing || current.courses.none { it.id == courseId }) return

        val lastSaved = current.courseOutlines[courseId]?.syncedAt
        val schedule = outlineSchedules.getOrPut(courseId) { RefreshSchedule() }
        if (!force && !schedule.isDue(lastSaved, Instant.now())) return

        val showProgress = force || lastSaved == null
        val loading = current.copy(busy = showProgress, backgroundSync = !showProgress)
        launchRefresh(loading) {
            val attempt = syncCourseOutline(active, loading, courseId) ?: return@launchRefresh
            if (session !== active) return@launchRefresh
            val completed = attempt.state.copy(busy = false, backgroundSync = false)
            val saved = saveUpdatedSnapshot(active, current, completed)
            if (session !== active) return@launchRefresh
            schedule.record(courseId !in saved.courseOutlineErrors, attempt.error)
            mutableState.value = saved
        }
    }

    fun refreshGrades(courseId: Long?, force: Boolean) {
        applyBackgroundRun()
        val active = session ?: return
        val current = state.value as? SceleUiState.SignedIn ?: return
        if (current.isSyncing || courseId != null && current.courses.none { it.id == courseId }) return

        val report = current.gradeReports[courseId]
        val lastSaved = if (courseId == null) current.gradeOverview?.syncedAt else report?.syncedAt
        val metadataMissing = report?.hasCategoryMetadata == false
        val schedule = gradeSchedules.getOrPut(courseId) { RefreshSchedule() }
        if (!force && !schedule.isDue(lastSaved.takeUnless { metadataMissing }, Instant.now())) return

        val showProgress = force || lastSaved == null
        launchRefresh(current.copy(busy = showProgress, backgroundSync = !showProgress)) {
            val labelsOnly = !force && metadataMissing && lastSaved.isFresh()
            val attempt = syncGrades(active, current, courseId, labelsOnly) ?: return@launchRefresh
            if (session !== active) return@launchRefresh
            val saved = saveUpdatedSnapshot(active, current, attempt.state.copy(busy = false, backgroundSync = false))
            if (session !== active) return@launchRefresh
            val hasMetadata = saved.gradeReports[courseId]?.hasCategoryMetadata != false
            schedule.record(courseId !in saved.gradeErrors && hasMetadata, attempt.error)
            mutableState.value = saved
        }
    }

    private suspend fun syncGrades(
        active: Session,
        current: SceleUiState.SignedIn,
        courseId: Long?,
        labelsOnly: Boolean = false,
    ): SyncAttempt? = try {
        val updated = if (courseId == null) {
            current.copy(gradeOverview = client.gradeOverview(active.token, active.account.id))
        } else {
            val cached = current.gradeReports[courseId]
            val report = if (labelsOnly && cached != null) {
                client.loadGradeCategories(active.token, active.account.id, courseId, cached)
            } else {
                client.gradeReport(active.token, active.account.id, courseId)
            }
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
        active: Session,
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
            mutableState.value = updated
            retainReaderAccess(courseId, outline.readableModuleIds)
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
                retainReaderAccess(courseId, emptySet())
            }
            SyncAttempt(updated, error)
        }
    }

    private suspend fun retainReaderAccess(courseId: Long, readable: Set<Long>) {
        readerNextChecks.keys.removeAll { it.courseId == courseId && it.moduleId !in readable }
        readerCache.retainActivities(courseId, readable)
    }

    suspend fun savedCourseReading(request: CourseReadRequest): SavedCourseReading? {
        val active = session ?: return null
        return readerCache.readForDisplay(active.token, request).takeIf { session === active && canRead(request) }
    }

    suspend fun fetchCourseReading(
        request: CourseReadRequest,
        force: Boolean,
        onSyncing: () -> Unit,
    ): CourseReading? = readerRefreshLock.withLock {
        val active = session ?: throw SceleException(SceleFailure.SESSION_EXPIRED)
        if (!canRead(request)) throw SceleException(SceleFailure.ACCESS_DENIED)

        val key = if (request is CourseReadRequest.Forum) request.copy(forumId = null) else request
        val paging = request is CourseReadRequest.Forum && request.page > 0
        val now = Instant.now()
        val check = readerNextChecks[key].takeUnless { paging }
        if (!force && check != null && check.nextCheck.isAfter(now)) {
            check.error?.let { throw it }
            return@withLock null
        }

        val entry = readerCache.read(active.token, request)
        if (session !== active || !canRead(request)) throw SceleException(SceleFailure.ACCESS_DENIED)
        if (!force && check == null && entry != null && entry.savedAt.isFresh(now)) {
            if (paging) return@withLock entry.reading
            readerNextChecks[key] = ReaderCheck(entry.savedAt.plusSeconds(CACHE_LIFETIME_SECONDS))
            return@withLock null
        }

        onSyncing()
        try {
            val reading = client.readCourseContent(active.token, request)
            if (session !== active || !canRead(request)) throw SceleException(SceleFailure.ACCESS_DENIED)

            val partial = when (reading) {
                is CourseReading.Forum -> reading.partial
                is CourseReading.Thread -> reading.partial
                is CourseReading.Page -> false
            }
            val saved = !partial && readerCache.write(active.token, request, reading) {
                session === active && canRead(request)
            }
            if (session !== active || !canRead(request)) throw SceleException(SceleFailure.ACCESS_DENIED)
            if (!paging) {
                val nextCheck = if (saved) Instant.now().plusSeconds(CACHE_LIFETIME_SECONDS) else refreshRetryAt(null)
                readerNextChecks[key] = ReaderCheck(nextCheck)
            }
            reading
        } catch (error: SceleException) {
            if (session === active) {
                if (!paging && canRead(request)) readerNextChecks[key] = ReaderCheck(refreshRetryAt(error), error)
                when (error.failure) {
                    SceleFailure.SESSION_EXPIRED -> clearOutsideRefresh(R.string.error_expired)
                    SceleFailure.ACCESS_DENIED -> {
                        if (request is CourseReadRequest.Forum) {
                            readerNextChecks.keys.removeAll { it is CourseReadRequest.Thread &&
                                it.courseId == request.courseId && it.moduleId == request.moduleId }
                        }
                        readerCache.forget(request)
                    }
                    else -> Unit
                }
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
        val cached = imageCache.read(active.token, url)
        if (session !== active) return null
        if (cached?.isFresh(Instant.now()) == true) return cached.image

        val result = client.previewImage(active.token, url)
        if (session !== active) return null
        val image = when (result) {
            is PreviewImageResult.Loaded -> {
                imageCache.write(active.token, url, result.image) { session === active }
                result.image
            }
            PreviewImageResult.Missing -> {
                imageCache.forget(active.token, url)
                null
            }
            PreviewImageResult.Unavailable -> cached?.image
        }
        return image.takeIf { session === active }
    }

    fun loadMoreAnnouncements() {
        applyBackgroundRun()
        val current = mutableState.value as? SceleUiState.SignedIn ?: return
        val active = session ?: return
        val forum = current.news.forum ?: return
        val nextPage = current.news.nextPage ?: return
        if (current.isSyncing) return

        launchRefresh(current.copy(loadingMoreAnnouncements = true)) {
            try {
                val page = client.announcementPage(active.token, forum, nextPage)
                if (session !== active) return@launchRefresh
                val updated = current.copy(news = current.news.append(page), loadMoreError = null)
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
        if (!snapshot.partial && snapshot.syncedAt != current.syncedAt) workSchedule.record(true)
        val refreshedGrades = snapshot.gradeReports.keys.filter { snapshot.gradeReports[it] != current.gradeReports[it] }.toSet()
        val overviewRefreshed = snapshot.gradeOverview != current.gradeOverview
        refreshedGrades.forEach { gradeSchedules[it]?.record(true) }
        if (overviewRefreshed) gradeSchedules[null]?.record(true)
        outlineSchedules.keys.retainAll(ids)
        gradeSchedules.keys.removeAll { it != null && it !in ids }
        readerNextChecks.keys.removeAll { it.courseId !in ids }

        mutableState.value = current.copy(
            courses = snapshot.courses,
            assignments = snapshot.assignments,
            calendarSchedules = snapshot.calendarSchedules,
            courseOutlines = snapshot.courseOutlines,
            courseOutlineErrors = current.courseOutlineErrors.filterKeys { it in ids },
            syncedAt = snapshot.syncedAt,
            partial = snapshot.partial,
            error = current.error.takeIf { snapshot.partial || snapshot.syncedAt == current.syncedAt },
            gradeOverview = snapshot.gradeOverview,
            gradeReports = snapshot.gradeReports,
            gradeErrors = current.gradeErrors.filterKeys { id ->
                if (id == null) !overviewRefreshed else id in ids && id !in refreshedGrades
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
                val token = store.read()
                if (token == null) {
                    if (updates.settings.value.enabled || updates.settings.value.showGradeValues) {
                        updates.snapshotLock.withLock { updates.clearAccount() }
                    }
                    mutableState.value = SceleUiState.SignedOut()
                } else {
                    val earlierUpdate = updates.run.value.result
                    val saved = try {
                        cache.read(token)
                    } catch (_: LocalStorageException) {
                        null
                    }
                    if (updates.sessionExpired) throw SceleException(SceleFailure.SESSION_EXPIRED)
                    val account = saved?.account ?: client.account(token)
                    if (updates.sessionExpired) throw SceleException(SceleFailure.SESSION_EXPIRED)

                    val latest = updates.run.value.result
                    val snapshot = latest?.takeIf { it !== earlierUpdate && it.token == token }?.snapshot ?: saved
                    startSession(token, account, snapshot)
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

    private fun startSession(token: String, account: Account, saved: DashboardSnapshot? = null) {
        val active = Session(token, account)
        val loading = SceleUiState.SignedIn(
            accountName = account.name,
            busy = false,
            checkingUpdates = updates.run.value.running,
            courses = saved?.courses.orEmpty(),
            assignments = saved?.assignments.orEmpty(),
            syncedAt = saved?.syncedAt,
            dashboardSyncedAt = saved?.dashboardSyncedAt,
            partial = saved?.partial ?: false,
            news = saved?.news ?: AnnouncementArchive(),
            announcementsSyncedAt = saved?.announcementsSyncedAt,
            courseOutlines = saved?.courseOutlines.orEmpty(),
            calendarSchedules = saved?.calendarSchedules.orEmpty(),
            gradeOverview = saved?.gradeOverview,
            gradeReports = saved?.gradeReports.orEmpty(),
        )
        session = active
        appliedUpdate = updates.run.value.result
        mutableState.value = loading
        updates.schedule()
    }

    private suspend fun syncDashboard(
        active: Session,
        current: SceleUiState.SignedIn,
        force: Boolean,
        refreshWork: Boolean,
        refreshNews: Boolean,
    ) {
        val work = if (refreshWork) syncAssignments(active, current) ?: return else SyncAttempt(current)
        if (session !== active) return

        val news = when {
            !refreshNews -> SyncAttempt(work.state)
            work.failure.stopsFurtherSync() -> SyncAttempt(
                work.state.copy(announcementsError = work.state.error),
                work.error,
            )
            else -> syncAnnouncements(active, work.state) ?: return
        }

        var refreshed = news.state
        val outlineAttempts = mutableMapOf<Long, SceleException?>()
        var blocked = work.failure.stopsFurtherSync() || news.failure.stopsFurtherSync()
        if (force && !blocked) {
            for (id in news.state.courseOutlines.keys + news.state.courseOutlineErrors.keys) {
                if (session !== active) return
                val attempt = syncCourseOutline(active, refreshed, id) ?: return
                refreshed = attempt.state
                outlineAttempts[id] = attempt.error
                if (attempt.failure.stopsFurtherSync()) {
                    blocked = true
                    break
                }
            }
        }

        val grades = if (force && session === active && !blocked) {
            syncGrades(active, refreshed, null) ?: return
        } else null
        if (grades != null) refreshed = grades.state

        val completed = if (refreshed.error == null && !refreshed.partial &&
            refreshed.announcementsError == null && !refreshed.news.firstPagePartial &&
            (!force || refreshed.courseOutlineErrors.isEmpty() && null !in refreshed.gradeErrors)
        ) {
            refreshed.copy(dashboardSyncedAt = Instant.now())
        } else {
            refreshed
        }

        if (session !== active) return
        val saved = saveUpdatedSnapshot(active, current, completed.copy(busy = false, backgroundSync = false))
        if (session !== active) return
        if (refreshWork) workSchedule.record(saved.error == null && !saved.partial, work.error)
        if (refreshNews) newsSchedule.record(saved.announcementsError == null && !saved.news.firstPagePartial, news.error)
        for ((id, error) in outlineAttempts) {
            outlineSchedules.getOrPut(id) { RefreshSchedule() }.record(id !in saved.courseOutlineErrors, error)
        }
        if (grades != null) {
            gradeSchedules.getOrPut(null) { RefreshSchedule() }.record(null !in saved.gradeErrors, grades.error)
        }
        mutableState.value = if (saved.error != null || saved.partial ||
            saved.announcementsError != null || saved.news.firstPagePartial
        ) {
            saved.copy(retryHintAt = TimeSource.Monotonic.markNow())
        } else {
            saved
        }
    }

    private suspend fun syncAnnouncements(
        active: Session,
        current: SceleUiState.SignedIn,
    ): SyncAttempt? {
        return try {
            val forum = client.siteNewsForum(active.token)
            val news = if (forum == null) AnnouncementArchive()
            else current.news.refresh(forum, client.announcementPage(active.token, forum, 0))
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
        active: Session,
        current: SceleUiState.SignedIn,
    ): SyncAttempt? {
        var loading = current
        var enrollmentChecked = false
        return try {
            val courses = client.courses(active.token, active.account.id)
            if (session !== active) return null
            enrollmentChecked = true
            val enrolledIds = courses.mapTo(HashSet(), Course::id)
            val enrolled = current.toSnapshot(active.account).withCourses(courses)
            loading = current.copy(
                courses = courses,
                assignments = enrolled.assignments,
                calendarSchedules = enrolled.calendarSchedules,
                gradeOverview = enrolled.gradeOverview,
                gradeReports = enrolled.gradeReports,
                gradeErrors = current.gradeErrors.filterKeys { it == null || it in enrolledIds },
                courseOutlines = enrolled.courseOutlines,
                courseOutlineErrors = current.courseOutlineErrors.filterKeys { it in enrolledIds },
            )
            mutableState.value = loading
            outlineSchedules.keys.retainAll(enrolledIds)
            gradeSchedules.keys.removeAll { it != null && it !in enrolledIds }
            readerNextChecks.keys.removeAll { it.courseId !in enrolledIds }
            if (current.courses.any { it.id !in enrolledIds }) updates.reconcileEnrolledNotifications(enrolledIds)
            readerCache.retainCourses(enrolledIds)
            if (session !== active) return null

            val work = client.syncDeadlines(active.token, courses, loading.assignments, loading.calendarSchedules)
            if (session !== active) return null
            SyncAttempt(loading.copy(
                assignments = work.assignments,
                calendarSchedules = work.calendar,
                syncedAt = if (work.partial) current.syncedAt else Instant.now(),
                partial = work.partial,
                error = work.error?.failure?.message,
            ), work.error)
        } catch (error: SceleException) {
            if (session !== active) return null
            if (error.failure == SceleFailure.SESSION_EXPIRED) {
                clearSession(R.string.error_expired)
                null
            } else {
                SyncAttempt(
                    loading.copy(partial = loading.partial || enrollmentChecked, error = error.failure.message),
                    error,
                )
            }
        }
    }

    private suspend fun saveUpdatedSnapshot(
        active: Session,
        previous: SceleUiState.SignedIn,
        state: SceleUiState.SignedIn,
    ): SceleUiState.SignedIn {
        val snapshot = state.toSnapshot(active.account)
        if (snapshot == previous.toSnapshot(active.account)) return state

        return try {
            cache.write(active.token, snapshot)
            state
        } catch (_: LocalStorageException) {
            val changedWork = state.syncedAt != previous.syncedAt || state.courses != previous.courses ||
                state.assignments != previous.assignments || state.calendarSchedules != previous.calendarSchedules ||
                state.partial != previous.partial
            val changedNews = state.announcementsSyncedAt != previous.announcementsSyncedAt || state.news != previous.news
            val changedOutlines = state.courseOutlines.keys.filter { state.courseOutlines[it] != previous.courseOutlines[it] }
            val changedReports = state.gradeReports.keys.filter { state.gradeReports[it] != previous.gradeReports[it] }
            val gradeCacheErrors = buildMap<Long?, Int> {
                changedReports.forEach { put(it, R.string.error_cache) }
                if (state.gradeOverview != previous.gradeOverview) put(null, R.string.error_cache)
            }

            state.copy(
                syncedAt = previous.syncedAt,
                dashboardSyncedAt = previous.dashboardSyncedAt,
                announcementsSyncedAt = previous.announcementsSyncedAt,
                error = state.error ?: R.string.error_cache.takeIf { changedWork },
                announcementsError = state.announcementsError ?: R.string.error_cache.takeIf { changedNews },
                courseOutlineErrors = state.courseOutlineErrors + changedOutlines.associateWith { R.string.error_cache },
                gradeErrors = state.gradeErrors + gradeCacheErrors,
                retryHintAt = TimeSource.Monotonic.markNow(),
            )
        }
    }

    private fun SceleUiState.SignedIn.toSnapshot(account: Account) = DashboardSnapshot(
        account = account,
        courses = courses,
        assignments = assignments,
        syncedAt = syncedAt,
        partial = partial,
        news = news.firstPageOnly(),
        announcementsSyncedAt = announcementsSyncedAt,
        dashboardSyncedAt = dashboardSyncedAt,
        courseOutlines = courseOutlines,
        calendarSchedules = calendarSchedules,
        gradeOverview = gradeOverview,
        gradeReports = gradeReports,
    )

    private suspend fun clearSession(message: Int? = null) = withContext(NonCancellable) {
        session = null
        mutableState.value = SceleUiState.Restoring()
        restoreRetryAt = null
        workSchedule = RefreshSchedule()
        newsSchedule = RefreshSchedule()
        gradeSchedules.clear()
        appliedUpdate = null
        outlineSchedules.clear()
        readerNextChecks.clear()
        updates.setEnabled(false)
        try {
            store.clear()
            updates.clearAccount()
            cache.clear()
            readerCache.clear()
            imageCache.clear()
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
