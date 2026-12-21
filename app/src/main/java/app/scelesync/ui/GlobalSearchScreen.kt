package app.scelesync.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.scelesync.R
import app.scelesync.SceleUiState
import app.scelesync.data.CourseReadRequest
import app.scelesync.data.CourseReading
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal sealed interface SearchDestination {
    data class Course(val courseId: Long, val activityId: Long? = null) : SearchDestination
    data class Announcement(val announcementId: Long) : SearchDestination
    data class Thread(val courseId: Long, val activityId: Long, val discussionId: Long, val subject: String) : SearchDestination
}

private data class SearchItem(
    val destination: SearchDestination,
    val title: String,
    val context: String,
    val type: String,
    val text: String,
)

@Composable
internal fun GlobalSearchScreen(
    state: SceleUiState.SignedIn,
    query: String,
    onQuery: (String) -> Unit,
    savedCourseReading: SavedCourseReadingLoader,
    onBack: () -> Unit,
    onOpen: (SearchDestination) -> Unit,
) {
    val focus = remember { FocusRequester() }
    val index by produceState<List<SearchItem>?>(null, state.courses, state.courseOutlines, state.announcements, state.assignments) {
        value = withContext(Dispatchers.Default) {
            val assignments = state.assignments.associateBy { it.moduleId }
            buildList {
                for (course in state.courses) {
                    val title = course.title.sceleText()
                    add(SearchItem(SearchDestination.Course(course.id), title, course.code.sceleText(), "course", "$title ${course.code}"))
                    val outline = state.courseOutlines[course.id] ?: continue
                    for (section in outline.sections.filterNot { it.restricted }) {
                        for (activity in section.activities.filterNot { it.restricted }) {
                            val name = activity.title.sceleText()
                            val instructions = assignments[activity.id]?.instructionsHtml.orEmpty().sceleText()
                            add(SearchItem(SearchDestination.Course(course.id, activity.id), name, title, activity.type,
                                "$name $title ${section.title.sceleText()} ${activity.description.sceleText()} $instructions"))
                            if (activity.type == "forum") {
                                val forum = savedCourseReading(CourseReadRequest.Forum(course.id, activity.id))?.reading as? CourseReading.Forum
                                for (discussion in forum?.discussions.orEmpty()) {
                                    val subject = discussion.subject.sceleText()
                                    val target = SearchDestination.Thread(course.id, activity.id, discussion.id, subject)
                                    add(SearchItem(target, subject, "$title · $name", activity.type, "$subject $title $name"))
                                }
                            }
                        }
                    }
                }
                for (announcement in state.announcements) {
                    val title = announcement.title.sceleText()
                    add(SearchItem(SearchDestination.Announcement(announcement.id), title, "", "forum",
                        "$title ${announcement.contentHtml.sceleText()}"))
                }
            }.map { it.copy(text = it.text.lowercase(Locale.ROOT)) }
        }
    }
    val terms = remember(query) { query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter(String::isNotBlank) }
    val results by key(terms) {
        produceState<List<SearchItem>?>(null, index) {
            val searchable = index ?: return@produceState
            value = withContext(Dispatchers.Default) {
                if (terms.isEmpty()) searchable.filter { it.type == "course" }
                else searchable.filter { result -> terms.all(result.text::contains) }
                    .sortedByDescending { item -> terms.count { item.title.contains(it, ignoreCase = true) } }
            }
        }
    }
    val missing = state.courses.count { it.id !in state.courseOutlines }
    LaunchedEffect(Unit) { if (query.isEmpty()) focus.requestFocus() }

    Column(Modifier.fillMaxSize().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
            OutlinedTextField(
                query, onQuery, Modifier.weight(1f).focusRequester(focus),
                label = { Text(stringResource(R.string.search_all_courses)) },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = if (query.isEmpty()) null else {
                    { IconButton(onClick = { onQuery("") }) { Icon(Icons.Default.Close, stringResource(R.string.clear_search)) } }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                singleLine = true,
                shape = MaterialTheme.shapes.medium,
            )
        }
        if (missing > 0) {
            if (state.isSyncing) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            Text(
                pluralStringResource(R.plurals.search_coverage, state.courses.size, state.courses.size - missing, state.courses.size),
                Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val shown = results
            when {
                shown == null || shown.isEmpty() && state.isSyncing && missing > 0 -> item(key = "search-loading") {
                    LoadingStatus(R.string.searching_activities)
                }
                shown.isEmpty() && terms.isNotEmpty() -> item(key = "search-empty") {
                    val message = if (missing == 0) R.string.no_search_results else R.string.no_saved_search_results
                    Text(stringResource(message), Modifier.padding(vertical = 12.dp))
                }
            }
            items(shown.orEmpty(), key = { it.destination.toString() }) { item ->
                Surface(onClick = { onOpen(item.destination) }, shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        ActivityTypeIcon(item.type, MaterialTheme.colorScheme.primary)
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(item.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val context = if (item.destination is SearchDestination.Announcement) stringResource(R.string.announcements) else item.context
                            if (context.isNotBlank()) Text(context, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}
