package app.scelesync.ui

import android.text.Html
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Check
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.scelesync.R
import app.scelesync.SceleUiState
import app.scelesync.data.ActivityGrade
import app.scelesync.data.TrackedActivityKind
import app.scelesync.data.Assignment
import app.scelesync.data.CourseActivity
import app.scelesync.data.CourseActivityDate
import app.scelesync.data.Deadline
import app.scelesync.data.DueDateChange
import app.scelesync.data.SubmissionCheck
import app.scelesync.data.SubmissionStatus
import app.scelesync.data.submissionTarget
import app.scelesync.data.futureOpening
import app.scelesync.data.PreviewImageLoader
import app.scelesync.data.moodleBrowserUrl
import java.time.Instant


@Composable
internal fun DeadlineList(
    state: SceleUiState.SignedIn,
    deadlines: List<Deadline>,
    listState: LazyListState,
    selectedId: String?,
    showCourse: Boolean,
    currentTime: Instant,
    groupRecent: Boolean,
    emptyLabel: Int,
    onSelect: (String) -> Unit,
    courseHeader: (LazyListScope.() -> Unit)? = null,
    header: @Composable () -> Unit,
) {
    val (main, recent) = remember(deadlines, currentTime, groupRecent) {
        if (groupRecent) deadlines.partition { !it.dueAt.isBefore(currentTime) }
        else deadlines to emptyList()
    }
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        courseHeader?.invoke(this)
        item(key = "header", contentType = "header") { header() }
        if (state.error != null || state.partial || deadlines.isEmpty()) {
            item(key = "status", contentType = "status") {
                FeedStatus(
                    state,
                    emptyLabel = emptyLabel.takeIf { deadlines.isEmpty() },
                    loadingLabel = R.string.fetching_deadlines,
                    showPartial = true,
                )
            }
        }
        if (groupRecent && (recent.isNotEmpty() || main.isNotEmpty())) {
            item(key = "passed", contentType = "section") {
                Text(
                    stringResource(R.string.recently_passed),
                    Modifier.padding(top = 12.dp).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                )
                if (recent.isEmpty()) {
                    Text(
                        stringResource(R.string.no_passed_deadlines),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            items(recent, key = Deadline::key, contentType = { "deadline" }) { deadline ->
                DeadlineRow(
                    deadline, selectedId == deadline.key, showCourse, onSelect, currentTime,
                    passed = true, modifier = Modifier.animateItem(), submission = state.submissions[deadline.submissionTarget],
                    showOpeningHistory = !showCourse,
                    dueDateChange = state.dueDateChanges[deadline.key],
                )
            }
        }
        if (groupRecent && main.isNotEmpty()) {
            item(key = "upcoming", contentType = "section") {
                Text(
                    stringResource(R.string.range_upcoming),
                    Modifier.padding(top = 12.dp).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
        items(main, key = Deadline::key, contentType = { "deadline" }) { deadline ->
            DeadlineRow(
                deadline, selectedId == deadline.key, showCourse, onSelect, currentTime,
                passed = deadline.dueAt.isBefore(currentTime),
                modifier = Modifier.animateItem(),
                submission = state.submissions[deadline.submissionTarget],
                showOpeningHistory = !showCourse,
                dueDateChange = state.dueDateChanges[deadline.key],
            )
        }
    }
}

@Composable
internal fun SyncHeader(
    state: SceleUiState.SignedIn,
    onRefresh: () -> Unit,
    onSignOut: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenInbox: () -> Unit,
    hasUnreadInbox: Boolean,
    syncedAt: Instant?,
    needsRetry: Boolean,
    onOpenSearch: () -> Unit,
    showSearchAction: Boolean,
    currentTime: Instant,
) {
    var showAccount by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(start = 14.dp, top = 6.dp, end = 6.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SceleBrandMark(Modifier.size(36.dp))
        Text(stringResource(R.string.app_name), Modifier.weight(1f).padding(start = 9.dp),
            style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (showSearchAction) IconButton(onClick = onOpenSearch) {
            Icon(Icons.Default.Search, contentDescription = stringResource(R.string.search_all_courses))
        }
        SyncButton(
            syncing = state.isSyncing && state.detailRefresh == null,
            enabled = !state.isSyncing,
            marksCompletion = state.busy || state.backgroundSync,
            needsRetry = needsRetry,
            retryHintAt = state.retryHintAt,
            onRefresh = onRefresh,
        )
        IconButton(onClick = onOpenInbox) {
            BadgedBox(badge = { if (hasUnreadInbox) Badge(containerColor = MaterialTheme.colorScheme.error) }) {
                Icon(
                    painterResource(R.drawable.ic_inbox),
                    contentDescription = stringResource(
                        if (hasUnreadInbox) R.string.notification_inbox_unread else R.string.notification_inbox,
                    ),
                )
            }
        }
        Box {
            IconButton(onClick = { showAccount = true }) {
                Icon(Icons.Default.AccountCircle, contentDescription = stringResource(R.string.account))
            }
            DropdownMenu(expanded = showAccount, onDismissRequest = { showAccount = false }) {
                if (state.accountName.isNotBlank()) {
                    Text(
                        state.accountName,
                        Modifier.widthIn(max = 240.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (syncedAt != null) {
                    val label = if (syncedAt > currentTime.minusSeconds(60)) stringResource(R.string.dashboard_synced_just_now)
                    else stringResource(R.string.dashboard_synced_at, localDeadline(syncedAt))
                    Text(label, Modifier.widthIn(max = 240.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.settings)) },
                    onClick = {
                        showAccount = false
                        onOpenSettings()
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.sign_out)) },
                    enabled = !state.hasForegroundSync,
                    onClick = {
                        showAccount = false
                        onSignOut()
                    },
                )
            }
        }
    }
}

@Composable
internal fun FeedStatus(
    state: SceleUiState.SignedIn,
    emptyLabel: Int?,
    loadingLabel: Int,
    showPartial: Boolean = false,
) {
    val partial = showPartial && state.partial
    val message = state.error ?: when {
        partial -> R.string.feed_partial
        state.isSyncing && state.syncedAt == null -> loadingLabel
        else -> emptyLabel
    } ?: return

    if (message == loadingLabel) {
        LoadingStatus(loadingLabel)
        return
    }

    if (state.error != null || partial) LoadNotice(stringResource(message))
    else Text(stringResource(message), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun DeadlineRow(
    deadline: Deadline,
    selected: Boolean,
    showCourse: Boolean,
    onSelect: (String) -> Unit,
    currentTime: Instant,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    passed: Boolean = false,
    submission: SubmissionCheck? = null,
    showOpeningHistory: Boolean = false,
    dueDateChange: DueDateChange? = null,
) {
    val title = remember(deadline.title) { deadline.title.sceleText() }
    val course = remember(deadline.course) { deadline.course.title.sceleText() }
    Surface(
        selected = selected,
        onClick = { onSelect(deadline.key) },
        shape = MaterialTheme.shapes.medium,
        color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
        else MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth().revealContentChange(listOf(title, course, deadline.dueAt, deadline.opensAt)),
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ActivityTypeTile(deadline.module, emphasized = selected)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = if (compact) 2 else Int.MAX_VALUE,
                    overflow = TextOverflow.Ellipsis,
                )
                if (showCourse && course.isNotBlank()) {
                    Text(
                        course,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (compact) 1 else Int.MAX_VALUE,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val opening = if (showOpeningHistory) deadline.opensAt else deadline.opensAt.futureOpening(currentTime)
                opening?.let {
                    DeadlineDateLine(if (it > currentTime) R.string.schedule_opens else R.string.schedule_opened, it)
                }
                DeadlineDateLine(R.string.due, deadline.dueAt)
                DueDateChangeLabel(dueDateChange, deadline.dueAt, currentTime)
                ActivityStatuses(submission?.takeIf { it.status == SubmissionStatus.SUBMITTED }, passed)
            }
        }
    }
}

@Composable
internal fun DueDateChangeLabel(change: DueDateChange?, dueAt: Instant, now: Instant) {
    if (change == null || !change.appliesTo(dueAt, now)) return

    Text(stringResource(R.string.due_date_changed), style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary)
    DeadlineDateLine(R.string.previous_due, change.previous)
}

@Composable
private fun DeadlineDateLine(label: Int, time: Instant) {
    Text(
        stringResource(R.string.activity_date, stringResource(label), localDeadline(time)),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun DeadlineDetail(
    deadline: Deadline, loadPreviewImage: PreviewImageLoader, onBack: () -> Unit, submission: SubmissionCheck? = null,
    showOpeningHistory: Boolean = false,
    submissionUnavailable: Boolean = false,
    notice: (@Composable () -> Unit)? = null,
    grades: List<ActivityGrade> = emptyList(),
) {
    val assignment = deadline.assignment
    if (assignment != null) {
        AssignmentDetail(
            assignment.copy(dueAt = deadline.dueAt), loadPreviewImage, onBack, submission, showOpeningHistory,
            submissionUnavailable = submissionUnavailable || submission?.verified == false,
            notice = notice, grades = grades,
        )
        return
    }

    val activity = deadline.calendarActivity()
    CourseContentDetail(
        deadline.course, deadline.title, activity.description, loadPreviewImage, onBack, activity,
        submission, showOpeningHistory, deadline.dueAt, submissionUnavailable || submission?.verified == false, notice, grades,
    )
}

@Composable
internal fun Deadline.calendarActivity(): CourseActivity {
    val event = requireNotNull(event)
    val original = activity
    val dates = buildList {
        opensAt?.let { add(CourseActivityDate(stringResource(R.string.schedule_opens), it)) }
        add(CourseActivityDate(stringResource(R.string.due), dueAt))
    }
    return original?.copy(webUrl = original.webUrl ?: event.webUrl, dates = dates) ?: CourseActivity(
        id = event.moduleId ?: event.id,
        title = title,
        type = module,
        description = event.description,
        webUrl = event.webUrl,
        restricted = false,
        restriction = "",
        indent = 0,
        dates = dates,
        files = emptyList(),
    )
}

@Composable
internal fun AssignmentDetail(
    assignment: Assignment, loadPreviewImage: PreviewImageLoader, onBack: () -> Unit, submission: SubmissionCheck? = null,
    showOpeningHistory: Boolean = false,
    extensionDue: Instant? = submission?.extensionDue,
    submissionUnavailable: Boolean = false,
    notice: (@Composable () -> Unit)? = null,
    grades: List<ActivityGrade> = emptyList(),
) {
    val title = remember(assignment.title) { assignment.title.sceleText() }
    val course = remember(assignment.course) { assignment.course.title.sceleText() }
    val uriHandler = LocalUriHandler.current
    var linkFailed by remember { mutableStateOf(false) }
    val openInBrowser: (String) -> Unit = { url ->
        try {
            uriHandler.openUri(url)
            linkFailed = false
        } catch (_: IllegalArgumentException) {
            linkFailed = true
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
            }
            Text(
                course.ifBlank { stringResource(R.string.assignments) },
                modifier = Modifier.padding(end = 12.dp),
                style = MaterialTheme.typography.titleLarge,
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            notice?.invoke()
            val now = rememberCurrentTime()
            val opening = if (showOpeningHistory) assignment.opensAt else assignment.opensAt.futureOpening(now)
            val due = listOfNotNull(assignment.dueAt, extensionDue).maxOrNull()
            FeaturePanel(Modifier.fillMaxWidth()) {
                ActivityTypeTile(assignment.kind.module, emphasized = true)
                Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
                if (opening != null || due != null || submission != null || submissionUnavailable) {
                    opening?.let { DeadlineDateLine(if (it > now) R.string.schedule_opens else R.string.schedule_opened, it) }
                    due?.let {
                        DeadlineDateLine(if (assignment.kind == TrackedActivityKind.Quiz) R.string.quiz_closes else R.string.due, it)
                    }
                    ActivityStatuses(submission, due?.let { it <= now } == true, submissionUnavailable)
                }
                ActivityGradeLines(grades)
            }
            Button(onClick = { openInBrowser(assignment.webUrl) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.open_in_scele))
            }
            if (linkFailed) Text(stringResource(R.string.error_open_link), color = MaterialTheme.colorScheme.error)
            if (assignment.instructionsHtml.isNotBlank()) {
                DetailSection(stringResource(R.string.instructions)) {
                    MoodlePreview(assignment.instructionsHtml, assignment.webUrl, loadPreviewImage, openInBrowser)
                }
            }
            if (assignment.attachments.isNotEmpty()) {
                DetailSection(stringResource(R.string.attachments)) {
                    assignment.attachments.forEach { attachment ->
                        val link = remember(attachment.url, assignment.webUrl) {
                            attachment.url?.let { moodleBrowserUrl(it, assignment.webUrl) }
                        }
                        if (link == null) {
                            Text(attachment.name, style = MaterialTheme.typography.bodyMedium)
                        } else {
                            TextButton(onClick = { openInBrowser(link) }) {
                                Text(stringResource(R.string.open_attachment, attachment.name))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun DeadlinePassedLabel() {
    Row(
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Default.Warning, contentDescription = null,
            modifier = Modifier.size(13.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Text(
            stringResource(R.string.deadline_passed),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
internal fun SubmissionLabel(submission: SubmissionCheck?) {
    val status = when (submission?.status) {
        SubmissionStatus.SUBMITTED -> R.string.submission_submitted
        SubmissionStatus.NOT_SUBMITTED -> R.string.submission_pending
        SubmissionStatus.IN_PROGRESS -> R.string.submission_in_progress
        else -> return
    }
    if (submission.status == SubmissionStatus.SUBMITTED) {
        val colors = MaterialTheme.colorScheme
        Row(Modifier.clip(MaterialTheme.shapes.small).background(colors.tertiaryContainer).padding(horizontal = 7.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Check, null, Modifier.size(13.dp), tint = colors.onTertiaryContainer)
            Text(stringResource(status), style = MaterialTheme.typography.labelMedium, color = colors.onTertiaryContainer)
        }
    } else {
        Text(stringResource(status), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun ActivityMetadata(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

@Composable
internal fun ActivityStatuses(submission: SubmissionCheck?, passed: Boolean, unavailable: Boolean = false) {
    if (submission == null && !passed && !unavailable) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        SubmissionLabel(submission)
        if (passed) DeadlinePassedLabel()
        if (unavailable) {
            val label = if (submission == null || submission.status == SubmissionStatus.UNKNOWN) R.string.submission_unavailable
            else R.string.submission_saved_unverified
            Text(stringResource(label), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun DetailSection(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, modifier = Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        content()
    }
}

internal fun String.sceleText(): String = if ('<' in this || '&' in this) {
    Html.fromHtml(this, Html.FROM_HTML_MODE_COMPACT).toString().trim()
} else {
    trim()
}
