package app.darkloom.design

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

/** Behind white controls. Shows on black, and keeps them readable on top of a bright picture. */
val Shade = Color(0xFF2A2A2A).copy(alpha = 0.72f)

/** Only for recording. */
val RecordRed = Color(0xFFE5484D)

/** Greys without a tint, so they do not change how the colours of a photo look. Amber, a darkroom's safe light, marks what is chosen. */
private val Colours = darkColorScheme(
    primary = Color(0xFFF2B45A),
    onPrimary = Color(0xFF241700),
    primaryContainer = Color(0xFF3B2C13),
    onPrimaryContainer = Color(0xFFFFDDA6),
    secondary = Color(0xFFD2D2D2),
    onSecondary = Color(0xFF1C1C1C),
    secondaryContainer = Color(0xFF333333),
    onSecondaryContainer = Color(0xFFF2F2F2),
    tertiary = Color(0xFFF2B45A),
    onTertiary = Color(0xFF241700),
    background = Color(0xFF0B0B0B),
    onBackground = Color(0xFFF2F2F2),
    surface = Color(0xFF0B0B0B),
    onSurface = Color(0xFFF2F2F2),
    surfaceVariant = Color(0xFF232323),
    onSurfaceVariant = Color(0xFFABABAB),
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF141414),
    surfaceContainer = Color(0xFF1A1A1A),
    surfaceContainerHigh = Color(0xFF212121),
    surfaceContainerHighest = Color(0xFF2A2A2A),
    outline = Color(0xFF6B6B6B),
    outlineVariant = Color(0xFF333333),
)

private val Words = Typography().run {
    copy(
        headlineMedium = headlineMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp),
        headlineSmall = headlineSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.25).sp),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold),
    )
}

private val Corners = Shapes(
    extraSmall = RoundedCornerShape(12.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/** The look of the whole app. It is always dark, so that pictures are the brightest thing on the screen. */
@Composable
fun DarkloomTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colours, typography = Words, shapes = Corners, content = content)
}
