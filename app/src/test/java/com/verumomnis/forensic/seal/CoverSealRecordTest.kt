package com.verumomnis.forensic.seal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverSealRecordTest {
    private val sha = "1c2357933ef2babbaa5cfc89b77e71d23a26cb3d648a9680e1a5eccad54a0669" +
        "2292f01ad2ec8c1873a7cdc575b97e80a79d58d6d78f4959c40487fef1fee5e2"
    private val link = "https://verumglobal.foundation/verify.html?h=1c2357933ef2babbaa5cfc89b77e71d2&m=eyJ2IjoiMS4yIn0%3D"

    @Test
    fun recordCarriesSealIdTimePagesFullHashTypeAndLink() {
        val text = CoverSealRecord.build(
            CoverSealRecord.Input("VO-1C2357933EF2", 1798019579000L, 3, true, sha, "private", null, link)
        )
        val lines = text.split("\n")
        assertEquals("VERUM OMNIS - SEALED BUNDLE", lines[0])
        assertEquals("Seal: VO-1C2357933EF2", lines[1])
        assertEquals("Sealed: 2026-12-23 09:52:59 UTC", lines[2])
        assertEquals("Pages: 3 (this cover is page 1)", lines[3])
        assertEquals(sha.substring(0, 64), lines[5])
        assertEquals(sha.substring(64), lines[6])
        assertTrue(text.contains("Seal type: private"))
        assertTrue(text.contains("Verify online: $link"))
    }

    @Test
    fun scannerReadsTheTextRecord() {
        val text = CoverSealRecord.build(
            CoverSealRecord.Input("VO-1C2357933EF2", 1798019579000L, 2, false, sha, "private", null, link)
        )
        val p = CoverSealRecord.parse(text)
        assertNotNull(p)
        assertEquals("VO-1C2357933EF2", p!!.sealId)
        assertEquals("2026-12-23 09:52:59 UTC", p.sealedAt)
        assertEquals("2", p.pages)
        assertEquals(sha, p.sha512)
        assertEquals("private", p.sealType)
        assertEquals(link, p.verifyUrl)
    }

    @Test
    fun websiteCoverRecordWithLocalTimeParses() {
        val web = "VERUM OMNIS - SEALED BUNDLE\nSeal: VO-7F2C6814F2AE\nSealed: 18/12/2026 09:52:59 Africa/Johannesburg\n" +
            "Pages: 7 (this cover is page 1)\nSHA-512 (file as uploaded, before the seal):\n" +
            "7f2c6814f2ae5d085763fe0c9536423f04675a5a309709341b77b0b1601df0f4\nd94c0f54f1567e629264b6ec74c0c3dcc1e1aa08b5aa5e05201c1ade92d82f65\n" +
            "Seal type: private (free tier)\nVerify online: https://verumglobal.foundation/verify.html?h=7f2c6814f2ae5d085763fe0c9536423f&s=VO-7F2C6814F2AE\n" +
            "Seals prove integrity and time of sealing only."
        val p = CoverSealRecord.parse(web)!!
        assertEquals("18/12/2026 09:52:59 Africa/Johannesburg", p.sealedAt)
        assertEquals(128, p.sha512!!.length)
        assertTrue(p.verifyUrl!!.contains("s=VO-7F2C6814F2AE"))
    }

    @Test
    fun oldLinkQrAndOtherTextAreNotTextRecords() {
        assertNull(CoverSealRecord.parse(link))
        assertNull(CoverSealRecord.parse("{\"v\":\"VO-DSS-1.2\"}"))
        assertNull(CoverSealRecord.parse(null))
    }

    @Test
    fun foreignVerifyLinkIsNotOffered() {
        val p = CoverSealRecord.parse("VERUM OMNIS - SEALED BUNDLE\nSeal: VO-1C2357933EF2\nVerify online: https://example.com/verify.html")!!
        assertNull(p.verifyUrl)
    }

    @Test
    fun subjectMarkerMatchesTheWebsite() {
        assertEquals("|OTS:DELIVERED-FILE-SHA256", DocumentSealer.OTS_DELIVERED_FILE_MARKER)
    }
}
