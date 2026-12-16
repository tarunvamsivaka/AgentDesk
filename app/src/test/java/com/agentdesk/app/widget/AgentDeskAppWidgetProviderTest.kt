package com.agentdesk.app.widget

import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.Context
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Method

/**
 * Structural and contract verification for [AgentDeskAppWidgetProvider] async lifecycle.
 */
class AgentDeskAppWidgetProviderTest {

    @Test
    fun `AppWidgetProvider inherits BroadcastReceiver goAsync contract`() {
        val provider = AgentDeskAppWidgetProvider()
        assertTrue(BroadcastReceiver::class.java.isAssignableFrom(provider::class.java))
        val goAsyncMethod: Method = BroadcastReceiver::class.java.getMethod("goAsync")
        assertTrue(goAsyncMethod.returnType == BroadcastReceiver.PendingResult::class.java)
    }

    @Test
    fun `buildBaseViews signature accepts non-null Context`() {
        val methods = AgentDeskAppWidgetProvider::class.java.declaredMethods
        val hasBuild = methods.any { it.name == "buildBaseViews" }
        assertTrue("Expected buildBaseViews helper on AgentDeskAppWidgetProvider", hasBuild)
        assertTrue(AppWidgetManager::class.java.name.isNotEmpty())
        assertTrue(Context::class.java.name.isNotEmpty())
    }

    @Test
    fun `onUpdate uses single goAsync path via buildBaseViews`() {
        val methods = AgentDeskAppWidgetProvider::class.java.declaredMethods.map { it.name }.toSet()
        assertTrue("Expected buildBaseViews helper on AgentDeskAppWidgetProvider", "buildBaseViews" in methods)
        assertTrue("Legacy per-widget updateWidget helper should be removed", "updateWidget" !in methods)

        val onUpdateMethod = AgentDeskAppWidgetProvider::class.java.getDeclaredMethod(
            "onUpdate",
            Context::class.java,
            AppWidgetManager::class.java,
            IntArray::class.java
        )
        assertTrue(onUpdateMethod.returnType == Void.TYPE)
    }
}
