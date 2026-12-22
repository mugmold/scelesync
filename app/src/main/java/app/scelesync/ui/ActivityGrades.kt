package app.scelesync.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import app.scelesync.R
import app.scelesync.data.ActivityGrade

@Composable
internal fun ActivityGradeLines(grades: List<ActivityGrade>, compact: Boolean = false) {
    val visible = if (compact) grades.take(2) else grades
    for (grade in visible) {
        val name = grade.name.sceleText().takeUnless { grade.primary }.orEmpty()
        Text(
            if (name.isBlank()) stringResource(R.string.activity_grade, grade.score)
            else stringResource(R.string.activity_named_grade, name, grade.score),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.tertiary,
        )
    }
    val remaining = grades.size - visible.size
    if (remaining > 0) {
        Text(pluralStringResource(R.plurals.activity_more_grades, remaining, remaining),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
