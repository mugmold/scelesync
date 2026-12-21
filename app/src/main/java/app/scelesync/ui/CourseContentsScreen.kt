package app.scelesync.ui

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
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import java.time.Instant
import app.scelesync.data.coursePageUrl
import java.util.Locale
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
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                CourseHeading(course, onBack)
                if (!course.isTeaching) CourseNavigation(CourseMode.CONTENTS, onModeChange)
                if (types.isNotEmpty()) ActivityTypeFilter(types, excludedTypes, onExcludedTypesChange)
            }
        }
        if (error != null) {
            item(key = "error") { Text(stringResource(error), color = MaterialTheme.colorScheme.error) }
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
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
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
                Surface(
                    onClick = { onOpenActivity(activity.id) },
                    enabled = !activity.restricted,
                    modifier = Modifier.animateItem().fillMaxWidth().padding(start = (activity.indent * 8).dp)
                        .revealContentChange(Triple(activity.title, activity.type, activity.restriction.takeIf { activity.restricted })),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Row(
                        Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        ActivityTypeIcon(activity.type)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                activity.title.sceleText().ifBlank { activityTypeLabel(activity.type) },
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (activity.restricted) RestrictionNotice(activity.restriction)
                        }
                    }
                }
            }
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

private val OpeningDateLabels = setOf("opened", "opens", "start", "starts", "started", "start date")

private val PreviewImageExtensions = setOf("avif", "gif", "jpeg", "jpg", "png", "webp")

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
        if (!activity?.dates.isNullOrEmpty()) {
            item { ActivityScheduleDates(activity.dates, showOpeningHistory) }
        }
        if (submission != null) item { SubmissionLabel(submission) }
        if (showOpeningHistory && deadlineDue != null) {
            item { if (deadlineDue <= rememberCurrentTime()) DeadlinePassedLabel() }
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
internal fun ActivityScheduleDates(dates: List<CourseActivityDate>, showOpeningHistory: Boolean = false) {
    if (dates.isEmpty()) return
    val now = rememberCurrentTime()
    val visible = dates.filter { date ->
        showOpeningHistory || date.time > now || date.label.lowercase(Locale.ROOT) !in OpeningDateLabels
    }.sortedBy { it.time }
    if (visible.isEmpty()) return

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        visible.forEach { date ->
            val label = if (date.time <= now && date.label.lowercase(Locale.ROOT) in OpeningDateLabels) {
                stringResource(R.string.schedule_opened)
            } else date.label
            Text(
                stringResource(R.string.activity_date, label, localDeadline(date.time)),
                style = MaterialTheme.typography.bodyMedium,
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
