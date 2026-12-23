package app.scelesync.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.scelesync.R
import app.scelesync.DetailRefresh
import app.scelesync.SceleUiState
import app.scelesync.data.Course
import app.scelesync.data.takingCourses
import app.scelesync.data.GradeItem
import app.scelesync.data.GradeReportRow
import app.scelesync.data.isPublishedGrade
import app.scelesync.data.rows
import app.scelesync.data.scoreText
import app.scelesync.updates.GradeChange
import app.scelesync.updates.InboxEntry
import app.scelesync.updates.recentGradeUpdates
import app.scelesync.updates.titleResource

@Composable
internal fun GradesScreen(
    state: SceleUiState.SignedIn,
    course: Course?,
    onOpenCourse: (Long) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onRetry: () -> Unit,
    updates: List<InboxEntry>,
    showGradeValues: Boolean,
    backLabel: Int,
    targetItemId: Long?,
    onTargetOpened: () -> Unit,
    refreshAction: (@Composable () -> Unit)? = null,
) {
    val report = course?.let { state.gradeReports[it.id] }
    val hasGrades = if (course == null) state.gradeOverview != null else report != null
    val error = state.gradeErrors[course?.id]
    val rows = remember(report) { report?.rows().orEmpty() }
    val total = report?.items?.firstOrNull { it.type == "course" }
    val now = LocalDisplayNow.current
    val recentChanges = remember(updates, course?.id, now) {
        course?.let { updates.recentGradeUpdates(it.id, now) }.orEmpty()
    }
    val listState = key(course?.id) { rememberLazyListState() }
    var highlightedItemId by remember(course?.id) { mutableStateOf<Long?>(null) }
    val targetIndex = remember(targetItemId, rows) {
        if (targetItemId == null) -1 else rows.indexOfFirst { it is GradeReportRow.Item && it.grade.id == targetItemId }
    }
    val refreshingReport = course != null && state.detailRefresh == DetailRefresh.GradeReport(course.id)
    val missingTarget = targetItemId != null && report != null && targetIndex == -1 && total?.id != targetItemId
    LaunchedEffect(course?.id, targetItemId, targetIndex, total?.id) {
        if (targetItemId != null && (targetIndex >= 0 || total?.id == targetItemId)) {
            val firstReportRow = if (total != null) 2 else 1
            highlightedItemId = targetItemId
            listState.scrollToItem(if (total?.id == targetItemId) 1 else firstReportRow + targetIndex)
            onTargetOpened()
        }
    }
    Column(modifier.fillMaxSize()) {
        if (course != null) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, top = 12.dp, end = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f)) { CourseHeading(course, onBack, backLabel) }
                refreshAction?.invoke()
            }
        }
        if (course != null && report == null && error == null && state.isSyncing) {
            CenteredLoadingStatus(R.string.fetching_grades, Modifier.fillMaxWidth().weight(1f))
            return@Column
        }
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            state = listState,
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = if (course == null) 20.dp else 4.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "heading") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (course == null) ScreenHeading(stringResource(R.string.grades), Modifier.padding(bottom = 8.dp))
                    when {
                        error != null -> {
                            val message = when {
                                error != R.string.error_service -> error
                                hasGrades -> R.string.grades_refresh_failed_cached
                                else -> R.string.grades_refresh_failed
                            }
                            LoadNotice(
                                stringResource(message),
                                onRetry = onRetry.takeIf { course != null && error != R.string.error_access },
                                retryEnabled = !state.isSyncing,
                            )
                        }
                        state.isSyncing && (!hasGrades || missingTarget && refreshingReport) ->
                            LoadingStatus(R.string.fetching_grades)
                        missingTarget && !refreshingReport -> {
                            val update = recentChanges[targetItemId]
                            val message = if (update?.message?.grade?.kind == GradeChange.HIDDEN) update.message.body
                            else stringResource(R.string.grade_item_unavailable)
                            Text(message, Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            if (course == null) {
                val courses = state.courses.takingCourses
                if (!state.isSyncing && error == null && courses.isEmpty()) {
                    item(key = "empty") { Text(stringResource(R.string.no_courses)) }
                }
                items(courses, key = Course::id) { enrolled ->
                    Surface(
                        onClick = { onOpenCourse(enrolled.id) },
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.animateItem().fillMaxWidth(),
                    ) {
                        GradeRow(
                            title = enrolled.title.sceleText().ifBlank { enrolled.code.sceleText() },
                            score = state.gradeOverview?.totals?.get(enrolled.id)?.sceleText().orEmpty(),
                        )
                    }
                }
            } else if (report != null) {
                if (report.items.isEmpty()) item(key = "empty") { Text(stringResource(R.string.no_grades)) }
                if (total != null) {
                    item(key = "course-total") {
                        GradeTotalCard(total, stringResource(R.string.course_total), Modifier.animateItem().fillMaxWidth())
                    }
                }
                itemsIndexed(
                    rows,
                    key = { index, row ->
                        when (row) {
                            is GradeReportRow.Category -> "category-${row.id}-$index"
                            is GradeReportRow.Item -> "item-${row.grade.id}"
                        }
                    },
                    contentType = { _, row -> if (row is GradeReportRow.Category) "category" else "grade" },
                ) { _, row ->
                    val indent = (row.depth.coerceIn(0, 3) * 12).dp
                    val rowModifier = Modifier.animateItem().padding(start = indent)
                    when (row) {
                        is GradeReportRow.Category -> {
                            Row(
                                rowModifier.padding(top = 14.dp, bottom = 3.dp).semantics { heading() },
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ActivityTypeIcon("folder", tint = MaterialTheme.colorScheme.primary)
                                Text(
                                    row.name.ifBlank { stringResource(R.string.grade_category) },
                                    style = MaterialTheme.typography.titleMedium,
                                )
                            }
                        }
                        is GradeReportRow.Item -> {
                            val grade = row.grade
                            val gradeModifier = rowModifier.fillMaxWidth()
                            val highlighted = highlightedItemId == grade.id
                            val change = recentChanges[grade.id]?.message?.grade?.takeIf {
                                val score = grade.scoreText
                                if (it.kind == GradeChange.HIDDEN) !score.isPublishedGrade()
                                else score.isPublishedGrade() && (it.score == null || it.score == score)
                            }
                            val updateLabel = change?.let { stringResource(it.kind.titleResource) }
                            val previous = change?.previousScore.takeIf { showGradeValues }
                                ?.let { stringResource(R.string.grade_previous_score, it) }
                            if (grade.type == "category") {
                                GradeTotalCard(
                                    grade,
                                    stringResource(R.string.category_total),
                                    gradeModifier,
                                    updateLabel = updateLabel,
                                    previous = previous,
                                    highlighted = highlighted,
                                )
                            } else {
                                val background = if (highlighted) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent
                                Column(gradeModifier.background(background, MaterialTheme.shapes.small)) {
                                    GradeRow(
                                        title = grade.name.sceleText().ifBlank { stringResource(R.string.grade_item) },
                                        score = grade.scoreText(),
                                        details = grade.detailsText(),
                                        feedback = grade.feedback.sceleText().takeUnless { it == "-" }.orEmpty(),
                                        updateLabel = updateLabel,
                                        previous = previous,
                                        icon = { GradeItemIcon(grade.module) },
                                    )
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GradeTotalCard(
    grade: GradeItem, label: String, modifier: Modifier, updateLabel: String? = null, previous: String? = null,
    highlighted: Boolean = false,
) {
    val isCourse = grade.type == "course"
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = when {
            isCourse -> MaterialTheme.colorScheme.primaryContainer
            highlighted -> MaterialTheme.colorScheme.surfaceContainerHigh
            else -> MaterialTheme.colorScheme.surfaceContainer
        },
    ) {
        GradeRow(
            title = label,
            score = grade.scoreText(),
            details = grade.detailsText(),
            updateLabel = updateLabel,
            previous = previous,
            scoreColor = if (isCourse) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary,
            icon = { Icon(Icons.Default.Star, contentDescription = null) },
        )
    }
}

@Composable
private fun GradeItemIcon(module: String) {
    when (module) {
        "attendance" -> Icon(
            Icons.Default.DateRange, contentDescription = stringResource(R.string.grade_attendance),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        "" -> Icon(
            Icons.Default.Edit, contentDescription = stringResource(R.string.grade_manual),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        else -> ActivityTypeIcon(module)
    }
}

@Composable
private fun GradeRow(
    title: String,
    score: String,
    details: String = "",
    feedback: String = "",
    updateLabel: String? = null,
    previous: String? = null,
    scoreColor: Color = MaterialTheme.colorScheme.primary,
    icon: (@Composable () -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        icon?.invoke()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (updateLabel != null) {
                Text(updateLabel, style = MaterialTheme.typography.labelMedium, color = scoreColor)
            }
            if (previous != null) {
                Text(previous, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (details.isNotBlank()) {
                Text(details, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (feedback.isNotBlank()) Text(feedback, style = MaterialTheme.typography.bodyMedium)
        }
        Crossfade(
            targetState = score,
            modifier = Modifier.widthIn(max = 104.dp),
            animationSpec = tween(durationMillis = 180),
            label = "grade score",
        ) { displayedScore ->
            if (displayedScore.isNotBlank()) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.small) {
                    Text(displayedScore, Modifier.padding(horizontal = 9.dp, vertical = 5.dp), color = scoreColor,
                        textAlign = TextAlign.End, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

private fun GradeItem.scoreText(): String = grade.sceleText().ifBlank { "-" }

private fun GradeItem.detailsText(): String {
    val score = scoreText()
    return listOf(range, percentage).map { it.sceleText() }
        .filter { it.isNotBlank() && it != "-" && it != score }.distinct().joinToString(" · ")
}
