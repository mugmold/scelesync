package app.scelesync.ui

import android.Manifest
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.scelesync.R
import app.scelesync.updates.BackgroundUpdates
import app.scelesync.updates.ReminderWindow

@Composable
internal fun NotificationSettings(
    updates: BackgroundUpdates,
    signedIn: Boolean,
    content: @Composable (onOpenSettings: () -> Unit) -> Unit,
) {
    var showingSettings by rememberSaveable { mutableStateOf(false) }
    var showingPrompt by rememberSaveable { mutableStateOf(false) }
    val settings by updates.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val permissionRequest = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        updates.refreshPermission()
    }

    val notificationsActive = settings.enabled && settings.systemAllowed
    LaunchedEffect(signedIn, notificationsActive) {
        if (signedIn) {
            if (updates.consumeStartupPrompt()) showingPrompt = true
            if (notificationsActive) showingPrompt = false
        } else {
            showingSettings = false
            showingPrompt = false
        }
    }

    content { showingSettings = true }

    if (signedIn && showingPrompt && !notificationsActive) {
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

    if (signedIn && showingSettings) {
        AlertDialog(
            onDismissRequest = { showingSettings = false },
            title = { Text(stringResource(R.string.settings)) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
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
                    if (settings.enabled && !settings.systemAllowed) {
                        Text(stringResource(R.string.notifications_blocked), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = {
                            context.startActivity(
                                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                            )
                        }) { Text(stringResource(R.string.open_android_notification_settings)) }
                    }
                    SettingSwitch(
                        title = R.string.show_grade_values,
                        hint = R.string.show_grade_values_hint,
                        checked = settings.showGradeValues,
                        onCheckedChange = updates::setShowGradeValues,
                    )
                    if (settings.enabled) {
                        SettingSwitch(
                            title = R.string.deadline_reminders,
                            hint = R.string.deadline_reminders_hint,
                            checked = settings.reminders,
                            onCheckedChange = updates::setReminders,
                        )
                        if (settings.reminders) {
                            Text(stringResource(R.string.reminder_times), style = MaterialTheme.typography.titleSmall)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                ReminderWindow.entries.forEach { window ->
                                    val selected = window in settings.reminderWindows
                                    FilterChip(
                                        selected = selected,
                                        onClick = { updates.setReminderWindow(window, !selected) },
                                        label = { Text(window.reminderLabel()) },
                                    )
                                }
                            }
                            Text(
                                stringResource(R.string.discussion_reminder_times),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showingSettings = false }) { Text(stringResource(R.string.done)) }
            },
        )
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
