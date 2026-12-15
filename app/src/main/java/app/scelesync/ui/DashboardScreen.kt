package app.scelesync.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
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
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.scelesync.R
import app.scelesync.SceleUiState
import app.scelesync.data.AssignmentFilters
import app.scelesync.data.AssignmentSort
import app.scelesync.data.Course
import app.scelesync.data.DateRange
import app.scelesync.data.PreviewImageLoader
import app.scelesync.data.TrackedActivityKind
import app.scelesync.data.filterAndSort
import java.time.Instant
import kotlinx.coroutines.delay

private enum class DashboardTab(val label: Int, val icon: ImageVector) {
    HOME(R.string.home, Icons.Default.Home),
    DEADLINES(R.string.deadlines, Icons.Default.DateRange),
    COURSES(R.string.courses, Icons.AutoMirrored.Filled.List),
}

private val AllAssignments = AssignmentFilters(DateRange.ALL_DATES, AssignmentSort.LAST_UPDATED)
private val ActivityTypeFilterSaver = listSaver<List<String>, String>(save = { it }, restore = { it })

@Composable
internal fun SignedInScreen(
    state: SceleUiState.SignedIn,
    onRefresh: () -> Unit,
    onRefreshCourseOutline: (Long) -> Unit,
    onRefreshAnnouncements: () -> Unit,
    onLoadMoreAnnouncements: () -> Unit,
    loadPreviewImage: PreviewImageLoader,
    savedCourseReading: CourseReadingLoader,
    fetchCourseReading: CourseReadingLoader,
    onSignOut: () -> Unit,
) {
    var tab by rememberSaveable { mutableStateOf(DashboardTab.HOME) }
    var courseId by rememberSaveable { mutableStateOf<Long?>(null) }
    var assignmentId by rememberSaveable { mutableStateOf<Long?>(null) }
    var announcementId by rememberSaveable { mutableStateOf<Long?>(null) }
    var showAnnouncements by rememberSaveable { mutableStateOf(false) }
    var deadlinesFilters by rememberSaveable(stateSaver = AssignmentFiltersSaver) {
        mutableStateOf(AssignmentFilters())
    }
    var courseDeadlinesFilters by rememberSaveable(stateSaver = AssignmentFiltersSaver) {
        mutableStateOf(AssignmentFilters())
    }
    var courseAllFilters by rememberSaveable(stateSaver = AssignmentFiltersSaver) {
        mutableStateOf(AllAssignments)
    }
    var courseMode by rememberSaveable { mutableStateOf(CourseMode.CONTENTS) }
    var courseActivityId by rememberSaveable { mutableStateOf<Long?>(null) }
    var courseSectionId by rememberSaveable { mutableStateOf<Long?>(null) }
    var excludedActivityTypes by rememberSaveable(stateSaver = ActivityTypeFilterSaver) {
        mutableStateOf(emptyList())
    }
    val deadlinesList = rememberLazyListState()
    val coursesList = rememberLazyListState()
    val homeList = rememberLazyListState()
    val announcementsList = rememberLazyListState()
    val courseWorkList = key(courseId) { rememberLazyListState() }
    val courseContentsList = key(courseId) { rememberLazyListState() }
    val course = remember(state.courses, tab, courseId) {
        if (tab == DashboardTab.COURSES) state.courses.firstOrNull { it.id == courseId } else null
    }
    val outline = course?.let { state.courseOutlines[it.id] }
    val courseError = course?.let { state.courseOutlineErrors[it.id] }
    val browsingContents = course != null && courseMode == CourseMode.CONTENTS
    val availableWork = remember(state.assignments, state.courseOutlines) {
        val restrictedIds = state.courseOutlines.values.asSequence().flatMap { it.sections.asSequence() }
            .flatMap { it.activities.asSequence() }.filter { it.restricted }.map { it.id }.toSet()
        state.assignments.filterNot { it.moduleId in restrictedIds }
    }
    val picked = remember(availableWork, assignmentId, course) {
        availableWork.firstOrNull { it.moduleId == assignmentId && (course == null || it.course.id == course.id) }
    }
    val activity = remember(outline, courseActivityId) {
        outline?.sections?.asSequence()?.flatMap { it.activities.asSequence() }
            ?.firstOrNull { it.id == courseActivityId && !it.restricted }
    }
    val section = remember(outline, courseSectionId) {
        outline?.sections?.firstOrNull { it.id == courseSectionId && !it.restricted }
    }
    LaunchedEffect(course?.id) {
        if (course != null && outline == null) onRefreshCourseOutline(course.id)
    }
    val announcement = remember(state.announcements, announcementId) {
        state.announcements.firstOrNull { it.id == announcementId }
    }

    val onBack: () -> Unit = {
        when {
            announcement != null -> announcementId = null
            activity != null -> courseActivityId = null
            section != null -> courseSectionId = null
            picked != null -> assignmentId = null
            showAnnouncements -> showAnnouncements = false
            course != null -> courseId = null
            else -> tab = DashboardTab.HOME
        }
    }
    val now = rememberCurrentTime()
    BackHandler(
        enabled = picked != null || course != null || announcement != null || showAnnouncements || tab != DashboardTab.HOME,
        onBack = onBack,
    )

    BoxWithConstraints(Modifier.widthIn(max = 1160.dp).fillMaxSize()) {
        val expanded = maxWidth >= 840.dp
        if (announcement != null || activity != null || section != null ||
            picked != null && (!expanded || tab == DashboardTab.HOME || browsingContents)
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                Box(Modifier.widthIn(max = 760.dp).fillMaxSize()) {
                    if (announcement != null) {
                        key(announcement.id) { AnnouncementDetail(announcement, loadPreviewImage, onBack) }
                    } else if (course != null && activity != null) {
                        key("activity", activity.id) {
                            when (activity.type) {
                                "forum" -> CourseForumScreen(
                                    course, activity, loadPreviewImage, savedCourseReading, fetchCourseReading, onBack,
                                )
                                "page" -> CoursePageScreen(
                                    course, activity, loadPreviewImage, savedCourseReading, fetchCourseReading, onBack,
                                )
                                "assign", "quiz" -> {
                                    val details = availableWork.firstOrNull { it.moduleId == activity.id }
                                    if (details == null) {
                                        CourseContentDetail(
                                            course, activity.title, activity.description, loadPreviewImage, onBack, activity,
                                        )
                                    } else {
                                        AssignmentDetail(
                                            details.copy(
                                                instructionsHtml = details.instructionsHtml.ifBlank { activity.description },
                                                attachments = (details.attachments + activity.files).distinctBy { it.url ?: it.name },
                                            ),
                                            loadPreviewImage,
                                            onBack,
                                        )
                                    }
                                }
                                else -> CourseContentDetail(
                                    course, activity.title, activity.description, loadPreviewImage, onBack, activity,
                                )
                            }
                        }
                    } else if (course != null && section != null) {
                        key("section", section.id) {
                            CourseContentDetail(course, section.title, section.summary, loadPreviewImage, onBack)
                        }
                    } else if (picked != null) {
                        key(picked.moduleId) { AssignmentDetail(picked, loadPreviewImage, onBack) }
                    }
                }
            }
            return@BoxWithConstraints
        }

        Column(Modifier.fillMaxSize()) {
            val browsingAnnouncements = tab == DashboardTab.HOME && showAnnouncements
            val workNeedsRetry = state.error != null || state.partial
            val newsNeedsRetry = state.announcementsError != null || state.news.firstPagePartial
            SyncHeader(
                state,
                onRefresh = when {
                    browsingAnnouncements && state.loadMoreError != null && !newsNeedsRetry -> onLoadMoreAnnouncements
                    browsingAnnouncements -> onRefreshAnnouncements
                    browsingContents -> { { onRefreshCourseOutline(course.id) } }
                    else -> onRefresh
                },
                onSignOut = onSignOut,
                syncedAt = when {
                    browsingAnnouncements -> state.announcementsSyncedAt
                    browsingContents -> outline?.syncedAt
                    tab == DashboardTab.HOME -> state.dashboardSyncedAt
                    else -> state.syncedAt
                },
                needsRetry = when {
                    browsingAnnouncements -> newsNeedsRetry || state.loadMoreError != null
                    browsingContents -> courseError != null
                    tab == DashboardTab.HOME -> workNeedsRetry || newsNeedsRetry || state.courseOutlineErrors.isNotEmpty()
                    else -> workNeedsRetry
                },
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            if (tab == DashboardTab.HOME) {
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
                        val zone = LocalTimeZone.current
                        val recentDeadlines = remember(availableWork, now, zone) {
                            availableWork.filterAndSort(AssignmentFilters(), true, now, zone)
                        }
                        HomeOverview(
                            state = state,
                            recentDeadlines = recentDeadlines,
                            currentTime = now,
                            listState = homeList,
                            onOpenAssignment = { assignmentId = it },
                            onOpenAnnouncement = { announcementId = it },
                            onViewDeadlines = {
                                deadlinesFilters = AssignmentFilters()
                                tab = DashboardTab.DEADLINES
                            },
                            onViewAnnouncements = { showAnnouncements = true },
                            modifier = contentWidth,
                        )
                    }
                }
            } else if (tab == DashboardTab.COURSES && course == null) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    EnrolledCourses(state, coursesList) {
                        courseId = it
                        assignmentId = null

                        courseMode = CourseMode.CONTENTS
                        courseActivityId = null
                        courseSectionId = null
                        excludedActivityTypes = emptyList()
                        courseDeadlinesFilters = AssignmentFilters()
                        courseAllFilters = AllAssignments
                    }
                }
            } else if (browsingContents) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                    CourseContentsScreen(
                        course = course,
                        outline = outline,
                        error = courseError,
                        excludedTypes = excludedActivityTypes,
                        onExcludedTypesChange = { excludedActivityTypes = it },
                        onBack = onBack,
                        onModeChange = { courseMode = it },
                        listState = courseContentsList,
                        onOpenActivity = { courseActivityId = it },
                        onOpenSection = { courseSectionId = it },
                        modifier = Modifier.widthIn(max = 760.dp).fillMaxSize(),
                    )
                }
            } else {
                val deadlinesOnly = course == null || courseMode == CourseMode.DEADLINES
                val filters = when {
                    course == null -> deadlinesFilters
                    deadlinesOnly -> courseDeadlinesFilters
                    else -> courseAllFilters
                }
                val browsing: @Composable () -> Unit = {
                    val zone = LocalTimeZone.current
                    val shown = remember(availableWork, course, filters, deadlinesOnly, now, zone) {
                        val source = if (course == null) availableWork else availableWork.filter {
                            it.course.id == course.id && (deadlinesOnly || it.kind == TrackedActivityKind.Assignment)
                        }
                        source.filterAndSort(filters, deadlinesOnly, now, zone)
                    }
                    AssignmentList(
                        state = state,
                        assignments = shown,
                        listState = if (course == null) deadlinesList else courseWorkList,
                        selectedId = picked?.moduleId,
                        showCourse = course == null,
                        currentTime = now,
                        groupRecent = filters.range == DateRange.RECENT,
                        emptyLabel = if (deadlinesOnly) R.string.no_matching_deadlines else R.string.no_matching_assignments,
                        onSelect = { assignmentId = it },
                    ) {
                        AssignmentControls(
                            course = course,
                            courseMode = courseMode,
                            filters = filters,
                            onBack = {
                                courseId = null
                                assignmentId = null
                            },
                            onModeChange = { mode ->
                                courseMode = mode
                                assignmentId = null
                            },
                            onFiltersChange = { update ->
                                when {
                                    course == null -> deadlinesFilters = update
                                    deadlinesOnly -> courseDeadlinesFilters = update
                                    else -> courseAllFilters = update
                                }
                                assignmentId = null
                            },
                        )
                    }
                }
                if (expanded) {
                    Row(Modifier.weight(1f).fillMaxWidth()) {
                        Box(Modifier.weight(1f).fillMaxSize()) { browsing() }
                        VerticalDivider()
                        Box(Modifier.weight(1f).fillMaxSize(), contentAlignment = Alignment.Center) {
                            if (picked == null) {
                                Text(
                                    stringResource(if (deadlinesOnly) R.string.select_deadline else R.string.select_assignment),
                                    Modifier.padding(24.dp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                key(picked.moduleId) { AssignmentDetail(picked, loadPreviewImage, onBack) }
                            }
                        }
                    }
                } else {
                    Box(Modifier.weight(1f).fillMaxWidth()) { browsing() }
                }
            }
            NavigationBar(windowInsets = androidx.compose.foundation.layout.WindowInsets(0)) {
                DashboardTab.entries.forEach { option ->
                    NavigationBarItem(
                        selected = tab == option,
                        onClick = {
                            if (tab != option || showAnnouncements) {
                                tab = option
                                showAnnouncements = false
                                announcementId = null
                                assignmentId = null
                                courseActivityId = null
                                courseSectionId = null
                            }
                        },
                        icon = { Icon(option.icon, contentDescription = null) },
                        label = { Text(stringResource(option.label)) },
                    )
                }
            }
        }
    }
}

