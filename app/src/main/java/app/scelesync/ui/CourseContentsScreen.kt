package app.scelesync.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.scelesync.R
import app.scelesync.data.Course
import app.scelesync.data.CourseActivity
import app.scelesync.data.CourseActivityDate
import app.scelesync.data.CourseOutline
import app.scelesync.data.PreviewImageLoader
import app.scelesync.data.SubmissionCheck
import app.scelesync.data.SubmissionTarget
import app.scelesync.data.submissionTarget
import java.time.Instant
import app.scelesync.data.coursePageUrl
import org.jsoup.nodes.Element

internal enum class CourseMode(val label: Int) {
    CONTENTS(R.string.course_contents),
    DEADLINES(R.string.deadlines),
}

@Composable
internal fun CourseNavigation(mode: CourseMode, onChange: (CourseMode) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CourseMode.entries.forEach { option ->
            FilterChip(
                selected = option == mode,
                onClick = { onChange(option) },
                label = { Text(stringResource(option.label)) },
            )
        }
    }
}

@Composable
internal fun CourseContentsScreen(
    course: Course,
    outline: CourseOutline?,
    error: Int?,
    excludedTypes: List<String>,
    onExcludedTypesChange: (List<String>) -> Unit,
    onBack: () -> Unit,
    onModeChange: (CourseMode) -> Unit,
    listState: LazyListState,
    onOpenActivity: (Long) -> Unit,
    onOpenSection: (Long) -> Unit,
    activitySchedules: Map<Long, ActivitySchedule>,
    submissions: Map<SubmissionTarget, SubmissionCheck>,
    submissionErrors: Set<SubmissionTarget>,
    currentTime: Instant,
    muted: Boolean,
    notificationsActive: Boolean,
    onOpenSettings: () -> Unit,
    onMute: (Boolean) -> Unit,
    refreshAction: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sections = outline?.sections.orEmpty()
    val types = remember(sections) {
        sections.flatMap { section -> section.activities.map(CourseActivity::type) }.distinct()
    }
    val visibleSections = remember(sections, excludedTypes) {
        if (excludedTypes.isEmpty()) sections else sections.mapNotNull { section ->
            val matching = section.activities.filterNot { it.type in excludedTypes }
            if (matching.isEmpty() && !section.restricted) null else section.copy(activities = matching)
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "controls") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FeaturePanel(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back_to_courses))
                        }
                        refreshAction()
                    }
                    val title = course.title.sceleText()
                    Text(title.ifBlank { stringResource(R.string.unnamed_course) }, Modifier.semantics { heading() },
                        style = MaterialTheme.typography.headlineLarge)
                    val code = course.code.sceleText()
                    if (code.isNotBlank() && code != title) {
                        Text(code, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (outline != null && error != R.string.error_cache) {
                        Text(stringResource(R.string.course_contents_synced_at, localDeadline(outline.syncedAt)),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (!course.isTeaching) {
                        CourseNotificationToggle(muted, notificationsActive, onMute)
                        if (!muted && !notificationsActive) {
                            TextButton(onClick = onOpenSettings) { Text(stringResource(R.string.notification_settings)) }
                        }
                    }
                }
                if (!course.isTeaching) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        CourseNavigation(CourseMode.CONTENTS, onModeChange)
                        if (types.isNotEmpty()) ActivityTypeFilter(types, excludedTypes, onExcludedTypesChange)
                    }
                } else if (types.isNotEmpty()) {
                    ActivityTypeFilter(types, excludedTypes, onExcludedTypesChange)
                }
            }
        }
        if (error != null) {
            item(key = "error") { ReadingLoadNotice(error, hasContent = outline != null) }
        }
        when {
            outline == null && error == null -> item(key = "loading") {
                LoadingStatus(R.string.fetching_course_contents)
            }
            outline != null && visibleSections.isEmpty() -> item(key = "empty") {
                val label = if (sections.isEmpty()) R.string.empty_course_contents else R.string.no_matching_activities
                Text(stringResource(label), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        visibleSections.forEach { section ->
            item(key = "section-${section.id}", contentType = "section") {
                Column(Modifier.animateItem().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        section.title.sceleText(),
                        Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleLarge,
                    )
                    if (section.restricted) {
                        RestrictionNotice(section.restriction)
                    } else if (section.summary.isNotBlank()) {
                        TextButton(onClick = { onOpenSection(section.id) }) {
                            Text(stringResource(R.string.section_overview))
                        }
                    }
                }
            }
            items(section.activities, key = { "activity-${it.id}" }, contentType = { "activity" }) { activity ->
                val schedule = activitySchedules[activity.id]
                val target = activity.submissionTarget(course.id).takeUnless { course.isTeaching }
                val submission = submissions[target]
                Surface(
                    onClick = { onOpenActivity(activity.id) },
                    enabled = !activity.restricted,
                    modifier = Modifier.animateItem().fillMaxWidth().padding(start = (activity.indent.coerceIn(0, 3) * 8).dp)
                        .revealContentChange(Triple(activity.title, activity.type, activity.restriction.takeIf { activity.restricted })),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Row(
                        Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        ActivityTypeTile(activity.type, emphasized = schedule?.dueAt != null)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                activity.title.sceleText().ifBlank { activityTypeLabel(activity.type) },
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (activity.restricted) {
                                RestrictionNotice(activity.restriction)
                            } else {
                                ActivityScheduleDates(schedule?.dates.orEmpty(), currentTime, showOpeningHistory = true, compact = true)
                                ActivityStatuses(submission, schedule?.dueAt?.let { it <= currentTime } == true, target in submissionErrors)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CourseNotificationToggle(muted: Boolean, notificationsActive: Boolean, onMute: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val receivingUpdates = !muted && notificationsActive
    val status = when {
        muted -> R.string.course_notifications_muted
        receivingUpdates -> R.string.course_notifications_on
        else -> R.string.course_notifications_unavailable
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = if (receivingUpdates) colors.primaryContainer else colors.surfaceContainerLow,
        border = BorderStroke(1.dp, if (receivingUpdates) colors.primary.copy(alpha = 0.5f) else colors.outlineVariant),
    ) {
        Row(
            Modifier.fillMaxWidth().toggleable(value = !muted, role = Role.Switch) { onMute(!it) }
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.Notifications, contentDescription = null,
                tint = if (receivingUpdates) colors.primary else colors.onSurfaceVariant)
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.course_notifications), style = MaterialTheme.typography.labelLarge)
                Text(stringResource(status),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            Switch(checked = !muted, onCheckedChange = null)
        }
    }
}

@Composable
private fun ActivityTypeFilter(types: List<String>, excludedTypes: List<String>, onChange: (List<String>) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val options = types.map { it to activityTypeLabel(it) }.sortedBy { it.second }
    val selectedCount = types.count { it !in excludedTypes }
    Box {
        OutlinedButton(onClick = { open = true }) {
            Text(
                if (selectedCount == types.size) stringResource(R.string.all_activity_types)
                else stringResource(R.string.selected_activity_type_count, selectedCount, types.size),
            )
            Icon(Icons.Default.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            modifier = Modifier.heightIn(max = 360.dp),
        ) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.all_activity_types)) },
                onClick = { onChange(if (selectedCount == types.size) types else emptyList()) },
                modifier = Modifier.semantics {
                    toggleableState = when (selectedCount) {
                        types.size -> ToggleableState.On
                        0 -> ToggleableState.Off
                        else -> ToggleableState.Indeterminate
                    }
                },
                leadingIcon = { Checkbox(checked = selectedCount == types.size, onCheckedChange = null) },
            )
            options.forEach { (type, label) ->
                val checked = type !in excludedTypes
                DropdownMenuItem(
                    text = { Text(label) },
                    onClick = { onChange(if (checked) excludedTypes + type else excludedTypes - type) },
                    modifier = Modifier.semantics { toggleableState = ToggleableState(checked) },
                    leadingIcon = { Checkbox(checked = checked, onCheckedChange = null) },
                )
            }
        }
    }
}

@Composable
private fun RestrictionNotice(reason: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.activity_restricted), color = MaterialTheme.colorScheme.primary)
            val message = remember(reason) { reason.sceleText() }
            if (message.isNotBlank()) {
                Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private val PreviewImageExtensions = setOf("avif", "gif", "jpeg", "jpg", "png", "webp")

@Composable
internal fun ActivityDetailLoading(title: String, onBack: () -> Unit, notice: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
        }
        Text(title.sceleText(), style = MaterialTheme.typography.headlineMedium)
        notice?.invoke()
        LoadingStatus(R.string.checking_activity_details)
    }
}

