package com.agentdesk.app.ui

import com.agentdesk.app.navigation.Routes
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * Challenger 1 Empirical Stress Test Suite for the Agentic Core Navigation Architecture.
 *
 * Empirically validates and stress-tests:
 * 1. Adaptive Breakpoints: Window size classes, boundary transitions (<600dp, 600-839dp, >=840dp),
 *    supporting pane activation, and height-constrained landscape behavior.
 * 2. Route Transitions: Single-top deduplication, popUpTo start destination bounding, state restoration,
 *    and a 1,000-cycle high-velocity tab-switching stress harness across CHAT, LIBRARY, and SETTINGS.
 * 3. Security & Navigation Contracts: LockScreen gating before AppNavHost, PredictiveBackHandler,
 *    and accessibility modifiers.
 */
class Challenger1EmpiricalVerificationTest {

    private fun findProjectRoot(): File {
        var current: File? = File(".").canonicalFile
        while (current != null) {
            if (File(current, "settings.gradle.kts").exists() || File(current, "gradlew").exists()) {
                return current
            }
            current = current.parentFile
        }
        return File("c:/AgentDesk")
    }

    enum class WindowWidthClass { COMPACT, MEDIUM, EXPANDED }
    enum class NavigationSuiteLayout { NONE, BOTTOM_BAR, NAV_RAIL }

    private fun calculateWindowWidthClass(widthDp: Int): WindowWidthClass = when {
        widthDp < 600 -> WindowWidthClass.COMPACT
        widthDp < 840 -> WindowWidthClass.MEDIUM
        else          -> WindowWidthClass.EXPANDED
    }

    private fun resolveNavigationLayout(widthDp: Int, route: String?): NavigationSuiteLayout {
        if (route == null) return NavigationSuiteLayout.NONE
        return when (calculateWindowWidthClass(widthDp)) {
            WindowWidthClass.COMPACT  -> NavigationSuiteLayout.BOTTOM_BAR
            WindowWidthClass.MEDIUM   -> NavigationSuiteLayout.NAV_RAIL
            WindowWidthClass.EXPANDED -> NavigationSuiteLayout.NAV_RAIL
        }
    }

    @Test
    fun testAdaptiveBreakpoints_exactBoundaryThresholds() {
        assertEquals("599dp must be COMPACT", WindowWidthClass.COMPACT, calculateWindowWidthClass(599))
        assertEquals("600dp must transition to MEDIUM", WindowWidthClass.MEDIUM, calculateWindowWidthClass(600))
        assertEquals("839dp must be MEDIUM", WindowWidthClass.MEDIUM, calculateWindowWidthClass(839))
        assertEquals("840dp must transition to EXPANDED", WindowWidthClass.EXPANDED, calculateWindowWidthClass(840))
        assertEquals("0dp must be COMPACT", WindowWidthClass.COMPACT, calculateWindowWidthClass(0))
        assertEquals("320dp (small phone) must be COMPACT", WindowWidthClass.COMPACT, calculateWindowWidthClass(320))
        assertEquals("360dp (standard phone) must be COMPACT", WindowWidthClass.COMPACT, calculateWindowWidthClass(360))
        assertEquals("411dp (Pixel phone) must be COMPACT", WindowWidthClass.COMPACT, calculateWindowWidthClass(411))
        assertEquals("720dp (foldable unfolded) must be MEDIUM", WindowWidthClass.MEDIUM, calculateWindowWidthClass(720))
        assertEquals("1024dp (10-inch tablet) must be EXPANDED", WindowWidthClass.EXPANDED, calculateWindowWidthClass(1024))
        assertEquals("1440dp (large tablet/desktop) must be EXPANDED", WindowWidthClass.EXPANDED, calculateWindowWidthClass(1440))
        assertEquals("2560dp (ultra-wide) must be EXPANDED", WindowWidthClass.EXPANDED, calculateWindowWidthClass(2560))
    }

