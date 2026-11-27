package com.agentdesk.core.common.model

import kotlinx.serialization.Serializable

/**
 * Cryptographic provenance tag tracking the origin and trust tier of data entering the agent system.
 *
 * Implements Threat Model invariant rules:
 * - USER_DIRECT: Input typed directly by the authenticated user in ChatScreen or trusted UI.
 * - TRUSTED_APP_DATA: Trusted internal app data stored securely within Room DB and authored by the user (e.g., local notes).
 * - UNTRUSTED_EXTERNAL: External files, shared items, notifications, web content, or clipboard data.
 */
@Serializable
enum class DataProvenance {
    /** Text typed directly by the authenticated user in ChatScreen */
    USER_DIRECT,

    /** Trusted app data stored securely within Room DB and authored by the user */
    TRUSTED_APP_DATA,

    /** External files, shared items, notifications, or clipboard data */
    UNTRUSTED_EXTERNAL
}
