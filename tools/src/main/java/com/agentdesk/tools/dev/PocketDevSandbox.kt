package com.agentdesk.tools.dev

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Result of auditing an HTML/JS snippet before rendering inside AgentDesk's air-gapped
 * Pocket Dev Companion WebView (Wave 3 AD-027).
 */
sealed class SandboxAuditResult {
    data class Safe(val cspHeader: String, val sanitizedHtml: String) : SandboxAuditResult()
    data class Blocked(val violations: List<String>) : SandboxAuditResult()
}

/**
 * Zero-network offline developer helper & WebView HTML/JS sandbox gate (Wave 3 AD-027).
 * Enforces strict Content-Security-Policy and rejects external network calls (`fetch`,
 * `XMLHttpRequest`, `WebSocket`, remote `<script src>`) before any local preview renders.
 */
@Singleton
class PocketDevSandbox @Inject constructor() {

    fun auditHtmlPreview(rawHtml: String): SandboxAuditResult {
        val trimmed = rawHtml.trim()
        if (trimmed.isBlank()) {
            return SandboxAuditResult.Blocked(listOf("HTML snippet is empty."))
        }

        val lower = trimmed.lowercase()
        val violations = mutableListOf<String>()

        if (REMOTE_RESOURCE_REGEX.containsMatchIn(lower)) {
            violations.add("Remote network resource reference is blocked in offline sandbox.")
        }
        if (lower.contains("fetch(") || lower.contains("xmlhttprequest") || lower.contains("websocket(")) {
            violations.add("Network API calls (fetch/XHR/WebSocket) are blocked in offline sandbox.")
        }
        if (lower.contains("document.cookie") || lower.contains("window.top")) {
            violations.add("Cross-frame or cookie access is blocked in offline sandbox.")
        }

        if (violations.isNotEmpty()) {
            return SandboxAuditResult.Blocked(violations)
        }

        return SandboxAuditResult.Safe(
            cspHeader = STRICT_OFFLINE_CSP,
            sanitizedHtml = trimmed
        )
    }

    fun formatJsonPretty(rawJson: String): String {
        val text = rawJson.trim()
        if (text.isEmpty()) return ""
        val out = StringBuilder(text.length + 32)
        var indent = 0
        var inQuotes = false
        var escaped = false

        for (ch in text) {
            if (escaped) {
                out.append(ch)
                escaped = false
                continue
            }
            if (ch == '\\' && inQuotes) {
                out.append(ch)
                escaped = true
                continue
            }
            if (ch == '"') {
                inQuotes = !inQuotes
                out.append(ch)
                continue
            }
            if (inQuotes) {
                out.append(ch)
                continue
            }
            when (ch) {
                '{', '[' -> {
                    out.append(ch).append('\n')
                    indent += 2
                    out.append(" ".repeat(indent))
                }
                '}', ']' -> {
                    indent = (indent - 2).coerceAtLeast(0)
                    out.append('\n').append(" ".repeat(indent)).append(ch)
                }
                ',' -> {
                    out.append(ch).append('\n').append(" ".repeat(indent))
                }
                ':' -> out.append(": ")
                ' ', '\n', '\r', '\t' -> Unit
                else -> out.append(ch)
            }
        }
        return out.toString()
    }

    companion object {
        const val STRICT_OFFLINE_CSP =
            "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; img-src data:;"

        private val REMOTE_RESOURCE_REGEX = Regex("""(?:src|href)\s*=\s*["']\s*(?:https?:|//)""")
    }
}
