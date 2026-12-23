package app.scelesync.ui

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clip
import app.scelesync.R
import app.scelesync.SceleUiState
import app.scelesync.data.Announcement
import app.scelesync.data.Deadline
import app.scelesync.data.PreviewImageLoader
import app.scelesync.data.moodleBrowserUrl
import app.scelesync.data.SubmissionStatus
import app.scelesync.data.submissionTarget
import java.time.Instant
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.ZonedDateTime
import java.util.Locale

private const val ANNOUNCEMENT_PREVIEW_COUNT = 3
private val OverviewDate = DateTimeFormatter.ofPattern("EEEE, MMM d", Locale.ENGLISH)

@StringRes
internal fun homeGreeting(time: LocalTime): Int = when (time.hour) {
    in 5..11 -> R.string.home_good_morning
    in 12..17 -> R.string.home_good_afternoon
    else -> R.string.home_good_evening
}

@Composable
internal fun HomeOverview(
    state: SceleUiState.SignedIn,
    deadlinePreview: List<Deadline>,
    recentDeadlineCount: Int,
    currentTime: Instant,
    listState: LazyListState,
    onOpenDeadline: (String) -> Unit,
    onOpenAnnouncement: (Long) -> Unit,
    onViewDeadlines: () -> Unit,
    onViewAnnouncements: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenAgenda: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val localNow = currentTime.atZone(LocalTimeZone.current)
    val next = remember(deadlinePreview, currentTime) { deadlinePreview.firstOrNull { it.dueAt >= currentTime } }
    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "overview", contentType = "heading") {
            Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                HomeGreetingHeader(localNow)
                Surface(
                    onClick = onOpenSearch, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerLow, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Search, null, tint = MaterialTheme.colorScheme.primary)
                        Text(stringResource(R.string.search_all_courses), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        item(key = "deadlines", contentType = "heading") {
            OverviewHeading(
                title = stringResource(R.string.recent_deadlines),
                count = recentDeadlineCount,
                onViewAll = onViewDeadlines,
            )
        }
        item(key = "next-deadline", contentType = "feature") {
            if (next != null) {
                FeaturePanel(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.extraLarge).clickable { onOpenDeadline(next.key) }) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        ActivityTypeTile(next.module, emphasized = true)
                        Text(stringResource(R.string.next_deadline), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary)
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(next.title.sceleText(), style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(next.course.title.sceleText(), color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(localDeadline(next.dueAt), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    DueDateChangeLabel(state.dueDateChanges[next.key], next.dueAt, currentTime)
                    ActivityStatuses(
                        state.submissions[next.submissionTarget]?.takeIf { it.status == SubmissionStatus.SUBMITTED },
                        passed = false,
                    )
                }
            } else if (state.syncedAt != null && !state.partial && state.error == null) {
                FeaturePanel(Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.no_upcoming_deadlines), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onOpenAgenda) { Text(stringResource(R.string.open_agenda)) }
                }
            }
        }
        if (deadlinePreview.isEmpty() && state.syncedAt == null || state.error != null || state.partial) {
            item(key = "deadline-status", contentType = "status") {
                FeedStatus(
                    state,
                    emptyLabel = R.string.no_recent_deadlines.takeIf { deadlinePreview.isEmpty() },
                    loadingLabel = R.string.fetching_deadlines,
                    showPartial = true,
                )
            }
        }
        items(deadlinePreview.filterNot { it.key == next?.key }, key = Deadline::key, contentType = { "deadline" }) {
            DeadlineRow(
                it, selected = false, showCourse = true, onSelect = onOpenDeadline, currentTime = currentTime, compact = true,
                passed = it.dueAt.isBefore(currentTime),
                modifier = Modifier.animateItem(),
                submission = state.submissions[it.submissionTarget],
                dueDateChange = state.dueDateChanges[it.key],
            )
        }
        item(key = "announcements", contentType = "heading") {
            Column(Modifier.padding(top = 14.dp)) {
                OverviewHeading(
                    title = stringResource(R.string.announcements),
                    onViewAll = onViewAnnouncements,
                )
            }
        }
        val duplicateError = state.error != null && state.error == state.announcementsError
        if (state.showAnnouncementStatus && !duplicateError) {
            item(key = "announcement-status", contentType = "status") { AnnouncementStatus(state) }
        }
        items(
            state.announcements.take(ANNOUNCEMENT_PREVIEW_COUNT),
            key = { "announcement-${it.id}" },
            contentType = { "announcement" },
        ) {
            AnnouncementRow(it, onOpenAnnouncement, Modifier.animateItem())
        }
    }
}

