package app.scelesync.ui

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.scelesync.R
import app.scelesync.SceleUiState
import app.scelesync.updates.UpdateSettings
import java.time.Instant

@Composable
internal fun SyncStatusCard(state: SceleUiState.SignedIn, settings: UpdateSettings, onSync: () -> Unit) {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(ConnectivityManager::class.java) }
    var connection by remember(manager) { mutableStateOf(manager.connectionStatus()) }
    ForegroundRefresh(manager) { connection = manager.connectionStatus() }
    val connected = connection != ConnectionStatus.Offline

    val incomplete = state.error != null || state.partial || state.announcementsError != null ||
        state.news.firstPagePartial || state.courseOutlineErrors.isNotEmpty() || null in state.gradeErrors
    val status = when {
        !connected -> R.string.sync_status_offline
        state.isSyncing -> R.string.sync_status_running
        incomplete -> R.string.sync_status_incomplete
        connection == ConnectionStatus.Limited -> R.string.sync_status_limited
        else -> R.string.sync_status_connected
    }
    val background = when {
        !settings.enabled -> R.string.sync_status_background_off
        !settings.systemAllowed -> R.string.sync_status_android_blocked
        !connected -> R.string.sync_status_background_waiting
        else -> R.string.sync_status_background_on
    }
    val colors = MaterialTheme.colorScheme
    val indicator = when {
        !connected -> colors.onSurfaceVariant
        state.isSyncing || incomplete || connection == ConnectionStatus.Limited -> colors.primary
        else -> colors.tertiary
    }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = colors.surfaceContainer,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(8.dp).background(indicator, CircleShape))
                Text(stringResource(R.string.sync_status_title), style = MaterialTheme.typography.titleMedium)
            }
            Text(
                stringResource(status),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium,
                color = indicator,
            )
            HorizontalDivider(color = colors.outlineVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LastSyncTime(stringResource(R.string.sync_status_last_deadlines), state.syncedAt)
                if (state.dashboardSyncedAt != null) {
                    LastSyncTime(stringResource(R.string.sync_status_last_all_lists), state.dashboardSyncedAt)
                }
            }
            Text(stringResource(background), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            Button(onClick = onSync, enabled = connected && !state.isSyncing, modifier = Modifier.fillMaxWidth()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (connected && state.isSyncing) {
                        LoadingRing(Modifier.size(16.dp))
                    } else {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Text(stringResource(if (connected && state.isSyncing) R.string.sync_status_running else R.string.refresh))
                }
            }
        }
    }
}

@Composable
private fun LastSyncTime(label: String, instant: Instant?) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
        Text(
            if (instant == null) stringResource(R.string.sync_status_not_synced_yet) else localDeadline(instant),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

private enum class ConnectionStatus { Offline, Limited, Online }

private fun ConnectivityManager?.connectionStatus(): ConnectionStatus {
    val capabilities = this?.getNetworkCapabilities(activeNetwork)
    return when {
        capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != true -> ConnectionStatus.Offline
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) -> ConnectionStatus.Online
        else -> ConnectionStatus.Limited
    }
}
