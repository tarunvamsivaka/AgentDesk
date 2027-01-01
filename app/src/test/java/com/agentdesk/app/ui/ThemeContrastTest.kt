package com.agentdesk.app.ui

import androidx.compose.ui.graphics.Color
import com.agentdesk.app.ui.theme.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/**
 * Validates the Obsidian Orbit (Dark) and Swiss Tactile OS (Light) color tokens
 * and verifies mathematical WCAG 2.2 AA contrast ratios for accessibility.
 */
class ThemeContrastTest {

    private fun linearize(channel: Float): Double {
        return if (channel <= 0.04045f) {
            channel / 12.92
        } else {
            ((channel + 0.055) / 1.055).pow(2.4)
        }
    }

    private fun relativeLuminance(color: Color): Double {
        val r = linearize(color.red)
        val g = linearize(color.green)
        val b = linearize(color.blue)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    private fun contrastRatio(fg: Color, bg: Color): Double {
        val l1 = relativeLuminance(fg)
        val l2 = relativeLuminance(bg)
        val lighter = maxOf(l1, l2)
        val darker = minOf(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    @Test
    fun testObsidianOrbitAndSwissTactilePaletteTokens() {
        // Obsidian Orbit (Dark)
        assertEquals(Color(0xFF0A0B0E), WisprBackground)
        assertEquals(Color(0xFF14161B), WisprSurface)
        assertEquals(Color(0xFF6EA8FE), WisprAccent)
        assertEquals(Color(0xFFF8F9FA), WisprTextPrimary)
        assertEquals(Color(0xFF252830), WisprBorder)

        // Swiss Tactile OS (Light)
        assertEquals(Color(0xFFFFFFFF), WisprLightBackground)
        assertEquals(Color(0xFFF4F6F9), WisprLightSurface)
        assertEquals(Color(0xFF155EEF), WisprLightPrimary)
        assertEquals(Color(0xFF0E1014), WisprLightTextPrimary)
        assertEquals(Color(0xFFE5E8EC), WisprLightBorder)
    }

    @Test
    fun testWcagContrastTextPrimaryOnBackground() {
        val darkRatio = contrastRatio(WisprTextPrimary, WisprBackground)
        assertTrue("Expected dark primary contrast >= 15.0, but was $darkRatio", darkRatio >= 15.0)

        val lightRatio = contrastRatio(WisprLightTextPrimary, WisprLightBackground)
        assertTrue("Expected light primary contrast >= 15.0, but was $lightRatio", lightRatio >= 15.0)
    }

    @Test
    fun testWcagContrastTextSecondaryOnBackground() {
        val darkRatio = contrastRatio(WisprTextSecondary, WisprBackground)
        assertTrue("Expected dark secondary contrast >= 4.5, but was $darkRatio", darkRatio >= 4.5)

        val lightRatio = contrastRatio(WisprLightTextSecondary, WisprLightBackground)
        assertTrue("Expected light secondary contrast >= 4.5, but was $lightRatio", lightRatio >= 4.5)
    }

    @Test
    fun testWcagContrastAccentOnBackground() {
        val darkRatio = contrastRatio(WisprAccent, WisprBackground)
        assertTrue("Expected dark cobalt AAA contrast >= 7.0, but was $darkRatio", darkRatio >= 7.0)

        val lightRatio = contrastRatio(WisprLightPrimary, WisprLightBackground)
        assertTrue("Expected light cobalt contrast >= 4.5, but was $lightRatio", lightRatio >= 4.5)

        val lightOnStoneRatio = contrastRatio(WisprLightPrimary, WisprLightSurface)
        assertTrue("Expected light cobalt on stone >= 4.5, but was $lightOnStoneRatio", lightOnStoneRatio >= 4.5)
    }

    @Test
    fun testDarkAndLightColorSchemeMapping() {
        val darkScheme = WisprDarkColorScheme
        assertEquals(WisprBackground, darkScheme.background)
        assertEquals(WisprBackground, darkScheme.surface)
        assertEquals(WisprSurface, darkScheme.surfaceContainer)
        assertEquals(WisprAccent, darkScheme.primary)
        assertEquals(WisprTextPrimary, darkScheme.onBackground)
        assertEquals(WisprTextPrimary, darkScheme.onSurface)
        assertEquals(WisprBorder, darkScheme.outline)

        val lightScheme = WisprLightColorScheme
        assertEquals(WisprLightBackground, lightScheme.background)
        assertEquals(WisprLightBackground, lightScheme.surface)
        assertEquals(WisprLightSurface, lightScheme.surfaceContainer)
        assertEquals(WisprLightPrimary, lightScheme.primary)
        assertEquals(WisprLightTextPrimary, lightScheme.onBackground)
        assertEquals(WisprLightBorder, lightScheme.outline)
    }
}
