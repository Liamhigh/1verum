package com.verumomnis.forensic.engine

import org.junit.Assert.*
import org.junit.Test

/** A report relied on by its number and not in the file (KNOWN_BUGS BUG-022). Invented references. */
class CitedRecordsTest {
    private val cites = "This report builds on the findings of Report QX-BF-2031-0419 dated 19 May 2031."

    @Test fun aReportCitedByItsNumberAndCarriedByNoPageIsNamedWithEveryPageThatCitesIt() {
        val pages = mapOf(
            1 to "Report Reference: QX-BF-2031-0423-SUPP\nSupplementary to: QX-BF-2031-0419", 3 to cites,
            9 to "Following the pattern in the\nprimary report (QX-BF-2031-0419), the offer was made."
        )
        assertEquals(listOf(CitedRecords.Missing("Report", "QX-BF-2031-0419", listOf(1, 3, 9))), CitedRecords.notInBundle(pages))
    }

    @Test fun aReportThatIsInTheFileOrIsTheFileItselfIsNotMissing() {
        assertTrue(CitedRecords.notInBundle(mapOf(1 to cites, 2 to "Report Reference: QX-BF-2031-0419 | Date: 19 May 2031")).isEmpty())
        assertTrue(CitedRecords.notInBundle(mapOf(1 to cites, 2 to "REPORT QX-BF-2031-0419\nThe findings follow.")).isEmpty())
        assertTrue(CitedRecords.notInBundle(mapOf(1 to cites), listOf("QX-BF-2031-0419.pdf")).isEmpty())
    }

    @Test fun aShortCitationAndALongerNumberDoNotMakeItPresent() {
        val body = "The offer was made in the spring.\nIt was not answered.\nNothing else was sent.\nThe buyer waited.\n"
        fun missing(page: String, vararg own: String) = CitedRecords.notInBundle(mapOf(1 to page), own.toList()).map { it.reference }
        assertEquals(listOf("QX-BF-2031-0419"), missing("See Report QX-BF-2031-0419."))
        assertEquals(listOf("QX-BF-2031-0419"), missing("The offer is in Report No. QX-BF-2031-0419, and it was late."))
        assertEquals(listOf("QX-BF-2031-0419"), missing("$body The same is said in the report\nQX-BF-2031-0419\n$body"))
        assertEquals(listOf("QX-BF-2031-0419"), missing(cites, "QX-BF-2031-0419-ANNEXES.pdf"))
        assertTrue(missing("Report No. QX-BF-2031-0419\n$body").isEmpty())
        assertTrue(missing("Report No. QX-BF-2031-0419 Date: 4 March 2031\n$body").isEmpty())
    }

    @Test fun aCaseNumberAShortLabelAndAStandardAreNotMissingDocuments() {
        assertTrue(CitedRecords.notInBundle(mapOf(1 to "See Case CCT999/31, letter AF3/AF4, certificate ISO-27001 and the judgment of 2031-05-19.")).isEmpty())
    }

    @Test fun pagesThatFollowOnAreGivenAsARange() {
        assertEquals("PDF page: 4, PDF page: 5, PDF page: 47 to PDF page: 226", V527ReportComposer.pageList(listOf(5, 4) + (47..226)))
        val scattered = V527ReportComposer.pageList((1..40).map { it * 2 } + (100..109))
        assertEquals((1..12).joinToString(", ") { "PDF page: ${it * 2}" } + " (plus 38 further page(s))", scattered)
    }

    @Test fun aSmudgeReadAsTwoOrThreeLettersIsNotACountry() {
        assertEquals("South Africa", V527ReportComposer.jurisdictionsNamed(listOf("Registry of South Africa", "1234 rol aed :", "the FRANCH ~ uae", "AED")))
        assertEquals("United Arab Emirates", V527ReportComposer.jurisdictionsNamed(listOf("A fee of AED 4,000 was paid.")))
        assertEquals("United Arab Emirates and South Africa", V527ReportComposer.jurisdictionsNamed(listOf("An office in Dubai", "The SAPS docket")))
    }
}
