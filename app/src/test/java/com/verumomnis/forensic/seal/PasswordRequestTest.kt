package com.verumomnis.forensic.seal

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.pdmodel.PDDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PasswordRequestTest {
    @Test
    fun askLinkRoundTripMatchesWebsiteShape() {
        val sha = "ab".repeat(64)
        val link = PasswordRequest.askLink("VO-693D9D10BFC0", Instant.parse("2026-12-31T02:57:23Z"), sha)!!
        assertTrue(link, link.contains("?ask=VO-693D9D10BFC0.20261231T025723Z." + "ab".repeat(16)))
        val ask = PasswordRequest.parseAsk(link.substringAfter("ask="))
        assertNotNull(ask)
        assertEquals("VO-693D9D10BFC0", ask!!.sealId)
        assertEquals("2026-12-31T02:57:23Z", ask.sealedAt)
    }

    @Test
    fun lockedMarkerIsReadableAndPdfStillOpensWithPassword() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val src = javaClass.classLoader!!.getResourceAsStream("website-cover-qr/sample-evidence.pdf")!!.use { it.readBytes() }
        val sealed = DocumentSealer.sealWithBundledWatermark(
            ctx, src,
            DocumentSealer.SealOptions(
                timestampMs = Instant.parse("2026-12-31T02:57:23Z").toEpochMilli(),
                anchorToBlockchain = false,
                originalName = "Sample evidence.pdf",
                password = "correct horse"
            )
        )
        val mark = PasswordRequest.readLocked(sealed.sealedPdf)
        assertNotNull(mark)
        assertEquals(sealed.sealId, mark!!.sealId)
        PDDocument.load(sealed.sealedPdf, "correct horse").use { assertTrue(it.numberOfPages > 0) }
    }

    @Test
    fun recordRoundTrip() {
        val record = PasswordRequest.buildRecord(
            name = "Ada",
            company = "",
            ask = null,
            inside = PasswordRequest.LockedMark("VO-693D9D10BFC0", "2026-12-31T02:57:23Z"),
            fileName = "locked.pdf",
            sha512 = "cd".repeat(64),
            requestedAt = "2026-12-31T04:00:00Z"
        )
        val text = PasswordRequest.recordText(record)
        assertEquals(record, PasswordRequest.parseRecord(text))
        val pdf = PasswordRequest.requestPdf(record, null)
        assertTrue(pdf.size > 100)
    }
}
