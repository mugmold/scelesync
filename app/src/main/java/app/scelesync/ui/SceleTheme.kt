package app.scelesync.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Graphite = darkColorScheme(
    primary = Color(0xFFF1C66A),
    onPrimary = Color(0xFF2B210D),
    background = Color(0xFF292A2C),
    onBackground = Color(0xFFF4F1E9),
    surface = Color(0xFF292A2C),
    surfaceContainer = Color(0xFF343537),
    onSurface = Color(0xFFF4F1E9),
    onSurfaceVariant = Color(0xFFBCB9B1),
    outline = Color(0xFF898783),
    outlineVariant = Color(0xFF48494B),
    error = Color(0xFFFFB4A9),
)

@Composable
internal fun SceleTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Graphite, content = content)
}
