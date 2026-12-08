package com.agentdesk.app.service

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.agentdesk.core.common.agent.ActionTraceBus
import com.agentdesk.core.common.agent.ScreenObservation
import com.agentdesk.tools.accessibility.AccessibilityNodeReader
import com.agentdesk.tools.accessibility.AccessibilityTreeSerializer
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * Opt-in, offline-only AccessibilityService for AgentDesk v3.0 cross-app UI automation.
 *
 * Security invariants:
 * - Disabled by default; requires explicit user opt-in in Android Accessibility Settings.
 * - [AccessibilityTreeSerializer] skips all `isPassword == true` nodes and scrubs text via `Redactor`.
 * - Cached [AccessibilityNodeInfo] references are cleared immediately after every step.
 */
class AgentDeskAccessibilityService : AccessibilityService() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface AccessibilityEntryPoint {
        fun actionTraceBus(): ActionTraceBus
    }

    private val handleLock = Any()
    private var cachedHandles: Map<Int, AndroidAccessibilityNodeReader> = emptyMap()
    private var overlayController: ActionOverlayController? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        runCatching {
            val traceBus = EntryPointAccessors
                .fromApplication(applicationContext, AccessibilityEntryPoint::class.java)
                .actionTraceBus()
            overlayController = ActionOverlayController(this, traceBus).also { it.start() }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // On-demand observation only; never passively record background screen events.
    }

    override fun onInterrupt() {
        clearCachedHandles()
        overlayController?.destroy()
        overlayController = null
    }

    override fun onDestroy() {
        clearCachedHandles()
        overlayController?.destroy()
        overlayController = null
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    fun observeCurrentScreen(serializer: AccessibilityTreeSerializer): ScreenObservation? {
        val root = rootInActiveWindow ?: return null
        val pkg = root.packageName?.toString().orEmpty().ifBlank { "unknown" }
        // Exclude AgentDesk's own overlay/app window from cross-app observation
        if (pkg == packageName) return null
        clearCachedHandles()
        val serialized = serializer.serialize(pkg, AndroidAccessibilityNodeReader(root))
        synchronized(handleLock) {
            cachedHandles = serialized.nodeHandles.mapValues { (_, reader) ->
                reader as AndroidAccessibilityNodeReader
            }
        }
        return serialized.observation
    }

    fun performTap(nodeId: Int): Boolean {
        val target = synchronized(handleLock) { cachedHandles[nodeId] } ?: return false
        return try {
            var current: AccessibilityNodeInfo? = target.info
            var clicked = false
            while (current != null && !clicked) {
                if (current.isClickable) {
                    clicked = current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }
                if (!clicked) {
                    current = current.parent
                }
            }
            clicked
        } finally {
            clearCachedHandles()
        }
    }

    fun performTypeText(nodeId: Int, text: String): Boolean {
        val target = synchronized(handleLock) { cachedHandles[nodeId] } ?: return false
        return try {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            target.info.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } finally {
            clearCachedHandles()
        }
    }

    fun performScroll(direction: String): Boolean {
        val root = rootInActiveWindow ?: return false
        return try {
            val scrollable = findFirstScrollable(root) ?: return false
            val action = when (direction.lowercase()) {
                "up", "left" -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                else -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            }
            scrollable.performAction(action)
        } finally {
            clearCachedHandles()
        }
    }

    fun performBack(): Boolean {
        clearCachedHandles()
        return performGlobalAction(GLOBAL_ACTION_BACK)
    }

    private fun findFirstScrollable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isScrollable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findFirstScrollable(child)
            if (found != null) return found
        }
        return null
    }

    private fun clearCachedHandles() {
        synchronized(handleLock) {
            cachedHandles = emptyMap()
        }
    }

    private class AndroidAccessibilityNodeReader(
        val info: AccessibilityNodeInfo
    ) : AccessibilityNodeReader {
        override val className: String? get() = info.className?.toString()
        override val text: String? get() = info.text?.toString()
        override val contentDescription: String? get() = info.contentDescription?.toString()
        override val hintText: String? get() = info.hintText?.toString()
        override val isVisibleToUser: Boolean get() = info.isVisibleToUser
        override val isPassword: Boolean get() = info.isPassword
        override val isClickable: Boolean get() = info.isClickable
        override val isEditable: Boolean get() = info.isEditable
        override val isScrollable: Boolean get() = info.isScrollable
        override val childCount: Int get() = info.childCount
        override fun childAt(index: Int): AccessibilityNodeReader? =
            info.getChild(index)?.let { AndroidAccessibilityNodeReader(it) }
    }

    companion object {
        @Volatile
        var instance: AgentDeskAccessibilityService? = null
            private set

        fun isConnected(): Boolean = instance != null
    }
}
