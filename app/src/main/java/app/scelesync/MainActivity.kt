package app.scelesync

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.core.os.BundleCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import app.scelesync.calendar.enqueueCalendarSync
import app.scelesync.ui.NotificationSettings
import app.scelesync.ui.ProvideDeviceTimeZone
import app.scelesync.ui.SceleScreen
import app.scelesync.ui.SceleTheme
import app.scelesync.updates.UpdateDestination
import app.scelesync.widget.isDeadlineWidgetAction
import app.scelesync.widget.widgetDestination
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    private val services get() = application as SceleApplication
    private val updateIntent = MutableStateFlow<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pending = if (savedInstanceState == null) intent
            else BundleCompat.getParcelable(savedInstanceState, UPDATE_INTENT, Intent::class.java)
        readUpdateIntent(pending)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            val model = viewModel {
                SceleViewModel(
                    services.client,
                    services.sessionRepository,
                    services.dashboard,
                    services.courseContent,
                    services.updates,
                )
            }
            val state by model.state.collectAsStateWithLifecycle()
            val pendingUpdate by updateIntent.collectAsStateWithLifecycle()
            val settings by services.updates.settings.collectAsStateWithLifecycle()
            val history by services.updates.history.collectAsStateWithLifecycle()
            val signedIn = state as? SceleUiState.SignedIn
            signedIn?.accountId?.let { account ->
                LifecycleResumeEffect(account) {
                    enqueueCalendarSync(services, account)
                    model.refresh(false)
                    onPauseOrDispose {}
                }
            }
            val destination = pendingUpdate?.let {
                UpdateDestination.from(it, settings.generation) ?: it.widgetDestination(signedIn?.accountId)
            }
            SceleTheme {
                ProvideDeviceTimeZone {
                    NotificationSettings(services.updates, signedIn, services.deadlineCalendar, { model.refresh(true) }) { openSettings ->
                        SceleScreen(
                            state = state,
                            onSignIn = model::signIn,
                            onRefresh = model::refresh,
                            onRefreshDeadlines = model::refreshDeadlines,
                            onRefreshGrades = model::refreshGrades,
                            onRefreshCourseOutline = model::refreshCourseOutline,
                            onRefreshSearchIndex = model::refreshSearchIndex,
                            onLoadMoreAnnouncements = model::loadMoreAnnouncements,
                            loadPreviewImage = model::loadPreviewImage,
                            savedCourseReading = model::savedCourseReading,
                            fetchCourseReading = model::fetchCourseReading,
                            onRetryRestore = model::retryRestore,
                            onSignOut = model::signOut,
                            onOpenSettings = openSettings,
                            updateDestination = destination,
                            onUpdateOpened = { updateIntent.compareAndSet(pendingUpdate, null) },
                            inbox = history,
                            onReadInbox = model::readInbox,
                            onMarkInboxEntryRead = model::markInboxEntryRead,
                            onRefreshSubmission = model::refreshSubmission,
                            mutedCourseIds = settings.mutedCourseIds,
                            notificationsActive = settings.notificationsActive,
                            showGradeValues = settings.showGradeValues,
                            hideSubmittedDeadlines = settings.hideSubmittedDeadlines,
                            onMuteCourse = services.updates::setCourseMuted,
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        services.updates.refreshPermission()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readUpdateIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putParcelable(UPDATE_INTENT, updateIntent.value)
    }

    private fun readUpdateIntent(intent: Intent?) {
        val generation = services.updates.settings.value.generation
        updateIntent.value = intent?.takeIf { it.isDeadlineWidgetAction() || UpdateDestination.from(it, generation) != null }
    }

    private companion object {
        const val UPDATE_INTENT = "update_intent"
    }
}
