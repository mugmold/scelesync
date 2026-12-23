package app.scelesync.ui

import android.Manifest
import android.app.TimePickerDialog
import android.text.format.DateFormat
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.scelesync.R
import app.scelesync.SceleUiState
import app.scelesync.calendar.DeadlineCalendar
import app.scelesync.updates.BackgroundUpdates
import app.scelesync.updates.DiscussionReminderWindows
import app.scelesync.updates.QuietHours
import app.scelesync.updates.ReminderWindow
import app.scelesync.updates.NotificationProblem
import app.scelesync.updates.UpdateSettings
import app.scelesync.updates.notificationProblem
import java.time.LocalTime

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NotificationSettings(
    updates: BackgroundUpdates,
    signedIn: SceleUiState.SignedIn?,
    calendar: DeadlineCalendar,
    onSync: () -> Unit,
    content: @Composable (onOpenSettings: () -> Unit) -> Unit,
) {
    var showingSettings by rememberSaveable { mutableStateOf(false) }
    var showingPrompt by rememberSaveable { mutableStateOf(false) }
    val settings by updates.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val permissionRequest = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        updates.refreshPermission()
    }

    val notificationsActive = settings.notificationsActive
    LaunchedEffect(signedIn != null, notificationsActive) {
        if (signedIn != null) {
            if (updates.consumeStartupPrompt()) showingPrompt = true
            if (notificationsActive) showingPrompt = false
        } else {
            showingSettings = false
            showingPrompt = false
        }
    }

    content { showingSettings = true }

    if (signedIn != null && showingPrompt && !notificationsActive) {
        AlertDialog(
            onDismissRequest = { showingPrompt = false },
            title = { Text(stringResource(R.string.notification_prompt_title)) },
            text = { Text(stringResource(R.string.notification_prompt_message)) },
            confirmButton = {
                TextButton(onClick = {
                    showingPrompt = false
                    showingSettings = true
                }) { Text(stringResource(R.string.open_settings)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    updates.dismissStartupPrompt()
                    showingPrompt = false
                }) { Text(stringResource(R.string.dont_show_again)) }
            },
        )
    }

    if (signedIn != null && showingSettings) {
        ModalBottomSheet(
            onDismissRequest = { showingSettings = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(Modifier.fillMaxHeight(0.82f).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ScreenHeading(stringResource(R.string.settings))
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    SyncStatusCard(signedIn, onSync)
                    SettingSwitch(
                        title = R.string.hide_submitted_deadlines,
                        hint = R.string.hide_submitted_deadlines_hint,
                        checked = settings.hideSubmittedDeadlines,
                        onCheckedChange = { hide -> updates.setHideSubmittedDeadlines(hide, signedIn.accountId) },
                    )
                    signedIn.accountId?.let { account ->
                        CalendarSyncSettings(calendar, account, hasDeadlinesSnapshot = signedIn.syncedAt != null)
                    }
                    SettingSwitch(
                        title = R.string.enable_update_notifications,
                        hint = R.string.enable_update_notifications_hint,
                        checked = settings.enabled,
                        onCheckedChange = { enabled ->
                            updates.setEnabled(enabled)
                            if (enabled && !updates.settings.value.systemAllowed && Build.VERSION.SDK_INT >= 33) {
                                permissionRequest.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        },
                    )
                    NotificationProblemNotice(
                        settings = settings,
                        syncing = signedIn.isSyncing,
                        onSync = onSync,
                        onOpenAndroidSettings = {
                            context.startActivity(
                                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                            )
                        },
                    )
                    SettingSwitch(
                        title = R.string.show_grade_values,
                        hint = R.string.show_grade_values_hint,
                        checked = settings.showGradeValues,
                        onCheckedChange = updates::setShowGradeValues,
                    )
                    if (settings.enabled) {
                        QuietHoursSettings(settings.quietHours, updates::setQuietHours)
                        SettingSwitch(
                            title = R.string.deadline_reminders,
                            hint = R.string.deadline_reminders_hint,
                            checked = settings.reminders,
                            onCheckedChange = updates::setReminders,
                        )
                        if (settings.reminders) {
                            ReminderTimePicker(R.string.reminder_times, ReminderWindow.entries, settings.reminderWindows) { window, selected ->
                                updates.setReminderWindow(window, selected)
                            }
                            ReminderTimePicker(R.string.discussion_reminder_times, DiscussionReminderWindows, settings.discussionWindows) { window, selected ->
                                updates.setReminderWindow(window, selected, discussion = true)
                            }
                        }
                    }
                }
                Button(onClick = { showingSettings = false }, modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                    Text(stringResource(R.string.done))
                }
            }
        }
    }
}

