package app.scelesync.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import app.scelesync.R
import app.scelesync.SceleUiState
import app.scelesync.data.AgendaEvent
import app.scelesync.data.Deadline
import app.scelesync.data.SubmissionTarget
import app.scelesync.data.agendaEvents
import app.scelesync.data.submissionTarget
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.launch

private val WeekLabel = DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH)
private val DayLabel = DateTimeFormatter.ofPattern("EEEE, MMM d", Locale.ENGLISH)
private val DayOfWeekLabel = DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH)
private val CompactDayLabel = DateTimeFormatter.ofPattern("EEEEE", Locale.ENGLISH)
private val AgendaDayGap = 2.dp

private val KeepWeekSwipeInAgenda = object : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        Offset(available.x, 0f)

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
        Velocity(available.x, 0f)
}

@Composable
internal fun DeadlineViewOptions(agenda: Boolean, onChange: (Boolean) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = !agenda, onClick = { onChange(false) }, label = { Text(stringResource(R.string.deadline_list)) })
        FilterChip(selected = agenda, onClick = { onChange(true) }, label = { Text(stringResource(R.string.agenda)) })
    }
}

@Composable
internal fun WeeklyAgendaScreen(
    state: SceleUiState.SignedIn,
    deadlines: List<Deadline>,
    now: Instant,
    zone: ZoneId,
    onRetry: () -> Unit,
    onRefreshSubmission: (SubmissionTarget, String?) -> Unit,
    onOpenDeadline: (String) -> Unit,
    onOpenCourse: (Long, Long?) -> Unit,
    active: Boolean = true,
    hideSubmitted: Boolean = true,
) {
    val today = now.atZone(zone).toLocalDate()
    val weeks = remember(today) { AgendaWeekRange(today) }
    var viewedWeek by rememberSaveable { mutableLongStateOf(today.weekStart().toEpochDay()) }
    var selectedWeekday by rememberSaveable { mutableIntStateOf(today.dayOfWeek.value - 1) }
    val pager = key(weeks.firstWeek) {
        val state = rememberPagerState(initialPage = weeks.pageFor(LocalDate.ofEpochDay(viewedWeek))) { weeks.lastPage + 1 }
        LaunchedEffect(state, weeks) {
            snapshotFlow { state.settledPage }.collect { viewedWeek = weeks.startOf(it).toEpochDay() }
        }
        state
    }
    var choosingDate by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val start = weeks.startOf(pager.settledPage)
    val first = weeks.firstDayOf(start)
    val end = weeks.endOf(start)
    val selected = weeks.selectedDate(start, selectedWeekday)
    fun goTo(date: LocalDate, animate: Boolean) {
        val page = weeks.pageFor(date)
        scope.launch {
            selectedWeekday = date.dayOfWeek.value - 1
            if (animate) pager.animateScrollToPage(page) else pager.scrollToPage(page)
            listState.scrollToItem(0)
        }
    }
    if (choosingDate) {
        AgendaDatePicker(weeks, selected, onDismiss = { choosingDate = false }) {
            choosingDate = false
            goTo(it, animate = false)
        }
    }
    val courses = remember(state.courses) { state.courses.filterNot { it.isTeaching }.associateBy { it.id } }
    val byDay = remember(deadlines, state.assignments, state.calendarSchedules, state.courseOutlines, state.submissions, courses, zone, hideSubmitted) {
        agendaEvents(state.courses, deadlines, state.assignments, state.calendarSchedules, state.courseOutlines, state.submissions, hideSubmitted)
            .groupBy { it.at.atZone(zone).toLocalDate() }
    }
    val dayItems = byDay[selected].orEmpty()
    val eligible = remember(deadlines, selected, zone) {
        deadlines.filter { it.dueAt.atZone(zone).toLocalDate() == selected || it.opensAt?.atZone(zone)?.toLocalDate() == selected }
    }
    ForegroundRefresh(selected, enabled = active && !state.isSyncing) {
        val visibleKeys = listState.layoutInfo.visibleItemsInfo.mapTo(HashSet()) { it.key }
        val visibleDeadlines = dayItems.asSequence().filter { it.rowKey in visibleKeys }
            .mapNotNull(AgendaEvent::deadlineKey).toSet()
        val candidates = eligible.filter { it.key in visibleDeadlines }
        for (deadline in deadlineSubmissionChecks(candidates, eligible, state.submissions, Instant.now())) {
            deadline.submissionTarget?.let { onRefreshSubmission(it, deadline.key) }
        }
    }
    LazyColumn(
        state = listState,
        modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Column(Modifier.fillMaxWidth()) {
                TextButton(onClick = { choosingDate = true }) {
                    Column(Modifier.weight(1f, fill = false)) {
                        Text(agendaWeekLabel(first, end, today.year), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.agenda_jump_to_date), style = MaterialTheme.typography.labelSmall)
                    }
                    Icon(Icons.Default.ArrowDropDown, contentDescription = null)
                }
                Row(Modifier.align(Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { goTo(today, animate = true) }) { Text(stringResource(R.string.range_today)) }
                    IconButton(
                        onClick = { scope.launch { pager.animateScrollToPage((pager.currentPage - 1).coerceAtLeast(0)) } },
                        enabled = pager.currentPage > 0,
                    ) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.previous_week)) }
                    IconButton(
                        onClick = { scope.launch { pager.animateScrollToPage((pager.currentPage + 1).coerceAtMost(weeks.lastPage)) } },
                        enabled = pager.currentPage < weeks.lastPage,
                    ) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.following_week)) }
                }
            }
            HorizontalPager(state = pager, modifier = Modifier.fillMaxWidth().nestedScroll(KeepWeekSwipeInAgenda)) { page ->
                val pageStart = weeks.startOf(page)
                val selectedOnPage = weeks.selectedDate(pageStart, selectedWeekday)
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val columns = agendaDayColumns(maxWidth)
                    Column(verticalArrangement = Arrangement.spacedBy(AgendaDayGap)) {
                        repeat((7 + columns - 1) / columns) { row ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AgendaDayGap)) {
                                repeat(columns) { column ->
                                    val offset = row * columns + column
                                    val day = pageStart.plusDays(offset.toLong())
                                    if (offset < 7 && day in weeks.firstDate..weeks.lastDate) {
                                        AgendaDay(
                                            day, today, selectedOnPage == day, !byDay[day].isNullOrEmpty(),
                                            onClick = { selectedWeekday = offset },
                                            modifier = Modifier.weight(1f),
                                        )
                                    } else {
                                        Box(Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }
            }
            FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Box(Modifier.size(12.dp).border(2.dp, MaterialTheme.colorScheme.primary, MaterialTheme.shapes.extraSmall))
                    Text(stringResource(R.string.range_today), style = MaterialTheme.typography.labelMedium)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    AgendaDot(true)
                    Text(stringResource(R.string.agenda_has_activities), style = MaterialTheme.typography.labelMedium)
                }
            }
            if (first == weeks.firstDate || end == weeks.lastDate) {
                Text(
                    stringResource(R.string.agenda_browsing_limit),
                    Modifier.padding(top = 8.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        item {
            val date = selected.withAgendaYear(DayLabel.format(selected), today.year)
            Text(if (selected == today) stringResource(R.string.agenda_today_label, date) else date,
                Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleLarge)
        }
        if (state.error != null || state.partial) item(key = "agenda-sync-notice") {
            LoadNotice(stringResource(if (state.syncedAt != null) R.string.agenda_refresh_failed_cached else R.string.agenda_refresh_failed),
                onRetry, retryEnabled = !state.isSyncing)
        } else if (state.syncedAt == null && dayItems.isEmpty()) item {
            LoadingStatus(R.string.fetching_deadlines)
        } else if (dayItems.isEmpty()) item {
            Text(stringResource(R.string.no_agenda_items), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(dayItems, key = { it.rowKey }) { entry ->
            Surface(
                onClick = { if (entry.deadlineKey == null) onOpenCourse(entry.courseId, entry.moduleId) else onOpenDeadline(entry.deadlineKey) },
                modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                    Text(localClock(entry.at.atZone(zone).toLocalTime()), style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary)
                    ActivityTypeIcon(entry.module)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(entry.title.sceleText(), style = MaterialTheme.typography.titleMedium)
                        val schedule = stringResource(if (entry.opens) R.string.schedule_opens else R.string.due)
                        Text("$schedule · ${courses[entry.courseId]?.title.orEmpty().sceleText()}",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (entry.submitted) Text(stringResource(R.string.submission_submitted),
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        if (!entry.opens) DueDateChangeLabel(state.dueDateChanges[entry.deadlineKey], entry.at, now)
                    }
                }
            }
        }
    }
}

internal fun agendaDayColumns(width: Dp): Int {
    val fittingColumns = ((width + AgendaDayGap) / (48.dp + AgendaDayGap)).toInt()
    return if (fittingColumns >= 7) 7 else fittingColumns.coerceIn(1, 4)
}

internal fun agendaWeekLabel(first: LocalDate, last: LocalDate, currentYear: Int): String {
    val lastLabel = last.withAgendaYear(WeekLabel.format(last), currentYear)
    if (first == last) return lastLabel

    val firstLabel = WeekLabel.format(first)
    val start = if (first.year == last.year) firstLabel else first.withAgendaYear(firstLabel, currentYear)
    return "$start - $lastLabel"
}

internal fun LocalDate.withAgendaYear(label: String, currentYear: Int): String =
    if (year == currentYear) label else "$label ($year)"

private val AgendaEvent.rowKey: String
    get() = "$courseId/$module/$moduleId/$deadlineKey/$at/$opens/$title"

@Composable
private fun AgendaDay(
    day: LocalDate,
    today: LocalDate,
    selected: Boolean,
    hasItems: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val date = day.withAgendaYear(DayLabel.format(day), today.year)
    val isToday = day == today
    val label = if (isToday) stringResource(R.string.agenda_today_label, date) else date
    val description = if (hasItems) stringResource(R.string.agenda_day_has_items, label) else label
    val colors = MaterialTheme.colorScheme
    val formatter = if (LocalDensity.current.fontScale > 1.2f) CompactDayLabel else DayOfWeekLabel

    Surface(
        selected = selected,
        onClick = onClick,
        modifier = modifier.heightIn(min = 58.dp).semantics { contentDescription = description },
        shape = MaterialTheme.shapes.small,
        color = if (selected) colors.surfaceContainerHighest else colors.surfaceContainer,
        border = if (isToday) BorderStroke(2.dp, colors.primary) else null,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text(formatter.format(day), style = MaterialTheme.typography.labelSmall, maxLines = 1)
            Text(day.dayOfMonth.toString(), style = MaterialTheme.typography.titleMedium, maxLines = 1)
            AgendaDot(hasItems)
        }
    }
}

@Composable
private fun AgendaDot(visible: Boolean) {
    Box(Modifier.padding(vertical = 3.dp).size(6.dp)
        .background(if (visible) MaterialTheme.colorScheme.tertiary else Color.Transparent, CircleShape))
}


@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AgendaDatePicker(
    weeks: AgendaWeekRange,
    selected: LocalDate,
    onDismiss: () -> Unit,
    onSelect: (LocalDate) -> Unit,
) {
    val window = LocalWindowInfo.current.containerSize
    val compact = with(LocalDensity.current) { window.height.toDp() < 620.dp || window.width.toDp() < 360.dp || fontScale > 1.2f }
    val state = rememberDatePickerState(
        initialSelectedDateMillis = selected.pickerMillis(),
        initialDisplayMode = if (compact) DisplayMode.Input else DisplayMode.Picker,
        yearRange = weeks.firstDate.year..weeks.lastDate.year,
        selectableDates = remember(weeks) {
            object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean =
                    utcTimeMillis.pickerDate() in weeks.firstDate..weeks.lastDate
            }
        },
    )
    val date = state.selectedDateMillis?.pickerDate()?.takeIf { it in weeks.firstDate..weeks.lastDate }
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = { date?.let(onSelect) }, enabled = date != null) {
                Text(stringResource(R.string.agenda_go_to_date))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    ) {
        DatePicker(
            state,
            title = { Text(stringResource(R.string.agenda_jump_to_date), Modifier.padding(start = 24.dp, top = 16.dp)) },
            showModeToggle = !compact,
        )
    }
}
