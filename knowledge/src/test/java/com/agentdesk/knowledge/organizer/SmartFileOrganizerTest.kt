package com.agentdesk.knowledge.organizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartFileOrganizerTest {

    private val organizer = SmartFileOrganizer()

    @Test
    fun `classifies downloads into consumer folders with mandatory approval flag`() {
        val candidates = listOf(
            LocalFileCandidate("content://doc/1", "IRCTC_Ticket_4521896304.pdf", "application/pdf"),
            LocalFileCandidate("content://doc/2", "Electricity_Bill_Jan2027.pdf", "application/pdf"),
            LocalFileCandidate("content://doc/3", "DBMS_Unit3_Notes.pdf", "application/pdf"),
            LocalFileCandidate("content://doc/4", "Aadhaar_Copy.pdf", "application/pdf"),
            LocalFileCandidate("content://doc/5", "Screenshot_20270102.png", "image/png")
        )

        val proposal = organizer.buildProposal(candidates)

        assertTrue(proposal.requiresUserApproval)
        assertEquals(5, proposal.moves.size)
        assertEquals(OrganizerFolder.TICKETS_AND_TRAVEL, proposal.moves[0].targetFolder)
        assertEquals(OrganizerFolder.RECEIPTS_AND_BILLS, proposal.moves[1].targetFolder)
        assertEquals(OrganizerFolder.STUDY_AND_NOTES, proposal.moves[2].targetFolder)
        assertEquals(OrganizerFolder.IDS_AND_OFFICIAL, proposal.moves[3].targetFolder)
        assertEquals(OrganizerFolder.SCREENSHOTS_AND_MEDIA, proposal.moves[4].targetFolder)
    }

    @Test
    fun `filterApproved executes only user-checked URIs`() {
        val candidates = listOf(
            LocalFileCandidate("content://doc/1", "invoice_2027.pdf", "application/pdf"),
            LocalFileCandidate("content://doc/2", "syllabus_r23.pdf", "application/pdf")
        )
        val proposal = organizer.buildProposal(candidates)

        val approved = proposal.filterApproved(setOf("content://doc/1"))
        assertEquals(1, approved.size)
        assertEquals("invoice_2027.pdf", approved.first().originalName)
    }

    @Test
    fun `uses OCR preview text when filename is generic`() {
        val proposal = organizer.buildProposal(
            listOf(
                LocalFileCandidate(
                    uriString = "content://doc/9",
                    displayName = "IMG_20270105.jpg",
                    mimeType = "image/jpeg",
                    previewText = "GST Invoice Total Rs 890"
                )
            )
        )

        assertEquals(OrganizerFolder.RECEIPTS_AND_BILLS, proposal.moves.first().targetFolder)
    }
}
