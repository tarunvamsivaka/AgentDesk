package com.agentdesk.app.navigation

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffoldDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.agentdesk.app.ui.hub.ToolsHubScreen
import com.agentdesk.app.ui.theme.accessibleFocusRing
import com.agentdesk.app.ui.theme.accessibleTouchTarget
import com.agentdesk.feature.chat.ChatScreen
import com.agentdesk.feature.library.LibraryScreen
import com.agentdesk.feature.settings.SettingsScreen
import kotlinx.coroutines.flow.Flow
import kotlin.coroutines.cancellation.CancellationException

/** Route constants for the agentic NavHost. */
object Routes {
    const val CHAT = "chat"
    const val HUB = "hub"
    const val LIBRARY = "library"
    const val SETTINGS = "settings"
}

/** Bottom nav destinations for the agentic core (Chat, Offline Tools Hub, RAG Library, Security/Settings). */
data class BottomNavItem(
    val route: String,
    val label: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector
)

val bottomNavItems = listOf(
    BottomNavItem(Routes.CHAT, "Chat", Icons.AutoMirrored.Filled.Chat),
    BottomNavItem(Routes.HUB, "Tools", Icons.Default.Build),
    BottomNavItem(Routes.LIBRARY, "Library", Icons.AutoMirrored.Filled.MenuBook),
    BottomNavItem(Routes.SETTINGS, "Settings", Icons.Default.Settings)
)

@Composable
fun AppNavHost(
    startDestination: String = Routes.CHAT,
    initialPrompt: String? = null,
    onInitialPromptConsumed: () -> Unit = {}
) {
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()

    // Switch to Chat tab whenever an incoming prompt arrives from Voice Overlay or ProcessText
    LaunchedEffect(initialPrompt) {
        if (!initialPrompt.isNullOrBlank() && navBackStackEntry?.destination?.route != Routes.CHAT) {
            navController.navigate(Routes.CHAT) {
                popUpTo(navController.graph.findStartDestination().id) {
                    saveState = true
                }
                launchSingleTop = true
                restoreState = true
            }
        }
    }

    // Predictive Back Navigation: Intercept back gesture when navigating backstack
    PredictiveBackHandler(enabled = navController.previousBackStackEntry != null) { progress: Flow<BackEventCompat> ->
        try {
            progress.collect { _ ->
                // Predictive back progress tracking without activity teardown
            }
            navController.popBackStack()
        } catch (_: CancellationException) {
            // Cancelled by user swipe gesture
        }
    }

    val adaptiveInfo = currentWindowAdaptiveInfo()
    val layoutType = NavigationSuiteScaffoldDefaults.calculateFromAdaptiveInfo(adaptiveInfo)

    NavigationSuiteScaffold(
        layoutType = layoutType,
        navigationSuiteItems = {
            bottomNavItems.forEach { item ->
                val selected = navBackStackEntry?.destination?.hierarchy
                    ?.any { it.route == item.route } == true
                item(
                    selected = selected,
                    onClick = {
                        navController.navigate(item.route) {
                            popUpTo(navController.graph.findStartDestination().id) {
                                saveState = true
                            }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                    icon = {
                        Icon(
                            imageVector = item.icon,
                            contentDescription = item.label
                        )
                    },
                    label = {
                        Text(
                            text = item.label,
                            style = MaterialTheme.typography.labelSmall
                        )
                    },
                    modifier = Modifier
                        .accessibleTouchTarget()
                        .accessibleFocusRing()
                )
            }
        },
        modifier = Modifier.fillMaxSize()
    ) {
        NavHost(
            navController = navController,
            startDestination = startDestination,
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
        ) {
            composable(Routes.CHAT) {
                ChatScreen(
                    initialPrompt = initialPrompt,
                    onInitialPromptConsumed = onInitialPromptConsumed
                )
            }
            composable(Routes.HUB) { ToolsHubScreen() }
            composable(Routes.LIBRARY) { LibraryScreen() }
            composable(Routes.SETTINGS) { SettingsScreen() }
        }
    }
}
