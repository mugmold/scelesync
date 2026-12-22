package app.scelesync.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.scelesync.R
import kotlinx.coroutines.flow.drop

internal enum class DashboardTab(val label: Int, val icon: ImageVector) {
    HOME(R.string.home, Icons.Default.Home),
    DEADLINES(R.string.deadlines, Icons.Default.DateRange),
    COURSES(R.string.courses, Icons.AutoMirrored.Filled.List),
    GRADES(R.string.grades, Icons.Default.Star),
}

@Composable
internal fun DashboardDock(current: DashboardTab, onSelect: (DashboardTab) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
        Surface(
            modifier = Modifier.widthIn(max = 540.dp).fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge, color = colors.surfaceContainerLow,
            border = BorderStroke(1.dp, colors.outlineVariant),
        ) {
            BoxWithConstraints(Modifier.padding(5.dp)) {
                val spacing = 3.dp
                val tabWidth = (maxWidth - spacing * (DashboardTab.entries.size - 1)) / DashboardTab.entries.size
                val offset by animateDpAsState((tabWidth + spacing) * current.ordinal, tween(230), label = "selected tab position")
                Box(Modifier.matchParentSize()) {
                    Box(Modifier.offset { IntOffset(offset.roundToPx(), 0) }.width(tabWidth).fillMaxHeight()
                        .background(colors.primaryContainer, MaterialTheme.shapes.large))
                }
                Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(spacing)) {
                    for (option in DashboardTab.entries) {
                        val selected = option == current
                        val color by animateColorAsState(
                            if (selected) colors.primary else colors.onSurfaceVariant, tween(180), label = "tab color",
                        )
                        Column(
                            Modifier.weight(1f).heightIn(min = 52.dp).clip(MaterialTheme.shapes.large)
                                .selectable(selected = selected, role = Role.Tab, onClick = { onSelect(option) })
                                .padding(horizontal = 2.dp, vertical = 7.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                        ) {
                            Icon(option.icon, contentDescription = null, tint = color)
                            Text(
                                stringResource(option.label),
                                color = color,
                                style = MaterialTheme.typography.labelSmall,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun DashboardPager(
    tab: DashboardTab,
    swipeEnabled: Boolean,
    onSelect: (DashboardTab) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (DashboardTab) -> Unit,
) {
    val pager = rememberPagerState(initialPage = tab.ordinal) { DashboardTab.entries.size }
    val select by rememberUpdatedState(onSelect)

    LaunchedEffect(tab) {
        if (pager.settledPage != tab.ordinal || pager.isScrollInProgress) {
            pager.animateScrollToPage(tab.ordinal)
        }
    }
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.drop(1).collect { page ->
            select(DashboardTab.entries[page])
        }
    }

    HorizontalPager(
        state = pager,
        modifier = modifier.clipToBounds(),
        userScrollEnabled = swipeEnabled,
        beyondViewportPageCount = 1,
        key = { DashboardTab.entries[it] },
    ) { page ->
        Column(Modifier.fillMaxWidth().fillMaxHeight()) { content(DashboardTab.entries[page]) }
    }
}
