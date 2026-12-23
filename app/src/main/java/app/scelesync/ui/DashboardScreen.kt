package app.scelesync.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.scelesync.R
import app.scelesync.DetailRefresh
import app.scelesync.SceleUiState
import app.scelesync.data.GradeActivity
import app.scelesync.data.activityGrades
import app.scelesync.data.gradeActivity
import app.scelesync.data.AssignmentFilters
import app.scelesync.data.Course
import app.scelesync.data.CACHE_LIFETIME_SECONDS
import app.scelesync.data.DateRange
import app.scelesync.data.PreviewImageLoader
import app.scelesync.data.SubmissionTarget
import app.scelesync.data.courseDeadlines
import app.scelesync.data.filterAndSort
import app.scelesync.data.recentDeadlineRows
import app.scelesync.data.submissionTarget
import app.scelesync.data.withoutSubmitted
import app.scelesync.data.withSubmissionExtension
import app.scelesync.updates.InboxEntry
import app.scelesync.updates.InboxAvailability
import app.scelesync.updates.UpdateDestination
import app.scelesync.updates.withinInboxRetention
import app.scelesync.widget.hasDeadlineWidget
import app.scelesync.widget.widgetSubmissionCandidates
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import java.time.Instant
import kotlinx.coroutines.delay


private val ActivityTypeFilterSaver = listSaver<List<String>, String>(save = { it }, restore = { it })

