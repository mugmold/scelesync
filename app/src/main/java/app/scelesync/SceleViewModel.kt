package app.scelesync

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.scelesync.data.Account
import app.scelesync.data.AnnouncementArchive
import app.scelesync.data.Assignment
import app.scelesync.data.Course
import app.scelesync.data.DashboardCache
import app.scelesync.data.DashboardSnapshot
import app.scelesync.data.LocalStorageException
import app.scelesync.data.PreviewImage
import app.scelesync.data.SceleClient
import app.scelesync.data.SceleException
import app.scelesync.data.SceleFailure
import app.scelesync.data.SessionStore
import app.scelesync.data.reconcileWith
import app.scelesync.data.retainEnrolledCourses
import java.time.Instant
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    ) : SceleUiState {
        val announcements get() = news.items
        val announcementsPartial get() = news.partial
    }
}

internal class SceleViewModel(
    private val client: SceleClient,
    private val store: SessionStore,
    private val cache: DashboardCache,
) : ViewModel() {
    private class Session(val token: String, val account: Account)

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
            val completed = syncAnnouncements(active, loading) ?: return@launch
            val saved = saveUpdatedSnapshot(active, current, completed)
            mutableState.value = if (saved.announcementsError != null || saved.news.firstPagePartial) {
                saved.copy(retryHintAt = TimeSource.Monotonic.markNow())
            } else {
                saved
            }
        }
    }

    suspend fun loadPreviewImage(url: String): PreviewImage? {
        val active = session ?: return null
        return client.previewImage(active.token, url).takeIf { session === active }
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
                        loadMoreError = error.failure.specificMessage ?: R.string.error_more_announcements,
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
        )
        session = active
        mutableState.value = loading
        syncDashboard(active, loading)
    }

    private suspend fun syncDashboard(
        active: Session,
        current: SceleUiState.SignedIn,
    ) {
        val work = syncAssignments(active, current) ?: return
        mutableState.value = work.copy(error = work.error ?: current.error, partial = work.partial || current.partial)

        val result = if (work.error == R.string.error_rate_limit || work.error == R.string.error_service_busy ||
            work.error == R.string.error_account_service || work.error == R.string.error_timeout
        ) {
            work.copy(busy = false, announcementsError = work.error)
        } else {
            syncAnnouncements(active, work) ?: return
        }

        val completed = if (result.error == null && !result.partial &&
            result.announcementsError == null && !result.news.firstPagePartial
        ) {
            result.copy(dashboardSyncedAt = result.announcementsSyncedAt)
        } else {
            result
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
    ): SceleUiState.SignedIn? {
        return try {
            val forum = client.siteNewsForum(active.token)
            val news = if (forum == null) AnnouncementArchive()
            else current.news.refresh(forum, client.announcementPage(active.token, forum, 0))
            current.copy(
                news = news,
                announcementsSyncedAt = if (news.firstPagePartial) current.announcementsSyncedAt else Instant.now(),
                announcementsError = null,
                loadMoreError = null,
                busy = false,
            )
        } catch (error: SceleException) {
            if (error.failure == SceleFailure.SESSION_EXPIRED) {
                clearSession(R.string.error_expired)
                return null
            }
            val message = error.failure.specificMessage ?: if (current.announcements.isNotEmpty()) {
                R.string.saved_announcements
            } else {
                R.string.error_announcements
            }
            current.copy(busy = false, announcementsError = message)
        }
    }

    private suspend fun syncAssignments(
        active: Session,
        current: SceleUiState.SignedIn,
    ): SceleUiState.SignedIn? {
        var loading = current
        var enrollmentChecked = false
        return try {
            val courses = client.courses(active.token, active.account.id)
            enrollmentChecked = true
            loading = current.copy(
                courses = courses,
                assignments = current.assignments.retainEnrolledCourses(courses),
            )
            mutableState.value = loading
            val feed = client.assignments(active.token, courses)
            loading.copy(
                assignments = feed.reconcileWith(loading.assignments),
                syncedAt = if (feed.isPartial) current.syncedAt else Instant.now(),
                partial = feed.isPartial,
                error = null,
            )
        } catch (error: SceleException) {
            if (error.failure == SceleFailure.SESSION_EXPIRED) {
                clearSession(R.string.error_expired)
                null
            } else {
                val message = if (error.failure == SceleFailure.CONNECTION &&
                    (loading.syncedAt != null || loading.courses.isNotEmpty())
                ) {
                    R.string.showing_saved
                } else {
                    error.failure.message
                }
                loading.copy(partial = loading.partial || enrollmentChecked, error = message)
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

            state.copy(
                syncedAt = previous.syncedAt,
                dashboardSyncedAt = previous.dashboardSyncedAt,
                announcementsSyncedAt = previous.announcementsSyncedAt,
                error = state.error ?: R.string.error_cache.takeIf { changedWork },
                announcementsError = state.announcementsError ?: R.string.error_cache.takeIf { changedNews },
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
    )

    private suspend fun clearSession(message: Int? = null) {
        session = null
        try {
            store.clear()
            cache.clear()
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
            SceleFailure.CONNECTION -> R.string.error_connection
            SceleFailure.DNS -> R.string.error_dns
            SceleFailure.TIMEOUT -> R.string.error_timeout
            SceleFailure.TLS -> R.string.error_tls
            SceleFailure.RATE_LIMITED -> R.string.error_rate_limit
            SceleFailure.SERVICE_BUSY -> R.string.error_service_busy
            SceleFailure.ACCOUNT_SERVICE_UNAVAILABLE -> R.string.error_account_service
            SceleFailure.SERVICE -> R.string.error_service
        }

    private val SceleFailure.specificMessage: Int?
        get() = when (this) {
            SceleFailure.RATE_LIMITED, SceleFailure.SERVICE_BUSY, SceleFailure.ACCOUNT_SERVICE_UNAVAILABLE, SceleFailure.DNS,
            SceleFailure.TIMEOUT, SceleFailure.TLS -> message
            else -> null
        }
}