@Composable
private fun rememberCurrentTime(): Instant {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val now by produceState(Instant.now(), lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = Instant.now()
                delay(60_000L)
            }
        }
    }
    return now
}

@Composable
private fun EnrolledCourses(
    state: SceleUiState.SignedIn,
    listState: LazyListState,
    onOpen: (Long) -> Unit,
) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
    ) {
        item(key = "courses", contentType = "header") {
            Text(
                stringResource(R.string.my_courses),
                Modifier.padding(bottom = 10.dp).semantics { heading() },
                style = MaterialTheme.typography.headlineLarge,
            )
        }
        if (state.courses.isEmpty() || state.error != null) {
            item(key = "status", contentType = "status") {
                FeedStatus(
                    state,
                    emptyLabel = R.string.no_courses.takeIf { state.courses.isEmpty() },
                    loadingLabel = R.string.fetching_courses,
                )
            }
        }
        items(state.courses, key = Course::id, contentType = { "course" }) { course ->
            val title = remember(course.title) { course.title.sceleText() }
            val code = remember(course.code) { course.code.sceleText() }
            Surface(
                onClick = { onOpen(course.id) },
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(title.ifBlank { stringResource(R.string.unnamed_course) }, style = MaterialTheme.typography.titleMedium)
                    if (code.isNotBlank() && code != title) {
                        Text(code, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
internal fun CourseHeading(course: Course?, onBack: () -> Unit) {
    if (course == null) {
        Text(
            stringResource(R.string.deadlines),
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineLarge,
        )
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back_to_courses))
            }
            Text(
                remember(course.title) { course.title.sceleText() }.ifBlank { stringResource(R.string.unnamed_course) },
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineSmall,
            )
        }
    }
}
