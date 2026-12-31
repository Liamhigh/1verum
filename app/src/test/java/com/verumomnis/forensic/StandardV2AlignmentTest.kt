package com.verumomnis.forensic

import com.verumomnis.forensic.core.ConstitutionalPrompt
import com.verumomnis.forensic.core.StandardV2Prompt
import com.verumomnis.forensic.engine.V21MatterEvidence
import com.verumomnis.forensic.engine.V21PromptBuilder
import com.verumomnis.forensic.engine.V527ReportComposer
import com.verumomnis.forensic.engine.V527ReportInput
import com.verumomnis.forensic.engine.V527ReportVerifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** AI and Forensic Engine Standard v2.0 (seal VO-98209308AC65): prompt asset and wording rules. */
class StandardV2AlignmentTest {

    private fun assetFile(): File =
        listOf(File("src/main/assets"), File("app/src/main/assets"))
            .map { File(it, StandardV2Prompt.ASSET_PATH) }
            .first { it.isFile }

    @Test fun partTwoAssetIsBundledAndMatchesEmbeddedText() {
        val asset = assetFile().readText(Charsets.UTF_8)
        assertEquals(asset, StandardV2Prompt.PART_TWO)
        assertEquals(StandardV2Prompt.PART_TWO_SHA256, StandardV2Prompt.sha256Hex(asset))
        assertEquals("VO-98209308AC65", StandardV2Prompt.SEAL_ID)
    }

    @Test fun partTwoCarriesEverySectionAndThePrimeRule() {
        val p = StandardV2Prompt.PART_TWO
        listOf("12 Role and prime rule", "13 Definitions", "14 Inputs and what you may verify", "15 Method",
            "16 Language", "17 The report", "18 When something fails", "19 Matter block", "20 Wording to use").forEach {
            assertTrue("missing $it", p.contains(it))
        }
        assertTrue(p.contains(StandardV2Prompt.SYSTEM_INSTRUCTION))
        assertTrue(p.contains("They are never softened to \"might\", \"possibly\", \"appears to\" or \"suggests\"."))
        assertTrue(p.contains("A seal proves the truth of the record"))
        assertTrue(p.contains("INDETERMINATE DUE TO CONCEALMENT | A forensic classification, not an accusation."))
        assertTrue(p.contains("Context | Does it still hold once the surrounding words, dates, versions and identities are read? | Compare it with"))
        assertTrue(p.trimEnd().endsWith("Both are given, with what is needed to settle it."))
    }

    @Test fun reportWriterPromptUsesStandardV2Verbatim() {
        val prompt = ConstitutionalPrompt.reportWriter()
        assertTrue(prompt.contains(StandardV2Prompt.SYSTEM_INSTRUCTION))
        assertTrue(prompt.contains(StandardV2Prompt.PART_TWO.trimEnd()))
        assertTrue(prompt.contains("VO-98209308AC65"))
        assertFalse(prompt.contains("VO-465462861DE4"))
    }

    @Test fun reportPromptBuilderUsesStandardV2AndMatterBlock() {
        val prompt = V21PromptBuilder.buildPrompt(
            V21MatterEvidence(caseName = "Test matter", sourceName = "bundle.pdf", sourceSha512 = "ab", totalPages = 2)
        )
        assertTrue(prompt.contains(StandardV2Prompt.PART_TWO.trimEnd()))
        assertTrue(prompt.contains("SYSTEM INSTRUCTION (Standard v2.0 section 12)"))
        assertTrue(prompt.contains("PARTY_NAMES:"))
        assertFalse(prompt.contains("VERBATIM SEALED SYSTEM PROMPT v2.1"))
    }

    @Test fun communicatorFollowsPrimeRuleAndLanguageRules() {
        val c = ConstitutionalPrompt.communicatorStandard()
        assertTrue(c.contains("Standard v2.0, seal VO-98209308AC65"))
        assertTrue(c.contains("PRIME RULE:"))
        assertTrue(c.contains("never softened"))
        assertFalse(c.contains("VO-465462861DE4"))
    }

    private fun compose(unread: List<Int> = emptyList()) = V527ReportComposer.build(
        V527ReportInput(
            sourceName = "bundle.pdf", sourceSha512 = "abc", sourceSizeBytes = 10, totalPages = 3,
            unreadPageNumbers = unread,
            aiModelLine = "AI model: gemma-3-4b-it, run on this device."
        )
    ).plainText

    @Test fun unreadPagesAreACoverageLimitNotConcealment() {
        val text = compose(listOf(2))
        assertTrue(text.contains("Coverage limit: PDF page 2 could not be read reliably."))
        text.lines().filter { it.contains("INDETERMINATE DUE TO CONCEALMENT") && !it.contains("Unread pages are listed above as coverage limits") }.forEach {
            assertFalse("unread page labelled concealment: $it", it.contains("PDF page: 2") || it.contains("unread", ignoreCase = true))
        }
        assertTrue(text.contains("cited in the record; not in the bundle").not())
        assertTrue(text.contains("forensic classification, not an accusation"))
    }

    @Test fun reportNamesModelAndWhereItRanAndStandard() {
        val text = compose()
        assertTrue(text.contains("AI Model and Where It Ran"))
        assertTrue(text.contains("AI model: gemma-3-4b-it, run on this device."))
        assertTrue(text.contains("AI and Forensic Engine Standard v2.0 (seal VO-98209308AC65)"))
        assertTrue(text.trimEnd().lines().last { it.isNotBlank() }.trim() == "The verdict on any named person is reserved for the court.")
    }

    @Test fun reportDoesNotDenySealTruth() {
        val text = compose(listOf(1)).lowercase()
        assertFalse(text.contains("does not prove truth"))
        assertFalse(text.contains("does not prove authenticity"))
        assertFalse(text.contains("not a truth oracle"))
        assertTrue(compose().contains("A seal proves the truth of the record"))
    }

    @Test fun verifierAllowsTwoSeparatePassagesOnOnePage() {
        val block = """
            [D-01] R-01 [D]
            Quote A: "The goods were delivered on Monday." || Document type: Letter | Title: t | Person: A | Date: 1 May | PDF page: 3
            Quote B: "The goods were never delivered." || Document type: Letter | Title: t | Person: B | Date: 1 May | PDF page: 3
            These cannot both be true because one says delivered and the other says never delivered.
        """.trimIndent()
        val r = V527ReportVerifier.verifyText(block)
        assertFalse(r.details["T2"].orEmpty(), r.failedTests.any { it.startsWith("T2") })
        val same = block.replace("The goods were never delivered.", "The goods were delivered on Monday.")
        val r2 = V527ReportVerifier.verifyText(same)
        assertTrue(r2.failedTests.any { it.startsWith("T2") })
    }
}
