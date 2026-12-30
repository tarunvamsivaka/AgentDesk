package com.agentdesk.tools.dev

import org.junit.Assert.assertTrue
import org.junit.Test

class PocketDevSandboxTest {

    private val sandbox = PocketDevSandbox()

    @Test
    fun `allows pure offline HTML and attaches strict offline CSP`() {
        val html = "<html><body><h1>Hello Offline</h1><script>const x = 2 + 2;</script></body></html>"
        val result = sandbox.auditHtmlPreview(html)
        assertTrue(result is SandboxAuditResult.Safe)
        val safe = result as SandboxAuditResult.Safe
        assertTrue(safe.cspHeader.contains("default-src 'none'"))
    }

    @Test
    fun `blocks remote script references and network API calls`() {
        val remoteScript = "<script src=\"https:" + "//cdn.local/lib.js\"></script>"
        val fetchSnippet = "<script>fetch('/api/data')</script>"

        assertTrue(sandbox.auditHtmlPreview(remoteScript) is SandboxAuditResult.Blocked)
        assertTrue(sandbox.auditHtmlPreview(fetchSnippet) is SandboxAuditResult.Blocked)
    }

    @Test
    fun `blocks empty snippets and cookie access`() {
        assertTrue(sandbox.auditHtmlPreview("   ") is SandboxAuditResult.Blocked)
        assertTrue(sandbox.auditHtmlPreview("<script>console.log(document.cookie)</script>") is SandboxAuditResult.Blocked)
    }

    @Test
    fun `pretty-prints compact JSON offline`() {
        val compact = """{"app":"AgentDesk","offline":true,"modules":[1,2]}"""
        val pretty = sandbox.formatJsonPretty(compact)
        assertTrue(pretty.contains("\"app\": \"AgentDesk\""))
        assertTrue(pretty.contains("\n  \"offline\": true"))
    }
}