@Composable
internal fun CourseContentDetail(
    course: Course,
    title: String,
    html: String,
    loadPreviewImage: PreviewImageLoader,
    onBack: () -> Unit,
    activity: CourseActivity? = null,
    submission: SubmissionCheck? = null,
    showOpeningHistory: Boolean = false,
    deadlineDue: Instant? = null,
    submissionUnavailable: Boolean = false,
    notice: (@Composable () -> Unit)? = null,
) {
    val uriHandler = LocalUriHandler.current
    var linkFailed by rememberSaveable { mutableStateOf(false) }
    val openBrowser: (String) -> Unit = { url ->
        linkFailed = runCatching { uriHandler.openUri(url) }.isFailure
    }
    val filesByDirectory = remember(activity?.files) { activity?.files.orEmpty().groupBy { it.directory } }
    val url = if (activity == null) coursePageUrl(course.id) else activity.webUrl

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            CourseHeading(course, onBack)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (activity != null) {
                    ActivityTypeIcon(activity.type, tint = MaterialTheme.colorScheme.primary)
                }
                Text(
                    title.sceleText(),
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.semantics { heading() },
                )
            }
        }
        if (notice != null) item(key = "refresh-notice") { notice() }
        if (!activity?.dates.isNullOrEmpty() || submission != null || submissionUnavailable) {
            item {
                val now = rememberCurrentTime()
                ActivityMetadata {
                    ActivityScheduleDates(activity?.dates.orEmpty(), now, showOpeningHistory)
                    ActivityStatuses(submission, deadlineDue?.let { it <= now } == true, submissionUnavailable)
                }
            }
        }
        if (html.isNotBlank()) {
            item {
                MoodlePreview(html, activity?.webUrl ?: coursePageUrl(course.id), loadPreviewImage, openBrowser)
            }
        }
        filesByDirectory.forEach { (directory, files) ->
            if (directory.isNotBlank()) {
                item {
                    Text(directory, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                }
            }
            items(files) { attachment ->
                val fileUrl = attachment.url
                if (fileUrl == null) {
                    Text(attachment.name)
                } else {
                    if (activity?.type == "resource" && attachment.name.substringAfterLast('.').lowercase() in PreviewImageExtensions) {
                        val image = remember(fileUrl, attachment.name) {
                            Element("img").attr("src", fileUrl).attr("alt", attachment.name).outerHtml()
                        }
                        MoodlePreview(image, url ?: coursePageUrl(course.id), loadPreviewImage, openBrowser)
                    }
                    TextButton(onClick = { openBrowser(fileUrl) }) { Text(attachment.name) }
                }
            }
        }
        if (url != null) {
            item {
                ReaderActions {
                    Button(onClick = { openBrowser(url) }) { Text(stringResource(R.string.open_in_scele)) }
                }
                if (linkFailed) Text(stringResource(R.string.error_open_link), color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
internal fun ActivityScheduleDates(
    dates: List<CourseActivityDate>, now: Instant, showOpeningHistory: Boolean = false, compact: Boolean = false,
) {
    if (dates.isEmpty()) return
    val visible = dates.filter { date ->
        showOpeningHistory || date.time > now || !date.isOpening
    }.sortedBy { it.time }
    if (visible.isEmpty()) return

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        visible.forEach { date ->
            val label = if (date.time <= now && date.isOpening) {
                stringResource(R.string.schedule_opened)
            } else date.label
            Text(
                stringResource(R.string.activity_date, label, localDeadline(date.time)),
                style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun ActivityTypeIcon(type: String, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    val drawable = when (type) {
        "assign", "feedback", "questionnaire", "survey" -> R.drawable.ic_activity_assignment
        "quiz" -> R.drawable.ic_activity_quiz
        "url", "lti" -> R.drawable.ic_activity_link
        "forum", "chat" -> R.drawable.ic_activity_forum
        "resource", "page", "book" -> R.drawable.ic_activity_file
        "folder" -> R.drawable.ic_activity_folder
        "label", "h5pactivity", "scorm" -> R.drawable.ic_activity_media
        else -> null
    }
    val label = activityTypeLabel(type)
    if (drawable == null) {
        Icon(Icons.AutoMirrored.Filled.List, contentDescription = label, tint = tint)
    } else {
        Icon(painterResource(drawable), contentDescription = label, tint = tint)
    }
}

@Composable
private fun activityTypeLabel(type: String): String = when (type) {
    "assign" -> stringResource(R.string.assignment)
    "quiz" -> stringResource(R.string.quiz)
    "label" -> stringResource(R.string.activity_text_and_media)
    "resource" -> stringResource(R.string.activity_file)
    "url" -> stringResource(R.string.activity_link)
    "lti" -> stringResource(R.string.activity_external_tool)
    "h5pactivity" -> "H5P"
    "scorm" -> "SCORM"
    else -> type.replace('_', ' ').replaceFirstChar(Char::uppercaseChar)
}
