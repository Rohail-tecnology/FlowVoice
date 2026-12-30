package com.flowvoice.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.flowvoice.app.domain.model.ThemeMode

// Editorial "Voice in Motion" palette — warm parchment, deep botanical green, terracotta pulse.
// Explicitly avoids generic AI purple/blue defaults.
private val FlowLightColors = lightColorScheme(
    primary = Color(0xFF1E4D3B),
    onPrimary = Color(0xFFFAF6F0),
    primaryContainer = Color(0xFFD5E6DD),
    onPrimaryContainer = Color(0xFF102B20),
    secondary = Color(0xFF7D5337),
    onSecondary = Color(0xFFFAF6F0),
    secondaryContainer = Color(0xFFE6DDCE),
    onSecondaryContainer = Color(0xFF1C1917),
    tertiary = Color(0xFFC95B42),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFF6DDD6),
    onTertiaryContainer = Color(0xFF42180E),
    background = Color(0xFFFAF6F0),
    onBackground = Color(0xFF1C1917),
    surface = Color(0xFFFAF6F0),
    onSurface = Color(0xFF1C1917),
    surfaceVariant = Color(0xFFEDE5D8),
    onSurfaceVariant = Color(0xFF615A51),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF5EFE5),
    surfaceContainer = Color(0xFFEFE8DC),
    surfaceContainerHigh = Color(0xFFE8DFD1),
    surfaceContainerHighest = Color(0xFFE0D5C5),
    outline = Color(0xFFACA295),
    outlineVariant = Color(0xFFE1D7C8),
    error = Color(0xFFB5382A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF8E2DE),
    onErrorContainer = Color(0xFF4A120C)
)

private val FlowDarkColors = darkColorScheme(
    primary = Color(0xFF7FC4A4),
    onPrimary = Color(0xFF0F291E),
    primaryContainer = Color(0xFF1D3F31),
    onPrimaryContainer = Color(0xFFD5EDE1),
    secondary = Color(0xFFD8AE8F),
    onSecondary = Color(0xFF3A2414),
    secondaryContainer = Color(0xFF332F29),
    onSecondaryContainer = Color(0xFFF2EDE4),
    tertiary = Color(0xFFE87C64),
    onTertiary = Color(0xFF2D110A),
    tertiaryContainer = Color(0xFF4E2318),
    onTertiaryContainer = Color(0xFFFBDCD5),
    background = Color(0xFF161513),
    onBackground = Color(0xFFF2EDE4),
    surface = Color(0xFF161513),
    onSurface = Color(0xFFF2EDE4),
    surfaceVariant = Color(0xFF26231F),
    onSurfaceVariant = Color(0xFFA69D90),
    surfaceContainerLowest = Color(0xFF11100E),
    surfaceContainerLow = Color(0xFF1D1B18),
    surfaceContainer = Color(0xFF24211D),
    surfaceContainerHigh = Color(0xFF2D2924),
    surfaceContainerHighest = Color(0xFF36322C),
    outline = Color(0xFF736B5F),
    outlineVariant = Color(0xFF36312A),
    error = Color(0xFFF2A49A),
    onError = Color(0xFF4A120C),
    errorContainer = Color(0xFF4E1F1A),
    onErrorContainer = Color(0xFFFBE4E0)
)

// Editorial serif for headlines paired with crisp sans-serif for product clarity.
val FlowTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Normal,
        fontSize = 34.sp,
        lineHeight = 40.sp,
        letterSpacing = (-0.4).sp
    ),
    headlineLarge = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Normal,
        fontSize = 30.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.3).sp
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Normal,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.2).sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Medium,
        fontSize = 20.sp,
        lineHeight = 26.sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.2.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.2.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.3.sp
    )
)

val FlowShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

@Composable
fun FlowVoiceTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit
) {
    val darkTheme = when (themeMode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    MaterialTheme(
        colorScheme = if (darkTheme) FlowDarkColors else FlowLightColors,
        typography = FlowTypography,
        shapes = FlowShapes,
        content = content
    )
}
