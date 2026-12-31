package com.verumomnis.forensic.seal

import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Batch 2: receipt parsing, upgrade and Bitcoin block check against real receipts. */
class OtsReceiptTest {
    private fun res(name: String) = javaClass.classLoader!!.getResourceAsStream("ots/" + name)!!.use { it.readBytes() }

    private val client = OkHttpClient()
    private fun online(): Boolean = runCatching {
        client.newCall(Request.Builder().url("https://mempool.space/api/blocks/tip/height").build()).execute().use { it.isSuccessful }
    }.getOrDefault(false)

    private val fetcher = OtsReceipt.CalendarFetcher { url ->
        runCatching {
            client.newCall(Request.Builder().url(url).header("Accept", "application/vnd.opentimestamps.v1").build())
                .execute().use { it.code to it.body?.bytes() }
        }.getOrDefault(-1 to null)
    }
    private val getter = OtsReceipt.HttpGetter { url ->
        runCatching {
            client.newCall(Request.Builder().url(url).build()).execute().use { if (it.isSuccessful) it.body?.string() else null }
        }.getOrNull()
    }

    @Test
    fun parsesConfirmedAndPendingReceipts() {
        val c = OtsReceipt.summary(res("v2-confirmed.ots"))
        assertTrue(c.error ?: "", c.valid)
        assertEquals("1e366ababb7878d798afd29d8d49ee41c498d2de1cbad382d93c7bca45fc03ba", c.digestHex)
        assertEquals(listOf(981574L), c.bitcoinHeights)
        val p = OtsReceipt.summary(res("v2-pending.ots"))
        assertTrue(p.error ?: "", p.valid)
        assertEquals(c.digestHex, p.digestHex)
        assertFalse(p.hasBitcoin)
        assertTrue(p.pending.any { it.uri.contains("calendar.opentimestamps.org") })
        val a = OtsReceipt.summary(res("audio-confirmed.ots"))
        assertEquals(listOf(981680L), a.bitcoinHeights)
    }

    @Test
    fun rejectsNonReceipts() {
        assertFalse(OtsReceipt.summary("not an ots".toByteArray()).valid)
        assertFalse(OtsReceipt.summary(ByteArray(0)).valid)
    }

    @Test
    fun serializeRoundTrips() {
        val bytes = res("v2-confirmed.ots")
        val p = OtsReceipt.parse(bytes)
        assertArrayEquals(bytes, OtsReceipt.serialize(p, bytes))
    }

    @Test
    fun upgradesPendingReceiptFromItsCalendar() {
        assumeTrue(online())
        val pending = res("v2-pending.ots")
        val r = OtsReceipt.upgrade(pending, fetcher)
        assertEquals(r.message, OtsReceipt.UpgradeStatus.CONFIRMED, r.status)
        val s = OtsReceipt.summary(r.bytes)
        assertTrue(s.hasBitcoin)
        assertEquals(981574L, s.bitcoinHeights.first())
        // original untouched
        assertArrayEquals(res("v2-pending.ots"), pending)
    }

    @Test
    fun confirmsBlockAgainstExplorers() {
        assumeTrue(online())
        val r = OtsReceipt.checkChain(res("v2-confirmed.ots"), getter)
        assertEquals(r.message, OtsReceipt.ChainStatus.CONFIRMED, r.status)
        assertEquals(981574L, r.height)
        val a = OtsReceipt.checkChain(res("audio-confirmed.ots"), getter)
        assertEquals(a.message, OtsReceipt.ChainStatus.CONFIRMED, a.status)
        assertEquals(981680L, a.height)
    }

    @Test
    fun reportsMismatchWhenBlockRootDiffers() {
        val fake = OtsReceipt.HttpGetter { url ->
            when {
                url.contains("block-height") -> "00".repeat(32)
                else -> "{\"merkle_root\":\"" + "11".repeat(32) + "\",\"timestamp\":1798216782}"
            }
        }
        assertEquals(OtsReceipt.ChainStatus.MISMATCH, OtsReceipt.checkChain(res("v2-confirmed.ots"), fake).status)
        val down = OtsReceipt.HttpGetter { null }
        assertEquals(OtsReceipt.ChainStatus.UNAVAILABLE, OtsReceipt.checkChain(res("v2-confirmed.ots"), down).status)
        assertEquals(OtsReceipt.ChainStatus.NO_ATTESTATION, OtsReceipt.checkChain(res("v2-pending.ots"), down).status)
    }
}