@Composable
private fun HomeGreetingHeader(now: ZonedDateTime) {
    val time = now.toLocalTime()
    val clock = localClock(time)
    val date = OverviewDate.format(now)
    val timestamp = stringResource(R.string.home_date_and_time, date, clock)
    val colors = MaterialTheme.colorScheme
    val secondary = MaterialTheme.typography.bodyMedium
    val digits = secondary.copy(fontFeatureSettings = "tnum")

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        HomeTimeText(
            stringResource(homeGreeting(time)), MaterialTheme.typography.displaySmall, colors.onSurface,
            Modifier.semantics { heading() },
        )
        FlowRow(
            Modifier.clearAndSetSemantics { contentDescription = timestamp },
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HomeTimeText(date, secondary, colors.onSurfaceVariant)
            Row {
                HomeTimeText(clock.substringBefore(':'), digits, colors.onSurfaceVariant)
                Text(":", style = digits, color = colors.onSurfaceVariant)
                HomeTimeText(clock.substringAfter(':'), digits, colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun HomeTimeText(value: String, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
    AnimatedContent(
        targetState = value,
        modifier = modifier,
        transitionSpec = {
            (slideInVertically(tween(200)) { it / 3 } + fadeIn(tween(200))) togetherWith
                (slideOutVertically(tween(200)) { -it / 3 } + fadeOut(tween(150)))
        },
        label = "home time change",
    ) { text -> Text(text, style = style, color = color) }
}

@Composable
internal fun AnnouncementsScreen(
    state: SceleUiState.SignedIn,
    listState: LazyListState,
    onBack: () -> Unit,
    onOpen: (Long) -> Unit,
    onLoadMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "heading", contentType = "heading") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BackButton(onBack)
                Text(
                    stringResource(R.string.announcements),
                    Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall,
                )
            }
        }
        if (state.showAnnouncementStatus) {
            item(key = "status", contentType = "status") { AnnouncementStatus(state) }
        }
        items(state.announcements, key = Announcement::id, contentType = { "announcement" }) {
            AnnouncementRow(it, onOpen, Modifier.animateItem())
        }
        if (state.news.nextPage != null) {
            item(key = "load-more", contentType = "footer") {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    state.loadMoreError?.let { message ->
                        Text(
                            stringResource(message),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (state.loadingMoreAnnouncements) {
                        LoadingStatus(R.string.loading_more_announcements)
                    } else {
                        TextButton(onClick = onLoadMore, enabled = !state.isSyncing) {
                            val label = if (state.loadMoreError == null) R.string.load_more else R.string.retry
                            Text(stringResource(label))
                        }
                    }
                }
            }
        }
    }
}

private val SceleUiState.SignedIn.showAnnouncementStatus: Boolean
    get() = announcements.isEmpty() || announcementsError != null || announcementsPartial ||
        busy && announcementsSyncedAt == null

@Composable
internal fun AnnouncementDetail(announcement: Announcement?, loadPreviewImage: PreviewImageLoader, onBack: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    var linkFailed by remember { mutableStateOf(false) }
    val openLink: (String) -> Unit = { url ->
        try {
            uriHandler.openUri(url)
            linkFailed = false
        } catch (_: IllegalArgumentException) {
            linkFailed = true
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            BackButton(onBack)
            Text(stringResource(R.string.announcements), style = MaterialTheme.typography.titleLarge)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (announcement == null) {
                LoadNotice(stringResource(R.string.announcement_no_longer_loaded))
                return@Column
            }
            val title = remember(announcement.title) { announcement.title.sceleText() }
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
            PublicationDate(announcement.publishedAt)
            if (announcement.contentHtml.isNotBlank()) {
                MoodlePreview(announcement.contentHtml, announcement.webUrl, loadPreviewImage, openLink)
            }
            if (announcement.attachments.isNotEmpty()) {
                Text(stringResource(R.string.attachments), Modifier.semantics { heading() })
                announcement.attachments.forEach { attachment ->
                    val link = remember(attachment.url, announcement.webUrl) {
                        attachment.url?.let { moodleBrowserUrl(it, announcement.webUrl) }
                    }
                    if (link == null) {
                        Text(attachment.name)
                    } else {
                        TextButton(onClick = { openLink(link) }) {
                            Text(stringResource(R.string.open_attachment, attachment.name))
                        }
                    }
                }
            }
            Button(onClick = { openLink(announcement.webUrl) }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text(stringResource(R.string.open_in_scele))
            }
            if (linkFailed) Text(stringResource(R.string.error_open_link), color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun BackButton(onBack: () -> Unit) {
    IconButton(onClick = onBack) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
    }
}

@Composable
private fun OverviewHeading(title: String, count: Int = 0, onViewAll: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        TextButton(onClick = onViewAll) {
            Text(if (count > 0) stringResource(R.string.view_all_count, count) else stringResource(R.string.view_all))
        }
    }
}

@Composable
private fun AnnouncementStatus(state: SceleUiState.SignedIn) {
    val label = state.announcementsError ?: when {
        state.announcementsPartial -> R.string.announcements_partial
        state.busy && state.announcementsSyncedAt == null -> R.string.fetching_announcements
        else -> R.string.no_announcements
    }
    if (label == R.string.fetching_announcements) {
        LoadingStatus(label)
        return
    }

    Text(
        stringResource(label),
        color = if (state.announcementsError != null) MaterialTheme.colorScheme.error
        else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun AnnouncementRow(announcement: Announcement, onOpen: (Long) -> Unit, modifier: Modifier) {
    val title = remember(announcement.title) { announcement.title.sceleText() }
    Surface(
        onClick = { onOpen(announcement.id) },
        modifier = modifier.fillMaxWidth().revealContentChange(title to announcement.publishedAt),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.large,
    ) {
        Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            ActivityTypeTile("forum")
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                PublicationDate(announcement.publishedAt)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PublicationDate(instant: Instant?) {
    if (instant != null) {
        Text(
            localDayLabel(instant),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
