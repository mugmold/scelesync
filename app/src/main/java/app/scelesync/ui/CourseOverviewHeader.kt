package app.scelesync.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.scelesync.R
import app.scelesync.data.Course
import java.time.Instant

internal fun LazyListScope.courseOverviewHeader(
    course: Course,
    mode: CourseMode,
    listState: LazyListState,
    contentsSyncedAt: Instant?,
    muted: Boolean,
    notificationsActive: Boolean,
    onBack: () -> Unit,
    onModeChange: (CourseMode) -> Unit,
    onOpenSettings: () -> Unit,
    onMute: (Boolean) -> Unit,
    refresh: @Composable () -> Unit,
) {
    item(key = "course-overview") {
        val title = course.title.sceleText().ifBlank { stringResource(R.string.unnamed_course) }
        FeaturePanel(Modifier.fillMaxWidth()) {
            CourseHeaderActions(onBack, refresh = refresh)
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
            val code = course.code.sceleText()
            if (code.isNotBlank() && code != title) {
                Text(code, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (contentsSyncedAt != null) {
                Text(stringResource(R.string.course_contents_synced_at, localDeadline(contentsSyncedAt)),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!course.isTeaching) {
                CourseNotificationToggle(muted, notificationsActive, onMute)
                if (!muted && !notificationsActive) {
                    TextButton(onClick = onOpenSettings) { Text(stringResource(R.string.notification_settings)) }
                }
            }
        }
    }

    stickyHeader(key = "course-navigation") {
        val collapsed by remember(listState) { derivedStateOf { listState.firstVisibleItemIndex > 0 } }
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth().padding(bottom = if (course.isTeaching) 0.dp else 4.dp)) {
                AnimatedVisibility(
                    visible = collapsed,
                    enter = fadeIn() + slideInVertically { -it / 4 } + expandVertically(expandFrom = Alignment.Top),
                    exit = fadeOut() + slideOutVertically { -it / 4 } + shrinkVertically(shrinkTowards = Alignment.Top),
                ) {
                    val title = course.title.sceleText().ifBlank { stringResource(R.string.unnamed_course) }
                    CourseHeaderActions(onBack, title, refresh)
                }
                if (!course.isTeaching) CourseNavigation(mode, onModeChange)
            }
        }
    }
}

@Composable
private fun CourseHeaderActions(onBack: () -> Unit, title: String? = null, refresh: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back_to_courses))
        }
        if (title != null) {
            Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        refresh()
    }
}
