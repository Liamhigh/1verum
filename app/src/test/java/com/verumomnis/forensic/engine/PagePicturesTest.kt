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
            maxPictures = 1) { Ocr(2) { _, _ -> "Words." } }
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
        assertTrue(page.summary().contains("no words in a picture on page(s) 1"))
    }

    @Test fun anExhibitThatComesBackOnManyPagesIsNotABackground() {
        val exhibit = picture("exhibit")
        val watermark = PictureArea(0f, 0f, 1f, 1f, 900, 1200, "watermark")
        val left = PdfPagePictures.toRead(List(8) { if (it < 5) listOf(exhibit, watermark) else listOf(watermark) }, List(8) { emptyList() })
        assertEquals(List(5) { "exhibit" }, left.flatten().map { it.key })
    }

    @Test fun aKnownPictureIsReusedPastTheLimitAndAnotherSizeIsReadAgain() {
        val ocr = Ocr(3) { _, _ -> "Words of the exhibit." }
        val small = PictureArea(0.1f, 0.1f, 0.4f, 0.3f, 600, 800, "a")
        val pages = extractPdfPages(List(3) { typed }, true, 30, 200, maxPictures = 1,
            pictures = listOf(listOf(picture("a")), listOf(picture("a")), listOf(small))) { ocr }.coverage.pages
        assertEquals(1, ocr.calls.size)
        assertEquals(listOf(0, 0, 1), pages.map { it.picturesUnread })
    }

    @Test fun aBlankReadingIsNotReusedForTheNextPage() {
        val ocr = Ocr(2) { index, _ -> if (index == 0) "" else "Words after all." }
        val pages = extractPdfPages(List(2) { typed }, true, 30, 200, pictures = List(2) { listOf(picture("a")) }) { ocr }.coverage.pages
        assertTrue(pages[1].extractedText!!.endsWith("Words after all."))
        assertEquals(1, pages[0].picturesWithoutWords)
    }

    @Test fun aPageCutIntoTilesIsReadWholeAndASheetOfPicturesBesideTextIsLimitedAndNamed() {
        val tiles = List(20) { PictureArea(0f, it * 0.05f, 1f, it * 0.05f + 0.05f, 900, 90, "t$it") }
        val whole = Ocr(4) { _, _ -> "The scanned page." }
        val scanned = extractPdfPages(listOf("$typed\n$footer", "$typed\n$footer", footer, footer), true, 30, 200,
            pictures = listOf(emptyList(), emptyList(), tiles, emptyList())) { whole }.coverage
        assertEquals(listOf(2 to null), whole.calls)
        assertEquals(OCR, scanned.pages[2].status)
        assertFalse(scanned.incomplete)
        val sheet = extractPdfPages(listOf(typed), true, 30, 200, pictures = listOf(tiles)) { Ocr(1) { _, _ -> "Words." } }.coverage
        assertEquals(8, sheet.pages.single().picturesUnread)
        assertTrue(sheet.incomplete)
    }

    @Test fun aPageThatCouldNotBeFollowedIsNamedBesideTypedText() {
        val lost = PictureArea(0f, 0f, 1f, 1f, 0, 0, "lost", lost = true)
        val coverage = extractPdfPages(listOf(typed), true, 30, 200, pictures = listOf(listOf(picture("a"), lost))) { Ocr(1) { _, _ -> "Words." } }.coverage
        assertEquals(1, coverage.pages.single().picturesUnread)
        assertTrue(coverage.summary().contains("a picture was not, on page(s) 1"))
    }

    @Test fun aLongScreenshotKeepsTheFewTypedWordsOfItsPage() {
        val long = PictureArea(0.4f, 0.05f, 0.5f, 0.95f, 700, 5000, "long")
        val page = extractPdfPages(listOf("Exhibit 7"), true, 30, 200, pictures = listOf(listOf(long))) { Ocr(1) { _, _ -> "The whole chat." } }.coverage.pages.single()
        assertEquals("Exhibit 7\n\nThe whole chat.", page.extractedText)
    }

    @Test fun anUnreadPictureCanBeReadAgainAndTheTypedTextStays() {
        val first = extractPdfPages(listOf(typed), true, 30, 200, pictures = listOf(listOf(picture("a")))) { Ocr(1) { _, _ -> error("synthetic") } }.coverage
        assertEquals(listOf(1), first.remainingPages.map { it.page })
        val attempt = com.verumomnis.forensic.model.PdfRetryAttempt("again", "2027-01-01T08:00:00Z", listOf(1))
        val failed = retryPdfPages(first, attempt, 200) { Ocr(1) { _, _ -> error("synthetic") } }.coverage
        assertEquals(typed, failed.pages.single().extractedText)
        assertTrue(failed.incomplete)
        val done = retryPdfPages(first, attempt, 200) { Ocr(1) { _, _ -> "$typed\nThe words of the picture." } }.coverage
        assertEquals("$typed\n\nThe words of the picture.", done.pages.single().extractedText)
        assertEquals(TEXT_LAYER, done.pages.single().status)
        assertFalse(done.incomplete)
        assertTrue(done.remainingPages.isEmpty())
    }

    @Test fun textStandingOnAPictureMeansItWasReadAndAWatermarkIsLeftOut() {
        fun line(text: String, y: Float) = PlacedLine(text, FloatArray(text.length * 2) { if (it % 2 == 0) 0.5f else y })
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

    private fun line(text: String, x: Float, y: Float) = PlacedLine(text, FloatArray(text.length * 2) { if (it % 2 == 0) x else y })

    @Test fun aStampInTheMiddleOfTheScanDoesNotCountAsItsWords() {
        val stamp = listOf("Registry of sealed exhibits, page", "Scan this square to check the seal", "REGISTRY", "Case 4711, part of the same bundle")
        // Short words of the page's own at its edges, so that only its place shows that the stamp is one.
        val placed = List(4) { i ->
            val own = listOf("ab", "cd", "ef", "gh").map { it + "wxyz"[i] }
            listOf(line(own[0], 0.1f, 0.02f), line(own[1], 0.1f, 0.05f)) + stamp.mapIndexed { n, text -> line("$text ${i + 1}", 0.3f, 0.2f + n * 0.2f) } +
                listOf(line(own[2], 0.1f, 0.94f), line(own[3], 0.1f, 0.97f))
        }
        val stamps = RepeatedLines.stamps(placed)
        assertEquals(4, stamps.size)
        val layers = placed.map { page -> page.joinToString("\n") { it.text } }
        assertEquals("abw\ncdw\nefw\nghw", RepeatedLines.of(layers, stamps).withoutRepeated(layers[0]))
        assertEquals(listOf(1, 1, 1, 1), PdfPagePictures.toRead(List(4) { listOf(picture("scan$it", 0.1f).copy(top = 0f, bottom = 1f)) }, placed).map { it.size })
        val pages = extractPdfPages(layers, true, 30, 200, pictures = List(4) { listOf(picture("scan$it")) }, stamps = stamps) {
            Ocr(4) { index, _ -> if (index == 3) "REGISTRY 4\nScan this square to check the seal 4" else "The signed lease." }
        }.coverage.pages
        assertEquals(listOf(OCR, OCR, OCR, UNREAD), pages.map { it.status })
    }

    @Test fun aLongSealedScanDoesNotEndAtTheLimitForWholePages() {
        val seal = "VERUM OMNIS SEALED ORIGINAL | Seal: VO-AAAAAAAAAAAA | page"
        val scan = picture("scan").copy(top = 0f, bottom = 1f)
        val pages = extractPdfPages(List(6) { "$seal ${it + 1}/6" }, true, 30, 2, pictures = List(6) { listOf(scan.copy(key = "scan$it")) }) {
            Ocr(6) { index, _ -> "Words of page $index." }
        }.coverage.pages
        assertTrue(pages.all { it.status == OCR })
        assertEquals("$seal 6/6\n\nWords of page 5.", pages.last().extractedText)
    }

    @Test fun anUnreadableTextLayerWithASmallPictureIsStillReadAsAWholePage() {
        val whole = Ocr(1) { _, _ -> "The whole page." }
        val page = extractPdfPages(listOf("\u0000".repeat(60)), true, 30, 200, pictures = listOf(listOf(picture("a")))) { whole }.coverage.pages.single()
        assertEquals(listOf(0 to null), whole.calls)
        assertEquals("The whole page.", page.extractedText)
    }

    @Test fun wordsThatMoveAboutAndCopiesOfOnePageAreNotAStamp() {
        val form = "Name of the applicant as given in the register"
        assertTrue(RepeatedLines.stamps(List(4) { listOf(line(form, 0.1f, 0.1f + it * 0.1f), line("Entry ${"abcd"[it]}", 0.1f, 0.9f)) }).none { "applicant" in it })
        assertTrue(RepeatedLines.stamps(List(4) { listOf(line(form, 0.1f, 0.1f), line("Entry", 0.1f, 0.9f)) }).isEmpty())
    }

    @Test fun theSameFaintPageUnderOtherPrintIsReadAgain() {
        val page = PictureArea(0f, 0f, 1f, 1f, 800, 1150, "blank")
        val read = PdfPagePictures.toRead(List(2) { listOf(page, PictureArea(0.1f, 0.2f, 0.8f, 0.8f, 1260, 1530, "print$it")) }, List(2) { emptyList() })
        val texts = extractPdfPages(List(2) { typed }, true, 30, 200, pictures = read) { Ocr(2) { index, _ -> "Words of page $index." } }.coverage.pages
        assertEquals(listOf("$typed\n\nWords of page 0.", "$typed\n\nWords of page 1."), texts.map { it.extractedText })
    }

    @Test fun aScanStoredAsAFaintPageWithSharperPartsIsReadOnceAndAFineScreenshotOnItByItself() {
        val page = PictureArea(0f, 0f, 1f, 1f, 800, 1150, "page")
        val print = PictureArea(0.1f, 0.2f, 0.8f, 0.8f, 1260, 1530, "print")
        val chat = PictureArea(0.1f, 0.2f, 0.3f, 0.6f, 1080, 2400, "chat")
        val read = PdfPagePictures.toRead(listOf(listOf(page, print), listOf(page.copy(key = "other"), chat)), List(2) { emptyList() })
        assertEquals(listOf(listOf("page+print"), listOf("other", "chat")), read.map { p -> p.map { it.key } })
        assertEquals(1800 to 2588, read[0].single().let { it.pixelWidth to it.pixelHeight })
        assertEquals(1080, read[1].last().pixelWidth)
    }
}
