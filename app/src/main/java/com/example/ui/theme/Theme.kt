package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Immutable
data class CosmicPalette(
    val isDark: Boolean,
    val cyan: Color,
    val gold: Color,
    val violet: Color,
    val green: Color,
    val rose: Color,
    val orange: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val glassSurface: Color,
    val glassElevated: Color,
    val glassBottomFallback: Color,
    val glassBorder: Color,
    val glassHighlight: Color,
    val codeSurface: Color,
    val dialogSurface: Color,
    val backdropTop: Color,
    val backdropMid: Color,
    val backdropBottom: Color,
    val navBarTop: Color,
    val navBarBottom: Color,
    val navRailContainer: Color,
    val starAlphaScale: Float,
    val onAccentDarkInk: Color
)

val LocalCosmicPalette = staticCompositionLocalOf {
    darkCosmicPalette(
        colorScheme = CosmicDarkColorScheme,
        primary = NebulaCyan,
        secondary = StarlightGold,
        tertiary = AstralViolet
    )
}

object CosmicTheme {
    val colors: CosmicPalette
        @Composable get() = LocalCosmicPalette.current
}

private fun darkCosmicPalette(
    colorScheme: ColorScheme,
    primary: Color,
    secondary: Color,
    tertiary: Color
) = CosmicPalette(
    isDark = true,
    cyan = primary,
    gold = secondary,
    violet = tertiary,
    green = AuroraGreen,
    rose = SupernovaRose,
    orange = Color(0xFFF59E0B),
    textPrimary = colorScheme.onBackground,
    textSecondary = colorScheme.onSurfaceVariant,
    textMuted = CosmicMist,
    glassSurface = CosmicGlassSurface,
    glassElevated = CosmicGlassElevated,
    glassBottomFallback = Color(0xE0101627),
    glassBorder = CosmicGlassBorder,
    glassHighlight = CosmicGlassHighlight,
    codeSurface = Color(0x990A0E19),
    dialogSurface = Color(0xF0151D31),
    backdropTop = CosmicVoid,
    backdropMid = CosmicDeepIndigo,
    backdropBottom = CosmicNebulaSlate,
    navBarTop = Color(0xCC12192A),
    navBarBottom = Color(0xE60B101D),
    navRailContainer = Color(0xBF12192A),
    starAlphaScale = 1f,
    onAccentDarkInk = Color(0xFF04121C)
)

private fun lightCosmicPalette(
    colorScheme: ColorScheme,
    primary: Color,
    secondary: Color,
    tertiary: Color
) = CosmicPalette(
    isDark = false,
    cyan = primary,
    gold = secondary,
    violet = tertiary,
    green = DayGreen,
    rose = DayRose,
    orange = Color(0xFFC2410C),
    textPrimary = colorScheme.onBackground,
    textSecondary = colorScheme.onSurfaceVariant,
    textMuted = DayInkMuted,
    glassSurface = DayGlassSurface,
    glassElevated = DayGlassElevated,
    glassBottomFallback = Color(0xEDF2F6FC),
    glassBorder = DayGlassBorder,
    glassHighlight = DayGlassHighlight,
    codeSurface = Color(0xB8E7EEF8),
    dialogSurface = Color(0xF5F6F9FE),
    backdropTop = DaySkyTop,
    backdropMid = DaySkyMid,
    backdropBottom = DaySkyBottom,
    navBarTop = Color(0xCCF3F7FC),
    navBarBottom = Color(0xE6E9F0FA),
    navRailContainer = Color(0xBFF3F7FC),
    starAlphaScale = 0.5f,
    onAccentDarkInk = Color.White
)

private val CosmicDarkColorScheme = darkColorScheme(
    primary = NebulaCyan,
    onPrimary = NebulaOnCyan,
    primaryContainer = NebulaCyanContainer,
    onPrimaryContainer = NebulaOnCyanContainer,
    secondary = StarlightGold,
    onSecondary = StarlightOnGold,
    secondaryContainer = StarlightGoldContainer,
    onSecondaryContainer = StarlightOnGoldContainer,
    tertiary = AstralViolet,
    onTertiary = Color.White,
    tertiaryContainer = AstralVioletContainer,
    onTertiaryContainer = Color(0xFFEBD4FF),
    background = CosmicVoid,
    onBackground = StarlightWhite,
    surface = CosmicGlassSurface,
    onSurface = StarlightWhite,
    surfaceVariant = CosmicNebulaSlate,
    onSurfaceVariant = NebulaSilver,
    surfaceContainerLowest = Color(0xFF080B13),
    surfaceContainerLow = CosmicGlassSurface,
    surfaceContainer = Color(0xFF161E2F),
    surfaceContainerHigh = CosmicGlassElevated,
    surfaceContainerHighest = Color(0xFF212B42),
    outline = Color(0xFF3A496B),
    outlineVariant = CosmicGlassBorder,
    error = SupernovaRose,
    onError = Color(0xFF2B040E),
    errorContainer = SupernovaRoseContainer,
    onErrorContainer = Color(0xFFFFD8DF)
)

private val CosmicLightColorScheme = lightColorScheme(
    primary = DayCyan,
    onPrimary = DayOnCyan,
    primaryContainer = DayCyanContainer,
    onPrimaryContainer = DayOnCyanContainer,
    secondary = DayGold,
    onSecondary = DayOnGold,
    secondaryContainer = DayGoldContainer,
    onSecondaryContainer = DayOnGoldContainer,
    tertiary = DayViolet,
    onTertiary = Color.White,
    tertiaryContainer = DayVioletContainer,
    onTertiaryContainer = Color(0xFF2B0052),
    background = DaySkyTop,
    onBackground = DayInkPrimary,
    surface = Color(0xFFFFFFFF),
    onSurface = DayInkPrimary,
    surfaceVariant = Color(0xFFE7ECF6),
    onSurfaceVariant = DayInkSecondary,
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF1F5FA),
    surfaceContainer = Color(0xFFEBF0F7),
    surfaceContainerHigh = Color(0xFFE4EBF4),
    surfaceContainerHighest = Color(0xFFDCE4F0),
    outline = Color(0xFF94A3B8),
    outlineVariant = DayGlassBorder,
    error = DayRose,
    onError = Color.White,
    errorContainer = Color(0xFFFFD9E0),
    onErrorContainer = Color(0xFF4A0015)
)

val CosmicShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun MyApplicationTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val useDynamic = dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val colorScheme: ColorScheme = when {
        useDynamic -> if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        darkTheme -> CosmicDarkColorScheme
        else -> CosmicLightColorScheme
    }

    val cosmicPalette = if (darkTheme) {
        darkCosmicPalette(
            colorScheme = colorScheme,
            primary = if (useDynamic) colorScheme.primary else NebulaCyan,
            secondary = if (useDynamic) colorScheme.tertiary else StarlightGold,
            tertiary = if (useDynamic) colorScheme.secondary else AstralViolet
        )
    } else {
        lightCosmicPalette(
            colorScheme = colorScheme,
            primary = if (useDynamic) colorScheme.primary else DayCyan,
            secondary = DayGold,
            tertiary = if (useDynamic) colorScheme.tertiary else DayViolet
        )
    }

    CompositionLocalProvider(LocalCosmicPalette provides cosmicPalette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = CosmicShapes,
            content = content
        )
    }
}

