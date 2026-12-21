package app.scelesync.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.scelesync.R
import kotlin.math.abs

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
internal fun DashboardPageTransition(
    tab: DashboardTab,
    modifier: Modifier,
    content: @Composable (DashboardTab) -> Unit,
) {
    AnimatedContent(
        targetState = tab,
        modifier = modifier.clipToBounds(),
        transitionSpec = {
            val direction = if (targetState.ordinal > initialState.ordinal) AnimatedContentTransitionScope.SlideDirection.Start
            else AnimatedContentTransitionScope.SlideDirection.End
            slideIntoContainer(direction, tween(250)) togetherWith slideOutOfContainer(direction, tween(250))
        },
        label = "dashboard page slide",
        content = { Column(Modifier.fillMaxWidth().fillMaxHeight()) { content(it) } },
    )
}

@Composable
internal fun Modifier.swipeDashboardTabs(
    current: DashboardTab,
    enabled: Boolean,
    onSelect: (DashboardTab) -> Unit,
): Modifier {
    val direction = LocalLayoutDirection.current
    val select by rememberUpdatedState(onSelect)
    if (!enabled) return this

    return pointerInput(current, direction) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val edge = 24.dp.toPx()
            if (down.position.x < edge || down.position.x > size.width - edge) return@awaitEachGesture

            var distance = 0f
            // children see input first so the calendar pager and vertical lists can claim their own drags
            val drag = awaitTouchSlopOrCancellation(down.id) { change, overSlop ->
                if (abs(overSlop.x) >= abs(overSlop.y) * 1.4f && current.adjacentTab(overSlop.x, direction) != null) {
                    distance = change.position.x - down.position.x
                    change.consume()
                }
            } ?: return@awaitEachGesture
            val completed = horizontalDrag(drag.id) { change ->
                distance += change.positionChange().x
                change.consume()
            }
            val threshold = (size.width * 0.16f).coerceIn(64.dp.toPx(), 120.dp.toPx())
            if (!completed || abs(distance) < threshold) return@awaitEachGesture

            current.adjacentTab(distance, direction)?.let(select)
        }
    }
}

private fun DashboardTab.adjacentTab(distance: Float, direction: LayoutDirection): DashboardTab? {
    val forward = if (direction == LayoutDirection.Ltr) distance < 0 else distance > 0
    return DashboardTab.entries.getOrNull(ordinal + if (forward) 1 else -1)
}
