package com.verumomnis.forensic.engine

import com.verumomnis.forensic.model.PageReadStatus.*
import org.junit.Assert.*
import org.junit.Test

/** A typed line on a page must not hide the words in its picture (KNOWN_BUGS BUG-021). */
class PagePicturesTest {
    private val footer = "Confidential – Registry Case #4711"
    private fun picture(key: String, top: Float = 0.1f) = PictureArea(0.1f, top, 0.9f, top + 0.4f, 600, 800, key)

    private class Ocr(override val pageCount: Int, val read: (Int, PictureArea?) -> String) : PdfOcrPages {
        val calls = mutableListOf<Pair<Int, String?>>()
        override fun recognise(index: Int): String { calls += index to null; return read(index, null) }
        override fun recognisePicture(index: Int, picture: PictureArea): String { calls += index to picture.key; return read(index, picture) }
        override fun close() {}
    }

    private val typed = "A typed page with quite enough words of its own to be read as text."

    @Test fun aPageWithOnlyTheRunningFooterIsReadFromItsPicture() {
        val layers = listOf("$typed\n$footer", "$typed again\n$footer", footer, footer)
        val ocr = Ocr(4) { _, _ -> "The supplier keeps seventy per cent." }
        val result = extractPdfPages(layers, true, 30, 200, pictures = listOf(emptyList(), emptyList(), listOf(picture("a")), emptyList())) { ocr }
        assertEquals(listOf(2 to "a"), ocr.calls)
        assertEquals(listOf(TEXT_LAYER, TEXT_LAYER, OCR, TEXT_LAYER), result.coverage.pages.map { it.status })
        assertEquals("$footer\n\nThe supplier keeps seventy per cent.", result.coverage.pages[2].extractedText)
        assertFalse(result.coverage.incomplete)
    }

    @Test fun aTypedPageKeepsItsTextAndGainsTheWordsOfItsPictures() {
        val ocr = Ocr(1) { _, p -> if (p?.key == "a") "They sell our goods here." else "Is the van booked?" }
        val page = extractPdfPages(listOf(typed), true, 30, 200, pictures = listOf(listOf(picture("a"), picture("b", 0.5f)))) { ocr }
            .coverage.pages.single()
        assertEquals("$typed\n\nThey sell our goods here.\n\nIs the van booked?", page.extractedText)
        assertEquals(TEXT_LAYER, page.status)
        assertEquals(2, page.picturesRead)
        assertTrue(page.extractedText!!.takeLast(page.pictureTextChars).startsWith("They sell"))
        assertEquals("Embedded PDF text, and on-device OCR of the pictures", page.textSource)
    }

    @Test fun theSamePictureIsReadOnceAndItsWordsStandOnEveryPageThatShowsIt() {
        val ocr = Ocr(2) { _, _ -> "Words of the exhibit." }
        val result = extractPdfPages(listOf(typed, "$typed Second copy."), true, 30, 200, pictures = List(2) { listOf(picture("same")) }) { ocr }
        assertEquals(1, ocr.calls.size)
        assertTrue(result.coverage.pages.all { "Words of the exhibit." in it.extractedText!! })
    }

    @Test fun aPictureThatCouldNotBeReadIsNamedAndTheReadingIsNotComplete() {
        val limited = extractPdfPages(listOf(typed, typed), true, 30, 200, pictures = listOf(listOf(picture("a")), listOf(picture("b"))),
            maxPicturePages = 1) { Ocr(2) { _, _ -> "Words." } }
        assertEquals(listOf(0, 1), limited.coverage.pages.map { it.picturesUnread })
        assertTrue(limited.coverage.incomplete)
        assertTrue(limited.coverage.summary().contains("a picture was not, on page(s) 2"))
        val failing = extractPdfPages(listOf(typed), true, 30, 200, pictures = listOf(listOf(picture("a")))) { Ocr(1) { _, _ -> error("synthetic") } }
        assertEquals(typed, failing.coverage.pages.single().extractedText)
        assertTrue(failing.coverage.incomplete)
        val none = extractPdfPages(listOf(typed), true, 30, 200, pictures = listOf(listOf(picture("a")))) { error("no renderer") }
        assertEquals(TEXT_LAYER, none.coverage.pages.single().status)
        assertTrue(none.coverage.incomplete)
    }

    @Test fun aPhotographWithoutWordsIsNotCalledUnreadBesideTypedText() {
        val page = extractPdfPages(listOf(typed), true, 30, 200, pictures = listOf(listOf(picture("a")))) { Ocr(1) { _, _ -> "" } }.coverage
        assertEquals("embedded_text_and_no_words_found_in_pictures", page.pages.single().reason)
        assertFalse(page.incomplete)
    }

    @Test fun textStandingOnAPictureMeansItWasReadAndAWatermarkIsLeftOut() {
        fun line(text: String, y: Float) = PlacedLine(text, text.map { 0.5f to y })
        val covered = listOf(line("Recognised earlier by another program, all of it.", 0.3f))
        val onlyFooter = listOf(line("$footer and a long tail of words", 0.3f))
        val pages = List(6) { i -> listOf(picture("p$i"), PictureArea(0f, 0f, 1f, 1f, 900, 1200, "watermark")) }
        val left = PdfPagePictures.toRead(pages, listOf(covered) + List(5) { onlyFooter })
        assertEquals(listOf(0, 1, 1, 1, 1, 1), left.map { it.size })
        assertTrue(left.flatten().none { it.key == "watermark" })
    }

    @Test fun copiesOfAnEmailAreNotTakenForHeaders() {
        val mail = "From: A\nTo: B\nThe first line of the message itself\nA second line\nAnd a third\nRegards\nA"
        assertTrue("The first line of the message itself" in RepeatedLines.of(List(4) { mail }).withoutRepeated(mail))
    }

    @Test fun anOrdinaryPictureIsOneViewAndALongScreenshotIsReadInOverlappingStrips() {
        fun plan(w: Float, h: Float, px: Int) = PictureStrips.plan(w, h, px, 2600, 200f / 72f, PictureArea.LONG, 2400, 240, 12)
        val small = plan(180f, 180f, 600)
        assertEquals(1, small.strips.size)
        assertEquals(1200, small.width)
        val scan = plan(595f, 842f, 2480)
        assertEquals(1, scan.strips.size)
        assertTrue(scan.strips.single().height <= 2600)
        val long = plan(60f, 700f, 1080)
        assertTrue(long.strips.size > 1)
        assertTrue(long.strips.zipWithNext().all { (a, b) -> b.top < a.top + a.height })
        assertTrue(long.strips.last().let { it.top + it.height } >= (700f * long.scale).toInt())
        assertEquals("One line here\nTwo line here\nThree line here\nYes",
            PictureStrips.join(listOf("One line here\nTwo line here", "Two line here\nThree line here\nYes")))
    }
}
