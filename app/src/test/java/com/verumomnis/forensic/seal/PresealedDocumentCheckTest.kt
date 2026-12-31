package com.verumomnis.forensic.seal

import com.verumomnis.forensic.model.LinkedDocumentRecord
import com.verumomnis.forensic.work.ReportProvenance
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PresealedDocumentCheckTest {
    private val plain = "%PDF-1.4\nplain unsealed content".toByteArray()

    @Test fun unsealedPdfIsANewDocument() {
        val outcome = PresealedDocumentCheck.classify(plain, emptySet())
        assertEquals(PresealedDocumentCheck.Status.NOT_SEALED, outcome.status)
        assertEquals(SealHasher.sha512Hex(plain), outcome.fileSha512)
    }

    @Test fun exactCopyOfAVaultSealedPdfIsAVerifiedOriginal() {
        val hash = SealHasher.sha512Hex(plain)
        val outcome = PresealedDocumentCheck.classify(plain, setOf(hash.uppercase()))
        assertEquals(PresealedDocumentCheck.Status.VERIFIED_ORIGINAL, outcome.status)
        assertTrue(outcome.basis.contains("Exact byte match"))
    }

    @Test fun legacySealTraceWithoutVaultMatchIsTreatedAsNew() {
        val legacy = ("%PDF-1.4\n/Subject (VO-SEAL|" + "a".repeat(128) + "|VO-ABCDEF123456)\n").toByteArray()
        val outcome = PresealedDocumentCheck.classify(legacy, emptySet())
        assertEquals(PresealedDocumentCheck.Status.CONTAINS_EARLIER_SEAL, outcome.status)
        assertEquals(listOf("VO-ABCDEF123456"), outcome.earlierSealIds)
        assertTrue(outcome.namesSealItDoesNotMatch)
    }

    @Test fun aPrintedSealFooterAloneIsANewDocumentThatNeedsNoConfirmation() {
        val printed = EvidencePages.pdf(null) { line("Seal: VO-111111111111  |  SHA-512: " + "ab".repeat(8)) }
        val outcome = PresealedDocumentCheck.classify(printed, emptySet())
        assertEquals(PresealedDocumentCheck.Status.CONTAINS_EARLIER_SEAL, outcome.status)
        assertFalse(outcome.namesSealItDoesNotMatch)
    }

    @Test fun printedSealFootersAreReferencedByPageExcludingTheOwnSeal() {
        val refs = PresealedDocumentCheck.findPageSealReferences(
            listOf(
                1 to "Seal: VO-111111111111  |  SHA-512: abcdef...  |  2026-11-01  |  1/3",
                2 to "Seal: VO-111111111111  |  SHA-512: abcdef...",
                4 to "Seal: VO-111111111111",
                5 to "VERUM OMNIS SEAL | VO-222222222222",
                6 to "Seal: VO-OWNSEAL00000"
            ),
            ownSealIds = setOf("VO-OWNSEAL00000")
        )
        assertEquals(listOf("VO-111111111111", "VO-222222222222"), refs.map { it.sealId })
        assertEquals(listOf(1, 2, 4), refs.first().pages)
        assertEquals("1–2, 4", ReportProvenance.formatPages(refs.first().pages))
    }

    @Test fun provenanceDistinguishesVerifiedOriginalFromNewSeal() {
        val reportTime = Instant.parse("2026-12-06T13:40:00Z")
        val presealed = ReportProvenance.lines(
            LinkedDocumentRecord("id", "a.pdf", "f".repeat(128), "t", "p", true,
                sourceAlreadySealed = true, sealId = "VO-X", sealCheckBasis = "VO-SEAL2 self-integrity check passed"),
            analysedSha512 = "f".repeat(128), reportTime = reportTime
        )
        assertTrue(presealed.any { it.contains("NOT sealed again") })
        assertTrue(presealed.any { it.contains("VO-SEAL2 self-integrity check passed") })
        assertTrue(presealed.last().contains(reportTime.toString()))

        val fresh = ReportProvenance.lines(
            LinkedDocumentRecord("id", "b.pdf", "e".repeat(128), "t", "p", true,
                sealId = "VO-Y", sealedSha512 = "d".repeat(128), sealedAt = "2026-12-06T13:00:00Z",
                earlierSealIds = listOf("VO-OLD")),
            analysedSha512 = "e".repeat(128), reportTime = reportTime
        )
        assertTrue(fresh.any { it == "Sealed PDF SHA-512: ${"d".repeat(128)}" })
        assertTrue(fresh.any { it.contains("VO-OLD") && it.contains("do not cover this file") })
        assertFalse(fresh.any { it.contains("NOT sealed again") })
    }
}
