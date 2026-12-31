package com.verumomnis.forensic.seal

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Reads an OpenTimestamps receipt and reports the timestamp facts in it.
 * It never says whether a document is genuine: that check stays on the website.
 */
object ReceiptFacts {
    fun describe(proof: ByteArray, checkNetwork: Boolean): String {
        val s = OtsReceipt.summary(proof)
        if (!s.valid) return "This file is not a readable OpenTimestamps receipt." + (s.error?.let { " ($it)" } ?: "")
        val lines = mutableListOf<String>()
        lines += "Receipt digest (SHA-256): " + s.digestHex
        if (s.pending.isNotEmpty()) {
            lines += "Accepted for the Bitcoin blockchain by: " + s.pending.joinToString { it.uri }
        }
        if (!s.hasBitcoin) {
            lines += "Bitcoin block: not in this receipt yet. It is added once Bitcoin has confirmed it."
        } else {
            lines += "Bitcoin attestation names block " + s.bitcoinHeights.joinToString()
        }
        if (checkNetwork) {
            val check = AnchorUpgrader.upgradeAndCheck(proof)
            if (!s.hasBitcoin && check.summary.hasBitcoin) {
                lines += "After asking the calendars, the upgraded receipt names block " + check.summary.bitcoinHeights.joinToString()
            }
            val chain = check.chain
            if (chain != null) {
                lines += "Block check: " + chain.message
                chain.blockTime?.let {
                    lines += "Bitcoin block time (UTC): " +
                        DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss").withZone(ZoneOffset.UTC).format(Instant.ofEpochSecond(it))
                }
            } else if (!check.summary.hasBitcoin) {
                lines += "No Bitcoin block could be read now: Bitcoin has not confirmed it yet, or the calendars could not be reached."
            }
        }
        lines += "These are facts about the receipt only. To check whether a sealed document matches it, open the Verification Hub at verumglobal.foundation/verify.html."
        lines += "You can also check the receipt yourself at opentimestamps.org and look up the block at mempool.space."
        return lines.joinToString("\n")
    }

    /** Legacy digest formulas, so a receipt can be matched to the formula that produced it. */
    fun legacyDigestFromHexText(sha512Hex: String): String =
        OtsReceipt.toHex(java.security.MessageDigest.getInstance("SHA-256").digest(sha512Hex.trim().lowercase().toByteArray(Charsets.UTF_8)))

    fun legacyDigestFromDecodedBytes(sha512Hex: String): String =
        OtsReceipt.toHex(java.security.MessageDigest.getInstance("SHA-256").digest(OtsReceipt.hex(sha512Hex.trim().lowercase())))
}
