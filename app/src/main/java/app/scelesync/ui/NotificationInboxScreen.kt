package app.scelesync.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.scelesync.R
import app.scelesync.updates.InboxEntry
import app.scelesync.updates.UpdateDestination
import app.scelesync.updates.withinInboxRetention

@Composable
internal fun NotificationInboxScreen(
    entries: List<InboxEntry>, onBack: () -> Unit, onOpen: (UpdateDestination) -> Unit, onOpenSettings: () -> Unit,
) {
    val now = LocalDisplayNow.current
    val visible = remember(entries, now) { entries.withinInboxRetention(now) }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
            }
            Box(Modifier.weight(1f))
            TextButton(onClick = onOpenSettings) { Text(stringResource(R.string.notification_settings)) }
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "inbox-heading") {
                ScreenHeading(stringResource(R.string.notification_inbox), Modifier.padding(bottom = 10.dp))
            }
            if (visible.isEmpty()) {
                item {
                    FeaturePanel(Modifier.fillMaxWidth()) {
                        Icon(painterResource(R.drawable.ic_inbox), null, tint = MaterialTheme.colorScheme.primary)
                        Text(stringResource(R.string.inbox_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            items(visible, key = InboxEntry::id) { entry ->
                val unreadLabel = stringResource(R.string.notification_unread)
                Surface(
                    onClick = { onOpen(entry.message.destination.copy(inboxEntryId = entry.id)) },
                    shape = MaterialTheme.shapes.medium,
                    color = if (entry.unread) MaterialTheme.colorScheme.surfaceContainerHigh
                    else MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth().semantics {
                        if (entry.unread) stateDescription = unreadLabel
                    },
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (entry.unread) {
                                Box(Modifier.size(7.dp).background(MaterialTheme.colorScheme.error, CircleShape))
                            }
                            Text(
                                entry.message.title,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = if (entry.unread) FontWeight.SemiBold else null,
                            )
                        }
                        Text(entry.message.body, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            localDeadline(entry.postedAt),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