@Composable
internal fun SignedInScreen(
    state: SceleUiState.SignedIn,
    onRefresh: (Boolean) -> Unit,
    onRefreshDeadlines: (Boolean) -> Unit,
    onRefreshGrades: (Long?, Boolean) -> Unit,
    onRefreshCourseOutline: (Long, Boolean) -> Unit,
    onRefreshSearchIndex: () -> Unit,
    onLoadMoreAnnouncements: () -> Unit,
    loadPreviewImage: PreviewImageLoader,
    savedCourseReading: SavedCourseReadingLoader,
    fetchCourseReading: CourseReadingLoader,
    onSignOut: () -> Unit,
    onOpenSettings: () -> Unit,
    updateDestination: UpdateDestination?,
    onUpdateOpened: () -> Unit,
    inbox: List<InboxEntry>,
    onReadInbox: (Set<String>) -> Unit,
    onMarkInboxEntryRead: (String) -> Unit,
    onRefreshSubmission: (SubmissionTarget, String?) -> Unit,
    mutedCourseIds: Set<Long>,
    notificationsActive: Boolean,
    showGradeValues: Boolean,
    hideSubmittedDeadlines: Boolean,
    onMuteCourse: (Long, Boolean) -> Unit,
) {
    val pager = rememberPagerState { DashboardTab.entries.size }
    val tab = DashboardTab.entries[pager.currentPage]
    val navigationScope = rememberCoroutineScope()
    var tabAnimation by remember { mutableStateOf<Job?>(null) }

    fun jumpToTab(destination: DashboardTab) {
        tabAnimation?.cancel()
        pager.requestScrollToPage(destination.ordinal)
    }
    var courseId by rememberSaveable { mutableStateOf<Long?>(null) }
    var deadlineKey by rememberSaveable { mutableStateOf<String?>(null) }
    var gradeCourseId by rememberSaveable { mutableStateOf<Long?>(null) }
    var gradeItemId by rememberSaveable { mutableStateOf<Long?>(null) }
    var announcementId by rememberSaveable { mutableStateOf<Long?>(null) }
    var showAnnouncements by rememberSaveable { mutableStateOf(false) }
    var showInbox by rememberSaveable { mutableStateOf(false) }
    var returnToInbox by rememberSaveable { mutableStateOf(false) }
    val inboxState = rememberSaveableStateHolder()
    var newInboxEntries by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var viewingSearchResult by rememberSaveable { mutableStateOf(false) }
    var searchResultActivityId by rememberSaveable { mutableStateOf<Long?>(null) }
    var showAgenda by rememberSaveable { mutableStateOf(false) }
    var viewingAgendaCourse by rememberSaveable { mutableStateOf(false) }
    var agendaActivityId by rememberSaveable { mutableStateOf<Long?>(null) }
    val agendaState = rememberSaveableStateHolder()
    var deadlinesFilters by rememberSaveable(stateSaver = AssignmentFiltersSaver) {
        mutableStateOf(AssignmentFilters())
    }
    var courseDeadlinesFilters by rememberSaveable(stateSaver = AssignmentFiltersSaver) {
        mutableStateOf(AssignmentFilters())
    }
    var showingCourseDeadlines by rememberSaveable { mutableStateOf(false) }
    var courseActivityId by rememberSaveable { mutableStateOf<Long?>(null) }
    var courseDiscussionId by rememberSaveable { mutableStateOf<Long?>(null) }
    var courseDiscussionSubject by rememberSaveable { mutableStateOf("") }
    var courseSectionId by rememberSaveable { mutableStateOf<Long?>(null) }
    var excludedActivityTypes by rememberSaveable(stateSaver = ActivityTypeFilterSaver) {
        mutableStateOf(emptyList())
    }
    val openUpdate: (UpdateDestination) -> Unit = { destination ->
        destination.inboxEntryId?.let(onMarkInboxEntryRead)
        returnToInbox = showInbox
        jumpToTab(if (destination.courseId != null) DashboardTab.GRADES else DashboardTab.DEADLINES)
        gradeCourseId = destination.courseId
        gradeItemId = destination.gradeItemId
        deadlineKey = destination.deadlineKey.takeIf { destination.courseId == null }
        announcementId = null
        showAnnouncements = false
        showInbox = false
        showSearch = false
        viewingSearchResult = false
        showAgenda = false
        viewingAgendaCourse = false
        courseId = null
        courseActivityId = null
        courseDiscussionId = null
        courseDiscussionSubject = ""
        courseSectionId = null
    }
    fun openInbox() {
        if (showInbox) return
        inboxState.removeState("inbox")
        val unread = inbox.withinInboxRetention(Instant.now()).filter(InboxEntry::unread)
        newInboxEntries = unread.map(InboxEntry::id)
        onReadInbox(newInboxEntries.toSet())
        showInbox = true
    }

    LaunchedEffect(updateDestination) {
        val destination = updateDestination ?: return@LaunchedEffect
        if (destination.inbox) {
            showSearch = false
            openInbox()
        } else openUpdate(destination)
        onUpdateOpened()
    }
    ForegroundRefresh(showSearch, enabled = showSearch) {
        onRefresh(false)
        onRefreshSearchIndex()
    }

    fun openCourse(id: Long, activityId: Long? = null) {
        jumpToTab(DashboardTab.COURSES)
        courseId = id
        courseActivityId = activityId
        courseDiscussionId = null
        courseDiscussionSubject = ""
        courseSectionId = null
        deadlineKey = null
        showingCourseDeadlines = false
        excludedActivityTypes = emptyList()
        courseDeadlinesFilters = AssignmentFilters()
        viewingAgendaCourse = false
    }

    val deadlinesList = rememberLazyListState()
    val coursesList = rememberLazyGridState()
    val homeList = rememberLazyListState()
    val announcementsList = rememberLazyListState()
    val courseWorkList = key(courseId) { rememberLazyListState() }
    val courseContentsList = key(courseId) { rememberLazyListState() }
    val course = remember(state.courses, tab, courseId) {
        if (tab == DashboardTab.COURSES) state.courses.firstOrNull { it.id == courseId } else null
    }
    val courseMode = if (showingCourseDeadlines && course?.isTeaching != true) CourseMode.DEADLINES else CourseMode.CONTENTS
    val outline = course?.let { state.courseOutlines[it.id] }
    val courseError = course?.let { state.courseOutlineErrors[it.id] }
    val browsingContents = course != null && courseMode == CourseMode.CONTENTS
    val deadlines = remember(state.courses, state.assignments, state.calendarSchedules, state.courseOutlines, state.submissions) {
        courseDeadlines(state.courses, state.assignments, state.calendarSchedules, state.courseOutlines)
            .map { it.withSubmissionExtension(state.submissions[it.submissionTarget]) }
    }
    val visibleDeadlines = remember(deadlines, state.submissions, hideSubmittedDeadlines) {
        if (hideSubmittedDeadlines) deadlines.withoutSubmitted(state.submissions) else deadlines
    }
    val picked = deadlines.firstOrNull { it.key == deadlineKey && (course == null || it.course.id == course.id) }
    val gradeCourse = state.courses.firstOrNull { it.id == gradeCourseId && !it.isTeaching }
    val viewingGrades = tab == DashboardTab.GRADES
    val missingUpdateTarget = (viewingGrades && gradeCourseId != null && gradeCourse == null) ||
        (tab == DashboardTab.DEADLINES && course == null && deadlineKey != null && picked == null)
    val opensLabel = stringResource(R.string.schedule_opens)
    val dueLabel = stringResource(R.string.due)
    val courseActivities = remember(outline) { outline?.sections.orEmpty().flatMap { it.activities }.associateBy { it.id } }
    val courseAssignments = remember(state.assignments, course?.id) {
        state.assignments.filter { it.course.id == course?.id }.associateBy { it.moduleId }
    }
    val courseEvents = remember(state.calendarSchedules, course?.id) {
        state.calendarSchedules.filter { it.courseId == course?.id }
    }
    val activitySchedules = remember(courseActivities, courseAssignments, courseEvents, state.submissions, course?.id, opensLabel, dueLabel) {
        if (course == null) emptyMap() else courseActivities.mapValues { (_, module) ->
            module.schedule(
                courseAssignments[module.id], courseEvents, state.submissions[module.submissionTarget(course.id)],
                opensLabel, dueLabel,
            )
        }
    }
    val activity = courseActivityId?.let(courseActivities::get)?.takeUnless { it.restricted }?.let { selected ->
        selected.copy(dates = activitySchedules[selected.id]?.dates.orEmpty())
    }
    val courseGradeReport = state.gradeReports[course?.id].takeUnless { course?.isTeaching == true }
    val courseGrades = remember(courseGradeReport) { courseGradeReport?.activityGrades().orEmpty() }
    val pickedGrades = remember(picked, state.gradeReports[picked?.course?.id]) {
        val target = picked?.gradeActivity
        if (target == null) emptyList() else state.gradeReports[picked.course.id]?.activityGrades()?.get(target).orEmpty()
    }
    val section = remember(outline, courseSectionId) {
        outline?.sections?.firstOrNull { it.id == courseSectionId && !it.restricted }
    }
    val submissionTarget = if (course?.isTeaching == true) null else
        picked?.submissionTarget ?: course?.let { activity?.submissionTarget(it.id) }
    val cachedSubmission = submissionTarget?.let(state.submissions::get)
    val submissionFailed = submissionTarget in state.submissionErrors
    val waitingForSubmission = submissionTarget != null && cachedSubmission == null && !submissionFailed
    val tracksDeadlineDetails = picked != null ||
        (activity?.type == "assign" || activity?.type == "quiz") && course?.isTeaching != true
    val deadlineDetailsFailed = tracksDeadlineDetails && if (course == null) {
        state.error != null || state.partial
    } else {
        course.id in state.courseDeadlineErrors
    }
    val activityDetailsFailed = (activity != null || section != null) && courseError != null
    val detailNotice: (@Composable () -> Unit)? = when {
        deadlineDetailsFailed -> {
            {
                val assignment = picked?.assignment ?: activity?.let { courseAssignments[it.id] }
                val hasDetails = assignment != null || picked?.event != null ||
                    activity?.let { it.description.isNotBlank() || it.dates.isNotEmpty() || it.files.isNotEmpty() } == true
                val label = when {
                    picked?.module == "forum" && picked.activity != null -> R.string.forum_schedule_refresh_failed
                    hasDetails -> R.string.activity_refresh_failed_cached
                    else -> R.string.activity_refresh_failed
                }
                LoadNotice(
                    stringResource(label),
                    { if (course != null) onRefreshCourseOutline(course.id, true) else onRefreshDeadlines(true) },
                    retryEnabled = !state.isSyncing,
                )
            }
        }
        activityDetailsFailed -> {
            {
                LoadNotice(stringResource(R.string.activity_refresh_failed_cached),
                    { course?.let { onRefreshCourseOutline(it.id, true) } }, retryEnabled = !state.isSyncing)
            }
        }
        else -> null
    }
    ForegroundRefresh(
        submissionTarget,
        enabled = submissionTarget != null && !showInbox && !showSearch && course?.isTeaching != true,
    ) {
        if (submissionTarget != null) {
            val associated = picked ?: deadlines.firstOrNull { it.submissionTarget == submissionTarget }
            onRefreshSubmission(submissionTarget, associated?.key)
        }
    }
    ForegroundRefresh(
        listOf(tab, course?.id, gradeCourse?.id, courseMode, courseActivityId, picked?.key),
        enabled = !pager.isScrollInProgress && !showInbox && !showSearch && announcementId == null,
    ) {
        when {
            viewingGrades -> {
                onRefreshGrades(gradeCourse?.id, false)
                if (gradeCourse == null) onRefresh(false)
            }
            course != null -> {
                onRefreshCourseOutline(course.id, false)
                if (!course.isTeaching && (activity != null || picked != null)) onRefreshGrades(course.id, false)
            }
            picked != null -> {
                if (picked.module == "forum" && picked.activity == null) onRefreshCourseOutline(picked.course.id, false)
                onRefreshDeadlines(false)
                onRefreshGrades(picked.course.id, false)
            }
            else -> onRefresh(false)
        }
    }
    val announcement = remember(state.announcements, announcementId) {
        state.announcements.firstOrNull { it.id == announcementId }
    }

    val onBack: () -> Unit = {
        when {
            showSearch -> showSearch = false
            showInbox -> showInbox = false
            returnToInbox -> {
                returnToInbox = false
                deadlineKey = null
                gradeCourseId = null
                gradeItemId = null
                showInbox = true
            }
            viewingSearchResult && courseActivityId == searchResultActivityId && courseSectionId == null -> {
                viewingSearchResult = false
                courseId = null
                courseActivityId = null
                courseSectionId = null
                announcementId = null
                showSearch = true
            }
            viewingAgendaCourse && courseActivityId == agendaActivityId && courseSectionId == null && deadlineKey == null -> {
                viewingAgendaCourse = false
                courseId = null
                courseActivityId = null
                jumpToTab(DashboardTab.DEADLINES)
            }
            announcementId != null -> announcementId = null
            activity != null -> courseActivityId = null
            section != null -> courseSectionId = null
            picked != null || missingUpdateTarget && !viewingGrades -> deadlineKey = null
            showAnnouncements -> showAnnouncements = false
            viewingGrades && gradeCourseId != null -> {
                gradeCourseId = null
                gradeItemId = null
            }
            course != null -> courseId = null
            else -> jumpToTab(DashboardTab.HOME)
        }
    }
    val now = LocalDisplayNow.current
    val hasUnreadInbox = remember(inbox, now) { inbox.withinInboxRetention(now).any(InboxEntry::unread) }
    val zone = LocalTimeZone.current
    val recentDeadlines = remember(visibleDeadlines, now, zone) { visibleDeadlines.filterAndSort(AssignmentFilters(), now, zone) }
    val homePreview = remember(recentDeadlines, now) { recentDeadlines.recentDeadlineRows(now) }
    val showingDeadlineList = tab == DashboardTab.DEADLINES && !showAgenda || course != null && !browsingContents
    val screeningFilters = when {
        !showingDeadlineList -> AssignmentFilters()
        course != null -> courseDeadlinesFilters
        else -> deadlinesFilters
    }
    val context = LocalContext.current
    val rawListing = remember(deadlines, course, screeningFilters, now, zone) {
        val scope = if (course == null) deadlines else deadlines.filter { it.course.id == course.id }
        scope.filterAndSort(screeningFilters, now, zone)
    }
    ForegroundRefresh(
        listOf(tab, course?.id, screeningFilters),
        enabled = !pager.isScrollInProgress && (tab == DashboardTab.HOME || showingDeadlineList || browsingContents && course?.isTeaching == false) &&
            (!browsingContents || !state.isSyncing) &&
            !showInbox && !showSearch && !showAnnouncements && announcementId == null && picked == null && activity == null && section == null,
    ) {
        val checkTime = Instant.now()
        val visibleCheckBefore = checkTime.minusSeconds(CACHE_LIFETIME_SECONDS)
        if (browsingContents) {
            for (item in courseContentsList.layoutInfo.visibleItemsInfo) {
                val moduleId = (item.key as? String)?.removePrefix("activity-")?.toLongOrNull() ?: continue
                val module = courseActivities[moduleId]?.takeUnless { it.restricted } ?: continue
                val target = module.submissionTarget(course.id) ?: continue
                if (state.submissions[target]?.checkedAt?.let { it > visibleCheckBefore } == true) continue
                onRefreshSubmission(target, deadlines.firstOrNull { it.submissionTarget == target }?.key)
            }
            return@ForegroundRefresh
        }
        val visibleKeys = (if (course == null) deadlinesList else courseWorkList).layoutInfo.visibleItemsInfo
            .mapTo(HashSet()) { it.key }
        val onScreen = if (tab == DashboardTab.HOME) homePreview else rawListing.filter { it.key in visibleKeys }
        for (deadline in deadlineSubmissionChecks(onScreen, rawListing, state.submissions, checkTime)) {
            deadline.submissionTarget?.let { onRefreshSubmission(it, deadline.key) }
        }
        if (course == null && hasDeadlineWidget(context)) {
            for (deadline in widgetSubmissionCandidates(deadlines, state.submissions, checkTime)) {
                deadline.submissionTarget?.let { onRefreshSubmission(it, deadline.key) }
            }
        }
    }
    BackHandler(
        enabled = showSearch || viewingSearchResult || showInbox || picked != null || course != null ||
            announcementId != null || showAnnouncements || tab != DashboardTab.HOME,
        onBack = onBack,
    )

    BoxWithConstraints(Modifier.widthIn(max = 1160.dp).fillMaxSize()) {
        val expanded = maxWidth >= 840.dp
        if (showSearch) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                Box(Modifier.widthIn(max = 760.dp).fillMaxSize()) {
                    GlobalSearchScreen(state, searchQuery, { searchQuery = it }, savedCourseReading, onBack) { destination ->
                        showSearch = false
                        viewingSearchResult = true
                        searchResultActivityId = null
                        showAnnouncements = false
                        announcementId = null
                        when (destination) {
                            is SearchDestination.Course -> {
                                searchResultActivityId = destination.activityId
                                openCourse(destination.courseId, destination.activityId)
                            }
                            is SearchDestination.Thread -> {
                                searchResultActivityId = destination.activityId
                                openCourse(destination.courseId, destination.activityId)
                                courseDiscussionId = destination.discussionId
                                courseDiscussionSubject = destination.subject
                            }
                            is SearchDestination.Announcement -> {
                                jumpToTab(DashboardTab.HOME)
                                deadlineKey = null
                                courseActivityId = null
                                courseSectionId = null
                                announcementId = destination.announcementId
                            }
                        }
                    }
                }
            }
            return@BoxWithConstraints
        }
        if (showInbox) {
            val availability = remember(deadlines, state.courses, state.gradeReports, state.gradeErrors) {
                InboxAvailability(
                    deadlines = deadlines,
                    gradeCourseIds = state.courses.filterNot(Course::isTeaching).mapTo(HashSet(), Course::id),
                    gradeReports = state.gradeReports,
                    restrictedGradeCourses = state.gradeErrors.entries.mapNotNullTo(HashSet()) { (courseId, error) ->
                        courseId.takeIf { error == R.string.error_access }
                    },
                )
            }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                Box(Modifier.widthIn(max = 760.dp).fillMaxSize()) {
                    inboxState.SaveableStateProvider("inbox") {
                        NotificationInboxScreen(
                            entries = inbox,
                            openedUnread = newInboxEntries,
                            showGradeValues = showGradeValues,
                            onBack = onBack,
                            onOpen = openUpdate,
                            canOpen = availability::canOpen,
                            onReadInbox = onReadInbox,
                        )
                    }
                }
            }
            return@BoxWithConstraints
        }
        if (missingUpdateTarget) {
            Column(
                Modifier.widthIn(max = 760.dp).fillMaxSize().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                }
                if (state.isSyncing && state.syncedAt == null) {
                    CenteredLoadingStatus(
                        if (viewingGrades) R.string.fetching_grades else R.string.checking_activity_details,
                        Modifier.fillMaxWidth().weight(1f),
                    )
                } else {
                    LoadNotice(stringResource(R.string.update_target_unavailable), { onRefresh(true) }, !state.isSyncing)
                }
            }
            return@BoxWithConstraints
        }
        if (announcementId != null || activity != null || section != null ||
            picked != null && (!expanded || tab == DashboardTab.HOME || browsingContents || showAgenda)
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                Box(Modifier.widthIn(max = 760.dp).fillMaxSize()) {
                    if (waitingForSubmission && activity != null) {
                        ActivityDetailLoading(activity.title, onBack, detailNotice)
                    } else if (announcementId != null) {
                        key(announcementId) { AnnouncementDetail(announcement, loadPreviewImage, onBack) }
                    } else if (course != null && activity != null) {
                        key("activity", activity.id) {
                            DashboardActivityDetail(
                                course = course,
                                activity = activity,
                                assignment = courseAssignments[activity.id],
                                dueAt = activitySchedules[activity.id]?.dueAt,
                                submission = cachedSubmission,
                                extensionDue = cachedSubmission?.extensionDue,
                                submissionFailed = submissionFailed,
                                discussionId = courseDiscussionId,
                                discussionSubject = courseDiscussionSubject,
                                now = now,
                                loadPreviewImage = loadPreviewImage,
                                savedCourseReading = savedCourseReading,
                                fetchCourseReading = fetchCourseReading,
                                onBack = onBack,
                                notice = detailNotice,
                                grades = courseGrades[GradeActivity(activity.type, activity.instanceId)].orEmpty(),
                            )
                        }
                    } else if (course != null && section != null) {
                        key("section", section.id) {
                            CourseContentDetail(course, section.title, section.summary, loadPreviewImage, onBack, notice = detailNotice)
                        }
                    } else if (picked != null) {
                        key(picked.key) {
                            DashboardDeadlineDetail(
                                picked, waitingForSubmission, cachedSubmission, course != null,
                                submissionFailed, loadPreviewImage, savedCourseReading, fetchCourseReading, onBack, detailNotice, pickedGrades,
                            )
                        }
                    }
                }
            }
            return@BoxWithConstraints
        }

        val selectTab: (DashboardTab) -> Unit = { option ->
            if (tab != option || showAnnouncements || pager.isScrollInProgress) {
                courseId = null
                gradeCourseId = null
                gradeItemId = null
                returnToInbox = false
                showAnnouncements = false
                announcementId = null
                viewingSearchResult = false
                viewingAgendaCourse = false
                deadlineKey = null
                courseActivityId = null
                courseSectionId = null
            }
            tabAnimation?.cancel()
            if (pager.isScrollInProgress || pager.currentPage == option.ordinal) {
                pager.requestScrollToPage(option.ordinal)
            } else {
                tabAnimation = navigationScope.launch {
                    pager.animateScrollToPage(option.ordinal, animationSpec = tween(180))
                }
            }
        }
        val courseHeader: (LazyListScope.() -> Unit)? = course?.let { openCourse ->
            val refreshPresentation = key(openCourse.id) {
                rememberSyncButtonPresentation(
                    syncing = state.detailRefresh == DetailRefresh.CourseContents(openCourse.id),
                    needsRetry = courseError != null || openCourse.id in state.courseDeadlineErrors,
                    retryHintAt = state.retryHintAt,
                )
            }
            val header: LazyListScope.() -> Unit = {
                val activeList = if (courseMode == CourseMode.CONTENTS) courseContentsList else courseWorkList
                courseOverviewHeader(
                    course = openCourse,
                    mode = courseMode,
                    listState = activeList,
                    contentsSyncedAt = outline?.syncedAt.takeUnless { courseError == R.string.error_cache },
                    muted = openCourse.id in mutedCourseIds,
                    notificationsActive = notificationsActive,
                    onBack = onBack,
                    onModeChange = {
                        showingCourseDeadlines = it == CourseMode.DEADLINES
                        deadlineKey = null
                    },
                    onOpenSettings = onOpenSettings,
                    onMute = { onMuteCourse(openCourse.id, it) },
                ) {
                    SyncButton(
                        presentation = refreshPresentation,
                        onRefresh = { onRefreshCourseOutline(openCourse.id, true) },
                        refreshLabel = R.string.refresh_course,
                        enabled = !state.isSyncing,
                    )
                }
            }
            header
        }
        Column(Modifier.fillMaxSize()) {
            val browsingAnnouncements = tab == DashboardTab.HOME && showAnnouncements
            val workNeedsRetry = state.error != null || state.partial
            val newsNeedsRetry = state.announcementsError != null || state.news.firstPagePartial
            if (course == null && (!viewingGrades || gradeCourse == null)) {
                SyncHeader(
                    state,
                    onRefresh = { onRefresh(true) },
                    onSignOut = onSignOut,
                    onOpenSettings = onOpenSettings,
                    onOpenInbox = ::openInbox,
                    onOpenSearch = { showSearch = true },
                    showSearchAction = tab != DashboardTab.HOME || browsingAnnouncements,
                    currentTime = now,
                    hasUnreadInbox = hasUnreadInbox,
                    syncedAt = state.dashboardSyncedAt,
                    needsRetry = state.lastFullSyncFailed || workNeedsRetry || newsNeedsRetry ||
                        state.courseOutlineErrors.isNotEmpty() || null in state.gradeErrors,
                )
            }
            DashboardPager(
                pager = pager,
                swipeEnabled = course == null && (!viewingGrades || gradeCourse == null) &&
                    picked == null && !browsingAnnouncements,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) { shownTab ->
                val shownCourse = course.takeIf { shownTab == DashboardTab.COURSES }
                if (shownTab == DashboardTab.DEADLINES) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                        Column(
                            Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                        ) {
                            ScreenHeading(stringResource(R.string.deadlines))
                            DeadlineViewOptions(agenda = showAgenda) {
                                showAgenda = it
                                deadlineKey = null
                            }
                        }
                    }
                }
                if (shownTab == DashboardTab.HOME) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                        val contentWidth = Modifier.widthIn(max = 760.dp).fillMaxSize()
                        if (showAnnouncements) {
                            AnnouncementsScreen(
                                state = state,
                                listState = announcementsList,
                                onBack = onBack,
                                onOpen = { announcementId = it },
                                onLoadMore = onLoadMoreAnnouncements,
                                modifier = contentWidth,
                            )
                        } else {
                            HomeOverview(
                                state = state,
                                deadlinePreview = homePreview,
                                recentDeadlineCount = recentDeadlines.size,
                                currentTime = now,
                                listState = homeList,
                                onOpenDeadline = { deadlineKey = it },
                                onOpenAnnouncement = { announcementId = it },
                                onViewDeadlines = {
                                    deadlinesFilters = AssignmentFilters()
                                    showAgenda = false
                                    jumpToTab(DashboardTab.DEADLINES)
                                },
                                onViewAnnouncements = { showAnnouncements = true },
                                onOpenSearch = { showSearch = true },
                                onOpenAgenda = { showAgenda = true; jumpToTab(DashboardTab.DEADLINES) },
                                modifier = contentWidth,
                            )
                        }
                    }
                } else if (shownTab == DashboardTab.GRADES) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                        GradesScreen(
                            state, gradeCourse, {
                                gradeCourseId = it
                                gradeItemId = null
                            }, onBack,
                            Modifier.widthIn(max = 760.dp),
                            updates = inbox,
                            showGradeValues = showGradeValues,
                            backLabel = if (returnToInbox) R.string.back_to_inbox else R.string.back_to_grades,
                            targetItemId = gradeItemId,
                            onTargetOpened = { gradeItemId = null },
                            onRetry = { onRefreshGrades(gradeCourse?.id, true) },
                            refreshAction = if (gradeCourse == null) null else {
                                {
                                    SyncButton(
                                        syncing = state.detailRefresh == DetailRefresh.GradeReport(gradeCourse.id),
                                        needsRetry = gradeCourse.id in state.gradeErrors,
                                        retryHintAt = state.retryHintAt,
                                        onRefresh = { onRefreshGrades(gradeCourse.id, true) },
                                        refreshLabel = R.string.refresh_grade_report,
                                        enabled = !state.isSyncing,
                                    )
                                }
                            },
                        )
                    }
                } else if (shownTab == DashboardTab.COURSES && shownCourse == null) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                        EnrolledCourses(state, coursesList) { openCourse(it) }
                    }
                } else if (shownCourse != null && browsingContents) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                        CourseContentsScreen(
                            course = shownCourse,
                            outline = outline,
                            error = courseError,
                            excludedTypes = excludedActivityTypes,
                            onExcludedTypesChange = { excludedActivityTypes = it },
                            listState = courseContentsList,
                            onOpenActivity = {
                                courseDiscussionId = null
                                courseDiscussionSubject = ""
                                courseActivityId = it
                            },
                            onOpenSection = { courseSectionId = it },
                            activitySchedules = activitySchedules,
                            grades = courseGrades,
                            submissions = state.submissions,
                            submissionErrors = state.submissionErrors,
                            currentTime = now,
                            header = requireNotNull(courseHeader),
                            modifier = Modifier.widthIn(max = 760.dp).fillMaxSize(),
                        )
                    }
                } else {
                    Crossfade(
                        targetState = shownTab == DashboardTab.DEADLINES && showAgenda,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        animationSpec = tween(130),
                        label = "deadline view",
                    ) { agenda ->
                        if (agenda) {
                            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                                agendaState.SaveableStateProvider("week") {
                                    WeeklyAgendaScreen(
                                        state, deadlines, now, zone,
                                        onRetry = { onRefreshDeadlines(true) },
                                        onRefreshSubmission = onRefreshSubmission,
                                        onOpenDeadline = { deadlineKey = it },
                                        onOpenCourse = { id, moduleId ->
                                            openCourse(id, moduleId)
                                            viewingAgendaCourse = true
                                            agendaActivityId = moduleId
                                        },
                                        active = !pager.isScrollInProgress && tab == DashboardTab.DEADLINES,
                                        hideSubmitted = hideSubmittedDeadlines,
                                    )
                                }
                            }
                        } else {
                            val filters = if (shownCourse == null) deadlinesFilters else courseDeadlinesFilters
                            val browsing: @Composable () -> Unit = {
                                val zone = LocalTimeZone.current
                                val shown = remember(deadlines, visibleDeadlines, shownCourse, filters, now, zone) {
                                    val source = if (shownCourse == null) visibleDeadlines else visibleDeadlines.filter { it.course.id == shownCourse.id }
                                    source.filterAndSort(filters, now, zone)
                                }
                                val listStatus = if (shownCourse == null) state else state.copy(
                                    error = state.courseDeadlineErrors[shownCourse.id] ?: courseError.takeIf { outline == null },
                                    partial = false,
                                    syncedAt = state.syncedAt ?: now.takeIf { shownCourse.id in state.courseDeadlinesSynced },
                                )
                                DeadlineList(
                                    state = listStatus,
                                    deadlines = shown,
                                    listState = if (shownCourse == null) deadlinesList else courseWorkList,
                                    selectedId = picked?.key,
                                    showCourse = shownCourse == null,
                                    currentTime = now,
                                    groupRecent = filters.range == DateRange.RECENT,
                                    emptyLabel = R.string.no_matching_deadlines,
                                    onSelect = { deadlineKey = it },
                                    courseHeader = courseHeader.takeIf { shownCourse != null },
                                ) {
                                    DeadlineControls(
                                        filters = filters,
                                        onFiltersChange = { update ->
                                            if (shownCourse == null) deadlinesFilters = update else courseDeadlinesFilters = update
                                            deadlineKey = null
                                        },
                                    )
                                }
                            }
                            if (expanded) {
                                Row(Modifier.fillMaxSize()) {
                                    Box(Modifier.weight(1f).fillMaxSize()) { browsing() }
                                    VerticalDivider()
                                    Box(Modifier.weight(1f).fillMaxSize(), contentAlignment = Alignment.Center) {
                                        if (picked == null) {
                                            Text(
                                                stringResource(R.string.select_deadline),
                                                Modifier.padding(24.dp),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        } else {
                                            key(picked.key) {
                                                DashboardDeadlineDetail(
                                                    picked, waitingForSubmission, cachedSubmission, course != null,
                                                    submissionFailed, loadPreviewImage, savedCourseReading, fetchCourseReading, onBack, detailNotice, pickedGrades,
                                                )
                                            }
                                        }
                                    }
                                }
                            } else {
                                Box(Modifier.fillMaxSize()) { browsing() }
                            }
                        }
                    }
                }
            }
            DashboardDock(DashboardTab.entries[pager.targetPage], selectTab)
        }
    }
}

