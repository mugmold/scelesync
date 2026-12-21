package app.scelesync.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.scelesync.R

@Composable
internal fun ReadingLoadNotice(
    error: Int, hasContent: Boolean, onRetry: (() -> Unit)? = null, retryEnabled: Boolean = true,
) {
    val label = if (error != R.string.error_service) error
    else if (hasContent) R.string.activity_refresh_failed_cached else R.string.activity_refresh_failed
    LoadNotice(stringResource(label), onRetry.takeUnless { error == R.string.error_access }, retryEnabled)
}

@Composable
internal fun LoadNotice(message: String, onRetry: (() -> Unit)? = null, retryEnabled: Boolean = true) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            if (onRetry != null) {
                TextButton(onClick = onRetry, enabled = retryEnabled) { Text(stringResource(R.string.retry)) }
            }
        }
    }
}
