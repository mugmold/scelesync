package app.scelesync.ui

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.scelesync.R
import app.scelesync.SceleUiState
import app.scelesync.updates.UpdateSettings

@Composable
internal fun SyncStatusCard(state: SceleUiState.SignedIn, settings: UpdateSettings, onSync: () -> Unit) {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(ConnectivityManager::class.java) }
    var connected by remember(manager) { mutableStateOf(manager.hasInternetNetwork()) }
    ForegroundRefresh(manager) { connected = manager.hasInternetNetwork() }

    val status = when {
        !connected -> R.string.sync_status_offline
        state.isSyncing -> R.string.sync_status_running
        state.error != null || state.partial || state.announcementsError != null ||
            state.news.firstPagePartial || state.courseOutlineErrors.isNotEmpty() ||
            null in state.gradeErrors -> R.string.sync_status_incomplete
        else -> R.string.sync_status_connected
    }
    val background = when {
        !settings.enabled -> R.string.sync_status_background_off
        !settings.systemAllowed -> R.string.sync_status_android_blocked
        !connected -> R.string.sync_status_background_waiting
        else -> R.string.sync_status_background_on
    }

    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.sync_status_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(status), style = MaterialTheme.typography.bodyMedium)
            val lastSync = state.syncedAt
            Text(
                if (lastSync == null) stringResource(R.string.sync_status_no_deadline_sync)
                else stringResource(R.string.sync_status_deadlines_at, localDeadline(lastSync)),
                style = MaterialTheme.typography.bodySmall,
            )
            val allLists = state.dashboardSyncedAt
            if (allLists != null) {
                Text(stringResource(R.string.dashboard_synced_at, localDeadline(allLists)),
                    style = MaterialTheme.typography.bodySmall)
            }
            Text(stringResource(background), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = onSync, enabled = connected && !state.isSyncing) {
                Text(stringResource(R.string.refresh))
            }
        }
    }
}

private fun ConnectivityManager?.hasInternetNetwork(): Boolean =
    this?.getNetworkCapabilities(activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
