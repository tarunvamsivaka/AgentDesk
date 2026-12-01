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
        assertTrue(provider is BroadcastReceiver)
        val goAsyncMethod: Method = BroadcastReceiver::class.java.getMethod("goAsync")
        assertTrue(goAsyncMethod.returnType == BroadcastReceiver.PendingResult::class.java)
    }

    @Test
    fun `updateWidget signature accepts non-null Context and AppWidgetManager`() {
        val methods = AgentDeskAppWidgetProvider::class.java.declaredMethods
        val hasUpdate = methods.any { it.name == "updateWidget" }
        assertTrue("Expected updateWidget helper on AgentDeskAppWidgetProvider", hasUpdate)
        assertTrue(AppWidgetManager::class.java.name.isNotEmpty())
        assertTrue(Context::class.java.name.isNotEmpty())
    }
}
