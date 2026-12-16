package app.scelesync.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer

@Composable
internal fun Modifier.revealContentChange(content: Any): Modifier {
    var previous by remember { mutableStateOf(content) }
    val opacity = remember { Animatable(1f) }

    LaunchedEffect(content) {
        if (content != previous) {
            previous = content
            opacity.snapTo(0.65f)
            opacity.animateTo(1f, tween(durationMillis = 220))
        }
    }

    return graphicsLayer { alpha = opacity.value }
}
