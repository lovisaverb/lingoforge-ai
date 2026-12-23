package com.englishcoach.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.englishcoach.app.core.model.FontScaleTier
import com.englishcoach.app.core.model.ThemeMode

val EvalGreen = Color(0xFF1B8A5A)
val EvalGreenOnDark = Color(0xFF6FDDA4)
val EvalGreenBg = Color(0xFFE4F6EC)

@Composable
fun adaptiveEvalGreen(): Color =
    if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) EvalGreenOnDark else EvalGreen
val EvalAmber = Color(0xFFB86B00)
val EvalAmberBg = Color(0xFFFFF3DC)
val EvalRed = Color(0xFFC62828)
val EvalRedBg = Color(0xFFFFE7E7)
val EvalPurple = Color(0xFF6B3FA0)
val EvalPurpleBg = Color(0xFFF3EBFF)
val ExplainBlue = Color(0xFF1D4ED8)
val EvalRedOnBlack = Color(0xFFFF6B6B)
val EvalNeutralOnBlack = Color(0xFFD0D5DD)
val OnBlackBodyText = Color(0xFFE6E0E9)

private val LightColors = lightColorScheme(
    primary = Color(0xFF0D6A62),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFB3EFE6),
    onPrimaryContainer = Color(0xFF00201C),
    secondary = Color(0xFF3E5F8A),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD6E3FF),
    onSecondaryContainer = Color(0xFF001B3B),
    tertiary = Color(0xFF8C5319),
    surface = Color(0xFFF7FAF8),
    surfaceVariant = Color(0xFFE7EFEC),
    background = Color(0xFFF4F8F6)
)

internal val DarkColors = darkColorScheme(
    primary = Color(0xFF5CD9CA),
    onPrimary = Color(0xFF003732),
    primaryContainer = Color(0xFF005049),
    onPrimaryContainer = Color(0xFFB3EFE6),
    secondary = Color(0xFFA7C8FF),
    onSecondary = Color(0xFF093059),
    secondaryContainer = Color(0xFF244670),
    onSecondaryContainer = Color(0xFFD6E3FF),
    tertiary = Color(0xFFF3B97E),
    surface = Color(0xFF101514),
    surfaceVariant = Color(0xFF1E2825),
    background = Color(0xFF0C1110)
)

@Composable
fun EnglishCoachTheme(
    themeMode: ThemeMode,
    fontScaleTier: FontScaleTier,
    content: @Composable () -> Unit
) {
    val dark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }
    val baseDensity = LocalDensity.current
    val scaledDensity = Density(
        density = baseDensity.density,
        fontScale = baseDensity.fontScale * fontScaleTier.multiplier
    )
    CompositionLocalProvider(LocalDensity provides scaledDensity) {
        MaterialTheme(
            colorScheme = if (dark) DarkColors else LightColors,
            content = content
        )
    }
}
