package com.agentdesk.knowledge.organizer

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Target virtual folder categories for SAF-based file organization (Wave 2 AD-017).
 */
enum class OrganizerFolder(val folderName: String) {
    RECEIPTS_AND_BILLS("Receipts & Bills"),
    TICKETS_AND_TRAVEL("Tickets & Travel"),
    STUDY_AND_NOTES("Study & Notes"),
    IDS_AND_OFFICIAL("IDs & Official"),
    SCREENSHOTS_AND_MEDIA("Screenshots & Media"),
    OTHER("Other")
}

/**
 * Candidate file discovered inside a user-granted SAF directory.
 */
data class LocalFileCandidate(
    val uriString: String,
    val displayName: String,
    val mimeType: String,
    val previewText: String = ""
)

/**
 * Proposed move action that MUST remain unexecuted until explicit user batch approval.
 */
data class ProposedFileMove(
    val uriString: String,
    val originalName: String,
    val targetFolder: OrganizerFolder,
    val reason: String
)

/**
 * Batch proposal surfaced in a single 1-tap approval screen.
 */
data class BatchMoveProposal(
    val moves: List<ProposedFileMove>,
    val requiresUserApproval: Boolean = true
) {
    fun filterApproved(approvedUris: Set<String>): List<ProposedFileMove> {
        return moves.filter { it.uriString in approvedUris }
    }
}

/**
 * Deterministic, zero-LLM SAF file classifier & batch-proposal builder (Wave 2 AD-017).
 * Never touches raw filesystem paths and never moves files without explicit user approval.
 */
@Singleton
class SmartFileOrganizer @Inject constructor() {

    fun buildProposal(candidates: List<LocalFileCandidate>): BatchMoveProposal {
        val moves = candidates
            .filter { it.uriString.isNotBlank() && it.displayName.isNotBlank() }
            .map { candidate ->
                val (folder, reason) = classify(candidate)
                ProposedFileMove(
                    uriString = candidate.uriString,
                    originalName = candidate.displayName,
                    targetFolder = folder,
                    reason = reason
                )
            }
        return BatchMoveProposal(moves = moves, requiresUserApproval = true)
    }

    private fun classify(candidate: LocalFileCandidate): Pair<OrganizerFolder, String> {
        val combined = "${candidate.displayName} ${candidate.previewText}".lowercase()
        val lowerMime = candidate.mimeType.lowercase()

        return when {
            ID_KEYWORDS.any { combined.contains(it) } ->
                OrganizerFolder.IDS_AND_OFFICIAL to "Matches identity or official document keywords"

            TICKET_KEYWORDS.any { combined.contains(it) } ->
                OrganizerFolder.TICKETS_AND_TRAVEL to "Matches train, flight, or travel ticket keywords"

            RECEIPT_KEYWORDS.any { combined.contains(it) } ->
                OrganizerFolder.RECEIPTS_AND_BILLS to "Matches invoice, bill, or receipt keywords"

            STUDY_KEYWORDS.any { combined.contains(it) } ->
                OrganizerFolder.STUDY_AND_NOTES to "Matches study material, syllabus, or lecture note keywords"

            lowerMime.startsWith("image/") || candidate.displayName.startsWith("screenshot", ignoreCase = true) ->
                OrganizerFolder.SCREENSHOTS_AND_MEDIA to "Image or screenshot file"

            else ->
                OrganizerFolder.OTHER to "General document"
        }
    }

    companion object {
        private val ID_KEYWORDS = listOf("aadhaar", "aadhar", "pan_card", "pancard", "passport", "license", "hallticket", "hall_ticket", "id_card", "marksheet")
        private val TICKET_KEYWORDS = listOf("irctc", "pnr", "boarding", "ticket", "eticket", "flight", "redbus", "train")
        private val RECEIPT_KEYWORDS = listOf("invoice", "receipt", "bill", "electricity", "gst", "payment", "statement", "fee_receipt")
        private val STUDY_KEYWORDS = listOf("lecture", "syllabus", "notes", "assignment", "lab", "dbms", "algorithm", "slides", "chapter", "unit")
    }
}
