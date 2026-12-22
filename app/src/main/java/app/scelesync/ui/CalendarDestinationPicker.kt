package app.scelesync.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.scelesync.R
import app.scelesync.calendar.WritableCalendar
import app.scelesync.calendar.accountHint
import app.scelesync.calendar.displayName
import app.scelesync.calendar.preferredCalendars

@Composable
internal fun CalendarDestinationPicker(
    calendars: List<WritableCalendar>,
    current: Long?,
    onDismiss: () -> Unit,
    onConfirm: (Long) -> Unit,
) {
    val ordered = remember(calendars, current) { calendars.preferredCalendars(current) }
    var selected by rememberSaveable { mutableStateOf(calendars.firstOrNull { it.id == current }?.id ?: calendars.singleOrNull()?.id) }
    var showAll by rememberSaveable { mutableStateOf(false) }
    val visible = if (showAll) ordered + calendars.filterNot { it in ordered } else ordered
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.calendar_choose)) },
        text = {
            Column(
                Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.calendar_destination_explanation))
                Column(Modifier.selectableGroup()) {
                    for (calendar in visible) {
                        val checked = selected == calendar.id
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                                .selectable(checked, role = Role.RadioButton, onClick = { selected = calendar.id })
                                .padding(vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = checked, onClick = null)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(calendar.calendarName(), style = MaterialTheme.typography.titleSmall)
                                val source = if (calendar.local) stringResource(R.string.calendar_on_device) else calendar.accountHint()
                                source?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                                if (calendar.id == current) {
                                    Text(stringResource(R.string.calendar_current_destination),
                                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
                if (!showAll && calendars.size > ordered.size) {
                    TextButton(onClick = { showAll = true }) { Text(stringResource(R.string.calendar_show_more)) }
                }
            }
        },
        confirmButton = {
            val id = selected
            Button(onClick = { id?.let(onConfirm) }, enabled = id != null) {
                Text(stringResource(R.string.calendar_use_destination))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
internal fun WritableCalendar.calendarName(): String {
    val fallback = when {
        local -> R.string.calendar_device
        provider == "com.google" -> R.string.calendar_google
        else -> R.string.calendar_personal
    }
    return displayName(stringResource(fallback))
}
