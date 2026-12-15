package app.scelesync

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.scelesync.data.Account
import app.scelesync.data.AnnouncementArchive
import app.scelesync.data.Assignment
import app.scelesync.data.Course
import app.scelesync.data.CourseOutline
import app.scelesync.data.CourseReadRequest
import app.scelesync.data.CourseReaderCache
import app.scelesync.data.CourseReading
import app.scelesync.data.DashboardCache
import app.scelesync.data.DashboardSnapshot
import app.scelesync.data.LocalStorageException
import app.scelesync.data.PreviewImage
import app.scelesync.data.PreviewImageCache
import app.scelesync.data.PreviewImageResult
import app.scelesync.data.SceleClient
import app.scelesync.data.SceleException
import app.scelesync.data.SceleFailure
import app.scelesync.data.SessionStore
import app.scelesync.data.TrackedActivityKind
import app.scelesync.data.reconcileWith
import app.scelesync.data.retainEnrolledCourses
import java.time.Instant
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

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
    ) : SceleUiState {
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
) : ViewModel() {
    private class Session(val token: String, val account: Account)

    private data class SyncAttempt(
        val state: SceleUiState.SignedIn,
        val failure: SceleFailure? = null,
    )

    private val mutableState = MutableStateFlow<SceleUiState>(SceleUiState.Restoring())
    val state = mutableState.asStateFlow()
    @Volatile private var session: Session? = null

    init {
        restore()
    }

    fun retryRestore() {
        val current = mutableState.value as? SceleUiState.Restoring ?: return
        if (current.error != null) restore()
    }

    fun signIn(username: String, password: String) {
        val current = mutableState.value as? SceleUiState.SignedOut ?: return
        if (current.busy || username.isBlank() || password.isEmpty()) return

        mutableState.value = SceleUiState.SignedOut(busy = true)
        viewModelScope.launch {
            try {
                val token = client.signIn(username.trim(), password)
                val account = client.account(token)
                store.write(token)
                startSession(token, account)
            } catch (error: SceleException) {
                mutableState.value = SceleUiState.SignedOut(error = error.failure.message)
            } catch (_: LocalStorageException) {
                mutableState.value = SceleUiState.SignedOut(error = R.string.error_storage)
            }
        }
    }

    fun refresh() {
        val current = mutableState.value as? SceleUiState.SignedIn ?: return
        val active = session ?: return
        if (current.busy || current.loadingMoreAnnouncements) return

        val loading = current.copy(busy = true)
        mutableState.value = loading
        viewModelScope.launch { syncDashboard(active, loading) }
    }

    fun refreshAnnouncements() {
        val current = mutableState.value as? SceleUiState.SignedIn ?: return
        val active = session ?: return
        if (current.busy || current.loadingMoreAnnouncements) return

        val loading = current.copy(busy = true)
        mutableState.value = loading

        viewModelScope.launch {
            val completed = syncAnnouncements(active, loading)?.state ?: return@launch
            val saved = saveUpdatedSnapshot(active, current, completed)
            mutableState.value = if (saved.announcementsError != null || saved.news.firstPagePartial) {
                saved.copy(retryHintAt = TimeSource.Monotonic.markNow())
            } else {
                saved
            }
        }
    }

    fun refreshCourseOutline(courseId: Long) {
        val active = session ?: return
        viewModelScope.launch {
            val current = state.first {
                it !is SceleUiState.SignedIn || !it.busy && !it.loadingMoreAnnouncements
            } as? SceleUiState.SignedIn ?: return@launch
            if (session !== active || current.courses.none { it.id == courseId }) return@launch

            val loading = current.copy(busy = true)
            mutableState.value = loading
            val completed = syncCourseOutline(active, loading, courseId)?.state ?: return@launch
            mutableState.value = saveUpdatedSnapshot(active, current, completed.copy(busy = false))
        }
    }

    private suspend fun syncCourseOutline(
        active: Session,
        current: SceleUiState.SignedIn,
        courseId: Long,
    ): SyncAttempt? = try {
        val outline = client.courseOutline(active.token, courseId)
        readerCache.retainActivities(courseId, outline)
        SyncAttempt(current.copy(
            courseOutlines = current.courseOutlines + (courseId to outline),
            courseOutlineErrors = current.courseOutlineErrors - courseId,
        ))
    } catch (error: SceleException) {
        if (error.failure == SceleFailure.SESSION_EXPIRED) {
            clearSession(R.string.error_expired)
            null
        } else {
            SyncAttempt(current.copy(
                courseOutlineErrors = current.courseOutlineErrors + (courseId to error.failure.message),
                retryHintAt = TimeSource.Monotonic.markNow(),
            ), error.failure)
        }
    }

    suspend fun savedCourseReading(request: CourseReadRequest): CourseReading? {
        val active = session ?: return null
        return readerCache.read(active.token, request).takeIf { session === active && canRead(request) }
    }

    suspend fun fetchCourseReading(request: CourseReadRequest): CourseReading {
        val active = session ?: throw SceleException(SceleFailure.SESSION_EXPIRED)
        if (!canRead(request)) throw SceleException(SceleFailure.ACCESS_DENIED)

        try {
            val reading = client.readCourseContent(active.token, request)
            if (session !== active || !canRead(request)) throw SceleException(SceleFailure.ACCESS_DENIED)

            val partial = when (reading) {
                is CourseReading.Forum -> reading.partial
                is CourseReading.Thread -> reading.partial
                is CourseReading.Page -> false
            }
            if (!partial) readerCache.write(active.token, request, reading)
            return reading
        } catch (error: SceleException) {
            if (session === active) {
                when (error.failure) {
                    SceleFailure.SESSION_EXPIRED -> clearSession(R.string.error_expired)
                    SceleFailure.ACCESS_DENIED -> readerCache.forget(request)
                    else -> Unit
                }
            }
            throw error
        }
    }

    private fun canRead(request: CourseReadRequest): Boolean {
        val signedIn = state.value as? SceleUiState.SignedIn ?: return false
        if (signedIn.courses.none { it.id == request.courseId }) return false
        return signedIn.courseOutlines[request.courseId]?.sections.orEmpty().any { section ->
            section.activities.any { it.id == request.moduleId && !it.restricted }
        }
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
        val current = mutableState.value as? SceleUiState.SignedIn ?: return
        val active = session ?: return
        val forum = current.news.forum ?: return
        val nextPage = current.news.nextPage ?: return
        if (current.busy || current.loadingMoreAnnouncements) return

        mutableState.value = current.copy(loadingMoreAnnouncements = true)
        viewModelScope.launch {
            try {
                val page = client.announcementPage(active.token, forum, nextPage)
                mutableState.value = current.copy(news = current.news.append(page), loadMoreError = null)
            } catch (error: SceleException) {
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

    fun signOut() {
        val current = mutableState.value
        when (current) {
            is SceleUiState.Restoring -> if (current.error == null) return
            is SceleUiState.SignedIn -> if (current.busy || current.loadingMoreAnnouncements) return
            is SceleUiState.SignedOut -> return
        }
        mutableState.value = SceleUiState.Restoring()
        viewModelScope.launch { clearSession() }
    }

    private fun restore() {
        mutableState.value = SceleUiState.Restoring()
        viewModelScope.launch {
            try {
                val token = store.read()
                if (token == null) {
                    mutableState.value = SceleUiState.SignedOut()
                } else {
                    val saved = try {
                        cache.read(token)
                    } catch (_: LocalStorageException) {
                        null
                    }
                    startSession(token, saved?.account ?: client.account(token), saved)
                }
            } catch (error: SceleException) {
                if (error.failure == SceleFailure.SESSION_EXPIRED) {
                    clearSession(R.string.error_expired)
                } else {
                    mutableState.value = SceleUiState.Restoring(error.failure.message)
                }
            } catch (_: LocalStorageException) {
                mutableState.value = SceleUiState.Restoring(R.string.error_storage)
            }
        }
    }

    private suspend fun startSession(token: String, account: Account, saved: DashboardSnapshot? = null) {
        val active = Session(token, account)
        val loading = SceleUiState.SignedIn(
            accountName = account.name,
            courses = saved?.courses.orEmpty(),
            assignments = saved?.assignments.orEmpty(),
            syncedAt = saved?.syncedAt,
            dashboardSyncedAt = saved?.dashboardSyncedAt,
            partial = saved?.partial ?: false,
            news = saved?.news ?: AnnouncementArchive(),
            announcementsSyncedAt = saved?.announcementsSyncedAt,
            courseOutlines = saved?.courseOutlines.orEmpty(),
        )
        session = active
        mutableState.value = loading
        syncDashboard(active, loading)
    }

    private suspend fun syncDashboard(
        active: Session,
        current: SceleUiState.SignedIn,
    ) {
        val (work, workFailure) = syncAssignments(active, current) ?: return
        mutableState.value = work.copy(error = work.error ?: current.error, partial = work.partial || current.partial)

        val result = if (workFailure.stopsFurtherSync()) {
            SyncAttempt(work.copy(busy = false, announcementsError = work.error), workFailure)
        } else {
            syncAnnouncements(active, work) ?: return
        }

        var refreshed = result.state
        if (!result.failure.stopsFurtherSync()) {
            for (id in result.state.courseOutlines.keys) {
                val attempt = syncCourseOutline(active, refreshed, id) ?: return
                refreshed = attempt.state
                if (attempt.failure.stopsFurtherSync()) break
            }
        }

        val completed = if (refreshed.error == null && !refreshed.partial &&
            refreshed.announcementsError == null && !refreshed.news.firstPagePartial &&
            refreshed.courseOutlineErrors.isEmpty()
        ) {
            refreshed.copy(dashboardSyncedAt = Instant.now())
        } else {
            refreshed
        }

        val saved = saveUpdatedSnapshot(active, current, completed)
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
                busy = false,
            ))
        } catch (error: SceleException) {
            if (error.failure == SceleFailure.SESSION_EXPIRED) {
                clearSession(R.string.error_expired)
                return null
            }
            SyncAttempt(current.copy(busy = false, announcementsError = error.failure.message), error.failure)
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
            enrollmentChecked = true
            val enrolledIds = courses.mapTo(HashSet(), Course::id)
            readerCache.retainCourses(enrolledIds)
            loading = current.copy(
                courses = courses,
                assignments = current.assignments.retainEnrolledCourses(courses),
                courseOutlines = current.courseOutlines.filterKeys { it in enrolledIds },
                courseOutlineErrors = current.courseOutlineErrors.filterKeys { it in enrolledIds },
            )
            mutableState.value = loading
            val assignmentFeed = client.assignments(active.token, courses)
            val (oldQuizzes, oldAssignments) = loading.assignments.partition { it.kind == TrackedActivityKind.Quiz }
            val freshAssignments = assignmentFeed.reconcileWith(oldAssignments)
            loading = loading.copy(assignments = freshAssignments + oldQuizzes)

            val quizFeed = client.quizzes(active.token, courses)
            val partial = assignmentFeed.isPartial || quizFeed.isPartial
            SyncAttempt(loading.copy(
                assignments = freshAssignments + quizFeed.reconcileWith(oldQuizzes),
                syncedAt = if (partial) current.syncedAt else Instant.now(),
                partial = partial,
                error = null,
            ))
        } catch (error: SceleException) {
            if (error.failure == SceleFailure.SESSION_EXPIRED) {
                clearSession(R.string.error_expired)
                null
            } else {
                SyncAttempt(
                    loading.copy(partial = loading.partial || enrollmentChecked, error = error.failure.message),
                    error.failure,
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
                state.assignments != previous.assignments || state.partial != previous.partial
            val changedNews = state.announcementsSyncedAt != previous.announcementsSyncedAt || state.news != previous.news
            val changedOutlines = state.courseOutlines.filter { (id, outline) -> previous.courseOutlines[id] != outline }

            state.copy(
                syncedAt = previous.syncedAt,
                dashboardSyncedAt = previous.dashboardSyncedAt,
                announcementsSyncedAt = previous.announcementsSyncedAt,
                error = state.error ?: R.string.error_cache.takeIf { changedWork },
                announcementsError = state.announcementsError ?: R.string.error_cache.takeIf { changedNews },
                courseOutlines = (state.courseOutlines - changedOutlines.keys) +
                    previous.courseOutlines.filterKeys { it in changedOutlines },
                courseOutlineErrors = state.courseOutlineErrors + changedOutlines.keys.associateWith { R.string.error_cache },
                retryHintAt = if (changedOutlines.isEmpty()) state.retryHintAt else TimeSource.Monotonic.markNow(),
            )
        }
    }

    private fun SceleUiState.SignedIn.toSnapshot(account: Account) = DashboardSnapshot(
        account = account,
        courses = courses,
        assignments = assignments,
        syncedAt = syncedAt,
        partial = partial,
        news = news,
        announcementsSyncedAt = announcementsSyncedAt,
        dashboardSyncedAt = dashboardSyncedAt,
        courseOutlines = courseOutlines,
    )

    private fun SceleFailure?.stopsFurtherSync(): Boolean = when (this) {
        SceleFailure.RATE_LIMITED, SceleFailure.SERVICE_BUSY, SceleFailure.ACCOUNT_SERVICE_UNAVAILABLE,
        SceleFailure.TIMEOUT, SceleFailure.CONNECTION, SceleFailure.DNS, SceleFailure.TLS -> true
        else -> false
    }

    private suspend fun clearSession(message: Int? = null) {
        session = null
        try {
            store.clear()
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
