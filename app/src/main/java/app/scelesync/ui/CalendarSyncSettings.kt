package app.scelesync.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.scelesync.R
import app.scelesync.calendar.DeadlineCalendar
import app.scelesync.calendar.WritableCalendar
import app.scelesync.data.LocalStorageException
import kotlinx.coroutines.launch

@Composable
internal fun CalendarSyncSettings(calendar: DeadlineCalendar, account: Long, hasDeadlinesSnapshot: Boolean) {
    var selected by remember(account) { mutableStateOf(calendar.selectedCalendar(account)) }
    var cleanupPending by remember(account) { mutableStateOf(calendar.needsCleanup(account)) }
    var choices by remember(account) { mutableStateOf<List<WritableCalendar>?>(null) }
    var confirmDisable by rememberSaveable(account) { mutableStateOf(false) }
    var chooseAfterPermission by rememberSaveable(account) { mutableStateOf(false) }
    var busy by remember(account) { mutableStateOf(false) }
    var message by remember(account) { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()

    fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            try {
                action()
            } catch (_: SecurityException) {
                message = R.string.calendar_permission_needed
            } catch (_: IllegalStateException) {
                message = R.string.calendar_sync_failed
            } catch (_: LocalStorageException) {
                message = R.string.calendar_sync_failed
            } finally {
                selected = calendar.selectedCalendar(account)
                cleanupPending = calendar.needsCleanup(account)
                busy = false
            }
        }
    }

    fun pickCalendar() = perform {
        val available = calendar.writableCalendars()
        if (available.isEmpty()) message = R.string.calendar_no_writable
        else choices = available
    }

    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (!calendar.hasPermission()) message = R.string.calendar_permission_needed
        else if (chooseAfterPermission) pickCalendar()
        else perform { calendar.sync(account) }
    }
    fun requestAccess(choose: Boolean) {
        chooseAfterPermission = choose
        permissions.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR))
    }

    var permissionGranted by remember(calendar) { mutableStateOf(calendar.hasPermission()) }
    ForegroundRefresh(calendar) { permissionGranted = calendar.hasPermission() }
    var destination by remember(account, selected, permissionGranted) { mutableStateOf<WritableCalendar?>(null) }
    var destinationMissing by remember(account, selected, permissionGranted) { mutableStateOf(false) }
    LaunchedEffect(calendar, selected, permissionGranted) {
        val id = selected ?: return@LaunchedEffect
        if (!permissionGranted) return@LaunchedEffect
        try {
            destination = calendar.writableCalendars().firstOrNull { it.id == id }
            destinationMissing = destination == null
        } catch (_: SecurityException) {
            permissionGranted = false
        } catch (_: IllegalStateException) {
            message = R.string.calendar_sync_failed
        }
    }

    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.calendar_heading), style = MaterialTheme.typography.titleMedium)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                    value = selected != null,
                    enabled = !busy,
                    role = Role.Switch,
                    onValueChange = { enable ->
                        if (!enable) confirmDisable = true
                        else if (calendar.hasPermission()) pickCalendar()
                        else requestAccess(choose = true)
                    },
                ),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.calendar_keep_in_sync), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.calendar_sync_hint), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = selected != null, onCheckedChange = null, enabled = !busy)
            }
            val status = if (busy) R.string.sync_status_running
                else message ?: when {
                    cleanupPending && !permissionGranted -> R.string.calendar_cleanup_needs_permission
                    cleanupPending -> R.string.calendar_cleanup_pending
                    selected != null && !permissionGranted -> R.string.calendar_permission_needed
                    destinationMissing -> R.string.calendar_destination_missing
                    selected != null && !hasDeadlinesSnapshot -> R.string.calendar_waiting_for_deadlines
                    else -> null
                }
            status?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
            destination?.let {
                val name = it.calendarName()
                Text(stringResource(R.string.calendar_sync_destination, name), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if ((selected != null || cleanupPending) && !permissionGranted) {
                TextButton(onClick = { requestAccess(choose = false) }) { Text(stringResource(R.string.calendar_grant_access)) }
            }
            if (permissionGranted && (message == R.string.calendar_sync_failed || cleanupPending)) {
                TextButton(onClick = { perform { calendar.sync(account) } }) { Text(stringResource(R.string.retry)) }
            }
            if (selected != null && permissionGranted && !busy) {
                TextButton(onClick = { pickCalendar() }) { Text(stringResource(R.string.calendar_change)) }
            }
        }
    }

    choices?.let { available ->
        CalendarDestinationPicker(
            calendars = available,
            current = selected,
            onDismiss = { choices = null },
            onConfirm = { id ->
                choices = null
                if (selected != id) perform { calendar.setCalendar(account, id) }
            },
        )
    }

    if (confirmDisable) {
        AlertDialog(
            onDismissRequest = { confirmDisable = false },
            title = { Text(stringResource(R.string.calendar_disable_title)) },
            text = { Text(stringResource(R.string.calendar_disable_message)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDisable = false
                    perform { calendar.setCalendar(account, null) }
                }) { Text(stringResource(R.string.calendar_turn_off)) }
            },
            dismissButton = { TextButton(onClick = { confirmDisable = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
