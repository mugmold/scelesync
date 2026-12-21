package app.scelesync.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.scelesync.R
import app.scelesync.SceleUiState
import app.scelesync.data.Course
import app.scelesync.data.takingCourses
import app.scelesync.data.GradeItem
import app.scelesync.data.GradeReportRow
import app.scelesync.data.rows

@Composable
internal fun GradesScreen(
    state: SceleUiState.SignedIn,
    course: Course?,
    onOpenCourse: (Long) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onRetry: () -> Unit,
    refreshAction: (@Composable () -> Unit)? = null,
) {
    val report = course?.let { state.gradeReports[it.id] }
    val hasGrades = if (course == null) state.gradeOverview != null else report != null
    val error = state.gradeErrors[course?.id]
    val rows = remember(report) { report?.rows().orEmpty() }
    val total = report?.items?.firstOrNull { it.type == "course" }
    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "heading") {
            if (course == null) {
                ScreenHeading(stringResource(R.string.grades), Modifier.padding(bottom = 8.dp))
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { CourseHeading(course, onBack, R.string.back_to_grades) }
                        refreshAction?.invoke()
                    }
                }
            }
        }
        if (error != null) {
            item(key = "error") {
                val message = if (error != R.string.error_service) error else if (hasGrades) {
                    R.string.grades_refresh_failed_cached
                } else {
                    R.string.grades_refresh_failed
                }
                LoadNotice(
                    stringResource(message),
                    onRetry = onRetry.takeIf { course != null && error != R.string.error_access },
                    retryEnabled = !state.isSyncing,
                )
            }
        } else if (state.isSyncing && !hasGrades) {
            item(key = "loading") { LoadingStatus(R.string.fetching_grades) }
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
                        if (grade.type == "category") {
                            GradeTotalCard(
                                grade,
                                stringResource(R.string.category_total),
                                rowModifier.fillMaxWidth(),
                            )
                        } else {
                            Column(rowModifier.fillMaxWidth()) {
                                GradeRow(
                                    title = grade.name.sceleText().ifBlank { stringResource(R.string.grade_item) },
                                    score = grade.scoreText(),
                                    details = grade.detailsText(),
                                    feedback = grade.feedback.sceleText().takeUnless { it == "-" }.orEmpty(),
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

@Composable
private fun GradeTotalCard(grade: GradeItem, label: String, modifier: Modifier) {
    val isCourse = grade.type == "course"
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = if (isCourse) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
    ) {
        GradeRow(
            title = label,
            score = grade.scoreText(),
            details = grade.detailsText(),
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
