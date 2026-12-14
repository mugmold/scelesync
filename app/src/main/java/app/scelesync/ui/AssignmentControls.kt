package app.scelesync.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.scelesync.R
import app.scelesync.data.AssignmentFilters
import app.scelesync.data.AssignmentSort
import app.scelesync.data.Course
import app.scelesync.data.DateRange
import app.scelesync.data.DateWindow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

internal val AssignmentFiltersSaver = listSaver<AssignmentFilters, String>(
    save = {
        listOf(it.range.name, it.sort.name, it.customWindow?.start.toString(), it.customWindow?.endInclusive.toString())
    },
    restore = {
        val window = if (it[2] == "null") null else DateWindow(LocalDate.parse(it[2]), LocalDate.parse(it[3]))
        val range = if (it[0] == "UPCOMING_AND_RECENT") DateRange.RECENT else DateRange.valueOf(it[0])
        AssignmentFilters(range, AssignmentSort.valueOf(it[1]), window)
    },
)

private val ShortDate = DateTimeFormatter.ofPattern("MMM d, uuuu", Locale.ENGLISH)

@Composable
internal fun AssignmentControls(
    course: Course?,
    deadlinesOnly: Boolean,
    filters: AssignmentFilters,
    onBack: () -> Unit,
    onModeChange: (Boolean) -> Unit,
    onFiltersChange: (AssignmentFilters) -> Unit,
) {
    var showPicker by rememberSaveable { mutableStateOf(false) }
    val rangeTitle = if (filters.range == DateRange.CUSTOM && filters.customWindow != null) {
        stringResource(
            R.string.custom_range_label,
            ShortDate.format(filters.customWindow.start),
            ShortDate.format(filters.customWindow.endInclusive),
        )
    } else {
        stringResource(filters.range.label)
    }

    Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        CourseHeading(course, onBack)
        if (course != null) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = deadlinesOnly,
                    onClick = { onModeChange(false) },
                    label = { Text(stringResource(R.string.deadlines)) },
                )
                FilterChip(
                    selected = !deadlinesOnly,
                    onClick = { onModeChange(true) },
                    label = { Text(stringResource(R.string.all_assignments)) },
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FilterMenu(
                label = stringResource(R.string.due_date_filter),
                selectedLabel = rangeTitle,
                options = DateRange.entries,
                optionLabel = { stringResource(it.label) },
            ) { range ->
                if (range == DateRange.CUSTOM) showPicker = true
                else onFiltersChange(filters.copy(range = range))
            }
            FilterMenu(
                label = stringResource(R.string.sort_by),
                selectedLabel = stringResource(filters.sort.label),
                options = AssignmentSort.entries,
                optionLabel = { stringResource(it.label) },
                onSelect = { onFiltersChange(filters.copy(sort = it)) },
            )
        }
    }

    if (showPicker) {
        CustomRangePicker(
            initial = filters.customWindow,
            onDismiss = { showPicker = false },
            onApply = {
                onFiltersChange(filters.copy(range = DateRange.CUSTOM, customWindow = it))
                showPicker = false
            },
        )
    }
}

@Composable
private fun <T> FilterMenu(
    label: String,
    selectedLabel: String,
    options: List<T>,
    optionLabel: @Composable (T) -> String,
    onSelect: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box {
            OutlinedButton(onClick = { open = true }) {
                Text(selectedLabel)
                Icon(Icons.Default.ArrowDropDown, contentDescription = null)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                options.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(optionLabel(option)) },
                        onClick = {
                            open = false
                            onSelect(option)
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CustomRangePicker(initial: DateWindow?, onDismiss: () -> Unit, onApply: (DateWindow) -> Unit) {
    val windowHeight = LocalWindowInfo.current.containerSize.height
    val compact = with(LocalDensity.current) { windowHeight.toDp() } < 620.dp
    val state = rememberDateRangePickerState(
        initialSelectedStartDateMillis = initial?.start?.pickerMillis(),
        initialSelectedEndDateMillis = initial?.endInclusive?.pickerMillis(),
        initialDisplayMode = if (compact) DisplayMode.Input else DisplayMode.Picker,
    )
    val first = state.selectedStartDateMillis?.pickerDate()
    val last = state.selectedEndDateMillis?.pickerDate()
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                enabled = first != null && last != null,
                onClick = { if (first != null && last != null) onApply(DateWindow(first, last)) },
            ) { Text(stringResource(R.string.apply)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    ) {
        DateRangePicker(
            state = state,
            title = {
                Text(stringResource(R.string.choose_date_range), Modifier.padding(start = 24.dp, top = 16.dp))
            },
            modifier = Modifier.fillMaxWidth().heightIn(max = 500.dp),
        )
    }
}

private fun LocalDate.pickerMillis(): Long = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

private fun Long.pickerDate(): LocalDate = Instant.ofEpochMilli(this).atZone(ZoneOffset.UTC).toLocalDate()

private val DateRange.label: Int
    get() = when (this) {
        DateRange.RECENT -> R.string.range_recent
        DateRange.UPCOMING -> R.string.range_upcoming
        DateRange.TODAY -> R.string.range_today
        DateRange.THIS_WEEK -> R.string.range_this_week
        DateRange.NEXT_WEEK -> R.string.range_next_week
        DateRange.THIS_MONTH -> R.string.range_this_month
        DateRange.PAST -> R.string.range_past
        DateRange.ALL_DATES -> R.string.range_all_dates
        DateRange.CUSTOM -> R.string.range_custom
    }

private val AssignmentSort.label: Int
    get() = when (this) {
        AssignmentSort.EARLIEST_DEADLINE -> R.string.sort_earliest
        AssignmentSort.LATEST_DEADLINE -> R.string.sort_latest
        AssignmentSort.LAST_UPDATED -> R.string.sort_updated
        AssignmentSort.TITLE -> R.string.sort_title
    }
