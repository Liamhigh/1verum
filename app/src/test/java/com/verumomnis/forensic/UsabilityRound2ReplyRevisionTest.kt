package com.verumomnis.forensic

import android.app.Application
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.verumomnis.forensic.chat.EmailParser
import com.verumomnis.forensic.chat.IncomingEvidenceAdvisor
import com.verumomnis.forensic.chat.SealedEmailReplyBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class UsabilityRound2ReplyRevisionTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    private fun review(raw: String) = IncomingEvidenceAdvisor.review(
        EmailParser.parseBytes("pasted_email.txt", "text/plain", raw.toByteArray()),
        emptyList()
    )

    private fun pdfText(p: com.verumomnis.forensic.chat.ProposedEmailReply): String {
        val bytes = SealedEmailReplyBuilder.renderFinalReplyPdf(p, "31 December 2026 09:40 SAST (UTC+2)")
        return PDDocument.load(bytes).use { PDFTextStripper().getText(it) }.replace(Regex("\\s+"), " ")
    }

    @Test fun revisionRequestChangesTheLetterAndIsNeverPastedIntoIt() {
        val r = review("From: Jane Smith <jane@attorneys.co.za>\nSubject: Re: Amended Lease Annexure\n\nPlease confirm whether the lease renewal was signed.")
        val v1 = SealedEmailReplyBuilder.proposeReply(r, "Liam Highcock")
        val request = "Please make it shorter and ask for a reply within 7 days."
        val v2 = SealedEmailReplyBuilder.proposeReply(r, "Liam Highcock", userInstruction = request, previousProposal = v1)
        assertEquals(2, v2.version)
        val body = v2.bodyParagraphs.joinToString("\n")
        assertFalse(body.contains("make it shorter", ignoreCase = true))
        assertFalse(body.contains("Additional point noted"))
        assertTrue("revision should add the requested response period", body.contains("within 7 days"))
        assertTrue("revision should shorten the letter", body.length < v1.bodyParagraphs.joinToString("\n").length)
        val pdf = pdfText(v2)
        assertFalse(pdf.contains("make it shorter", ignoreCase = true))
        assertFalse(pdf.contains("Additional point noted"))
        assertTrue(pdf.contains("within 7 days"))
        assertFalse(pdf.contains("draft", ignoreCase = true))
    }

    @Test fun unrecognisedRevisionNeverPastesTheRequest() {
        val r = review("From: Jane Smith <jane@attorneys.co.za>\nSubject: Query\n\nPlease respond.")
        val v1 = SealedEmailReplyBuilder.proposeReply(r, "Liam Highcock")
        val request = "Please rewrite the opening paragraph in a different order"
        val v2 = SealedEmailReplyBuilder.proposeReply(r, "Liam Highcock", userInstruction = request, previousProposal = v1)
        assertFalse(v2.bodyParagraphs.joinToString("\n").contains("different order"))
        assertFalse(pdfText(v2).contains("different order"))
    }

    @Test fun addRequestAddsOnlyTheRequestedContent() {
        val r = review("From: Jane Smith <jane@attorneys.co.za>\nSubject: Query\n\nPlease respond.")
        val v1 = SealedEmailReplyBuilder.proposeReply(r, "Liam Highcock")
        val v2 = SealedEmailReplyBuilder.proposeReply(r, "Liam Highcock", userInstruction = "Add that the keys were returned on 3 March 2026", previousProposal = v1)
        val body = v2.bodyParagraphs.joinToString("\n")
        assertTrue(body.contains("The keys were returned on 3 March 2026."))
        assertFalse(body.contains("Add that", ignoreCase = true))
    }

    @Test fun sealGuardRemovesAPastedInstructionFromAnOlderProposal() {
        val r = review("From: Jane Smith <jane@attorneys.co.za>\nSubject: Query\n\nPlease respond.")
        val v1 = SealedEmailReplyBuilder.proposeReply(r, "Liam Highcock")
        val request = "Please make it shorter and ask for a reply within 7 days."
        val stale = v1.copy(
            bodyParagraphs = v1.bodyParagraphs + ("Additional point noted for the record: " + request),
            revisionNote = SealedEmailReplyBuilder.REVISION_NOTE_PREFIX + request
        )
        val pdf = pdfText(stale)
        assertFalse(pdf.contains("make it shorter", ignoreCase = true))
        assertFalse(pdf.contains("Additional point noted"))
    }

    @Test fun missingEmailHeadersAreLeftOutInsteadOfUnknownOrUndated() {
        val r = review("From: Jane Smith <jane@attorneys.co.za>\nSubject: Re: Amended Lease Annexure\n\nPlease confirm.")
        val v1 = SealedEmailReplyBuilder.proposeReply(r, "Liam Highcock")
        val pdf = pdfText(v1)
        assertTrue(pdf.contains("In reply to email"))
        assertFalse(pdf.contains("Unknown"))
        assertFalse(pdf.contains("Undated"))
        assertTrue(pdf.contains("From: Jane Smith"))
    }
}