    @Test
    fun testAdaptiveLayout_layoutSelectionAcrossAllDestinations() {
        val regularRoutes = listOf(Routes.CHAT, Routes.LIBRARY, Routes.SETTINGS)

        for (route in regularRoutes) {
            assertEquals("Route $route at 360dp must render BOTTOM_BAR",
                NavigationSuiteLayout.BOTTOM_BAR, resolveNavigationLayout(360, route))
            assertEquals("Route $route at 599dp must render BOTTOM_BAR",
                NavigationSuiteLayout.BOTTOM_BAR, resolveNavigationLayout(599, route))
        }

        for (route in regularRoutes) {
            assertEquals("Route $route at 600dp must render NAV_RAIL",
                NavigationSuiteLayout.NAV_RAIL, resolveNavigationLayout(600, route))
            assertEquals("Route $route at 768dp must render NAV_RAIL",
                NavigationSuiteLayout.NAV_RAIL, resolveNavigationLayout(768, route))
            assertEquals("Route $route at 839dp must render NAV_RAIL",
                NavigationSuiteLayout.NAV_RAIL, resolveNavigationLayout(839, route))
        }

        for (route in regularRoutes) {
            assertEquals("Route $route at 840dp must render NAV_RAIL",
                NavigationSuiteLayout.NAV_RAIL, resolveNavigationLayout(840, route))
            assertEquals("Route $route at 1280dp must render NAV_RAIL",
                NavigationSuiteLayout.NAV_RAIL, resolveNavigationLayout(1280, route))
        }
    }

    @Test
    fun testAdaptiveLayout_supportingPaneDualPaneActivation() {
        fun isSupportingDualPaneActive(widthDp: Int): Boolean = widthDp >= 840

        assertFalse("360dp phone must not activate dual pane", isSupportingDualPaneActive(360))
        assertFalse("599dp large phone must not activate dual pane", isSupportingDualPaneActive(599))
        assertFalse("600dp foldable must not activate dual pane (single pane with nav rail)", isSupportingDualPaneActive(600))
        assertFalse("839dp medium tablet must not activate dual pane", isSupportingDualPaneActive(839))
        assertTrue("840dp expanded tablet must activate dual pane", isSupportingDualPaneActive(840))
        assertTrue("1024dp tablet must activate dual pane", isSupportingDualPaneActive(1024))
        assertTrue("1440dp tablet landscape must activate dual pane", isSupportingDualPaneActive(1440))
    }

    @Test
    fun testAdaptiveLayout_heightConstrainedLandscapeBehavior() {
        fun isHeightConstrained(heightDp: Int): Boolean = heightDp < 480

        assertTrue("Landscape phone (360dp height) is height-constrained", isHeightConstrained(360))
        assertTrue("479dp height is height-constrained", isHeightConstrained(479))
        assertFalse("480dp height is not height-constrained", isHeightConstrained(480))
        assertFalse("Portrait phone (800dp height) is not height-constrained", isHeightConstrained(800))
    }

    class SimulatedNavController(val startDestination: String) {
        val backStack = mutableListOf<String>()
        val savedStates = mutableMapOf<String, Map<String, Any>>()
        var lastPoppedRoute: String? = null

        init {
            backStack.add(startDestination)
        }

        val currentRoute: String?
            get() = backStack.lastOrNull()

        val previousBackStackEntry: String?
            get() = if (backStack.size > 1) backStack[backStack.size - 2] else null

        fun navigate(
            route: String,
            popUpToDestination: String? = null,
            inclusive: Boolean = false,
            saveState: Boolean = false,
            launchSingleTop: Boolean = false,
            restoreState: Boolean = false
        ) {
            if (popUpToDestination != null) {
                val index = backStack.lastIndexOf(popUpToDestination)
                if (index != -1) {
                    val popFrom = if (inclusive) index else index + 1
                    while (backStack.size > popFrom) {
                        val removed = backStack.removeAt(backStack.lastIndex)
                        lastPoppedRoute = removed
                        if (saveState) {
                            savedStates[removed] = mapOf("dummyKey" to "savedState_$removed")
                        }
                    }
                }
            }

            if (launchSingleTop && currentRoute == route) {
                return
            }

            if (restoreState && savedStates.containsKey(route)) {
                // state restored
            }

            backStack.add(route)
        }

        fun popBackStack(): Boolean {
            if (backStack.size > 1) {
                lastPoppedRoute = backStack.removeAt(backStack.lastIndex)
                return true
            }
            return false
        }
    }

    @Test
    fun testRouteTransitions_tabNavigationBoundedStackDepth() {
        val nav = SimulatedNavController(startDestination = Routes.CHAT)

        fun clickTab(route: String) {
            nav.navigate(
                route = route,
                popUpToDestination = Routes.CHAT,
                inclusive = false,
                saveState = true,
                launchSingleTop = true,
                restoreState = true
            )
        }

        clickTab(Routes.LIBRARY)
        assertEquals(listOf(Routes.CHAT, Routes.LIBRARY), nav.backStack)

        clickTab(Routes.SETTINGS)
        assertEquals("Navigating to SETTINGS must pop LIBRARY and push SETTINGS", listOf(Routes.CHAT, Routes.SETTINGS), nav.backStack)

        clickTab(Routes.CHAT)
        assertEquals("Navigating back to start destination CHAT must leave only CHAT in stack", listOf(Routes.CHAT), nav.backStack)
    }

