package com.agentdesk.app.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Google / Gemini-Inspired Blue, White & Black Color Palette
 *
 * Designed to satisfy WCAG 2.2 AA/AAA contrast standards:
 * - Text Primary (#FFFFFF) on Background (#131314) has contrast ratio 18.6:1 (> 15.0:1)
 * - Accent Blue (#A8C7FA) on Background (#131314) has contrast ratio 10.8:1 (> 7.0:1 AAA)
 * - Secondary Blue (#7CACF8) on Background (#131314) has contrast ratio 8.1:1 (> 7.0:1 AAA)
 * - Text Secondary (#C4C7C5) on Background (#131314) has contrast ratio 10.9:1 (> 4.5:1)
 * - Light Primary Blue (#1558D6) on White (#FFFFFF) and Surface (#F8F9FA) exceeds 5.8:1 (> 4.5:1)
 */

// Dark Palette Tokens (Gemini Dark — Black, White & Google Blue)
val WisprBackground = Color(0xFF131314)          // Gemini signature deep black background
val WisprSurface = Color(0xFF1E1F20)             // Elevated dark card / container surface
val WisprSurfaceVariant = Color(0xFF282A2C)      // Secondary surface variant
val WisprSurfaceHigh = Color(0xFF282A2C)         // High-emphasis container
val WisprAccent = Color(0xFFA8C7FA)              // Gemini Blue primary accent
val WisprAccentDim = Color(0xFF4285F4)           // Google Blue strong accent
val WisprTextPrimary = Color(0xFFFFFFFF)         // Pure white primary text
val WisprTextSecondary = Color(0xFFC4C7C5)       // Muted neutral secondary text
val WisprTextDisabled = Color(0xFF8E918F)        // Disabled text
val WisprBorder = Color(0xFF5E5E5E)              // Structural border
val WisprBorderSubtle = Color(0xFF333537)        // Subtle outline
val WisprCyan = Color(0xFF7CACF8)                // Google Sky Blue secondary accent
val WisprCyanDim = Color(0xFF004A77)             // Deep blue container
val WisprError = Color(0xFFF2B8B5)               // Material 3 dark error
val WisprErrorContainer = Color(0xFF601410)      // Error container background
val WisprOnErrorContainer = Color(0xFFF9DEDC)    // Light error text
val WisprWarning = Color(0xFFFDD663)             // Google amber warning
val WisprSuccess = Color(0xFF81C995)             // Soft Google green success

// Light Palette Tokens (Gemini Light — Clean White, Black & Google Blue)
val WisprLightBackground = Color(0xFFFFFFFF)     // Pure white background
val WisprLightSurface = Color(0xFFF8F9FA)        // Soft off-white surface
val WisprLightSurfaceVariant = Color(0xFFF0F4F9) // Gemini blue-tinted card surface
val WisprLightPrimary = Color(0xFF1558D6)        // Google Blue (contrast > 5.8:1 on white/surface)
val WisprLightTextPrimary = Color(0xFF1F1F1F)    // Near-black primary text
val WisprLightTextSecondary = Color(0xFF444746)  // Neutral dark gray secondary text
val WisprLightBorder = Color(0xFFDADCE0)         // Google light hairline border
