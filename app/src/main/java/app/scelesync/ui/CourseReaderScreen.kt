package app.scelesync.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.scelesync.R
import app.scelesync.data.AssignmentAttachment
import app.scelesync.data.ActivityGrade
import app.scelesync.data.Course
import app.scelesync.data.CourseActivity
import app.scelesync.data.CourseReadRequest
import app.scelesync.data.CourseReading
import app.scelesync.data.ForumDiscussion
import app.scelesync.data.ForumPost
import app.scelesync.data.PreviewImageLoader
import app.scelesync.data.SavedCourseReading
import app.scelesync.data.SceleException
import app.scelesync.data.SceleFailure
import app.scelesync.data.forumModuleUrl
import app.scelesync.data.forumIntroduction
import app.scelesync.data.forumThreadUrl
import java.time.Instant
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal typealias SavedCourseReadingLoader = suspend (CourseReadRequest) -> SavedCourseReading?
internal typealias CourseReadingLoader = suspend (CourseReadRequest, Boolean, () -> Unit) -> CourseReading?

private const val DescriptionPreviewLength = 280

@Composable
internal fun CourseForumScreen(
    course: Course,
    activity: CourseActivity,
    loadImage: PreviewImageLoader,
    savedReading: SavedCourseReadingLoader,
    fetchReading: CourseReadingLoader,
    onBack: () -> Unit,
    initialDiscussionId: Long? = null,
    initialDiscussionSubject: String = "",
    scheduleNotice: (@Composable () -> Unit)? = null,
    grades: List<ActivityGrade> = emptyList(),
) {
    val request = remember(course.id, activity.id) { CourseReadRequest.Forum(course.id, activity.id) }
    var discussionId by rememberSaveable { mutableStateOf(initialDiscussionId) }
    var discussionSubject by rememberSaveable { mutableStateOf(initialDiscussionSubject) }
    var showDescription by rememberSaveable { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var page by remember { mutableIntStateOf(0) }
    var requestPending by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(true) }
    var forceNextRequest by remember { mutableStateOf(false) }
    var firstPage by remember { mutableStateOf<CourseReading.Forum?>(null) }
    var loadedThrough by remember { mutableIntStateOf(0) }
    var loaded by remember { mutableStateOf<CourseReading.Forum?>(null) }
    var error by remember { mutableStateOf<Int?>(null) }
    var retryHintAt by remember { mutableStateOf<TimeMark?>(null) }
    val listState = rememberLazyListState()

    LaunchedEffect(request, page, refresh) {
        checking = true
        val force = forceNextRequest
        forceNextRequest = false
        if (page == 0 && loaded == null && refresh == 0) {
            val saved = savedReading(request)
            loaded = saved?.reading as? CourseReading.Forum
            firstPage = saved?.firstForumPage
            loadedThrough = saved?.lastForumPage ?: 0
        }
        val (incoming, failure) = loadReading(fetchReading, request.copy(page = page, forumId = loaded?.forumId), force) {
            requestPending = true
        }
        val received = incoming as? CourseReading.Forum
        val incomingPage = if (page == 0) received?.firstPageOnly() else received
        if (incomingPage != null) {
            val previous = loaded
            if (page == 0) {
                val sameOrder = firstPage?.sameFirstPageOrder(incomingPage) == true
                loaded = if (sameOrder && previous != null && loadedThrough > 0 && incomingPage.hasMore) {
                    previous.updateFirstPage(incomingPage)
                } else {
                    loadedThrough = 0
                    incomingPage
                }
                firstPage = incomingPage
            } else {
                val appended = previous?.append(incomingPage) ?: incomingPage
                loaded = appended.copy(partial = firstPage?.partial == true || appended.partial)
                if (!appended.partial) loadedThrough = page
            }
        } else if (failure == R.string.error_access) {
            loaded = null
            firstPage = null
            loadedThrough = 0
        }
        if (incoming != null || failure != null) {
            if (requestPending || error != failure || incoming != null) {
                retryHintAt = if (failure != null || loaded?.partial == true) TimeSource.Monotonic.markNow() else null
            }
            error = failure
        }
        requestPending = false
        checking = false
    }

    val selected = discussionId
    val forum = loaded
    val forumUrl = activity.webUrl ?: forumModuleUrl(activity.id)
    val description = remember(forum?.description, activity.description) {
        forumIntroduction(forum?.description, activity.description)
    }
    val viewingThread = selected != null && forum != null
    ForegroundRefresh(request, enabled = !viewingThread) {
        if (!checking) {
            checking = true
            page = 0
            refresh++
        }
    }
    val (open, linkFailed) = rememberReadingBrowser()
    val retryForum: () -> Unit = {
        if (!checking) {
            checking = true
            forceNextRequest = true
            page = 0
            refresh++
        }
    }

    BackHandler(enabled = viewingThread || showDescription) {
        if (viewingThread) discussionId = null else showDescription = false
    }
    if (viewingThread) {
        val threadRequest = CourseReadRequest.Thread(course.id, activity.id, selected, forum.forumId)
        key(selected) {
            ForumThreadScreen(
                subject = discussionSubject,
                request = threadRequest,
                loadImage = loadImage,
                savedReading = savedReading,
                fetchReading = fetchReading,
                onBack = { discussionId = null },
            )
        }
        return
    }
    if (showDescription) {
        ForumDescriptionScreen(description, forumUrl, loadImage, open, linkFailed, error, forum?.partial == true, checking, retryForum) {
            showDescription = false
        }
        return
    }

    Column(Modifier.fillMaxSize()) {
        ReaderHeader(
            title = activity.title,
            onBack = onBack,
            refreshing = requestPending,
            retryHintAt = retryHintAt,
            refreshLabel = R.string.refresh_forum,
            onRefresh = retryForum,
        )
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item("forum-overview") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (description.isNotBlank()) {
                        ForumDescriptionSummary(description, onOpen = { showDescription = true })
                    } else if (forum != null && forum.discussions.isNotEmpty()) {
                        ReaderMessage(R.string.forum_no_description)
                    }
                    ActivityScheduleDates(activity.dates, rememberCurrentTime())
                    ActivityGradeLines(grades)
                    scheduleNotice?.invoke()
                    ReaderActions { BrowserButton(forumUrl, open) }
                    if (linkFailed) ReaderMessage(R.string.error_open_link)
                    ReadingAttachments(forum?.files.orEmpty(), open)
                    Text(
                        stringResource(R.string.discussions),
                        Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleLarge,
                    )
                }
            }
            error?.let { message -> item("error") { ReadingLoadNotice(message, forum != null, retryForum, !checking) } }
            if (error == null && forum?.partial == true) item("partial") {
                LoadNotice(stringResource(R.string.activity_partial), retryForum, !checking)
            }
            if (!checking && error == null && forum?.discussions.isNullOrEmpty()) {
                item("empty") { ReaderMessage(R.string.no_discussions) }
            }
            items(forum?.discussions.orEmpty(), key = ForumDiscussion::id) { discussion ->
                Surface(
                    onClick = {
                        discussionSubject = discussion.subject
                        discussionId = discussion.id
                    },
                    modifier = Modifier.animateItem().fillMaxWidth().revealContentChange(discussion),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(discussion.subject.sceleText(), style = MaterialTheme.typography.titleMedium)
                        PostByline(discussion.author, discussion.createdAt)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                pluralStringResource(R.plurals.forum_replies, discussion.replyCount, discussion.replyCount),
                                style = MaterialTheme.typography.labelMedium,
                            )
                            if (discussion.pinned) Text(stringResource(R.string.forum_pinned), style = MaterialTheme.typography.labelMedium)
                            if (discussion.locked) Text(stringResource(R.string.forum_closed), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
            if (requestPending && (forum == null || page > 0)) {
                item("loading") { LoadingStatus(R.string.fetching_discussions) }
            } else if (forum?.hasMore == true && error != R.string.error_access) {
                item("more") {
                    ReaderActions {
                        OutlinedButton(enabled = !checking, onClick = {
                            checking = true
                            forceNextRequest = error != null
                            page = loadedThrough + 1
                            refresh++
                        }) {
                            Text(stringResource(R.string.load_more))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ForumDescriptionSummary(description: String, onOpen: () -> Unit) {
    val summary = remember(description) { description.sceleText().descriptionExcerpt() }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(R.string.forum_description),
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
            )
            if (summary.isNotBlank()) {
                Text(summary, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            }
            TextButton(onClick = onOpen, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text(stringResource(R.string.read_more))
            }
        }
    }
}

private fun String.descriptionExcerpt(): String = if (length <= DescriptionPreviewLength) this
else take(DescriptionPreviewLength).substringBeforeLast(' ') + "…"

@Composable
private fun ForumDescriptionScreen(
    description: String,
    forumUrl: String,
    loadImage: PreviewImageLoader,
    open: (String) -> Unit,
    linkFailed: Boolean,
    error: Int?,
    partial: Boolean,
    checking: Boolean,
    onRetry: () -> Unit,
    onBack: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        ReaderHeader(stringResource(R.string.forum_description), onBack)
        LazyColumn(
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (error != null) item { ReadingLoadNotice(error, description.isNotBlank(), onRetry, !checking) }
            else if (partial) item { LoadNotice(stringResource(R.string.activity_partial), onRetry, !checking) }
            item { MoodlePreview(description, forumUrl, loadImage, open, allowProfileLinks = false) }
            item {
                ReaderActions { BrowserButton(forumUrl, open) }
                if (linkFailed) ReaderMessage(R.string.error_open_link)
            }
        }
    }
}

@Composable
private fun ForumThreadScreen(
    subject: String,
    request: CourseReadRequest.Thread,
    loadImage: PreviewImageLoader,
    savedReading: SavedCourseReadingLoader,
    fetchReading: CourseReadingLoader,
    onBack: () -> Unit,
) {
    val (reading, pending, error, retryHintAt, refresh) = rememberSingleReading(request, savedReading, fetchReading)
    val thread = reading as? CourseReading.Thread
    val posts = thread?.posts.orEmpty()
    val byId = remember(posts) { posts.associateBy(ForumPost::id) }
    val original = remember(posts) { posts.firstOrNull { it.parentId == null } }
    val showInitialLoading = pending && thread == null
    val hasStatus = showInitialLoading || error != null || thread?.partial == true || posts.isEmpty()
    var showOriginalBody by rememberSaveable(request.discussionId) { mutableStateOf(false) }
    val url = forumThreadUrl(request.discussionId)
    val (open, linkFailed) = rememberReadingBrowser()
    Column(Modifier.fillMaxSize()) {
        ReaderHeader(
            title = subject,
            onBack = onBack,
            refreshing = pending,
            retryHintAt = retryHintAt,
            refreshLabel = R.string.refresh_discussion,
            onRefresh = refresh,
        )
        LazyColumn(
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (hasStatus || original == null) {
                item("status") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (original == null) ReaderActions { BrowserButton(url, open) }
                        if (linkFailed && original == null) ReaderMessage(R.string.error_open_link)
                        if (showInitialLoading) LoadingStatus(R.string.fetching_posts)
                        if (error != null) ReadingLoadNotice(error, thread != null, refresh, !pending)
                        else if (thread?.partial == true) LoadNotice(stringResource(R.string.activity_partial), refresh, !pending)
                        else if (thread != null && posts.isEmpty()) ReaderMessage(R.string.no_forum_posts)
                    }
                }
            }
            items(posts, key = ForumPost::id) { post ->
                Surface(
                    modifier = Modifier.animateItem(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        PostByline(post.author, post.createdAt)
                        val parent = byId[post.parentId]
                        if (parent != null) {
                            ReaderMessage(stringResource(R.string.reply_to_author, parent.author ?: stringResource(R.string.unknown_author)))
                        } else if (post.parentId == null) {
                            ReaderMessage(R.string.original_post)
                        }
                        if (post.privateReply) ReaderMessage(R.string.private_reply)
                        if (post.modifiedAt != null && post.createdAt != null && post.modifiedAt > post.createdAt) {
                            ReaderMessage(stringResource(R.string.post_edited, localDeadline(post.modifiedAt)))
                        }
                        if (post.subject.isNotBlank() && post.subject.sceleText() != subject.sceleText()) {
                            Text(post.subject.sceleText(), style = MaterialTheme.typography.titleMedium)
                        }
                        val isOriginal = post.id == original?.id
                        if (post.deleted) {
                            ReaderMessage(R.string.post_deleted)
                        } else if (post.html.isNotBlank()) {
                            val plain = remember(post.html) { if (isOriginal) post.html.sceleText() else "" }
                            val collapsible = plain.length > DescriptionPreviewLength
                            if (collapsible && !showOriginalBody) {
                                Text(
                                    plain.descriptionExcerpt(),
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            } else {
                                MoodlePreview(post.html, url, loadImage, open, allowProfileLinks = false)
                            }
                            if (collapsible) {
                                TextButton(
                                    onClick = { showOriginalBody = !showOriginalBody },
                                    modifier = Modifier.align(Alignment.CenterHorizontally),
                                ) {
                                    Text(stringResource(if (showOriginalBody) R.string.show_less else R.string.read_more))
                                }
                            }
                        }
                        if (isOriginal) {
                            ReaderActions { BrowserButton(url, open) }
                            if (linkFailed) ReaderMessage(R.string.error_open_link)
                        }
                        ReadingAttachments(post.files, open)
                    }
                }
            }
        }
    }
}

@Composable
internal fun CoursePageScreen(
    course: Course,
    activity: CourseActivity,
    loadImage: PreviewImageLoader,
    savedReading: SavedCourseReadingLoader,
    fetchReading: CourseReadingLoader,
    onBack: () -> Unit,
    grades: List<ActivityGrade> = emptyList(),
) {
    val request = CourseReadRequest.Page(course.id, activity.id)
    val (content, pending, error, retryHintAt, refresh) = rememberSingleReading(request, savedReading, fetchReading)
    val page = content as? CourseReading.Page
    val url = activity.webUrl
    val (open, linkFailed) = rememberReadingBrowser()
    Column(Modifier.fillMaxSize()) {
        ReaderHeader(
            title = activity.title,
            onBack = onBack,
            refreshing = pending,
            retryHintAt = retryHintAt,
            refreshLabel = R.string.refresh_page,
            onRefresh = refresh,
        )
        LazyColumn(
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (grades.isNotEmpty()) item("grades") { ActivityGradeLines(grades) }
            val html = page?.html?.ifBlank { activity.description } ?: activity.description
            if (pending && page == null && html.isBlank()) item("loading") { LoadingStatus(R.string.fetching_page) }
            if (error != null) item("error") {
                ReadingLoadNotice(error, hasContent = page != null || html.isNotBlank(), refresh, !pending)
            }
            if (html.isNotBlank() && url != null) item("page") { MoodlePreview(html, url, loadImage, open) }
            if (page != null && error == null && html.isBlank()) item("empty") { ReaderMessage(R.string.empty_page) }
            item("files") { ReadingAttachments(page?.files ?: activity.files, open) }
            if (url != null) item("browser") {
                ReaderActions { BrowserButton(url, open) }
                if (linkFailed) ReaderMessage(R.string.error_open_link)
            }
        }
    }
}

private data class ReadingUi(
    val reading: CourseReading?,
    val pending: Boolean,
    val error: Int?,
    val retryHintAt: TimeMark?,
    val refresh: () -> Unit,
)

@Composable
private fun rememberSingleReading(
    request: CourseReadRequest,
    savedReading: SavedCourseReadingLoader,
    fetchReading: CourseReadingLoader,
): ReadingUi {
    var refresh by remember(request) { mutableIntStateOf(0) }
    var forceNextRequest by remember(request) { mutableStateOf(false) }
    var cached by remember(request) { mutableStateOf<CourseReading?>(null) }
    var error by remember(request) { mutableStateOf<Int?>(null) }
    var pending by remember(request) { mutableStateOf(false) }
    var checking by remember(request) { mutableStateOf(true) }
    var retryHintAt by remember(request) { mutableStateOf<TimeMark?>(null) }
    LaunchedEffect(request, refresh) {
        checking = true
        val force = forceNextRequest
        forceNextRequest = false
        if (cached == null && refresh == 0) cached = savedReading(request)?.reading
        val (incoming, failure) = loadReading(fetchReading, request, force) { pending = true }
        if (incoming != null || failure == R.string.error_access) cached = incoming
        if (incoming != null || failure != null) {
            if (pending || error != failure || incoming != null) {
                val partial = (incoming as? CourseReading.Thread)?.partial == true
                retryHintAt = if (failure != null || partial) TimeSource.Monotonic.markNow() else null
            }
            error = failure
        }
        pending = false
        checking = false
    }
    ForegroundRefresh(request) {
        if (!checking) {
            checking = true
            refresh++
        }
    }
    return ReadingUi(cached, pending, error, retryHintAt) {
        if (!checking) {
            checking = true
            forceNextRequest = true
            refresh++
        }
    }
}

private suspend fun loadReading(
    loader: CourseReadingLoader,
    request: CourseReadRequest,
    force: Boolean,
    onSyncing: () -> Unit,
): Pair<CourseReading?, Int?> = try {
    loader(request, force, onSyncing) to null
} catch (error: SceleException) {
    null to if (error.failure == SceleFailure.ACCESS_DENIED) R.string.error_access else R.string.error_service
}

@Composable
private fun ReaderHeader(
    title: String,
    onBack: () -> Unit,
    refreshing: Boolean = false,
    retryHintAt: TimeMark? = null,
    refreshLabel: Int = R.string.refresh,
    onRefresh: (() -> Unit)? = null,
) {
    Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
        }
        Text(title.sceleText(), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        if (onRefresh != null) {
            SyncButton(
                syncing = refreshing,
                needsRetry = retryHintAt != null,
                retryHintAt = retryHintAt,
                onRefresh = onRefresh,
                refreshLabel = refreshLabel,
            )
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun PostByline(author: String?, published: Instant?) {
    Text(
        author?.sceleText()?.ifBlank { null } ?: stringResource(R.string.unknown_author),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (published != null) ReaderMessage(localDeadline(published))
}

@Composable
private fun ReaderMessage(label: Int) = ReaderMessage(stringResource(label))

@Composable
private fun ReaderMessage(message: String) {
    Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ReadingAttachments(files: List<AssignmentAttachment>, open: (String) -> Unit) {
    if (files.isEmpty()) return
    Column {
        Text(stringResource(R.string.attachments), style = MaterialTheme.typography.labelLarge)
        files.forEach { file ->
            val url = file.url
            if (url == null) Text(file.name)
            else TextButton(onClick = { open(url) }) { Text(file.name) }
        }
    }
}

@Composable
private fun rememberReadingBrowser(): Pair<(String) -> Unit, Boolean> {
    val uriHandler = LocalUriHandler.current
    var linkFailed by remember { mutableStateOf(false) }
    val open: (String) -> Unit = { url ->
        linkFailed = try {
            uriHandler.openUri(url)
            false
        } catch (_: IllegalArgumentException) {
            true
        }
    }
    return open to linkFailed
}

@Composable
internal fun ReaderActions(content: @Composable () -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) { content() }
}

@Composable
private fun BrowserButton(url: String, open: (String) -> Unit) {
    OutlinedButton(onClick = { open(url) }) { Text(stringResource(R.string.open_in_scele)) }
}