@Composable
private fun NotificationProblemNotice(
    settings: UpdateSettings,
    syncing: Boolean,
    onSync: () -> Unit,
    onOpenAndroidSettings: () -> Unit,
) {
    val problem = notificationProblem(settings.enabled, settings.systemAllowed, settings.backgroundCheckFailed) ?: return
    val blocked = problem == NotificationProblem.AndroidBlocked

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            stringResource(if (blocked) R.string.notifications_blocked else R.string.notification_check_failed),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(
            onClick = if (blocked) onOpenAndroidSettings else onSync,
            enabled = blocked || !syncing,
        ) {
            Text(stringResource(if (blocked) R.string.open_android_notification_settings else R.string.notification_refresh_courses))
        }
    }
}

@Composable
private fun ReminderTimePicker(
    @StringRes title: Int,
    windows: Iterable<ReminderWindow>,
    selected: Set<ReminderWindow>,
    onChange: (ReminderWindow, Boolean) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            windows.forEach { window ->
                FilterChip(
                    selected = window in selected,
                    onClick = { onChange(window, window !in selected) },
                    label = { Text(window.reminderLabel()) },
                )
            }
        }
    }
}

@Composable
private fun ReminderWindow.reminderLabel(): String = when {
    minutes % 1_440 == 0L -> stringResource(R.string.reminder_days, minutes / 1_440)
    minutes % 60 == 0L -> stringResource(R.string.reminder_hours, minutes / 60)
    else -> stringResource(R.string.reminder_minutes, minutes)
}

@Composable
private fun SettingSwitch(
    @StringRes title: Int,
    @StringRes hint: Int,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(checked, role = Role.Switch, onValueChange = onCheckedChange),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked, onCheckedChange = null)
    }
}


@Composable
private fun QuietHoursSettings(hours: QuietHours, onChange: (QuietHours) -> Unit) {
    var editingStart by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val latestHours by rememberUpdatedState(hours)
    val latestChange by rememberUpdatedState(onChange)
    val context = LocalContext.current

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SettingSwitch(R.string.quiet_hours, R.string.quiet_hours_hint, hours.enabled) {
            onChange(hours.copy(enabled = it))
        }
        if (hours.enabled) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { editingStart = true }) {
                    Text(stringResource(R.string.quiet_hours_from, localClock(hours.start)))
                }
                OutlinedButton(onClick = { editingStart = false }) {
                    Text(stringResource(R.string.quiet_hours_until, localClock(hours.end)))
                }
            }
            if (hours.start == hours.end) {
                Text(stringResource(R.string.quiet_hours_same_time), color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
            }
            SettingSwitch(
                R.string.quiet_hours_urgent, R.string.quiet_hours_urgent_hint, hours.allowUrgentReminders,
            ) { onChange(hours.copy(allowUrgentReminders = it)) }
        }
    }

    val start = editingStart
    if (start != null && hours.enabled) {
        val title = stringResource(if (start) R.string.quiet_hours_start else R.string.quiet_hours_end)
        DisposableEffect(context, start) {
            val current = if (start) latestHours.start else latestHours.end
            val dialog = TimePickerDialog(context, { _, hour, minute ->
                val time = LocalTime.of(hour, minute)
                latestChange(if (start) latestHours.copy(start = time) else latestHours.copy(end = time))
            }, current.hour, current.minute, DateFormat.is24HourFormat(context))
            dialog.setTitle(title)
            dialog.setOnDismissListener { editingStart = null }
            dialog.show()

            onDispose {
                dialog.setOnDismissListener(null)
                dialog.dismiss()
            }
        }
    }
}
