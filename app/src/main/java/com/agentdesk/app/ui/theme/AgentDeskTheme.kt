package com.agentdesk.app.ui.theme

import android.app.Activity
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

/**
 * Obsidian Orbit Dark Color Scheme
 */
val WisprDarkColorScheme = darkColorScheme(
    primary = WisprAccent,
    onPrimary = WisprBackground,
    primaryContainer = WisprCyanDim,
    onPrimaryContainer = WisprCyan,
    secondary = WisprCyan,
    onSecondary = WisprBackground,
    secondaryContainer = WisprCyanDim,
    onSecondaryContainer = WisprAccent,
    background = WisprBackground,
    onBackground = WisprTextPrimary,
    surface = WisprBackground,
    onSurface = WisprTextPrimary,
    surfaceVariant = WisprSurface,
    onSurfaceVariant = WisprTextSecondary,
    surfaceContainerLowest = WisprBackground,
    surfaceContainerLow = WisprSurface,
    surfaceContainer = WisprSurface,
    surfaceContainerHigh = WisprSurfaceVariant,
    surfaceContainerHighest = WisprSurface,
    outline = WisprBorder,
    outlineVariant = WisprBorder,
    error = WisprError,
    onError = Color.White,
    errorContainer = WisprErrorContainer,
    onErrorContainer = WisprOnErrorContainer
)

/**
 * Swiss Tactile OS Light Color Scheme
 */
val WisprLightColorScheme = lightColorScheme(
    primary = WisprLightPrimary,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE8F0FF),
    onPrimaryContainer = WisprLightPrimary,
    secondary = WisprLightPrimary,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE8F0FF),
    onSecondaryContainer = WisprLightPrimary,
    background = WisprLightBackground,
    onBackground = WisprLightTextPrimary,
    surface = WisprLightBackground,
    onSurface = WisprLightTextPrimary,
    surfaceVariant = WisprLightSurfaceVariant,
    onSurfaceVariant = WisprLightTextSecondary,
    surfaceContainerLowest = WisprLightBackground,
    surfaceContainerLow = WisprLightSurface,
    surfaceContainer = WisprLightSurface,
    surfaceContainerHigh = Color(0xFFECEFF4),
    surfaceContainerHighest = WisprLightSurface,
    outline = WisprLightBorder,
    outlineVariant = WisprLightBorder,
    error = WisprLightError,
    onError = Color.White,
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF991B1B)
)

/**
 * Swiss Tactile geometric sans-serif typography with crisp negative headline tracking.
 */
val WisprTypography = Typography(
    headlineLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.6).sp
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.5).sp
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 21.sp,
        lineHeight = 27.sp,
        letterSpacing = (-0.4).sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
        letterSpacing = (-0.25).sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        letterSpacing = (-0.15).sp
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.1).sp
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
        letterSpacing = 0.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.sp
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp,
        letterSpacing = 0.1.sp
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.1.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.2.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.2.sp
    )
)

/**
 * AgentDesk theme composable applying Swiss Tactile OS (Light) and Obsidian Orbit (Dark)
 * styling with edge-to-edge system bar appearance.
 */
@Composable
fun AgentDeskTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) WisprDarkColorScheme else WisprLightColorScheme

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val insetsController = WindowCompat.getInsetsController(window, view)
            insetsController.isAppearanceLightStatusBars = !darkTheme
            insetsController.isAppearanceLightNavigationBars = !darkTheme
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = WisprTypography,
        content = content
    )
}

/**
 * WCAG 2.2 AA compliant visible focus ring for keyboard / DPAD navigation.
 */
fun Modifier.accessibleFocusRing(
    ringColor: Color = WisprAccent,
    shape: Shape = RoundedCornerShape(12.dp)
): Modifier = composed {
    var isFocused by remember { mutableStateOf(false) }
    this
        .onFocusChanged { isFocused = it.isFocused }
        .then(if (isFocused) Modifier.border(2.dp, ringColor, shape) else Modifier)
}

/**
 * Guarantees minimum 44x44dp interactive touch target size per WCAG 2.2 AA standards.
 */
fun Modifier.accessibleTouchTarget(): Modifier =
    this.defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
