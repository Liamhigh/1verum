package com.verumomnis.forensic

import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.engine.ai.*
import com.verumomnis.forensic.vault.EvidenceVault
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class ConstitutionalReviewStoreTest {
    private val anchorA = ResolvedAnchor("DOC1", 1, "A", 0, 1, Sha512.hash("A"), "EXACT")
    private val anchorB = ResolvedAnchor("DOC2", 2, "B", 4, 5, Sha512.hash("B"), "EXACT")
    private val candidate = Candidate(
        id = "C1", title = "Conflict", classification = "D", actorA = "Alice", actorB = "Bob",
        sideA = anchorA, sideB = anchorB, contradiction = "Opposing statements"
    )
    private val documents = mapOf("DOC1" to "a".repeat(128), "DOC2" to "b".repeat(128))
    private val pages = mapOf("DOC1:1" to "c".repeat(128), "DOC2:2" to "d".repeat(128))
    private val law = VerifiedLegalReference(
        "Test Act", "section 1", "ZA", "https://example.gov.za/act", "Legal reviewer",
        "2026-12-21T00:00:00Z"
    )
    private val review = ReviewResult(
        "PASS", listOf("Both contexts reviewed"), "Human reviewer", "2026-12-21T00:00:00Z", listOf(law)
    )

    @Test
    fun persistedReview_isReturnedOnlyForTheExactSourceBinding() {
        val root = Files.createTempDirectory("verum-review-store").toFile()
        try {
            val vault = EvidenceVault(root)
            ConstitutionalReviewStore.save(vault, candidate, documents, pages, review, review.reviewedAt)
            val reviewer = ConstitutionalReviewStore.VaultHumanReviewer(vault, documents, pages)
            assertEquals(review, reviewer.review(candidate))

            val changedExtraction = pages + ("DOC2:2" to "e".repeat(128))
            val changedReviewer = ConstitutionalReviewStore.VaultHumanReviewer(vault, documents, changedExtraction)
            assertEquals("", changedReviewer.review(candidate).reviewer)
            assertEquals("", changedReviewer.review(candidate).reviewedAt)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun changedSemanticCandidate_neverInheritsEarlierPassOrLegalAttestation() {
        val root = Files.createTempDirectory("verum-review-semantics").toFile()
        try {
            val vault = EvidenceVault(root)
            ConstitutionalReviewStore.save(vault, candidate, documents, pages, review, review.reviewedAt)
            val reviewer = ConstitutionalReviewStore.VaultHumanReviewer(vault, documents, pages)
            val changed = listOf(
                candidate.copy(title = "Changed title"),
                candidate.copy(contradiction = "A materially different proposition"),
                candidate.copy(classification = "I"),
                candidate.copy(actorA = "A different speaker"),
                candidate.copy(actorB = "A different author"),
                candidate.copy(
                    actorA = candidate.actorB!!, actorB = candidate.actorA,
                    sideA = candidate.sideB!!, sideB = candidate.sideA
                ),
                candidate.copy(sideA = candidate.sideA.copy(startOffset = 2, endOffset = 3))
            )
            changed.forEach { altered ->
                assertNotEquals(
                    ConstitutionalReviewStore.candidateKey(candidate),
                    ConstitutionalReviewStore.candidateKey(altered)
                )
                assertEquals("", reviewer.review(altered).reviewer)
                assertTrue(reviewer.review(altered).legalReferences.isEmpty())
            }
            assertEquals("PASS", reviewer.review(candidate).verdict)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun standaloneFinding_reviewBindsOnlyItsSingleSource() {
        val root = Files.createTempDirectory("verum-review-standalone").toFile()
        try {
            val vault = EvidenceVault(root)
            val standalone = candidate.copy(actorB = null, sideB = null, contradiction = "A material statement")
            ConstitutionalReviewStore.save(vault, standalone, documents, pages, review, review.reviewedAt)
            val reviewer = ConstitutionalReviewStore.VaultHumanReviewer(vault, documents, pages)

            assertEquals(review, reviewer.review(standalone))
            assertNotEquals(
                ConstitutionalReviewStore.candidateKey(candidate),
                ConstitutionalReviewStore.candidateKey(standalone)
            )
            assertEquals("", reviewer.review(candidate).reviewer)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun laterCorrectiveFail_winsByRevisionEvenWithEarlierWallClockTimestamp() {
        val root = Files.createTempDirectory("verum-review-revision").toFile()
        try {
            val vault = EvidenceVault(root)
            ConstitutionalReviewStore.save(vault, candidate, documents, pages, review, review.reviewedAt)
            val corrective = review.copy(
                verdict = "FAIL", reasons = listOf("Corrective review rejects the proposition"),
                reviewedAt = "2026-12-20T23:00:00Z"
            )
            ConstitutionalReviewStore.save(
                vault, candidate, documents, pages, corrective, "2026-12-20T23:00:00Z"
            )
            val reviewer = ConstitutionalReviewStore.VaultHumanReviewer(vault, documents, pages)
            assertEquals("FAIL", reviewer.review(candidate).verdict)
            assertEquals(corrective.reviewedAt, reviewer.review(candidate).reviewedAt)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun laterReview_appendsWithoutRewritingEarlierDecision() {
        val root = Files.createTempDirectory("verum-review-history").toFile()
        try {
            val vault = EvidenceVault(root)
            val first = ConstitutionalReviewStore.save(vault, candidate, documents, pages, review, review.reviewedAt)
            val later = review.copy(
                verdict = "INSUFFICIENT", reasons = listOf("A legal exception needs examination"),
                reviewedAt = "2026-12-21T00:01:00Z"
            )
            val second = ConstitutionalReviewStore.save(vault, candidate, documents, pages, later, later.reviewedAt)
            assertNotEquals(first.absolutePath, second.absolutePath)
            assertTrue(first.isFile)
            assertTrue(second.isFile)
            val reviewer = ConstitutionalReviewStore.VaultHumanReviewer(vault, documents, pages)
            assertEquals("INSUFFICIENT", reviewer.review(candidate).verdict)
        } finally {
            root.deleteRecursively()
        }
    }
}