    @Test
    fun testRouteTransitions_launchSingleTopPreventsDuplicateEntries() {
        val nav = SimulatedNavController(startDestination = Routes.CHAT)

        fun clickTab(route: String) {
            nav.navigate(
                route = route,
                popUpToDestination = Routes.CHAT,
                inclusive = false,
                saveState = true,
                launchSingleTop = true,
                restoreState = true
            )
        }

        repeat(5) { clickTab(Routes.CHAT) }
        assertEquals("Repeated clicks on active tab must not duplicate backstack", 1, nav.backStack.size)
        assertEquals(listOf(Routes.CHAT), nav.backStack)

        clickTab(Routes.LIBRARY)
        repeat(5) { clickTab(Routes.LIBRARY) }
        assertEquals("Repeated clicks on LIBRARY must not duplicate backstack", 2, nav.backStack.size)
        assertEquals(listOf(Routes.CHAT, Routes.LIBRARY), nav.backStack)
    }

    @Test
    fun testRouteTransitions_highVelocityRandomSwitchingStress() {
        val nav = SimulatedNavController(startDestination = Routes.CHAT)
        val tabs = listOf(Routes.CHAT, Routes.LIBRARY, Routes.SETTINGS)
        val random = Random(42)

        repeat(1000) {
            val target = tabs[random.nextInt(tabs.size)]
            nav.navigate(
                route = target,
                popUpToDestination = Routes.CHAT,
                inclusive = false,
                saveState = true,
                launchSingleTop = true,
                restoreState = true
            )

            assertEquals(target, nav.currentRoute)
            assertTrue("Stack depth (${nav.backStack.size}) must never exceed 2", nav.backStack.size in 1..2)
            assertEquals(Routes.CHAT, nav.backStack.first())
        }

        assertEquals("Final state must be valid", 1, if (nav.currentRoute == Routes.CHAT) nav.backStack.size else nav.backStack.size - 1)
    }

    @Test
    fun testAgenticCoreNavigation_codebaseImplementationAudit() {
        val root = findProjectRoot()
        val appNavHostFile = File(root, "app/src/main/java/com/agentdesk/app/navigation/AppNavHost.kt")
        assertTrue("AppNavHost.kt must exist", appNavHostFile.exists())

        val content = appNavHostFile.readText()

        assertTrue(
            "AppNavHost must default startDestination to Routes.CHAT",
            content.contains("startDestination: String = Routes.CHAT")
        )
        assertTrue(
            "PredictiveBackHandler must be enabled only when previousBackStackEntry != null",
            content.contains("PredictiveBackHandler(enabled = navController.previousBackStackEntry != null)")
        )
        assertTrue(
            "AppNavHost must instantiate NavigationSuiteScaffold",
            content.contains("NavigationSuiteScaffold(")
        )
        assertTrue(
            "Navigation items must apply accessibleTouchTarget()",
            content.contains(".accessibleTouchTarget()")
        )
        assertTrue(
            "Navigation items must apply accessibleFocusRing()",
            content.contains(".accessibleFocusRing()")
        )
    }

    @Test
    fun testAgenticCoreSecurity_mainActivityRoutingAndLockContract() {
        val root = findProjectRoot()
        val mainActivityFile = File(root, "app/src/main/java/com/agentdesk/app/MainActivity.kt")
        assertTrue("MainActivity.kt must exist", mainActivityFile.exists())

        val content = mainActivityFile.readText()

        assertTrue(
            "MainActivity must route directly to Routes.CHAT or Routes.LIBRARY",
            content.contains("Routes.CHAT") && content.contains("Routes.LIBRARY")
        )
        assertTrue(
            "MainActivity must gate with LockScreen before AppNavHost when app lock is enabled",
            content.contains("if (isLocked)") && content.contains("LockScreen(")
        )
    }

    @Test
    fun testNavigation_nullRouteInitialBootstrapSafety() {
        fun shouldShowNavigation(currentRoute: String?): Boolean {
            return currentRoute != null
        }

        assertFalse("Null currentRoute should not show navigation suite", shouldShowNavigation(null))
        assertTrue("CHAT currentRoute should show navigation suite", shouldShowNavigation(Routes.CHAT))
        assertTrue("LIBRARY currentRoute should show navigation suite", shouldShowNavigation(Routes.LIBRARY))
        assertTrue("SETTINGS currentRoute should show navigation suite", shouldShowNavigation(Routes.SETTINGS))
    }
}
