package app.scelesync.ui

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.scelesync.R
import app.scelesync.updates.InboxEntry
import app.scelesync.updates.InboxCategory
import app.scelesync.updates.UpdateDestination
import app.scelesync.updates.withinInboxRetention

@Composable
internal fun NotificationInboxScreen(
    entries: List<InboxEntry>,
    openedUnread: List<String>,
    showGradeValues: Boolean,
    onBack: () -> Unit,
    onOpen: (UpdateDestination) -> Unit,
    canOpen: (UpdateDestination) -> Boolean,
    onReadInbox: (Set<String>) -> Unit,
) {
    val now = LocalDisplayNow.current
    val visible = remember(entries, now) { entries.withinInboxRetention(now) }
    val unreadIds = remember(visible) { visible.filter(InboxEntry::unread).mapTo(HashSet(), InboxEntry::id) }
    var category by rememberSaveable { mutableStateOf<InboxCategory?>(null) }
    val filtered = remember(visible, category) {
        val selected = category
        if (selected == null) visible else visible.filter { it.matches(selected) }
    }
    var newThisVisit by rememberSaveable { mutableStateOf(openedUnread) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(unreadIds, lifecycle) {
        if (unreadIds.isNotEmpty()) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                newThisVisit = (newThisVisit + unreadIds).distinct()
                onReadInbox(unreadIds)
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 8.dp, top = 8.dp, end = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
            }
            Text(
                stringResource(R.string.notification_inbox),
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
            )
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, top = 8.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "inbox-filters") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (option in listOf(null) + InboxCategory.entries) {
                        val label = when (option) {
                            null -> R.string.inbox_all
                            InboxCategory.Deadlines -> R.string.deadlines
                            InboxCategory.Reminders -> R.string.inbox_reminders
                            InboxCategory.Grades -> R.string.grades
                        }
                        FilterChip(
                            selected = category == option,
                            onClick = { category = option },
                            label = { Text(stringResource(label)) },
                        )
                    }
                }
            }
            if (filtered.isEmpty()) {
                item {
                    Text(
                        stringResource(if (category == null) R.string.inbox_empty else R.string.inbox_filter_empty),
                        Modifier.padding(vertical = 12.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            items(filtered, key = InboxEntry::id) { entry ->
                val isNew = entry.unread || entry.id in newThisVisit
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = if (isNew) MaterialTheme.colorScheme.surfaceContainerHigh
                    else MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                entry.message.title,
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = if (isNew) FontWeight.SemiBold else null,
                            )
                            if (isNew) {
                                Text(
                                    stringResource(R.string.notification_new),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        Text(entry.message.body, style = MaterialTheme.typography.bodyMedium)
                        val grade = entry.message.grade
                        val score = grade?.score.takeIf { showGradeValues }
                        if (score != null) {
                            val previous = grade?.previousScore
                            Text(
                                if (previous == null) stringResource(R.string.inbox_grade_score, score)
                                else stringResource(R.string.inbox_grade_comparison, previous, score),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Text(
                            localDeadline(entry.postedAt),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val destinations = entry.openDestinations(category, canOpen)
                        if (destinations.isNotEmpty()) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                destinations.forEach { InboxOpenButton(it, onOpen) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InboxOpenButton(destination: UpdateDestination, onOpen: (UpdateDestination) -> Unit) {
    val label = if (destination.courseId == null) R.string.inbox_open_deadline else R.string.inbox_open_grades
    TextButton(onClick = { onOpen(destination) }) { Text(stringResource(label)) }
}
