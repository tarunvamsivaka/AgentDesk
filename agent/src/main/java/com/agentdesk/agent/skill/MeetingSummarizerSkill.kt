package com.agentdesk.agent.skill

import com.agentdesk.agent.rule.Intents

/**
 * Result of running the [MeetingSummarizerSkill].
 */
data class MeetingSummaryResult(
    val summary: String,
    val actionItemsCount: Int,
    val sandboxResult: SandboxResult?
)

/**
 * Reference implementation of a community/built-in skill: MeetingSummarizerSkill.
 *
 * Capabilities & Security Constraints:
 * - Requests [SkillPermission.READ_DOCUMENTS] and [SkillPermission.PROPOSE_ACTIONS].
 * - Reads only redacted document summaries via [SkillSandbox.readDocumentSummary].
 * - Never accesses raw file storage or persistent databases directly.
 * - Proposes follow-up action items through [SkillSandbox.proposeAction], which enforces
 *   mandatory routing through [com.agentdesk.agent.policy.PolicyEngine] and audit logging.
 */
class MeetingSummarizerSkill(
    private val sandbox: SkillSandbox
) {
    companion object {
        const val SKILL_ID = "com.agentdesk.skill.meetingsummarizer"

        val MANIFEST: SkillManifest = SkillManifest.createSigned(
            skillId = SKILL_ID,
            version = "1.0.0",
            displayName = "Meeting Summarizer",
            description = "Analyzes meeting notes and proposes follow-up action items safely.",
            author = "AgentDesk Community",
            requestedPermissions = setOf(
                SkillPermission.READ_DOCUMENTS,
                SkillPermission.PROPOSE_ACTIONS
            )
        )
    }

    /**
     * Reads a meeting note summary and proposes creating a follow-up action item note.
     *
     * @param meetingTitle Title or keyword of the meeting notes to summarize.
     * @return [MeetingSummaryResult] detailing the outcome of the sandboxed operation.
     */
    suspend fun processMeeting(meetingTitle: String): MeetingSummaryResult {
        val docSummary = sandbox.readDocumentSummary(meetingTitle)
            ?: return MeetingSummaryResult(
                summary = "Failed to access meeting notes: permission denied or unavailable",
                actionItemsCount = 0,
                sandboxResult = SandboxResult.PermissionDenied(SkillPermission.READ_DOCUMENTS)
            )

        val processedSummary = "Summary of '$meetingTitle': Key decisions and action items identified."
        val actionItemText = "Action Item from $meetingTitle: Follow up with team on deliverables"

        // Propose creating a follow-up note through PolicyEngine
        val proposal = SkillActionRequest(
            intentName = Intents.NOTE_CREATE,
            parameters = mapOf(
                "title" to "Follow-up: $meetingTitle",
                "content" to actionItemText
            ),
            rationale = "Auto-generated follow-up note for $meetingTitle"
        )

        val sandboxOutcome = sandbox.proposeAction(proposal)

        return MeetingSummaryResult(
            summary = processedSummary,
            actionItemsCount = 1,
            sandboxResult = sandboxOutcome
        )
    }
}
