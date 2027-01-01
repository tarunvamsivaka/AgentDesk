package com.agentdesk.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression guards for the 6 QA fixes:
 * 1. Cross-process :notif_listener reply bridge provider (covered in ManifestSanitizationTest + NotificationReplyRegistryTest)
 * 2. Action Mode UI toggle wired in ChatScreen
 * 3. EXTRA_INITIAL_PROMPT consumed in MainActivity (onCreate + onNewIntent)
 * 4. AgentDeskTheme follows isSystemInDarkTheme() instead of hardcoded darkTheme = true
 * 5. ConfirmationDialog wires onEntityUpdated -> viewModel.onUpdatePendingEntities
 * 6. app/build.gradle.kts keeps CycloneDX version synced with versionName (no stale 3.0.0-rc2)
 */
class QaFixesRegressionTest {

    private fun repoFile(relativePath: String): File {
        var current: File? = File(".").canonicalFile
        while (current != null) {
            val candidate = File(current, relativePath)
            if (candidate.exists()) return candidate
            current = current.parentFile
        }
        return File(relativePath)
    }

    @Test
    fun `app build gradle syncs project version without stale rc2 string`() {
        val gradle = repoFile("app/build.gradle.kts").readText()
        assertFalse("Stale 3.0.0-rc2 version must not remain in app/build.gradle.kts", gradle.contains("3.0.0-rc2"))
        assertTrue("Project version must bind to resolvedVersionName", gradle.contains("version = resolvedVersionName"))
    }

    @Test
    fun `AgentDeskTheme defaults to system light and dark mode`() {
        val theme = repoFile("app/src/main/java/com/agentdesk/app/ui/theme/AgentDeskTheme.kt").readText()
        assertTrue(
            "AgentDeskTheme must default darkTheme to isSystemInDarkTheme()",
            theme.contains("darkTheme: Boolean = isSystemInDarkTheme()")
        )
    }

    @Test
    fun `MainActivity handles EXTRA_INITIAL_PROMPT in onCreate and onNewIntent`() {
        val mainActivity = repoFile("app/src/main/java/com/agentdesk/app/MainActivity.kt").readText()
        assertTrue("MainActivity must define EXTRA_INITIAL_PROMPT", mainActivity.contains("EXTRA_INITIAL_PROMPT"))
        assertTrue("MainActivity must override onNewIntent", mainActivity.contains("override fun onNewIntent"))
        assertTrue("MainActivity must forward initialPrompt to AppNavHost", mainActivity.contains("initialPrompt = initialPrompt"))
    }

    @Test
    fun `ChatScreen wires Action Mode toggle, initialPrompt, and inline confirmation editing`() {
        val chatScreen = repoFile("feature/chat/src/main/java/com/agentdesk/feature/chat/ChatScreen.kt").readText()
        assertTrue("ChatScreen must wire Action Mode toggle", chatScreen.contains("viewModel::toggleActionMode"))
        assertTrue("ChatScreen must wire confirmation entity editing", chatScreen.contains("viewModel.onUpdatePendingEntities"))
        assertTrue("ChatScreen must accept and consume initialPrompt", chatScreen.contains("initialPrompt: String? = null"))
    }
}
