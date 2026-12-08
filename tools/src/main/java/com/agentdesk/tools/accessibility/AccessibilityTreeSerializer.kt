package com.agentdesk.tools.accessibility

import com.agentdesk.core.common.agent.ScreenObservation
import com.agentdesk.core.common.agent.UiNodeSnapshot
import com.agentdesk.core.security.Redactor
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Lightweight node-reader abstraction so [AccessibilityTreeSerializer] is 100% pure Kotlin
 * and JVM-testable without Android framework mocks.
 */
interface AccessibilityNodeReader {
    val className: String?
    val text: String?
    val contentDescription: String?
    val hintText: String?
    val isVisibleToUser: Boolean
    val isPassword: Boolean
    val isClickable: Boolean
    val isEditable: Boolean
    val isScrollable: Boolean
    val childCount: Int
    fun childAt(index: Int): AccessibilityNodeReader?
}

/**
 * Result of serializing a foreground accessibility tree:
 * - [observation]: structured [ScreenObservation] with capped, scrubbed [UiNodeSnapshot]s
 * - [nodeHandles]: mapping from `nodeId` -> [AccessibilityNodeReader] for immediate action dispatch
 */
data class SerializedScreen(
    val observation: ScreenObservation,
    val nodeHandles: Map<Int, AccessibilityNodeReader>
)

/**
 * Compact, privacy-preserving accessibility tree serializer.
 *
 * Security & token-efficiency invariants:
 * 1. Strictly skips all `isPassword == true` nodes (never reads or logs password fields).
 * 2. Prunes invisible nodes and decorative non-interactive layout containers.
 * 3. Scrubs all extracted text/description/hint strings through [Redactor].
 * 4. Caps output at [MAX_NODES] (60) interactive or meaningful nodes.
 * 5. Renders a compact token-efficient prompt representation.
 */
@Singleton
class AccessibilityTreeSerializer @Inject constructor(
    private val redactor: Redactor
) {

    fun serialize(
        packageName: String,
        root: AccessibilityNodeReader?,
        timestampMillis: Long = System.currentTimeMillis()
    ): SerializedScreen {
        if (root == null) {
            return SerializedScreen(
                observation = ScreenObservation(packageName = packageName, nodes = emptyList(), timestampMillis = timestampMillis),
                nodeHandles = emptyMap()
            )
        }

        val snapshots = mutableListOf<UiNodeSnapshot>()
        val handles = LinkedHashMap<Int, AccessibilityNodeReader>()
        var nextId = 1

        fun traverse(node: AccessibilityNodeReader) {
            if (snapshots.size >= MAX_NODES) return
            if (!node.isVisibleToUser) return
            // Hard security invariant: never read or traverse password fields
            if (node.isPassword) return

            val simpleClass = simplifyClassName(node.className)
            val scrubbedText = scrubOrNull(node.text)
            val scrubbedDesc = scrubOrNull(node.contentDescription)
            val scrubbedHint = scrubOrNull(node.hintText)

            val isInteractive = node.isClickable || node.isEditable || node.isScrollable
            val hasMeaningfulContent = scrubbedText != null || scrubbedDesc != null || scrubbedHint != null
            val isDecorativeContainer = !isInteractive && !hasMeaningfulContent

            if (!isDecorativeContainer) {
                val id = nextId++
                snapshots.add(
                    UiNodeSnapshot(
                        nodeId = id,
                        className = simpleClass,
                        text = scrubbedText,
                        contentDescription = scrubbedDesc,
                        hint = scrubbedHint,
                        clickable = node.isClickable,
                        editable = node.isEditable,
                        scrollable = node.isScrollable
                    )
                )
                handles[id] = node
            }

            if (snapshots.size >= MAX_NODES) return
            for (i in 0 until node.childCount) {
                val child = node.childAt(i) ?: continue
                traverse(child)
                if (snapshots.size >= MAX_NODES) break
            }
        }

        traverse(root)
        return SerializedScreen(
            observation = ScreenObservation(
                packageName = packageName,
                nodes = snapshots,
                timestampMillis = timestampMillis
            ),
            nodeHandles = handles
        )
    }

    private fun scrubOrNull(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val redacted = redactor.redact(trimmed)
        return if (redacted.length > MAX_TEXT_LENGTH) {
            redacted.take(MAX_TEXT_LENGTH) + "…"
        } else {
            redacted
        }
    }

    companion object {
        const val MAX_NODES = 60
        private const val MAX_TEXT_LENGTH = 80

        fun simplifyClassName(rawClass: String?): String {
            val name = rawClass?.substringAfterLast('.')?.trim()
            return if (name.isNullOrEmpty()) "View" else name
        }

        /**
         * Formats a [ScreenObservation] into a compact token-efficient representation for SLM prompts.
         */
        fun formatForPrompt(observation: ScreenObservation): String = buildString {
            append("App: ").append(observation.packageName).append('\n')
            if (observation.nodes.isEmpty()) {
                append("(no interactive nodes)")
                return@buildString
            }
            for (node in observation.nodes) {
                append('[').append(node.nodeId).append("] ").append(node.className)
                val flags = buildList {
                    if (node.editable) add("editable")
                    if (node.clickable) add("clickable")
                    if (node.scrollable) add("scrollable")
                }
                if (flags.isNotEmpty()) {
                    append(" (").append(flags.joinToString(",")).append(')')
                }
                node.text?.let { append(" text=\"").append(it.replace("\"", "'")).append('"') }
                node.contentDescription?.let { append(" desc=\"").append(it.replace("\"", "'")).append('"') }
                node.hint?.let { append(" hint=\"").append(it.replace("\"", "'")).append('"') }
                append('\n')
            }
        }.trimEnd()
    }
}
