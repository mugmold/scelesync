package app.scelesync.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.scelesync.R
import app.scelesync.SceleUiState
import app.scelesync.data.Deadline
import app.scelesync.data.agendaEvents
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters.previousOrSame
import java.util.Locale
import kotlinx.coroutines.launch

private val WeekLabel = DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH)
private val DayLabel = DateTimeFormatter.ofPattern("EEEE, MMM d", Locale.ENGLISH)
private val DayOfWeekLabel = DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH)
private const val WeekPageCount = 5_201
private const val CurrentWeekPage = WeekPageCount / 2

@Composable
internal fun DeadlineViewOptions(agenda: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
    onOpenDeadline: (String) -> Unit,
    onOpenCourse: (Long, Long?) -> Unit,
) {
    val today = now.atZone(zone).toLocalDate()
    val anchor = LocalDate.ofEpochDay(rememberSaveable { today.with(previousOrSame(DayOfWeek.MONDAY)).toEpochDay() })
    var selectedWeekday by rememberSaveable { mutableIntStateOf(today.dayOfWeek.value - 1) }
    val pager = rememberPagerState(initialPage = CurrentWeekPage) { WeekPageCount }
    val scope = rememberCoroutineScope()
    val start = anchor.plusWeeks((pager.settledPage - CurrentWeekPage).toLong())
    val selected = start.plusDays(selectedWeekday.toLong())
    val courses = remember(state.courses) { state.courses.filterNot { it.isTeaching }.associateBy { it.id } }
    val byDay = remember(deadlines, state.assignments, state.calendarSchedules, state.courseOutlines, state.submissions, courses, zone) {
        agendaEvents(state.courses, deadlines, state.assignments, state.calendarSchedules, state.courseOutlines, state.submissions)
            .groupBy { it.at.atZone(zone).toLocalDate() }
    }
    LazyColumn(
        modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("${WeekLabel.format(start)} - ${WeekLabel.format(start.plusDays(6))}", Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = {
                    selectedWeekday = today.dayOfWeek.value - 1
                    val todayWeek = today.with(previousOrSame(DayOfWeek.MONDAY))
                    val page = (CurrentWeekPage + ChronoUnit.WEEKS.between(anchor, todayWeek)).coerceIn(0, (WeekPageCount - 1).toLong())
                    scope.launch { pager.animateScrollToPage(page.toInt()) }
                }) { Text(stringResource(R.string.range_today)) }
                IconButton(
                    onClick = { scope.launch { pager.animateScrollToPage((pager.currentPage - 1).coerceAtLeast(0)) } },
                    enabled = pager.currentPage > 0,
                ) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.previous_week)) }
                IconButton(
                    onClick = { scope.launch { pager.animateScrollToPage((pager.currentPage + 1).coerceAtMost(WeekPageCount - 1)) } },
                    enabled = pager.currentPage < WeekPageCount - 1,
                ) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.following_week)) }
            }
            HorizontalPager(state = pager, modifier = Modifier.fillMaxWidth()) { page ->
                val pageStart = anchor.plusWeeks((page - CurrentWeekPage).toLong())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    repeat(7) { offset ->
                        val day = pageStart.plusDays(offset.toLong())
                        val hasItems = !byDay[day].isNullOrEmpty()
                        val isSelected = offset == selectedWeekday
                        val description = if (hasItems) stringResource(R.string.agenda_day_has_items, DayLabel.format(day)) else DayLabel.format(day)
                        Surface(
                            selected = isSelected, onClick = { selectedWeekday = offset },
                            modifier = Modifier.weight(1f).heightIn(min = 58.dp).semantics { contentDescription = description },
                            shape = MaterialTheme.shapes.small,
                            color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                                Text(DayOfWeekLabel.format(day), style = MaterialTheme.typography.labelSmall)
                                Text(day.dayOfMonth.toString(), style = MaterialTheme.typography.titleMedium,
                                    color = if (hasItems || day == today) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                            }
                        }
                    }
                }
            }
        }
        item { Text(DayLabel.format(selected), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleLarge) }
        val dayItems = byDay[selected].orEmpty()
        if (dayItems.isEmpty()) item {
            Text(stringResource(R.string.no_agenda_items), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(dayItems) { entry ->
            Surface(
                onClick = { if (entry.deadlineKey == null) onOpenCourse(entry.courseId, entry.moduleId) else onOpenDeadline(entry.deadlineKey) },
                modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                    Text(localClock(entry.at.atZone(zone).toLocalTime()), style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary)
                    ActivityTypeIcon(entry.module)
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(entry.title.sceleText(), style = MaterialTheme.typography.titleMedium)
                        val schedule = stringResource(if (entry.opens) R.string.schedule_opens else R.string.due)
                        Text("$schedule · ${courses[entry.courseId]?.title.orEmpty().sceleText()}",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
