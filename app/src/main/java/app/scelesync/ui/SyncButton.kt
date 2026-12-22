package app.scelesync.ui

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.scelesync.R
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlinx.coroutines.delay

private val RetryHintDuration = 20.seconds
private const val SyncSuccessDurationMs = 800L

internal enum class SyncIcon { Refresh, Syncing, Success }

internal data class SyncButtonPresentation(
    val icon: SyncIcon,
    val highlighted: Boolean,
    val showRetryCaption: Boolean,
)

@Composable
internal fun rememberSyncButtonPresentation(
    syncing: Boolean,
    needsRetry: Boolean,
    retryHintAt: TimeMark?,
    marksCompletion: Boolean = true,
): SyncButtonPresentation {
    val highlighted = needsRetry && retryHintAt != null
    var showRetryCaption by remember(highlighted, retryHintAt) {
        mutableStateOf(highlighted && retryHintAt.elapsedNow() < RetryHintDuration)
    }
    LaunchedEffect(highlighted, retryHintAt) {
        if (highlighted) {
            delay(RetryHintDuration - retryHintAt.elapsedNow())
            showRetryCaption = false
        }
    }
    var pendingCompletion by remember { mutableStateOf(syncing && marksCompletion) }
    var showSuccess by remember { mutableStateOf(false) }
    val syncJustSucceeded = !syncing && !needsRetry && (pendingCompletion || showSuccess)

    LaunchedEffect(syncing, needsRetry, marksCompletion) {
        if (syncing) {
            pendingCompletion = pendingCompletion || marksCompletion
            showSuccess = false
            return@LaunchedEffect
        }
        val completed = pendingCompletion && !needsRetry
        pendingCompletion = false
        showSuccess = completed
        if (completed) {
            delay(SyncSuccessDurationMs)
            showSuccess = false
        }
    }

    return SyncButtonPresentation(
        icon = when {
            syncing -> SyncIcon.Syncing
            syncJustSucceeded -> SyncIcon.Success
            else -> SyncIcon.Refresh
        },
        highlighted = highlighted,
        showRetryCaption = showRetryCaption && !syncing,
    )
}

@Composable
internal fun SyncButton(
    syncing: Boolean,
    needsRetry: Boolean,
    retryHintAt: TimeMark?,
    onRefresh: () -> Unit,
    @StringRes refreshLabel: Int = R.string.refresh,
    marksCompletion: Boolean = true,
    enabled: Boolean = true,
) {
    SyncButton(rememberSyncButtonPresentation(syncing, needsRetry, retryHintAt, marksCompletion), onRefresh, refreshLabel, enabled)
}

@Composable
internal fun SyncButton(
    presentation: SyncButtonPresentation,
    onRefresh: () -> Unit,
    @StringRes refreshLabel: Int = R.string.refresh,
    enabled: Boolean = true,
) {
    val highlighted = presentation.highlighted
    val colors = MaterialTheme.colorScheme
    val syncBackground by animateColorAsState(
        if (highlighted) {
            colors.primary.copy(alpha = 0.16f).compositeOver(colors.surface)
        } else {
            colors.surface
        },
        label = "Sync button background",
    )
    Surface(
        onClick = onRefresh,
        enabled = enabled && presentation.icon != SyncIcon.Syncing,
        shape = CircleShape,
        color = if (presentation.icon == SyncIcon.Success) colors.surface else syncBackground,
    ) {
        Row(
            Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val tint = if (highlighted) colors.primary else colors.onSurface
            Crossfade(
                targetState = presentation.icon,
                modifier = Modifier.size(24.dp),
                animationSpec = tween(180),
                label = "sync icon",
            ) { icon ->
                when (icon) {
                    SyncIcon.Syncing -> LoadingRing(Modifier.size(24.dp), label = stringResource(R.string.syncing))
                    SyncIcon.Success -> Icon(
                        Icons.Default.Check,
                        contentDescription = stringResource(R.string.sync_complete),
                        tint = colors.primary,
                    )
                    SyncIcon.Refresh -> Icon(
                        Icons.Default.Refresh,
                        contentDescription = stringResource(refreshLabel),
                        tint = tint,
                    )
                }
            }
            AnimatedVisibility(
                visible = presentation.showRetryCaption,
                enter = expandHorizontally(expandFrom = Alignment.Start) + fadeIn(),
                exit = shrinkHorizontally(shrinkTowards = Alignment.Start) + fadeOut(),
            ) {
                Text(
                    stringResource(R.string.retry),
                    Modifier.padding(start = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    color = tint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}