@Composable
internal fun rememberCurrentTime(): Instant {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val now by produceState(Instant.now(), lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val moment = Instant.now()
                value = moment
                delay(60_000L - moment.toEpochMilli().mod(60_000L))
            }
        }
    }
    return now
}

@Composable
private fun EnrolledCourses(
    state: SceleUiState.SignedIn,
    listState: LazyGridState,
    onOpen: (Long) -> Unit,
) {
    val (teaching, taking) = remember(state.courses) { state.courses.partition(Course::isTeaching) }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(164.dp),
        state = listState,
        modifier = Modifier.widthIn(max = 940.dp).fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
    ) {
        item(key = "courses", span = { GridItemSpan(maxLineSpan) }, contentType = "header") {
            ScreenHeading(stringResource(R.string.my_courses), Modifier.padding(bottom = 8.dp))
        }
        if (state.courses.isEmpty() || state.error != null) {
            item(key = "status", span = { GridItemSpan(maxLineSpan) }, contentType = "status") {
                FeedStatus(
                    state,
                    emptyLabel = R.string.no_courses.takeIf { state.courses.isEmpty() },
                    loadingLabel = R.string.fetching_courses,
                )
            }
        }
        for ((label, courses) in listOf(R.string.courses_taking to taking, R.string.courses_teaching to teaching)) {
            if (courses.isEmpty()) continue
            item(key = label, span = { GridItemSpan(maxLineSpan) }, contentType = "course-heading") {
                Text(
                    stringResource(label),
                    Modifier.padding(top = 10.dp, bottom = 4.dp).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            items(courses, key = Course::id, contentType = { "course" }) { course ->
                val title = remember(course.title) { course.title.sceleText() }
                val code = remember(course.code) { course.code.sceleText() }
                Surface(
                    onClick = { onOpen(course.id) },
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.animateItem().fillMaxWidth().heightIn(min = 142.dp).revealContentChange(title to code),
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ActivityTypeTile(if (course.isTeaching) "page" else "course", emphasized = !course.isTeaching)
                        Text(title.ifBlank { stringResource(R.string.unnamed_course) }, style = MaterialTheme.typography.titleMedium,
                            maxLines = 3, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        if (code.isNotBlank() && code != title) {
                            Text(code, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun CourseHeading(course: Course?, onBack: () -> Unit, backLabel: Int = R.string.back_to_courses) {
    if (course == null) {
        ScreenHeading(stringResource(R.string.deadlines))
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(backLabel))
            }
            Text(
                remember(course.title) { course.title.sceleText() }.ifBlank { stringResource(R.string.unnamed_course) },
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineSmall,
            )
        }
    }
}
