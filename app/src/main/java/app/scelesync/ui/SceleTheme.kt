package app.scelesync.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Graphite = darkColorScheme(
    primary = Color(0xFFF1C66A),
    onPrimary = Color(0xFF2B210D),
    primaryContainer = Color(0xFF41351F),
    onPrimaryContainer = Color(0xFFFBE1A7),
    secondary = Color(0xFFD1C5B0),
    secondaryContainer = Color(0xFF3C372E),
    onSecondaryContainer = Color(0xFFF2E3C7),
    tertiary = Color(0xFF9DCAB1),
    tertiaryContainer = Color(0xFF273A33),
    onTertiaryContainer = Color(0xFFB7E0C9),
    background = Color(0xFF1B1C1F),
    onBackground = Color(0xFFF4F1E9),
    surface = Color(0xFF1B1C1F),
    surfaceContainerLowest = Color(0xFF18191C),
    surfaceContainerLow = Color(0xFF222327),
    surfaceContainer = Color(0xFF27282D),
    surfaceContainerHigh = Color(0xFF303137),
    surfaceContainerHighest = Color(0xFF383A41),
    onSurface = Color(0xFFF4F1E9),
    onSurfaceVariant = Color(0xFFBCB9B1),
    outline = Color(0xFF898783),
    outlineVariant = Color(0xFF393A41),
    error = Color(0xFFFFB4A9),
)

private val DefaultTypography = Typography()
private val SceleTypography = Typography(
    displaySmall = DefaultTypography.displaySmall.copy(fontSize = 40.sp, lineHeight = 44.sp, letterSpacing = (-1.7).sp, fontWeight = FontWeight.SemiBold),
    headlineLarge = DefaultTypography.headlineLarge.copy(fontSize = 32.sp, lineHeight = 36.sp, letterSpacing = (-0.9).sp, fontWeight = FontWeight.SemiBold),
    headlineMedium = DefaultTypography.headlineMedium.copy(fontSize = 28.sp, letterSpacing = (-0.55).sp, fontWeight = FontWeight.SemiBold),
    titleLarge = DefaultTypography.titleLarge.copy(fontSize = 21.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = DefaultTypography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
)

private val SceleShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
internal fun SceleTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Graphite, typography = SceleTypography, shapes = SceleShapes, content = content)
}
