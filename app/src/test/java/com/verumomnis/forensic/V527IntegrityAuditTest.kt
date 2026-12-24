package com.verumomnis.forensic

import com.verumomnis.forensic.engine.V527IntegrityAudit
import org.junit.Assert.*
import org.junit.Test

class V527IntegrityAuditTest {
    private fun page(
        n: Int,
        text: String,
        fonts: List<String> = listOf("Helvetica"),
        invisible: Boolean = false,
        largeImgs: Int = 0,
        totalImgs: Int = 0
    ) = V527IntegrityAudit.PageSignals(n, text, fonts, invisible, largeImgs, totalImgs)

    @Test
    fun detectsAllSpecIntegrityIndicatorsWithExpertExaminationAndPageAnchors() {
        val pages = listOf(
            page(1, "VERUM OMNIS SEALED ORIGINAL | Seal: VO-AAAAAAAAAAAA | page 1/10\nAgreement cover"),
            page(2, "Seal: VO-AAAAAAAAAAAA\nHidden text layer", listOf("HiddenHorzOCR")),
            page(3, "Bank statement dated Mon. Mar 28. 2024 signed below", invisible = true),
            page(4, "Chat export 2024/03/28, 14:22 2024/03/28, 14:22"),
            page(5, "Media IMG-20240328-WA0001.jpg and IMG-20240328-WA0003.jpg and IMG-20240328-WA0002.jpg", largeImgs = 1, totalImgs = 1),
            page(6, "Page 12/30", ),
            page(7, "Page 13/30"),
            page(8, "Page 3/30 — [Date] [Company Registration Number]")
        )
        val res = V527IntegrityAudit.audit(
            pages, producer = "pdf-lib", creator = "Exporter",
            creationText = "2024-01-01", modificationText = "2024-06-01",
            eofCount = 2, subject = "Seal VO-BBBBBBBBBBBB"
        )
        val codes = res.indicators.map { it.substringBefore(' ') }.toSet()
        assertTrue("Expected HIDDEN_OCR_TEXT_OVERLAY in $codes", "HIDDEN_OCR_TEXT_OVERLAY" in codes)
        assertTrue("Expected WEEKDAY_DATE_MISMATCH in $codes", "WEEKDAY_DATE_MISMATCH" in codes)
        assertTrue("Expected DUPLICATED_CHAT_TIMESTAMP in $codes", "DUPLICATED_CHAT_TIMESTAMP" in codes)
        assertTrue("Expected WHATSAPP_MEDIA_OMITTED_OR_UNORDERED in $codes", "WHATSAPP_MEDIA_OMITTED_OR_UNORDERED" in codes)
        assertTrue("Expected REORDERED_EMBEDDED_COUNTERS in $codes", "REORDERED_EMBEDDED_COUNTERS" in codes)
        assertTrue("Expected UNFILLED_SIGNATURE_OR_FORM_PLACEHOLDER in $codes", "UNFILLED_SIGNATURE_OR_FORM_PLACEHOLDER" in codes)

        res.indicators.forEach { ind ->
            assertTrue("Missing Recommended examination: $ind", ind.contains("Recommended examination:"))
            val tail = ind.substringAfterLast("Recommended examination:")
            assertTrue("Expert named: $ind", tail.contains("examiner", true) || tail.contains("analyst", true))
            assertTrue("Page anchor present: $ind", ind.contains("PDF page:"))
            assertFalse("No percentages in signals: $ind", "%" in ind)
            assertFalse("Does not assert forgery as fact: $ind", ind.contains("is forged", ignoreCase = true))
        }
        val wd = res.indicators.first { it.startsWith("WEEKDAY_DATE_MISMATCH") }
        assertTrue(wd.contains("PDF page: 3") && wd.contains("Thursday"))
        assertEquals("VO-BBBBBBBBBBBB", res.outerSealId)
        assertTrue(res.summaryLines.any { it.contains("B2 SEAL AUDIT") })
    }

    @Test
    fun buildsContiguousSealRangeAuditTableAndValidWeekdayNotFlagged() {
        val pages = (1..4).map { p ->
            page(p, "VERUM OMNIS SEALED ORIGINAL | Seal: ${if (p <= 2) "VO-111111111111" else "VO-222222222222"} | page $p/4\nTuesday, March 26, 2024 content $p")
        }
        val res = V527IntegrityAudit.audit(pages, null, null, null, null, 1, null)
        assertEquals(2, res.sealRanges.size)
        assertEquals(1, res.sealRanges[0].startPage)
        assertEquals(2, res.sealRanges[0].endPage)
        assertEquals("VO-111111111111", res.outerSealId)
        assertFalse(res.indicators.any { it.startsWith("WEEKDAY_DATE_MISMATCH") })
    }

}
