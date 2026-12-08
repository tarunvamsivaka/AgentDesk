package com.agentdesk.tools.accessibility

import com.agentdesk.core.security.Redactor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityTreeSerializerTest {

    private class FakeNode(
        override val className: String? = "android.widget.FrameLayout",
        override val text: String? = null,
        override val contentDescription: String? = null,
        override val hintText: String? = null,
        override val isVisibleToUser: Boolean = true,
        override val isPassword: Boolean = false,
        override val isClickable: Boolean = false,
        override val isEditable: Boolean = false,
        override val isScrollable: Boolean = false,
        val children: List<FakeNode> = emptyList()
    ) : AccessibilityNodeReader {
        override val childCount: Int get() = children.size
        override fun childAt(index: Int): AccessibilityNodeReader? = children.getOrNull(index)
    }

    private val serializer = AccessibilityTreeSerializer(Redactor())

    @Test
    fun `skips password nodes and scrubs PII via Redactor`() {
        val root = FakeNode(
            className = "android.widget.LinearLayout",
            children = listOf(
                FakeNode(
                    className = "android.widget.EditText",
                    text = "superSecret123",
                    hintText = "Password",
                    isPassword = true,
                    isEditable = true
                ),
                FakeNode(
                    className = "android.widget.TextView",
                    text = "Email tarun@example.com",
                    isClickable = true
                )
            )
        )

        val serialized = serializer.serialize("com.example.app", root, timestampMillis = 1234L)
        assertEquals(1, serialized.observation.nodes.size)
        val node = serialized.observation.nodes.first()
        assertFalse(node.text.orEmpty().contains("superSecret123"))
        assertFalse(node.text.orEmpty().contains("tarun@example.com"))
        assertTrue(node.text.orEmpty().contains("[EMAIL]"))
    }

    @Test
    fun `prunes invisible and decorative containers and caps at 60 nodes`() {
        val manyButtons = (1..75).map { idx ->
            FakeNode(
                className = "android.widget.Button",
                text = "Item $idx",
                isClickable = true
            )
        }
        val root = FakeNode(
            className = "android.widget.FrameLayout", // decorative container -> pruned
            children = listOf(
                FakeNode(
                    className = "android.widget.TextView",
                    text = "Hidden",
                    isVisibleToUser = false,
                    isClickable = true
                )
            ) + manyButtons
        )

        val serialized = serializer.serialize("com.whatsapp", root, timestampMillis = 5000L)
        assertEquals(AccessibilityTreeSerializer.MAX_NODES, serialized.observation.nodes.size)
        assertFalse(serialized.observation.nodes.any { it.text == "Hidden" })
        assertEquals("Item 1", serialized.observation.nodes.first().text)
        assertEquals("Item 60", serialized.observation.nodes.last().text)
    }

    @Test
    fun `formatForPrompt produces compact deterministic representation`() {
        val root = FakeNode(
            children = listOf(
                FakeNode(
                    className = "android.widget.EditText",
                    hintText = "Search",
                    isEditable = true
                ),
                FakeNode(
                    className = "android.widget.TextView",
                    text = "TARUN",
                    isClickable = true
                ),
                FakeNode(
                    className = "android.widget.ImageButton",
                    contentDescription = "Send",
                    isClickable = true
                )
            )
        )

        val serialized = serializer.serialize("com.whatsapp", root, timestampMillis = 1L)
        val formatted = AccessibilityTreeSerializer.formatForPrompt(serialized.observation)
        val expected = """
            App: com.whatsapp
            [1] EditText (editable) hint="Search"
            [2] TextView (clickable) text="TARUN"
            [3] ImageButton (clickable) desc="Send"
        """.trimIndent()
        assertEquals(expected, formatted)
    }
}
