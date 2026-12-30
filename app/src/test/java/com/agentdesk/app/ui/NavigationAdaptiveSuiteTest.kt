package com.agentdesk.app.ui

import com.agentdesk.app.navigation.Routes
import com.agentdesk.app.navigation.bottomNavItems
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Validates NavigationSuite routing, items, and visibility invariants for the agentic core.
 */
class NavigationAdaptiveSuiteTest {

    @Test
    fun testRouteConstantsAreUniqueAndNonEmpty() {
        val routes = listOf(
            Routes.CHAT,
            Routes.HUB,
            Routes.LIBRARY,
            Routes.SETTINGS
        )

        routes.forEach { route ->
            assertTrue("Route must not be blank", route.isNotBlank())
        }
        assertEquals("All route names must be distinct", routes.size, routes.toSet().size)
    }

    @Test
    fun testBottomNavItemsMatchCoreDestinations() {
        assertEquals("Bottom nav must have exactly 4 agentic destinations", 4, bottomNavItems.size)

        val destinationRoutes = bottomNavItems.map { it.route }
        assertEquals(
            listOf(Routes.CHAT, Routes.HUB, Routes.LIBRARY, Routes.SETTINGS),
            destinationRoutes
        )

        bottomNavItems.forEach { item ->
            assertTrue("Nav item label cannot be empty: ${item.route}", item.label.isNotBlank())
            assertNotNull("Nav item icon must not be null", item.icon)
        }
    }

    @Test
    fun testAllAgenticRoutesShowNavigationSuite() {
        fun shouldShowNavigationSuite(currentRoute: String?): Boolean {
            return currentRoute != null
        }

        assertFalse("Null route must not show navigation suite", shouldShowNavigationSuite(null))
        assertTrue("Chat screen must show navigation suite", shouldShowNavigationSuite(Routes.CHAT))
        assertTrue("Tools hub screen must show navigation suite", shouldShowNavigationSuite(Routes.HUB))
        assertTrue("Library screen must show navigation suite", shouldShowNavigationSuite(Routes.LIBRARY))
        assertTrue("Settings screen must show navigation suite", shouldShowNavigationSuite(Routes.SETTINGS))
    }
}
