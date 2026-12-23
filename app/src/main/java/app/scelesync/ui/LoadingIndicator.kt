package app.scelesync.ui

import androidx.annotation.StringRes
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
internal fun LoadingRing(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    label: String? = null,
) {
    val transition = rememberInfiniteTransition(label = "loading ring")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1150, easing = LinearEasing)),
        label = "rotation",
    )

    Canvas(modifier.semantics {
        progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
        if (label != null) contentDescription = label
    }) {
        val stroke = Stroke(width = size.minDimension * 0.1f, cap = StrokeCap.Round)
        val diameter = size.minDimension - stroke.width
        val radius = diameter / 2

        drawCircle(color.copy(alpha = 0.14f), radius = radius, style = stroke)
        drawArc(
            color = color,
            startAngle = phase * 360f - 90f,
            sweepAngle = 102f,
            useCenter = false,
            topLeft = center - Offset(radius, radius),
            size = Size(diameter, diameter),
            style = stroke,
        )
    }
}

@Composable
internal fun LoadingStatus(@StringRes label: Int, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LoadingRing(Modifier.size(21.dp))
        Text(
            text = stringResource(label),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
internal fun CenteredLoadingStatus(@StringRes label: Int, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.padding(16.dp), contentAlignment = Alignment.Center) {
        val typography = MaterialTheme.typography
        val textStyle = if (maxWidth < 600.dp) typography.bodyMedium else typography.bodyLarge
        Column(
            Modifier.widthIn(max = 320.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            LoadingRing(Modifier.size(24.dp))
            Text(
                text = stringResource(label),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = textStyle,
                textAlign = TextAlign.Center,
            )
        }
    }
}
