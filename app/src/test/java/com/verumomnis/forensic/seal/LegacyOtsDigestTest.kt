package com.verumomnis.forensic.seal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class LegacyOtsDigestTest {
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it.toInt() and 0xff) }

    @Test
    fun legacyDigestHashesTheHexTextLikeTheWebsite() {
        val sha512 = "ab".repeat(64)
        val expected = hex(MessageDigest.getInstance("SHA-256").digest(sha512.toByteArray(Charsets.UTF_8)))
        val actual = hex(com.verumomnis.forensic.blockchain.OpenTimestampsService.sha256OfSha512(sha512.uppercase()))
        assertEquals(expected, actual)
        assertEquals(expected, ReceiptFacts.legacyDigestFromHexText(sha512))
        assertNotEquals(expected, ReceiptFacts.legacyDigestFromDecodedBytes(sha512))
    }

    @Test
    fun receiptFactsNeverJudgeADocument() {
        val bad = ReceiptFacts.describe(byteArrayOf(1, 2, 3), checkNetwork = false)
        assertTrue(bad.contains("not a readable"))
        val proof = javaClass.classLoader!!.getResourceAsStream("ots/v2-confirmed.ots")!!.use { it.readBytes() }
        val text = ReceiptFacts.describe(proof, checkNetwork = false)
        assertTrue(text, text.contains("981574"))
        assertTrue(text, text.contains("Verification Hub"))
        assertTrue(!text.contains("Genuine", ignoreCase = true))
    }
}
