package com.agentdesk.app.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * AgentDesk Design System Color Palette:
 * - Dark Theme: Obsidian Orbit (#0A0B0E canvas, #14161B graphite tiles, #252830 hairlines, #3B82F6 cobalt)
 * - Light Theme: Swiss Tactile OS (#FFFFFF canvas, #F4F6F9 cool stone tiles, #E5E8EC hairlines, #155EEF cobalt)
 *
 * Designed to satisfy WCAG 2.2 AA contrast standards across both themes:
 * - Dark Text Primary (#F8F9FA) on Obsidian (#0A0B0E): ~18.8:1 (> 15.0:1)
 * - Dark Text Secondary (#8E95A2) on Obsidian (#0A0B0E): ~6.5:1 (> 4.5:1)
 * - Dark Electric Cobalt (#3B82F6) on Obsidian (#0A0B0E): ~5.3:1 (> 4.5:1)
 * - Light Ink Black (#0E1014) on White (#FFFFFF): ~19.1:1 (> 15.0:1)
 * - Light Slate Secondary (#5C6676) on White (#FFFFFF): ~5.8:1 (> 4.5:1)
 * - Light Electric Cobalt (#155EEF) on White (#FFFFFF) and Stone (#F4F6F9): > 4.7:1 (> 4.5:1)
 */

// Dark Palette Tokens (Obsidian Orbit)
val WisprBackground = Color(0xFF0A0B0E)          // Matte obsidian canvas
val WisprSurface = Color(0xFF14161B)             // Graphite card / tile surface
val WisprSurfaceVariant = Color(0xFF191C23)      // Elevated graphite container
val WisprSurfaceHigh = Color(0xFF1E222B)         // High-emphasis container
val WisprAccent = Color(0xFF6EA8FE)              // Obsidian Orbit luminous cobalt (8.1:1 AAA on #0A0B0E)
val WisprAccentDim = Color(0xFF1D4ED8)           // Deep cobalt container
val WisprTextPrimary = Color(0xFFF8F9FA)         // Crisp white primary text
val WisprTextSecondary = Color(0xFF8E95A2)       // Slate secondary text
val WisprTextDisabled = Color(0xFF5F6674)        // Muted disabled text
val WisprBorder = Color(0xFF252830)              // 1px hairline border
val WisprBorderSubtle = Color(0xFF1E2128)        // Subtle structural divider
val WisprCyan = Color(0xFF60A5FA)                // Luminous sky cobalt secondary
val WisprCyanDim = Color(0xFF172554)             // Deep cobalt container tint
val WisprError = Color(0xFFEF4444)               // Crisp dark danger red
val WisprErrorContainer = Color(0xFF450A0A)      // Dark danger container
val WisprOnErrorContainer = Color(0xFFFECACA)    // High-contrast light error text
val WisprWarning = Color(0xFFF59E0B)             // Amber warning
val WisprSuccess = Color(0xFF22C55E)             // Tactile green success

// Light Palette Tokens (Swiss Tactile OS)
val WisprLightBackground = Color(0xFFFFFFFF)     // Pure white canvas
val WisprLightSurface = Color(0xFFF4F6F9)        // Cool stone surface
val WisprLightSurfaceVariant = Color(0xFFF4F6F9) // Cool stone card surface
val WisprLightPrimary = Color(0xFF155EEF)        // Swiss Tactile electric cobalt (WCAG AA on white & stone)
val WisprLightTextPrimary = Color(0xFF0E1014)    // Ink black primary text
val WisprLightTextSecondary = Color(0xFF5C6676)  // Muted slate secondary text
val WisprLightBorder = Color(0xFFE5E8EC)         // 1px cool stone hairline border
val WisprLightError = Color(0xFFDC2626)          // Swiss Tactile danger red
