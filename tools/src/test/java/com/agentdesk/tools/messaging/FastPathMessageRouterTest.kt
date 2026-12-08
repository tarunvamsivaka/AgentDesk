package com.agentdesk.tools.messaging

import android.content.ContextWrapper
import com.agentdesk.tools.contact.ContactResolver
import com.agentdesk.tools.contact.Resolution
import com.agentdesk.tools.notification.NotificationReplyRegistry
import com.agentdesk.tools.notification.ReplyHandle
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FastPathMessageRouterTest {

    private class FakeContactResolver(
        private val resolution: Resolution
    ) : ContactResolver(ContextWrapper(null)) {
        override suspend fun resolve(input: String): Resolution = resolution
    }

    @Test
    fun `tier 1 routes via active NotificationReplyRegistry handle when present`() = runBlocking {
        val registry = NotificationReplyRegistry(clock = { 1000L })
        registry.register(
            ReplyHandle(
                threadKey = "whatsapp_tarun",
                senderName = "TARUN",
                packageName = "com.whatsapp",
                remoteInput = null,
                pendingIntent = null,
                resultKey = "reply",
                capturedAtMillis = 900L
            )
        )
        val router = FastPathMessageRouter(
            contactResolver = FakeContactResolver(Resolution.None),
            replyRegistry = registry
        )

        val route = router.route("TARUN", "whatsapp", "Hello")
        assertTrue(route is FastPathRoute.RemoteInputReply)
        val reply = route as FastPathRoute.RemoteInputReply
        assertEquals("whatsapp_tarun", reply.handle.threadKey)
        assertEquals("Hello", reply.message)
        assertTrue(reply.requiresPolicyConfirmation)
    }

    @Test
    fun `tier 2 routes via WhatsApp and SMS deep-link when ContactResolver resolves number`() = runBlocking {
        val registry = NotificationReplyRegistry()
        val resolver = FakeContactResolver(Resolution.Single("+1 (555) 123-4567", "TARUN"))
        val router = FastPathMessageRouter(resolver, registry)

        val waRoute = router.route("TARUN", "whatsapp", "Hello World!")
        assertTrue(waRoute is FastPathRoute.DirectDeepLink)
        val wa = waRoute as FastPathRoute.DirectDeepLink
        assertEquals(MessagingChannel.WHATSAPP, wa.channel)
        assertEquals("https://api.whatsapp.com/send?phone=15551234567&text=Hello%20World%21", wa.uriString)
        assertTrue(wa.requiresPolicyConfirmation)

        val smsRoute = router.route("TARUN", "sms", "On my way")
        assertTrue(smsRoute is FastPathRoute.DirectDeepLink)
        val sms = smsRoute as FastPathRoute.DirectDeepLink
        assertEquals(MessagingChannel.SMS, sms.channel)
        assertEquals("smsto:+15551234567?body=On%20my%20way", sms.uriString)
        assertTrue(sms.requiresPolicyConfirmation)
    }

    @Test
    fun `tier 3 returns REQUIRES_UI_AUTOMATION when no handle or contact number exists`() = runBlocking {
        val router = FastPathMessageRouter(
            contactResolver = FakeContactResolver(Resolution.None),
            replyRegistry = NotificationReplyRegistry()
        )

        val route = router.route("TARUN", "whatsapp", "Hello")
        assertTrue(route is FastPathRoute.RequiresUiAutomation)
        val fallback = route as FastPathRoute.RequiresUiAutomation
        assertEquals(FastPathRoute.SIGNAL_REQUIRES_UI_AUTOMATION, fallback.signal)
        assertEquals(MessagingChannel.WHATSAPP, fallback.channel)
        assertTrue(fallback.requiresPolicyConfirmation)
    }
}
