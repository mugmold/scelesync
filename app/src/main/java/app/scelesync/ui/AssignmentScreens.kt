package app.scelesync.ui

import android.text.Html
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.scelesync.R
import app.scelesync.SceleUiState
import app.scelesync.data.Assignment
import app.scelesync.data.PreviewImageLoader
import app.scelesync.data.moodleBrowserUrl
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay

private val DateLabel = DateTimeFormatter.ofPattern("EEE, MMM d, uuuu", Locale.ENGLISH)
private val TimeLabel = DateTimeFormatter.ofPattern("HH:mm z", Locale.ENGLISH)
private val SyncLabel = DateTimeFormatter.ofPattern("MMM d, HH:mm z", Locale.ENGLISH)
private val RetryHintDuration = 20.seconds
private const val SyncSuccessDurationMs = 800L

private enum class SyncIcon { Refresh, Syncing, Success }

@Composable
internal fun AssignmentList(
    state: SceleUiState.SignedIn,
    assignments: List<Assignment>,
    listState: LazyListState,
    selectedId: Long?,
    showCourse: Boolean,
    currentTime: Instant,
    groupRecent: Boolean,
    emptyLabel: Int,
    onSelect: (Long) -> Unit,
    header: @Composable () -> Unit,
) {
    val (main, recent) = remember(assignments, currentTime, groupRecent) {
        if (groupRecent) assignments.partition { it.dueAt?.isBefore(currentTime) != true }
        else assignments to emptyList()
    }
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(key = "header", contentType = "header") { header() }
        if (state.error != null || state.partial || assignments.isEmpty()) {
            item(key = "status", contentType = "status") {
                FeedStatus(
                    state,
                    emptyLabel = emptyLabel.takeIf { assignments.isEmpty() },
                    loadingLabel = R.string.fetching_assignments,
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
            items(recent, key = Assignment::id, contentType = { "assignment" }) { assignment ->
                AssignmentRow(assignment, selectedId == assignment.id, showCourse, onSelect, passed = true)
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
        items(main, key = Assignment::id, contentType = { "assignment" }) { assignment ->
            AssignmentRow(
                assignment, selectedId == assignment.id, showCourse, onSelect,
                passed = assignment.dueAt?.isBefore(currentTime) == true,
            )
        }
    }
}

@Composable
internal fun SyncHeader(
    state: SceleUiState.SignedIn,
    onRefresh: () -> Unit,
    onSignOut: () -> Unit,
    syncedAt: Instant?,
    needsRetry: Boolean,
) {
    var showAccount by remember { mutableStateOf(false) }
    val syncing = state.busy || state.loadingMoreAnnouncements
    val retryHintAt = state.retryHintAt
    val highlighted = needsRetry && retryHintAt != null
    var showRetryCaption by remember(highlighted, retryHintAt) {
        mutableStateOf(highlighted && retryHintAt.elapsedNow() < RetryHintDuration)
    }
    LaunchedEffect(highlighted, retryHintAt) {
        if (highlighted) {
            delay(RetryHintDuration - retryHintAt.elapsedNow())
            showRetryCaption = false
        }
    }
    var wasSyncing by remember { mutableStateOf(syncing) }
    var showSuccess by remember { mutableStateOf(false) }
    val syncJustSucceeded = !syncing && !needsRetry && (wasSyncing || showSuccess)

    LaunchedEffect(syncing, needsRetry) {
        val completed = wasSyncing && !syncing && !needsRetry
        wasSyncing = syncing
        showSuccess = completed
        if (completed) {
            delay(SyncSuccessDurationMs)
            showSuccess = false
        }
    }

    val colors = MaterialTheme.colorScheme
    val syncBackground by animateColorAsState(
        if (highlighted) {
            colors.primary.copy(alpha = 0.16f).compositeOver(colors.surface)
        } else {
            colors.surface
        },
        label = "Sync button background",
    )
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, top = 12.dp, end = 8.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
            if (syncedAt != null) {
                Text(
                    stringResource(R.string.synced_at, SyncLabel.format(syncedAt.atZone(LocalTimeZone.current))),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Surface(
            onClick = onRefresh,
            enabled = !syncing,
            shape = CircleShape,
            color = if (syncJustSucceeded) colors.surface else syncBackground,
        ) {
            Row(
                Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val tint = if (highlighted) colors.primary else colors.onSurface
                Crossfade(
                    targetState = when {
                        syncing -> SyncIcon.Syncing
                        syncJustSucceeded -> SyncIcon.Success
                        else -> SyncIcon.Refresh
                    },
                    modifier = Modifier.size(24.dp),
                    animationSpec = tween(180),
                    label = "sync icon",
                ) { icon ->
                    when (icon) {
                        SyncIcon.Syncing -> LoadingRing(Modifier.size(24.dp), label = stringResource(R.string.syncing))
                        SyncIcon.Success -> Icon(
                            Icons.Default.Check,
                            contentDescription = stringResource(R.string.sync_complete),
                            tint = colors.primary,
                        )
                        SyncIcon.Refresh -> Icon(
                            Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.refresh),
                            tint = tint,
                        )
                    }
                }
                AnimatedVisibility(
                    visible = showRetryCaption,
                    enter = expandHorizontally(expandFrom = Alignment.Start) + fadeIn(),
                    exit = shrinkHorizontally(shrinkTowards = Alignment.Start) + fadeOut(),
                ) {
                    Text(
                        stringResource(R.string.retry),
                        Modifier.padding(start = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        color = tint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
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
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.sign_out)) },
                    enabled = !state.busy && !state.loadingMoreAnnouncements,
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
        state.busy && state.syncedAt == null -> loadingLabel
        else -> emptyLabel
    } ?: return

    if (message == loadingLabel) {
        LoadingStatus(loadingLabel)
        return
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            stringResource(message),
            color = if (state.error != null) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (partial && state.error == null && emptyLabel != null) {
            Text(stringResource(emptyLabel), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun AssignmentRow(
    assignment: Assignment,
    selected: Boolean,
    showCourse: Boolean,
    onSelect: (Long) -> Unit,
    compact: Boolean = false,
    passed: Boolean = false,
) {
    val title = remember(assignment.title) { assignment.title.sceleText() }
    val course = remember(assignment.course) { assignment.course.title.sceleText() }
    Surface(
        selected = selected,
        onClick = { onSelect(assignment.id) },
        shape = MaterialTheme.shapes.medium,
        color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
        else MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.AutoMirrored.Filled.List,
                contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
                Text(
                    localDeadline(assignment.dueAt),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (passed) {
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
            }
        }
    }
}

@Composable
internal fun AssignmentDetail(assignment: Assignment, loadPreviewImage: PreviewImageLoader, onBack: () -> Unit) {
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
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    stringResource(R.string.assignment),
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(
                    title,
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineMedium,
                )
            }
            DuePanel(assignment.dueAt)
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
            Button(
                onClick = { openInBrowser(assignment.webUrl) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.open_in_scele))
            }
            if (linkFailed) {
                Text(stringResource(R.string.error_open_link), color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun DuePanel(dueAt: Instant?) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(
            Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.DateRange, contentDescription = null)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(R.string.due),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(localDeadline(dueAt), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

@Composable
private fun localDeadline(instant: Instant?): String {
    val deadline: ZonedDateTime = instant?.atZone(LocalTimeZone.current) ?: return stringResource(R.string.no_due)
    return stringResource(R.string.due_at, DateLabel.format(deadline), TimeLabel.format(deadline))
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
