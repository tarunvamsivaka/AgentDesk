package com.agentdesk.core.common.agent

import kotlinx.serialization.Serializable

/**
 * Compact, privacy-scrubbed snapshot of a single interactive or meaningful UI node
 * extracted from the foreground Android window.
 */
@Serializable
data class UiNodeSnapshot(
    val nodeId: Int,
    val className: String,
    val text: String? = null,
    val contentDescription: String? = null,
    val hint: String? = null,
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false
)

/**
 * Observed state of the current foreground screen for the v3.0 Observe-Plan-Act-Verify loop.
 */
@Serializable
data class ScreenObservation(
    val packageName: String,
    val nodes: List<UiNodeSnapshot>,
    val timestampMillis: Long = System.currentTimeMillis()
)

/**
 * Cross-app UI automation actuator contract implemented by [AgentDeskAccessibilityService] in `:app`
 * and consumed by `ActionLoopOrchestrator` in `:agent`.
 */
interface UiAutomationActuator {
    fun isServiceConnected(): Boolean
    suspend fun observeScreen(): ScreenObservation?
    suspend fun tap(nodeId: Int): Boolean
    suspend fun typeText(nodeId: Int, text: String): Boolean
    suspend fun scroll(direction: String): Boolean
    suspend fun pressBack(): Boolean
    suspend fun openApp(packageName: String): Boolean
}
